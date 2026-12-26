package com.casper.s9hud

import android.content.Context
import android.content.Intent
import android.os.Process
import android.os.SystemClock
import android.util.Log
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

    @Volatile
    private var rawBytesCount: Long = 0L

    @Volatile
    private var syncMatchCount: Long = 0L

    @Volatile
    private var activeReader: UsbFrameCodec.L2FrameReader? = null

    val liveRawBytes: Long
        get() = activeReader?.rawBytesRead ?: rawBytesCount

    val liveSyncMatches: Long
        get() = activeReader?.syncMatchCount ?: syncMatchCount

    val liveCrcErrors: Long
        get() = activeReader?.crcErrorCount ?: crcErrorCount

    data class GadgetIdentity(
        val vidPid: String,
        val rawIdVendor: String,
        val rawIdProduct: String,
        val product: String,
        val functions: String,
        val udc: String,
        val sysUsbConfig: String,
        val sysUsbConfigfs: String,
        val wlanIp: String,
        val adbTcpPort: String,
        val serialNumber: String = ""
    ) {
        fun isTargetVidPid(): Boolean = vidPid.equals(HUD_VID_PID, ignoreCase = true)

        fun isPureAcmFunction(): Boolean = functions.equals("acm", ignoreCase = true)

        fun isGoogleAoaFallback(): Boolean = vidPid.startsWith("18d1:", ignoreCase = true)

        fun isPureAcmHud(): Boolean =
            isTargetVidPid() && isPureAcmFunction() && udc.isNotEmpty()
    }

    private val lock = Any()
    private val sessionGen = java.util.concurrent.atomic.AtomicInteger(0)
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
        sessionGen.incrementAndGet()
        manualEnabled = enabled
        if (enabled) {
            rxCount = 0L
            crcErrorCount = 0L
            parseErrorCount = 0L
            rawBytesCount = 0L
            syncMatchCount = 0L
            activeReader = null
            currentHz = 0f
            seqFilter.reset()
            startReaderLoop()
        } else {
            stopReaderProcess("수동 OFF (대기 중)")
        }
    }

    /**
     * Re-applies raw tty line discipline, drains stale bytes, and reopens /dev/ttyGS0
     * after brief cable replug ONLY if the user has already manually enabled USB RX.
     */
    fun reopenIfManualEnabled() {
        if (!started || !manualEnabled) return
        sessionGen.incrementAndGet()
        seqFilter.reset()
        startReaderLoop()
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
                val reader = UsbFrameCodec.L2FrameReader(proc.inputStream)
                activeReader = reader

                var windowStartMs = SystemClock.elapsedRealtime()
                var windowCount = 0

                while (started && manualEnabled) {
                    val frame = reader.nextFrame() ?: break
                    rawBytesCount = reader.rawBytesRead
                    syncMatchCount = reader.syncMatchCount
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
                }
                rawBytesCount = reader.rawBytesRead
                syncMatchCount = reader.syncMatchCount
                crcErrorCount = reader.crcErrorCount
            } catch (e: Throwable) {
                if (started && manualEnabled) {
                    Log.w(TAG, "CDC-ACM read loop error: ${e.message}")
                }
            } finally {
                val r = activeReader
                if (r != null) {
                    rawBytesCount = r.rawBytesRead
                    syncMatchCount = r.syncMatchCount
                    crcErrorCount = r.crcErrorCount
                    activeReader = null
                }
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
        val cmd = "pkill -f '[c]at /dev/ttyGS0' 2>/dev/null || true; " +
            "stop DR-daemon 2>/dev/null || true; " +
            "[ -e $TTY_DEVICE ] && chmod 666 $TTY_DEVICE 2>/dev/null || true; " +
            "[ -e $TTY_DEVICE ] && " +
            "(if [ -x /data/adb/magisk/busybox ]; then " +
            "/data/adb/magisk/busybox stty -F $TTY_DEVICE raw -echo -echoe -echok -echonl -icanon -isig -icrnl -inlcr -ixon -ixoff -istrip -opost clocal -crtscts min 0 time 1 && " +
            "/data/adb/magisk/busybox dd if=$TTY_DEVICE of=/dev/null bs=4096 count=4 2>/dev/null || true; " +
            "/data/adb/magisk/busybox stty -F $TTY_DEVICE raw -echo -echoe -echok -echonl -icanon -isig -icrnl -inlcr -ixon -ixoff -istrip -opost clocal -crtscts min 1 time 0; " +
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
            val killGen = sessionGen.get()
            Thread({
                if (sessionGen.get() != killGen || manualEnabled) {
                    return@Thread
                }
                var killer: java.lang.Process? = null
                try {
                    killer = ProcessBuilder("su", "-c", "pkill -f '[c]at /dev/ttyGS0' 2>/dev/null || true")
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
        const val HUD_VID_PID = "1d6b:0104"
        const val HUD_SERIAL_NUMBER = "CASPER-S9-HUD-01"
        const val HUD_MANUFACTURER = "CasperHUD"
        const val HUD_PRODUCT_NAME = "S9-HUD-ACM"
        private const val G1 = "/config/usb_gadget/g1"
        private const val ANDROID0 = "/sys/class/android_usb/android0"
        private const val DEFAULT_UDC_NAME = "10c00000.dwc3"

        private fun runRootCapture(cmd: String, timeoutMs: Long = 4000L): Pair<Int, String> {
            var proc: java.lang.Process? = null
            var readerThread: Thread? = null
            return try {
                proc = ProcessBuilder("su", "-c", cmd)
                    .redirectErrorStream(true)
                    .start()
                val sb = StringBuilder(1024)
                val stream = proc.inputStream
                readerThread = Thread({
                    try {
                        val buf = ByteArray(1024)
                        while (sb.length < 16384) {
                            val n = stream.read(buf)
                            if (n <= 0) break
                            val remaining = 16384 - sb.length
                            sb.append(String(buf, 0, minOf(n, remaining), Charsets.UTF_8))
                        }
                    } catch (_: Throwable) {
                    }
                }, "hud-su-drain").apply {
                    isDaemon = true
                    start()
                }
                val finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
                if (!finished) {
                    proc.destroyForcibly()
                    try {
                        readerThread.join(300L)
                    } catch (_: InterruptedException) {
                    }
                    Pair(-1, "timeout")
                } else {
                    try {
                        readerThread.join(500L)
                    } catch (_: InterruptedException) {
                    }
                    Pair(proc.exitValue(), sb.toString().trim())
                }
            } catch (e: Throwable) {
                Pair(-2, e.message ?: e.javaClass.simpleName)
            } finally {
                try {
                    proc?.destroy()
                } catch (_: Throwable) {
                }
            }
        }

        fun readGadgetIdentityViaRoot(): GadgetIdentity {
            val cmd = "echo \"VID=\$(cat $G1/idVendor 2>/dev/null)\"; " +
                "echo \"PID=\$(cat $G1/idProduct 2>/dev/null)\"; " +
                "echo \"SER=\$(cat $G1/strings/0x409/serialnumber 2>/dev/null)\"; " +
                "echo \"PROD=\$(cat $G1/strings/0x409/product 2>/dev/null)\"; " +
                "echo \"FN=\$(cat $ANDROID0/functions 2>/dev/null)\"; " +
                "echo \"UDC=\$(cat $G1/UDC 2>/dev/null)\"; " +
                "echo \"CFG=\$(getprop sys.usb.config)\"; " +
                "echo \"CFGFS=\$(getprop sys.usb.configfs)\"; " +
                "echo \"WLAN=\$(ip -4 addr show wlan0 2>/dev/null | awk '/inet / {print \$2}' | cut -d/ -f1 | head -n 1)\"; " +
                "echo \"TCP=\$(getprop service.adb.tcp.port)\""
            val (rc, out) = runRootCapture(cmd, 3000L)
            if (rc != 0) {
                return GadgetIdentity("미확인", "", "", "미확인", "", "", "", "", "", "", "")
            }
            val map = HashMap<String, String>()
            for (line in out.lines()) {
                val eq = line.indexOf('=')
                if (eq > 0) {
                    map[line.substring(0, eq).trim()] = line.substring(eq + 1).trim()
                }
            }
            val rawVid = map["VID"] ?: ""
            val rawPid = map["PID"] ?: ""
            val vid = rawVid.removePrefix("0x").removePrefix("0X").lowercase()
            val pid = rawPid.removePrefix("0x").removePrefix("0X").lowercase()
            val vidPid = if (vid.isNotEmpty() && pid.isNotEmpty()) "$vid:$pid" else "미확인"
            return GadgetIdentity(
                vidPid = vidPid,
                rawIdVendor = rawVid,
                rawIdProduct = rawPid,
                product = (map["PROD"] ?: "").ifEmpty { "(없음)" },
                functions = map["FN"] ?: "",
                udc = map["UDC"] ?: "",
                sysUsbConfig = map["CFG"] ?: "",
                sysUsbConfigfs = map["CFGFS"] ?: "",
                wlanIp = map["WLAN"] ?: "",
                adbTcpPort = map["TCP"] ?: "",
                serialNumber = map["SER"] ?: ""
            )
        }

        /**
         * Manual-only runtime switch for Samsung Exynos 9810 (CONFIG_USB_ANDROID_SAMSUNG_COMPOSITE=y):
         * - NEVER unlinks/relinks /config/usb_gadget/g1/configs/b.1/ symlinks (avoids kernel misc_open deadlock).
         * - Sets sys.usb.config=none and sys.usb.configfs=2 (runtime-only) to disable ALL init.usb*.rc
         *   18d1:2d00..2d05 AOA triggers.
         * - Selects pure CDC-ACM via android0/functions="acm" with 0x1d6b:0x0104 / CASPER-S9-HUD-01 / S9-HUD-ACM.
         * - NEVER writes persist.sys.usb.config and NEVER runs on boot — reboot restores stock ADB.
         */
        fun switchToPureAcmGadgetViaRoot(): Pair<Boolean, GadgetIdentity> {
            val cmd = "UDC_VAL=\$(cat $G1/UDC 2>/dev/null); " +
                "[ -z \"\$UDC_VAL\" ] && UDC_VAL=\$(getprop sys.usb.controller); " +
                "[ -z \"\$UDC_VAL\" ] && UDC_VAL=$DEFAULT_UDC_NAME; " +
                "stop DR-daemon >/dev/null 2>&1 || true; " +
                "setprop sys.usb.config none; " +
                "i=0; while [ \$i -lt 15 ] && [ \"\$(getprop sys.usb.state)\" != \"none\" ]; do sleep 0.1; i=\$((i+1)); done; " +
                "setprop sys.usb.configfs 2; " +
                "echo 0 > $ANDROID0/enable 2>/dev/null || true; " +
                "echo 0x1d6b > $G1/idVendor; " +
                "echo 0x0104 > $G1/idProduct; " +
                "echo 0x02 > $G1/bDeviceClass; " +
                "echo 0x00 > $G1/bDeviceSubClass; " +
                "echo 0x00 > $G1/bDeviceProtocol; " +
                "mkdir -p $G1/strings/0x409 2>/dev/null || true; " +
                "echo \"$HUD_SERIAL_NUMBER\" > $G1/strings/0x409/serialnumber; " +
                "echo \"$HUD_MANUFACTURER\" > $G1/strings/0x409/manufacturer; " +
                "echo \"$HUD_PRODUCT_NAME\" > $G1/strings/0x409/product; " +
                "echo \"acm\" > $ANDROID0/functions; " +
                "echo \"\$UDC_VAL\" > $G1/UDC; " +
                "echo 1 > $ANDROID0/enable; " +
                "setprop service.adb.tcp.port 5555; start adbd >/dev/null 2>&1 || true; " +
                "if [ -e $TTY_DEVICE ]; then chmod 666 $TTY_DEVICE 2>/dev/null || true; " +
                "if [ -x /data/adb/magisk/busybox ]; then " +
                "/data/adb/magisk/busybox stty -F $TTY_DEVICE raw -echo -echoe -echok -echonl -icanon -isig -icrnl -inlcr -ixon -ixoff -istrip -opost clocal -crtscts min 1 time 0 </dev/null >/dev/null 2>&1 || true; fi; fi; " +
                "sleep 0.2"
            runRootCapture(cmd, 10000L)
            val id = readGadgetIdentityViaRoot()
            return Pair(id.isPureAcmHud(), id)
        }

        /**
         * Manual-only restore back to stock Samsung runtime USB composite (04e8:6860, mtp,acm,conn_gadget,adb).
         * NEVER touches configs/b.1/ symlinks.
         */
        fun restoreStockGadgetViaRoot(): Pair<Boolean, GadgetIdentity> {
            val cmd = "UDC_VAL=\$(cat $G1/UDC 2>/dev/null); " +
                "[ -z \"\$UDC_VAL\" ] && UDC_VAL=\$(getprop sys.usb.controller); " +
                "[ -z \"\$UDC_VAL\" ] && UDC_VAL=$DEFAULT_UDC_NAME; " +
                "echo 0 > $ANDROID0/enable 2>/dev/null || true; " +
                "setprop sys.usb.configfs 1; " +
                "echo 0x04e8 > $G1/idVendor; " +
                "echo 0x6860 > $G1/idProduct; " +
                "echo 0x00 > $G1/bDeviceClass; " +
                "echo 0x00 > $G1/bDeviceSubClass; " +
                "echo 0x00 > $G1/bDeviceProtocol; " +
                "mkdir -p $G1/strings/0x409 2>/dev/null || true; " +
                "SER_VAL=\$(getprop ro.serialno); " +
                "[ -n \"\$SER_VAL\" ] && echo \"\$SER_VAL\" > $G1/strings/0x409/serialnumber 2>/dev/null || true; " +
                "echo \"SAMSUNG\" > $G1/strings/0x409/manufacturer; " +
                "echo \"SAMSUNG_Android\" > $G1/strings/0x409/product; " +
                "echo \"mtp,acm,conn_gadget,adb\" > $ANDROID0/functions; " +
                "echo \"\$UDC_VAL\" > $G1/UDC; " +
                "echo 1 > $ANDROID0/enable; " +
                "setprop sys.usb.config mtp,conn_gadget,adb; " +
                "start adbd >/dev/null 2>&1 || true; " +
                "start DR-daemon >/dev/null 2>&1 || true; " +
                "sleep 0.2"
            runRootCapture(cmd, 10000L)
            val id = readGadgetIdentityViaRoot()
            return Pair(id.vidPid.equals("04e8:6860", ignoreCase = true), id)
        }
    }
}
