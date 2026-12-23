package com.casper.s9hud

import android.content.Context
import android.content.Intent
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.io.BufferedInputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Unidirectional read-only CDC-ACM (/dev/ttyGS0) USB receiver for Rooted Galaxy S9 HUD.
 *
 * Safety guarantees:
 * - Zero AOA (no UsbAccessory, no 18d1:2d00..2d05, never interferes with main-phone Wireless AA).
 * - Zero network sockets (no TCP/UDP/RNDIS).
 * - Manual-only activation: starts DISABLED on app launch and NEVER modifies USB ConfigFS
 *   or persist.sys.usb.config. Only frees /dev/ttyGS0 from DR-daemon when the user manually
 *   enables USB RX; ffs.adb remains 100% untouched and reboot restores stock state completely.
 * - Strictly unidirectional: read-only `cat /dev/ttyGS0` with L2 CRC16-CCITT-FALSE validation
 *   and zero ACK/TX writes back to Gen5W.
 */
class UsbAccessoryLink(
    private val context: Context,
    private val artCache: AlbumArtCache,
    private val onTelemetry: (TelemetryData, TelemetryStats) -> Unit,
    private val onMedia: (MediaData) -> Unit,
    private val onCameraFrame: (CameraFrameData) -> Unit,
    private val onStateChanged: (UsbLinkState, String) -> Unit
) {
    @Volatile
    private var started = false

    @Volatile
    private var manualEnabled = false

    @Volatile
    private var linkState: UsbLinkState = UsbLinkState.DISCONNECTED

    @Volatile
    private var detailText: String = "대기 중 (수동 ON 필요)"

    @Volatile
    var rxCount: Long = 0L
        private set

    @Volatile
    var crcErrorCount: Long = 0L
        private set

    @Volatile
    var parseErrorCount: Long = 0L
        private set

    @Volatile
    var currentHz: Float = 0f
        private set

    private val lock = Any()
    private var readerThread: Thread? = null
    private var catProcess: java.lang.Process? = null
    private val seqFilter = SeqFilter()
    private val mediaExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "hud-cdc-media").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }

    fun getState(): UsbLinkState = linkState
    fun getDetail(): String = detailText
    fun isManualEnabled(): Boolean = manualEnabled

    fun start() {
        started = true
        // Manual-only: do NOT auto-enable /dev/ttyGS0 or mutate USB state on startup
        if (!manualEnabled) {
            updateState(UsbLinkState.DISCONNECTED, "대기 중 (수동 ON 필요)")
        }
    }

    fun stop() {
        started = false
        manualEnabled = false
        stopReaderProcess("중지됨")
        mediaExecutor.shutdownNow()
    }

    // Legacy compatibility no-ops (AOA removed)
    fun handleIntent(@Suppress("UNUSED_PARAMETER") intent: Intent?) {}
    fun scanExistingAccessories() {}

    fun setManualEnabled(enabled: Boolean) {
        if (manualEnabled == enabled) return
        manualEnabled = enabled
        if (enabled) {
            rxCount = 0L
            crcErrorCount = 0L
            parseErrorCount = 0L
            currentHz = 0f
            seqFilter.reset()
            startReaderLoop()
        } else {
            stopReaderProcess("수동 OFF (대기 중)")
        }
    }

    private fun startReaderLoop() {
        synchronized(lock) {
            stopReaderProcessLocked(null)
            updateState(UsbLinkState.DISCONNECTED, "ttyGS0 준비 중...")
            val t = Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
                runCdcReadLoop()
            }, "hud-cdc-ttygs0-rx").apply {
                isDaemon = true
            }
            readerThread = t
            t.start()
        }
    }

    private fun runCdcReadLoop() {
        var preparedOnce = false
        while (started && manualEnabled) {
            if (!preparedOnce) {
                val prepOk = prepareTtyGs0ViaRoot()
                if (!prepOk) {
                    updateState(UsbLinkState.DISCONNECTED, "ttyGS0 준비 실패 (루트/권한 확인)")
                    if (!sleepQuiet(1500L)) break
                    continue
                }
                preparedOnce = true
            }

            var proc: java.lang.Process? = null
            try {
                // Strictly read-only stream from /dev/ttyGS0 (zero writes, works under SELinux Enforcing)
                proc = ProcessBuilder("su", "-c", "exec cat $TTY_DEVICE")
                    .redirectErrorStream(false)
                    .start()
                synchronized(lock) {
                    if (!started || !manualEnabled) {
                        proc.destroy()
                        return
                    }
                    catProcess = proc
                }

                updateState(UsbLinkState.CONNECTED, "CDC-ACM 읽기 전용 ($TTY_DEVICE)")
                val input = BufferedInputStream(proc.inputStream, 16 * 1024)
                val reader = UsbFrameCodec.L2FrameReader(input)

                var windowStartMs = SystemClock.elapsedRealtime()
                var windowCount = 0

                while (started && manualEnabled) {
                    val frame = reader.nextFrame() ?: break
                    crcErrorCount = reader.crcErrorCount
                    val nowMs = SystemClock.elapsedRealtime()
                    when (frame.type) {
                        UsbFrameCodec.TYPE_HUD_JSON -> {
                            val json = String(frame.payload, Charsets.UTF_8)
                            val data = PacketParser.parseTelemetry(json, nowMs)
                            if (data == null) {
                                parseErrorCount++
                                continue
                            }
                            if (!seqFilter.shouldAccept(data.seq, nowMs)) {
                                continue
                            }
                            rxCount++
                            windowCount++
                            val elapsed = nowMs - windowStartMs
                            if (elapsed >= 1000L) {
                                currentHz = windowCount * 1000f / elapsed
                                windowCount = 0
                                windowStartMs = nowMs
                            }
                            onTelemetry(
                                data,
                                TelemetryStats(
                                    receivedCount = rxCount,
                                    droppedOutOfOrder = seqFilter.droppedCount,
                                    parseErrors = parseErrorCount + crcErrorCount,
                                    lastSeq = seqFilter.lastSeq,
                                    hz = currentHz
                                )
                            )
                        }
                        UsbFrameCodec.TYPE_MEDIA_JSON -> {
                            val json = String(frame.payload, Charsets.UTF_8)
                            mediaExecutor.execute { handleMediaJson(json) }
                        }
                    }
                    crcErrorCount = reader.crcErrorCount
                }
                crcErrorCount = reader.crcErrorCount
            } catch (e: Throwable) {
                if (started && manualEnabled) {
                    Log.w(TAG, "CDC-ACM read loop error: ${e.message}")
                }
            } finally {
                try {
                    proc?.destroy()
                } catch (_: Throwable) {
                }
                synchronized(lock) {
                    if (catProcess === proc) {
                        catProcess = null
                    }
                }
            }

            if (started && manualEnabled) {
                updateState(UsbLinkState.DISCONNECTED, "ttyGS0 재오픈 대기 (1초)")
                preparedOnce = false
                if (!sleepQuiet(1000L)) break
            }
        }
    }

    /**
     * Frees /dev/ttyGS0 from Samsung DR-daemon (ddexe) and configures raw line discipline.
     * NEVER touches adbd, ffs.adb, or persist.sys.usb.config.
     */
    private fun prepareTtyGs0ViaRoot(): Boolean {
        val cmd = "pkill -f 'cat /dev/ttyGS0' 2>/dev/null || true; " +
            "stop DR-daemon 2>/dev/null || true; " +
            "[ -e $TTY_DEVICE ] && " +
            "(if [ -x /data/adb/magisk/busybox ]; then " +
            "/data/adb/magisk/busybox stty -F $TTY_DEVICE raw -echo -echoe -echok -echonl -icanon -isig -icrnl -inlcr -ixon -ixoff -istrip -opost clocal -crtscts; " +
            "else stty -F $TTY_DEVICE 0:0:cbd:a00:3:1c:7f:15:4:0:1:0:11:13:1a:0:12:f:17:16:0:0:0; fi) 2>/dev/null || true; " +
            "[ -r $TTY_DEVICE ]"
        var proc: java.lang.Process? = null
        return try {
            proc = ProcessBuilder("su", "-c", cmd)
                .redirectErrorStream(true)
                .start()
            val finished = proc.waitFor(3000L, TimeUnit.MILLISECONDS)
            if (!finished) {
                proc.destroyForcibly()
                false
            } else {
                proc.exitValue() == 0
            }
        } catch (e: Throwable) {
            Log.w(TAG, "prepareTtyGs0ViaRoot failed: ${e.message}")
            false
        } finally {
            try {
                proc?.destroy()
            } catch (_: Throwable) {
            }
        }
    }

    private fun handleMediaJson(jsonText: String) {
        val parsed = PacketParser.parseMedia(jsonText) ?: return
        val artwork = if (parsed.artBase64 != null) {
            artCache.decodeAndPut(parsed.trackId, parsed.artBase64)
        } else {
            artCache.get(parsed.trackId)
        }
        val fromCache = parsed.artBase64 == null && artwork != null
        onMedia(
            MediaData(
                trackId = parsed.trackId,
                title = parsed.title,
                artist = parsed.artist,
                artwork = artwork,
                fromCache = fromCache,
                updatedAtMs = SystemClock.elapsedRealtime()
            )
        )
    }

    private fun stopReaderProcess(reason: String) {
        synchronized(lock) {
            stopReaderProcessLocked(reason)
        }
    }

    private fun stopReaderProcessLocked(reason: String?) {
        val proc = catProcess
        catProcess = null
        if (proc != null) {
            try {
                proc.destroy()
            } catch (_: Throwable) {
            }
            try {
                proc.destroyForcibly()
            } catch (_: Throwable) {
            }
            Thread({
                var killer: java.lang.Process? = null
                try {
                    killer = ProcessBuilder("su", "-c", "pkill -f 'cat /dev/ttyGS0' 2>/dev/null || true")
                        .redirectErrorStream(true)
                        .start()
                    killer.waitFor(1500L, TimeUnit.MILLISECONDS)
                } catch (_: Throwable) {
                } finally {
                    try {
                        killer?.destroy()
                    } catch (_: Throwable) {
                    }
                }
            }, "hud-cdc-cleanup").apply {
                isDaemon = true
                start()
            }
        }
        readerThread?.interrupt()
        readerThread = null
        if (reason != null) {
            currentHz = 0f
            updateState(UsbLinkState.DISCONNECTED, reason)
        }
    }

    private fun updateState(state: UsbLinkState, detail: String) {
        linkState = state
        detailText = detail
        onStateChanged(state, detail)
    }

    private fun sleepQuiet(ms: Long): Boolean {
        return try {
            Thread.sleep(ms)
            true
        } catch (_: InterruptedException) {
            false
        }
    }

    companion object {
        private const val TAG = "CasperHUD-USB"
        private const val TTY_DEVICE = "/dev/ttyGS0"

        // Legacy helper kept untouched so unused MediaTcpServer compiles cleanly
        fun nv21ToArgb(src: ByteArray, off: Int, w: Int, h: Int, argb: IntArray) {
            val frameSize = w * h
            var yp = 0
            for (j in 0 until h) {
                val uvRow = off + frameSize + (j shr 1) * w
                var u = 0
                var v = 0
                for (i in 0 until w) {
                    val y = (src[off + yp].toInt() and 0xFF) - 16
                    val yClamped = if (y < 0) 0 else y
                    if ((i and 1) == 0) {
                        val uvIdx = uvRow + i
                        v = (src[uvIdx].toInt() and 0xFF) - 128
                        u = (src[uvIdx + 1].toInt() and 0xFF) - 128
                    }
                    val y1192 = 1192 * yClamped
                    var r = y1192 + 1634 * v
                    var g = y1192 - 833 * v - 400 * u
                    var b = y1192 + 2066 * u
                    r = r.coerceIn(0, 262143)
                    g = g.coerceIn(0, 262143)
                    b = b.coerceIn(0, 262143)
                    argb[yp] = (0xFF shl 24) or ((r shl 6) and 0xFF0000) or ((g shr 2) and 0xFF00) or ((b shr 10) and 0xFF)
                    yp++
                }
            }
        }
    }
}
