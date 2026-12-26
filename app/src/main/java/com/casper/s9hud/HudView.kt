package com.casper.s9hud

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Hardware-accelerated AMOLED HUD View rendering the single immutable HudUiState via HudRenderers.
 * - Pure #000000 background for zero glare / zero ghost outline on windshield film.
 * - Supports both horizontal (scaleX=-1) and vertical (scaleY=-1) reflection mirroring.
 * - OLED burn-in prevention: 9-point ±3px pixel shifting every 90 seconds.
 * - 500ms blink tick driven only when turn signal / BCW warnings are active.
 * - Preserves CAM benchmark view and unplug countdown / sleep blank screens.
 */
class HudView(context: Context) : View(context) {

    private val density = context.resources.displayMetrics.density
    private val renderers = HudRenderers(density)
    private val uiStateRef = AtomicReference(HudUiState())
    private val cameraRef = AtomicReference<CameraFrameData?>(null)
    private val thermalRef = AtomicReference<ThermalPowerState?>(null)
    private val telemetryRef = AtomicReference<TelemetryData?>(null)
    private val statsRef = AtomicReference<TelemetryStats?>(null)
    private val mediaRef = AtomicReference<MediaData?>(null)

    private val handler = Handler(Looper.getMainLooper())
    private var pixelShiftIndex = 0
    @Volatile
    private var pixelShiftX = 0f
    @Volatile
    private var pixelShiftY = 0f
    private var blinkOn = true
    private val blinkScheduled = AtomicBoolean(false)

    // --- Pre-allocated Paints for Camera Benchmark / Sleep / Countdown ---
    private val rectA = RectF()
    private val rectB = RectF()
    private val artPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val artBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(90, 255, 255, 255)
    }
    private val camMetaBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(200, 12, 16, 22)
    }
    private val camMetaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        color = Color.rgb(220, 232, 240)
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
        color = Color.rgb(176, 190, 197)
        letterSpacing = 0.03f
    }
    private val warnNumPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        fontFeatureSettings = "tnum"
        color = Color.rgb(255, 179, 0)
    }

    private val pixelShiftRunnable = object : Runnable {
        override fun run() {
            pixelShiftIndex = (pixelShiftIndex + 1) % PIXEL_SHIFT_OFFSETS.size
            val offset = PIXEL_SHIFT_OFFSETS[pixelShiftIndex]
            pixelShiftX = offset.first
            pixelShiftY = offset.second
            postInvalidateOnAnimation()
            handler.postDelayed(this, PIXEL_SHIFT_INTERVAL_MS)
        }
    }

    private val blinkRunnable = object : Runnable {
        override fun run() {
            blinkScheduled.set(false)
            val st = uiStateRef.get()
            if (st.bcw.anyActive || st.turnSignal != TurnSignalState.OFF) {
                blinkOn = !blinkOn
                postInvalidateOnAnimation()
                if (blinkScheduled.compareAndSet(false, true)) {
                    handler.postDelayed(this, BLINK_INTERVAL_MS)
                }
            } else {
                blinkOn = true
            }
        }
    }

    @Volatile
    var mirrorEnabled: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                postInvalidateOnAnimation()
            }
        }

    @Volatile
    var mirrorVertical: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                postInvalidateOnAnimation()
            }
        }

    @Volatile
    var controlsOverlayOpen: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                postInvalidateOnAnimation()
            }
        }

    @Volatile
    var cameraViewMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                postInvalidateOnAnimation()
            }
        }

    @Volatile
    var unplugCountdownSec: Int = 0
        set(value) {
            if (field != value) {
                field = value
                postInvalidateOnAnimation()
            }
        }

    @Volatile
    var blankedForSleep: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                postInvalidateOnAnimation()
            }
        }

    @Volatile
    var localEndpointHint: String = "USB CDC-ACM 연결 대기 중"
        set(value) {
            if (field != value) {
                field = value
                if (cameraViewMode) {
                    postInvalidateOnAnimation()
                }
            }
        }

    fun getPixelShiftX(): Float = pixelShiftX
    fun getPixelShiftY(): Float = pixelShiftY

    fun updateUiState(state: HudUiState) {
        uiStateRef.set(state)
        if (state.bcw.anyActive || state.turnSignal != TurnSignalState.OFF) {
            ensureBlinkRunning()
        }
        postInvalidateOnAnimation()
    }

    fun updateTelemetry(data: TelemetryData, stats: TelemetryStats) {
        telemetryRef.set(data)
        statsRef.set(stats)
        if (cameraViewMode) {
            postInvalidateOnAnimation()
        }
    }

    fun updateMedia(media: MediaData) {
        mediaRef.set(media)
    }

    fun updateThermal(state: ThermalPowerState) {
        thermalRef.set(state)
    }

    fun updateCameraFrame(frame: CameraFrameData?) {
        cameraRef.set(frame)
        if (cameraViewMode) {
            postInvalidateOnAnimation()
        }
    }

    fun getLastTelemetry(): TelemetryData? = telemetryRef.get()
    fun getLastMedia(): MediaData? = mediaRef.get()
    fun getLastThermal(): ThermalPowerState? = thermalRef.get()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        handler.removeCallbacks(pixelShiftRunnable)
        handler.postDelayed(pixelShiftRunnable, PIXEL_SHIFT_INTERVAL_MS)
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(pixelShiftRunnable)
        handler.removeCallbacks(blinkRunnable)
        blinkScheduled.set(false)
        super.onDetachedFromWindow()
    }

    private fun ensureBlinkRunning() {
        if (blinkScheduled.compareAndSet(false, true)) {
            blinkOn = true
            handler.postDelayed(blinkRunnable, BLINK_INTERVAL_MS)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // Pure OLED black clear
        canvas.drawColor(Color.BLACK)
        if (blankedForSleep) return

        val state = uiStateRef.get()
        val flipX = if (mirrorEnabled) -1f else 1f
        val flipY = if (mirrorVertical) -1f else 1f

        canvas.save()
        if (flipX < 0f || flipY < 0f) {
            canvas.scale(flipX, flipY, w * 0.5f, h * 0.5f)
        }

        // Film attachment alignment mode uses full exact screen edges (0..w, 0..h) without pixel shift
        if (state.filmAttachMode) {
            renderers.drawFilmAlignmentGrid(canvas, w, h)
            canvas.restore()
            return
        }

        canvas.translate(pixelShiftX, pixelShiftY)

        if (unplugCountdownSec > 0) {
            warnNumPaint.textSize = h * 0.19f
            canvas.drawText("${unplugCountdownSec}s", w * 0.5f, h * 0.48f, warnNumPaint)
            hintPaint.textSize = h * 0.055f
            canvas.drawText("전원 차단됨 — 절전 대기 중 (터치 시 취소)", w * 0.5f, h * 0.62f, hintPaint)
            canvas.restore()
            return
        }

        if (cameraViewMode) {
            drawCameraBenchmarkScreen(canvas, telemetryRef.get(), cameraRef.get(), SystemClock.elapsedRealtime(), w, h)
            canvas.restore()
            return
        }

        renderers.render(canvas, state, w, h, blinkOn)
        canvas.restore()
    }

    private fun drawCameraBenchmarkScreen(
        canvas: Canvas,
        t: TelemetryData?,
        frame: CameraFrameData?,
        nowMs: Long,
        w: Float,
        h: Float
    ) {
        val barH = h * 0.11f
        val isStale = t == null || (nowMs - t.receivedAtMs) > STALE_TIMEOUT_MS
        val hasFresh = frame != null && (nowMs - frame.receivedAtMs) <= CAMERA_TIMEOUT_MS && !frame.bitmap.isRecycled

        rectB.set(0f, 0f, w, barH)
        canvas.drawRect(rectB, camMetaBgPaint)
        val spdText = if (t != null && !isStale) "${t.speedKmh}km/h" else "--km/h"
        val topLine = if (hasFresh) {
            val fmtName = when (frame.format) {
                UsbFrameCodec.CAM_FMT_JPEG -> "JPEG75"
                UsbFrameCodec.CAM_FMT_NV21 -> "NV21"
                UsbFrameCodec.CAM_FMT_RGB565 -> "RGB565"
                else -> "RAW"
            }
            val mbps = (frame.throughputKBps * 8f) / 1000f
            val mbSec = frame.throughputKBps / 1024f
            "CAM $fmtName ${frame.width}x${frame.height} · ${"%.1f".format(frame.fps)}fps · ${"%.2f".format(mbSec)}MB/s (${"%.1f".format(mbps)}Mbps) · blit ${"%.1f".format(frame.decodeMs)}ms · $spdText"
        } else {
            "모드: CAM · $localEndpointHint · $spdText"
        }
        var metaSize = h * 0.032f
        camMetaPaint.textSize = metaSize
        val maxW = w * 0.94f
        val measured = camMetaPaint.measureText(topLine)
        if (measured > maxW && measured > 0f) {
            metaSize *= (maxW / measured)
            camMetaPaint.textSize = metaSize
        }
        camMetaPaint.textAlign = Paint.Align.CENTER
        val baseY = barH * 0.5f - (camMetaPaint.descent() + camMetaPaint.ascent()) * 0.5f
        canvas.drawText(topLine, w * 0.5f, baseY, camMetaPaint)
        camMetaPaint.textAlign = Paint.Align.LEFT

        if (!hasFresh) {
            hintPaint.textSize = h * 0.044f
            canvas.drawText("카메라 스트림 대기 중 (Gen5W 관리자 → 카메라 검증에서 송신 시작)", w * 0.5f, h * 0.52f, hintPaint)
            return
        }

        val availTop = barH + h * 0.02f
        val availBot = if (controlsOverlayOpen) h * 0.78f else h * 0.96f
        val availH = (availBot - availTop).coerceAtLeast(80f)
        val availW = w * 0.94f
        val srcAspect = frame.width.toFloat() / frame.height.toFloat().coerceAtLeast(1f)
        var drawW = availW
        var drawH = drawW / srcAspect
        if (drawH > availH) {
            drawH = availH
            drawW = drawH * srcAspect
        }
        val left = (w - drawW) * 0.5f
        val top = availTop + (availH - drawH) * 0.5f
        rectA.set(left, top, left + drawW, top + drawH)
        artPaint.colorFilter = null
        artPaint.alpha = 255
        canvas.drawBitmap(frame.bitmap, null, rectA, artPaint)
        artBorderPaint.strokeWidth = maxOf(1.5f, density)
        canvas.drawRect(rectA, artBorderPaint)
    }

    companion object {
        private const val STALE_TIMEOUT_MS = 3000L
        private const val CAMERA_TIMEOUT_MS = 2500L
        private const val PIXEL_SHIFT_INTERVAL_MS = 90_000L // 1.5 min OLED burn-in shift
        private const val BLINK_INTERVAL_MS = 450L

        private val PIXEL_SHIFT_OFFSETS = arrayOf(
            0f to 0f,
            3f to 0f,
            3f to 3f,
            0f to 3f,
            -3f to 3f,
            -3f to 0f,
            -3f to -3f,
            0f to -3f,
            3f to -3f
        )
    }
}
