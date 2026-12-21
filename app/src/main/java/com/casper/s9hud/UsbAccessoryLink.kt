package com.casper.s9hud

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * Direct USB AOA (Android Open Accessory) stream receiver for Galaxy S9 HUD.
 * - Keeps main phone Wireless Android Auto completely undisturbed (no Wi-Fi/tethering/BT).
 * - Matches exclusively manufacturer="CasperEV", model="CasperS9HUD".
 * - Reuses existing telemetry/media JSON payloads wrapped in CHUD binary framing.
 * - Decodes optional camera frames (JPEG / NV21 / RGB565) on a coalesced low-priority worker
 *   and sends timing ACKs back to Gen5W for real-car latency/CPU benchmarking.
 */
class UsbAccessoryLink(
    private val context: Context,
    private val artCache: AlbumArtCache,
    private val onTelemetry: (TelemetryData, TelemetryStats) -> Unit,
    private val onMedia: (MediaData) -> Unit,
    private val onCameraFrame: (CameraFrameData) -> Unit,
    private val onStateChanged: (UsbLinkState, String) -> Unit
) {
    private val appCtx = context.applicationContext
    private val usbManager = appCtx.getSystemService(Context.USB_SERVICE) as? UsbManager

    @Volatile
    private var started = false

    @Volatile
    private var linkState: UsbLinkState = UsbLinkState.DISCONNECTED

    @Volatile
    private var detailText: String = "대기 중"

    private val openLock = Any()
    private val writeLock = Any()
    private var activeAccessory: UsbAccessory? = null
    private var pfd: ParcelFileDescriptor? = null
    private var outStream: BufferedOutputStream? = null
    private var readerThread: Thread? = null
    private var receiverRegistered = false

    private val seqFilter = SeqFilter()
    private val mediaExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "hud-usb-media").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }

    private val pendingCameraRef = AtomicReference<UsbFrameCodec.CameraPayload?>(null)
    private val cameraSignal = Object()
    private var cameraThread: Thread? = null

    // 2-slot ping-pong double buffers (zero tearing/flicker, zero per-frame allocation)
    private val rgb565Bmps = arrayOfNulls<Bitmap>(2)
    private var rgb565Slot = 0
    private val nv21Bmps = arrayOfNulls<Bitmap>(2)
    private var nv21Slot = 0
    private var nv21ArgbBuf: IntArray? = null
    private var camFpsWindowStart = 0L
    private var camFpsFrames = 0
    private var camFpsBytes = 0L
    private var camCurrentFps = 0f
    private var camThroughputKBps = 0f

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent == null) return
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    val acc = extractAccessory(intent)
                    if (granted && acc != null && matchesCasperHud(acc)) {
                        openAccessory(acc)
                    } else if (!granted) {
                        updateState(UsbLinkState.PERMISSION_REQUIRED, "USB 권한 거부됨")
                    }
                }
                UsbManager.ACTION_USB_ACCESSORY_ATTACHED -> {
                    val acc = extractAccessory(intent)
                    if (acc != null && matchesCasperHud(acc)) {
                        tryAttachAccessory(acc)
                    }
                }
                UsbManager.ACTION_USB_ACCESSORY_DETACHED -> {
                    val acc = extractAccessory(intent)
                    if (acc == null || acc == activeAccessory) {
                        closeAccessory("USB 분리됨")
                    }
                }
            }
        }
    }

    fun getState(): UsbLinkState = linkState
    fun getDetail(): String = detailText

    fun start() {
        if (started) return
        started = true
        registerReceiver()
        startCameraWorker()
        scanExistingAccessories()
    }

    fun stop() {
        started = false
        unregisterReceiver()
        closeAccessory("중지됨")
        synchronized(cameraSignal) {
            cameraSignal.notifyAll()
        }
        cameraThread?.interrupt()
        cameraThread = null
        mediaExecutor.shutdownNow()
    }

    fun handleIntent(intent: Intent?) {
        if (intent == null || !started) return
        if (UsbManager.ACTION_USB_ACCESSORY_ATTACHED == intent.action) {
            val acc = extractAccessory(intent)
            if (acc != null && matchesCasperHud(acc)) {
                tryAttachAccessory(acc)
                return
            }
        }
        scanExistingAccessories()
    }

    fun scanExistingAccessories() {
        val mgr = usbManager ?: return
        if (activeAccessory != null && pfd != null) return
        val list = try {
            mgr.accessoryList
        } catch (_: Throwable) {
            null
        } ?: return
        val match = list.firstOrNull { matchesCasperHud(it) } ?: return
        tryAttachAccessory(match)
    }

    private fun tryAttachAccessory(acc: UsbAccessory) {
        val mgr = usbManager ?: return
        if (mgr.hasPermission(acc)) {
            openAccessory(acc)
        } else {
            updateState(UsbLinkState.PERMISSION_REQUIRED, "USB 액세서리 권한 요청 중")
            try {
                val flags = if (Build.VERSION.SDK_INT >= 31) {
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                } else {
                    PendingIntent.FLAG_UPDATE_CURRENT
                }
                val permIntent = Intent(ACTION_USB_PERMISSION).setPackage(appCtx.packageName)
                val pi = PendingIntent.getBroadcast(appCtx, 0, permIntent, flags)
                mgr.requestPermission(acc, pi)
            } catch (e: Throwable) {
                Log.w(TAG, "USB accessory requestPermission failed: ${e.message}")
            }
        }
    }

    private fun openAccessory(acc: UsbAccessory) {
        val mgr = usbManager ?: return
        synchronized(openLock) {
            if (pfd != null && activeAccessory == acc) return
            closeAccessoryLocked(null)
            val opened = try {
                mgr.openAccessory(acc)
            } catch (e: Throwable) {
                Log.w(TAG, "openAccessory failed: ${e.message}")
                null
            }
            if (opened == null) {
                updateState(UsbLinkState.DISCONNECTED, "액세서리 열기 실패")
                return
            }
            activeAccessory = acc
            pfd = opened
            val fd = opened.fileDescriptor
            val input = BufferedInputStream(FileInputStream(fd), 32 * 1024)
            outStream = BufferedOutputStream(FileOutputStream(fd), 8 * 1024)
            seqFilter.reset()
            updateState(UsbLinkState.CONNECTED, "USB AOA 직결 (${acc.model})")
            readerThread = Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
                runReadLoop(input)
            }, "hud-usb-aoa-rx").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun runReadLoop(input: BufferedInputStream) {
        var receivedCount = 0L
        var parseErrors = 0L
        var windowStartMs = SystemClock.elapsedRealtime()
        var windowCount = 0
        var currentHz = 0f

        try {
            while (started && pfd != null) {
                val frame = UsbFrameCodec.readNextFrame(input) ?: break
                val nowMs = SystemClock.elapsedRealtime()
                when (frame.type) {
                    UsbFrameCodec.TYPE_TELEMETRY -> {
                        val json = String(frame.payload, StandardCharsets.UTF_8)
                        val data = PacketParser.parseTelemetry(json, nowMs)
                        if (data == null) {
                            parseErrors++
                            continue
                        }
                        if (!seqFilter.shouldAccept(data.seq, nowMs)) {
                            continue
                        }
                        receivedCount++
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
                                receivedCount = receivedCount,
                                droppedOutOfOrder = seqFilter.droppedCount,
                                parseErrors = parseErrors,
                                lastSeq = seqFilter.lastSeq,
                                hz = currentHz
                            )
                        )
                    }
                    UsbFrameCodec.TYPE_MEDIA -> {
                        val json = String(frame.payload, StandardCharsets.UTF_8)
                        mediaExecutor.execute { handleMediaJson(json) }
                    }
                    UsbFrameCodec.TYPE_CAMERA -> {
                        val cam = UsbFrameCodec.decodeCameraPayload(frame.payload)
                        if (cam != null) {
                            // Latest-frame coalescing: drop older unread camera frame immediately
                            pendingCameraRef.set(cam)
                            synchronized(cameraSignal) {
                                cameraSignal.notifyAll()
                            }
                        }
                    }
                }
            }
        } catch (e: Throwable) {
            if (started) {
                Log.w(TAG, "USB AOA read loop ended: ${e.message}")
            }
        } finally {
            closeAccessory("USB 스트림 종료")
        }
    }

    private fun handleMediaJson(jsonText: String) {
        val parsed = PacketParser.parseMedia(jsonText)
        val respJson = if (parsed == null) {
            """{"ok":false,"error":"invalid_media_json"}"""
        } else {
            val artwork = if (parsed.artBase64 != null) {
                artCache.decodeAndPut(parsed.trackId, parsed.artBase64)
            } else {
                artCache.get(parsed.trackId)
            }
            val fromCache = parsed.artBase64 == null && artwork != null
            val artCached = artwork != null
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
            JSONObject()
                .put("ok", true)
                .put("track_id", parsed.trackId)
                .put("art_cached", artCached)
                .put("from_cache", fromCache)
                .put("need_art", !artCached)
                .toString()
        }
        sendAckFrame(UsbFrameCodec.TYPE_MEDIA_ACK, respJson)
    }

    private fun startCameraWorker() {
        cameraThread = Thread({
            while (started) {
                val job = pendingCameraRef.getAndSet(null)
                if (job == null) {
                    var shouldExit = false
                    synchronized(cameraSignal) {
                        if (!started) {
                            shouldExit = true
                        } else if (pendingCameraRef.get() == null) {
                            try {
                                cameraSignal.wait(2000L)
                            } catch (_: InterruptedException) {
                                shouldExit = true
                            }
                        }
                    }
                    if (shouldExit) break
                    continue
                }
                decodeAndDispatchCamera(job)
            }
        }, "hud-usb-cam-decode").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 2
            start()
        }
    }

    private fun decodeAndDispatchCamera(cam: UsbFrameCodec.CameraPayload) {
        val t0 = SystemClock.elapsedRealtimeNanos()
        val bmp = when (cam.format) {
            UsbFrameCodec.CAM_FMT_JPEG -> decodeJpeg(cam)
            UsbFrameCodec.CAM_FMT_RGB565 -> decodeRgb565(cam)
            UsbFrameCodec.CAM_FMT_NV21 -> decodeNv21(cam)
            else -> null
        }
        val decodeMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f
        if (bmp != null) {
            val nowMs = SystemClock.elapsedRealtime()
            if (camFpsWindowStart == 0L) {
                camFpsWindowStart = nowMs
            }
            camFpsFrames++
            camFpsBytes += cam.dataLength.toLong()
            val dt = nowMs - camFpsWindowStart
            if (dt >= 500L) {
                camCurrentFps = camFpsFrames * 1000f / dt
                camThroughputKBps = (camFpsBytes / 1024f) * (1000f / dt)
                camFpsFrames = 0
                camFpsBytes = 0L
                camFpsWindowStart = nowMs
            }
            onCameraFrame(
                CameraFrameData(
                    seq = cam.seq,
                    format = cam.format,
                    width = bmp.width,
                    height = bmp.height,
                    bitmap = bmp,
                    decodeMs = decodeMs,
                    fps = camCurrentFps,
                    bytes = cam.dataLength,
                    throughputKBps = camThroughputKBps,
                    receivedAtMs = nowMs
                )
            )
            val ack = JSONObject()
                .put("type", "cam_ack")
                .put("seq", cam.seq)
                .put("fmt", cam.format)
                .put("rx_bytes", cam.dataLength)
                .put("decode_ms", "%.2f".format(decodeMs).toDouble())
                .put("fps", "%.1f".format(camCurrentFps).toDouble())
                .put("kbps", "%.1f".format(camThroughputKBps).toDouble())
                .put("sent_ms", cam.sentElapsedMs)
                .toString()
            sendAckFrame(UsbFrameCodec.TYPE_CAMERA_ACK, ack)
        }
    }

    private fun decodeJpeg(cam: UsbFrameCodec.CameraPayload): Bitmap? {
        return try {
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeByteArray(cam.data, cam.dataOffset, cam.dataLength, opts)
        } catch (_: Throwable) {
            null
        }
    }

    private fun decodeRgb565(cam: UsbFrameCodec.CameraPayload): Bitmap? {
        val needed = cam.width * cam.height * 2
        if (cam.dataLength < needed) return null
        return try {
            // Ping-pong double buffer: write back slot while HudView renders front slot
            val slot = rgb565Slot
            rgb565Slot = 1 - slot
            var bmp = rgb565Bmps[slot]
            if (bmp == null || bmp.isRecycled || bmp.width != cam.width || bmp.height != cam.height) {
                bmp = Bitmap.createBitmap(cam.width, cam.height, Bitmap.Config.RGB_565)
                rgb565Bmps[slot] = bmp
            }
            bmp.copyPixelsFromBuffer(ByteBuffer.wrap(cam.data, cam.dataOffset, needed))
            bmp
        } catch (_: Throwable) {
            null
        }
    }

    private fun decodeNv21(cam: UsbFrameCodec.CameraPayload): Bitmap? {
        val w = cam.width
        val h = cam.height
        val frameSize = w * h
        val needed = frameSize + (frameSize / 2)
        if (cam.dataLength < needed) return null
        return try {
            var argb = nv21ArgbBuf
            if (argb == null || argb.size != frameSize) {
                argb = IntArray(frameSize)
                nv21ArgbBuf = argb
            }
            nv21ToArgb(cam.data, cam.dataOffset, w, h, argb)
            val slot = nv21Slot
            nv21Slot = 1 - slot
            var bmp = nv21Bmps[slot]
            if (bmp == null || bmp.isRecycled || bmp.width != w || bmp.height != h) {
                bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                nv21Bmps[slot] = bmp
            }
            bmp.setPixels(argb, 0, w, 0, 0, w, h)
            bmp
        } catch (_: Throwable) {
            null
        }
    }

    private fun sendAckFrame(type: Byte, json: String) {
        synchronized(writeLock) {
            val os = outStream ?: return
            try {
                UsbFrameCodec.writeJsonFrame(os, type, json)
            } catch (e: Throwable) {
                Log.w(TAG, "USB ACK write failed: ${e.message}")
            }
        }
    }

    private fun closeAccessory(reason: String) {
        synchronized(openLock) {
            closeAccessoryLocked(reason)
        }
    }

    private fun closeAccessoryLocked(reason: String?) {
        synchronized(writeLock) {
            try {
                outStream?.close()
            } catch (_: Throwable) {
            }
            outStream = null
        }
        try {
            pfd?.close()
        } catch (_: Throwable) {
        }
        pfd = null
        activeAccessory = null
        readerThread?.interrupt()
        readerThread = null
        if (reason != null) {
            updateState(UsbLinkState.DISCONNECTED, reason)
        }
    }

    private fun updateState(state: UsbLinkState, detail: String) {
        linkState = state
        detailText = detail
        onStateChanged(state, detail)
    }

    private fun registerReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_ACCESSORY_ATTACHED)
            addAction(UsbManager.ACTION_USB_ACCESSORY_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            appCtx.registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            appCtx.registerReceiver(usbReceiver, filter)
        }
        receiverRegistered = true
    }

    private fun unregisterReceiver() {
        if (!receiverRegistered) return
        try {
            appCtx.unregisterReceiver(usbReceiver)
        } catch (_: Throwable) {
        }
        receiverRegistered = false
    }

    @Suppress("DEPRECATION")
    private fun extractAccessory(intent: Intent): UsbAccessory? {
        return if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
        } else {
            intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY)
        }
    }

    companion object {
        private const val TAG = "CasperHUD-USB"
        const val ACTION_USB_PERMISSION = "com.casper.s9hud.USB_ACCESSORY_PERMISSION"
        const val AOA_MANUFACTURER = "CasperEV"
        const val AOA_MODEL = "CasperS9HUD"

        fun matchesCasperHud(acc: UsbAccessory?): Boolean {
            if (acc == null) return false
            return AOA_MANUFACTURER.equals(acc.manufacturer, ignoreCase = true) &&
                AOA_MODEL.equals(acc.model, ignoreCase = true)
        }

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
