package com.casper.s9hud

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import java.util.concurrent.atomic.AtomicReference

/**
 * Refined, Zero-GC, hardware-accelerated 50:50 Dual-Split AMOLED HUD Canvas.
 * - Pure #000000 background (no glass boxes or outer frames).
 * - Soft multi-pass light bloom + subtle vertical LinearGradient on TBT arrows (no cartoon outline).
 * - Clean underline-indicator lane guidance with separated compound multi-direction arrows.
 * - Baseline-aligned tight-tracked speed digits + modern flat vector speed camera icon.
 */
class HudView(context: Context) : View(context) {
    private val telemetryRef = AtomicReference<TelemetryData?>(null)
    private val statsRef = AtomicReference<TelemetryStats?>(null)
    private val mediaRef = AtomicReference<MediaData?>(null)
    private val thermalRef = AtomicReference<ThermalPowerState?>(null)

    private val density = context.resources.displayMetrics.density

    @Volatile
    var mirrorEnabled: Boolean = true
        set(value) {
            field = value
            postInvalidateOnAnimation()
        }

    @Volatile
    var artDimMode: Int = HudPrefs.ART_MODE_DIM_DESAT
        set(value) {
            field = value
            postInvalidateOnAnimation()
        }

    @Volatile
    var theme: HudTheme = HudTheme.LUXURY
        set(value) {
            if (field != value) {
                field = value
                applyThemeStyles()
                rebuildCachedShaders(width.toFloat(), height.toFloat())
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
    var unplugCountdownSec: Int = 0
        set(value) {
            field = value
            postInvalidateOnAnimation()
        }

    @Volatile
    var blankedForSleep: Boolean = false
        set(value) {
            field = value
            postInvalidateOnAnimation()
        }

    @Volatile
    var localEndpointHint: String = ":50500"
        set(value) {
            field = value
            postInvalidateOnAnimation()
        }

    // --- Pre-allocated Paints (zero allocation in onDraw) ---
    private val dividerGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val dividerCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val leftHDividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val rightHDividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val tbtGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val tbtCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val tbtHeadGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val tbtHeadFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val distNumPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.LEFT
        fontFeatureSettings = "tnum"
        letterSpacing = -0.03f
    }
    private val distUnitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.LEFT
    }

    private val laneRecGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val laneRecPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val laneDimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val laneRecFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val laneDimFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val laneBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val laneDividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.rgb(52, 56, 64)
    }

    private val speedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        fontFeatureSettings = "tnum"
        letterSpacing = -0.045f
    }
    private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        textAlign = Paint.Align.LEFT
    }

    private val arcTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.rgb(34, 48, 58)
    }
    private val arcOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.rgb(24, 58, 72)
    }
    private val arcGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val arcActivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val arcAccentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val camRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.rgb(255, 59, 48)
    }
    private val camFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.BLACK
    }
    private val camLimitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        fontFeatureSettings = "tnum"
        letterSpacing = -0.03f
    }
    private val camIconFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(208, 214, 224)
    }
    private val camIconStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.rgb(208, 214, 224)
    }
    private val camDistPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.LEFT
        fontFeatureSettings = "tnum"
        letterSpacing = -0.02f
    }

    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(220, 52, 46)
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }

    private val mediaBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x26FFFFFF // Ultra-thin 15% alpha white border
    }
    private val artPlaceholderFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(20, 22, 28)
    }
    private val artBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x26FFFFFF // Unified 1dp 15% alpha rim
    }
    private val mediaTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(245, 245, 247)
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val mediaArtistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }

    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(120, 120, 128)
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }
    private val warnBannerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 179, 0)
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }

    private val artPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dimDesatFilter: ColorMatrixColorFilter = run {
        val sat = ColorMatrix().apply { setSaturation(0.28f) }
        val lum = ColorMatrix(
            floatArrayOf(
                0.62f, 0f, 0f, 0f, 0f,
                0f, 0.62f, 0f, 0f, 0f,
                0f, 0f, 0.62f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            )
        )
        sat.postConcat(lum)
        ColorMatrixColorFilter(sat)
    }

    // --- Pre-allocated Geometry Objects (zero allocation in onDraw) ---
    private val rectA = RectF()
    private val rectB = RectF()
    private val arcRect = RectF()
    private val pathA = Path()
    private val pathHead = Path()
    private val artClipPath = Path()
    private val notePath = Path()

    // Cached shaders (rebuilt only on resize or theme change)
    private var verticalDividerShader: LinearGradient? = null
    private var leftHDividerShader: LinearGradient? = null
    private var rightHDividerShader: LinearGradient? = null
    private var tbtBodyShader: LinearGradient? = null

    init {
        setBackgroundColor(Color.BLACK)
        setLayerType(LAYER_TYPE_HARDWARE, null)
        applyThemeStyles()
    }

    private fun applyThemeStyles() {
        val t = theme
        tbtGlowPaint.color = t.tbtColor
        tbtHeadGlowPaint.color = t.tbtColor
        tbtCorePaint.color = t.tbtColor
        tbtHeadFillPaint.color = t.tbtColor

        distNumPaint.color = t.distColor
        distUnitPaint.color = t.distColor

        laneRecGlowPaint.color = t.recLaneColor
        laneRecPaint.color = t.recLaneColor
        laneRecFill.color = t.recLaneColor
        laneDimPaint.color = t.dimLaneColor
        laneDimFill.color = t.dimLaneColor
        laneBarPaint.color = t.recBracketColor

        speedPaint.textSkewX = if (t.italicSpeed) -0.13f else 0f
        unitPaint.color = t.unitColor
        unitPaint.textSkewX = if (t.italicSpeed) -0.10f else 0f

        arcGlowPaint.color = applyAlpha(t.tbtColor, 0x36)
        arcActivePaint.color = t.tbtColor
        arcAccentPaint.color = t.arcAccentColor

        camDistPaint.color = Color.rgb(232, 234, 240)
        mediaBorderPaint.color = t.mediaBorderColor
        artBorderPaint.color = 0x26FFFFFF
        mediaArtistPaint.color = t.subTextColor
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildCachedShaders(w.toFloat(), h.toFloat())
    }

    private fun rebuildCachedShaders(w: Float, h: Float) {
        if (w <= 0f || h <= 0f) return
        val t = theme
        val vTop = h * 0.11f
        val vBot = h * 0.89f
        verticalDividerShader = LinearGradient(
            w * 0.50f, vTop, w * 0.50f, vBot,
            intArrayOf(Color.TRANSPARENT, t.dividerColor, t.dividerColor, Color.TRANSPARENT),
            floatArrayOf(0f, 0.24f, 0.76f, 1f),
            Shader.TileMode.CLAMP
        )
        dividerGlowPaint.shader = verticalDividerShader
        dividerGlowPaint.alpha = 55
        dividerCorePaint.shader = verticalDividerShader
        dividerCorePaint.alpha = 255

        leftHDividerShader = LinearGradient(
            w * 0.06f, h * 0.595f, w * 0.44f, h * 0.595f,
            intArrayOf(Color.TRANSPARENT, t.hDividerColor, t.hDividerColor, Color.TRANSPARENT),
            floatArrayOf(0f, 0.22f, 0.78f, 1f),
            Shader.TileMode.CLAMP
        )
        leftHDividerPaint.shader = leftHDividerShader

        rightHDividerShader = LinearGradient(
            w * 0.56f, h * 0.655f, w * 0.94f, h * 0.655f,
            intArrayOf(Color.TRANSPARENT, t.hDividerColor, t.hDividerColor, Color.TRANSPARENT),
            floatArrayOf(0f, 0.22f, 0.78f, 1f),
            Shader.TileMode.CLAMP
        )
        rightHDividerPaint.shader = rightHDividerShader

        // Subtle vertical gradient sheen across TBT arrow body
        tbtBodyShader = LinearGradient(
            0f, h * 0.18f, 0f, h * 0.50f,
            t.tbtHighlightColor,
            t.tbtColor,
            Shader.TileMode.CLAMP
        )
        tbtCorePaint.shader = tbtBodyShader
        tbtHeadFillPaint.shader = tbtBodyShader
    }

    fun updateTelemetry(data: TelemetryData, stats: TelemetryStats) {
        telemetryRef.set(data)
        statsRef.set(stats)
        postInvalidateOnAnimation()
    }

    fun updateMedia(media: MediaData) {
        mediaRef.set(media)
        postInvalidateOnAnimation()
    }

    fun updateThermal(state: ThermalPowerState) {
        thermalRef.set(state)
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        if (blankedForSleep) return

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val nowMs = SystemClock.elapsedRealtime()
        val telemetry = telemetryRef.get()
        val isStale = telemetry == null || (nowMs - telemetry.receivedAtMs) > STALE_TIMEOUT_MS
        val thermal = thermalRef.get()
        val thermalLevel = thermal?.thermalLevel ?: ThermalLevel.NORMAL

        // Subtle OLED burn-in shift (±2px every 60s)
        val phase = ((nowMs / 60_000L) % 4L).toInt()
        val shiftX = when (phase) { 1 -> 2f; 2 -> 2f; 3 -> -2f; else -> -2f }
        val shiftY = when (phase) { 1 -> -2f; 2 -> 2f; 3 -> 2f; else -> -2f }

        canvas.save()
        if (mirrorEnabled) {
            canvas.scale(-1f, 1f, w * 0.5f, h * 0.5f)
        }
        canvas.translate(shiftX, shiftY)

        drawCenterDivider(canvas, w, h)

        if (!isStale && telemetry != null) {
            drawNavigationZone(canvas, telemetry, w, h)
        } else {
            hintPaint.textSize = h * 0.044f
            canvas.drawText("UDP $localEndpointHint 대기 중", w * 0.25f, h * 0.50f, hintPaint)
        }

        drawSpeedZone(canvas, if (isStale) null else telemetry, w, h, thermalLevel)

        // Hide bottom media strip while control bar overlay is open so text never bleeds through
        val media = mediaRef.get()
        if (
            media != null &&
            !controlsOverlayOpen &&
            artDimMode != HudPrefs.ART_MODE_HIDDEN &&
            thermalLevel != ThermalLevel.CRITICAL
        ) {
            val hideArtForHeat = thermalLevel == ThermalLevel.CAUTION
            drawMediaZone(canvas, media, w, h, hideArtForHeat)
        }

        if (thermal != null && thermalLevel != ThermalLevel.NORMAL) {
            drawThermalBadge(canvas, thermal, w, h)
        }

        val countdown = unplugCountdownSec
        if (countdown > 0) {
            warnBannerPaint.textSize = h * 0.048f
            canvas.drawText(
                "USB 해제 · ${countdown}초 후 화면 꺼짐 (터치 시 유지)",
                w * 0.5f,
                h * 0.085f,
                warnBannerPaint
            )
        }

        canvas.restore()
    }

    private fun drawCenterDivider(canvas: Canvas, w: Float, h: Float) {
        val cx = w * 0.50f
        val yTop = h * 0.11f
        val yBot = h * 0.89f
        dividerGlowPaint.strokeWidth = maxOf(5f, w * 0.0038f)
        dividerCorePaint.strokeWidth = maxOf(1.8f, w * 0.0012f)
        canvas.drawLine(cx, yTop, cx, yBot, dividerGlowPaint)
        canvas.drawLine(cx, yTop, cx, yBot, dividerCorePaint)
    }

    private fun drawNavigationZone(canvas: Canvas, t: TelemetryData, w: Float, h: Float) {
        if (t.dir != TbtDirection.NONE) {
            val hasLanes = t.lanes.isNotEmpty()
            // Vertically center [TBT Arrow + Distance] in the upper nav region (or full zone if no lanes)
            val centerY = if (hasLanes) h * 0.345f else h * 0.48f
            val box = h * 0.31f

            // Measure distance (+15% larger, no Korean direction label)
            val hasDist = t.distM > 0
            var numStr = ""
            var unitStr = ""
            var numW = 0f
            var unitW = 0f
            distNumPaint.textSize = h * 0.190f
            distUnitPaint.textSize = h * 0.106f
            if (hasDist) {
                val isKm = t.distM >= 1000
                numStr = if (isKm) {
                    val km = t.distM / 1000f
                    if (km >= 10f) "${km.toInt()}" else "%.1f".format(km)
                } else {
                    "${t.distM}"
                }
                unitStr = if (isKm) "km" else "m"
                numW = distNumPaint.measureText(numStr)
                unitW = distUnitPaint.measureText(unitStr)
            }

            val gap = if (hasDist) w * 0.030f else 0f
            val groupW = box + gap + numW + unitW
            val groupStartX = (w * 0.25f) - (groupW * 0.5f)
            val arrowCx = groupStartX + box * 0.5f
            rectA.set(arrowCx - box * 0.5f, centerY - box * 0.5f, arrowCx + box * 0.5f, centerY + box * 0.5f)
            drawModernTbtArrow(canvas, t.dir, rectA)

            if (hasDist) {
                val textX = groupStartX + box + gap
                val baselineY = centerY - (distNumPaint.descent() + distNumPaint.ascent()) * 0.5f
                canvas.drawText(numStr, textX, baselineY, distNumPaint)
                canvas.drawText(unitStr, textX + numW + w * 0.004f, baselineY, distUnitPaint)
            }
        }

        if (t.lanes.isNotEmpty()) {
            leftHDividerPaint.strokeWidth = maxOf(1.2f, density * 0.7f)
            canvas.drawLine(w * 0.06f, h * 0.595f, w * 0.44f, h * 0.595f, leftHDividerPaint)
            drawLaneGuidanceBar(canvas, t.lanes, w, h)
        }
    }

    private fun drawModernTbtArrow(canvas: Canvas, dir: TbtDirection, r: RectF) {
        val cx = r.centerX()
        val cy = r.centerY()
        val s = minOf(r.width(), r.height()) * 0.43f
        val coreW = maxOf(10f, s * 0.27f)
        tbtCorePaint.strokeWidth = coreW

        pathA.reset()
        when (dir) {
            TbtDirection.STRAIGHT -> {
                pathA.moveTo(cx, cy + s * 0.94f)
                pathA.lineTo(cx, cy - s * 0.44f)
                drawTbtSoftBloomAndCore(canvas, cx, cy - s * 0.96f, 0f, s * 0.50f, coreW)
            }
            TbtDirection.RIGHT -> {
                pathA.moveTo(cx - s * 0.36f, cy + s * 0.94f)
                pathA.lineTo(cx - s * 0.36f, cy + s * 0.06f)
                pathA.quadTo(cx - s * 0.36f, cy - s * 0.38f, cx + s * 0.08f, cy - s * 0.38f)
                pathA.lineTo(cx + s * 0.46f, cy - s * 0.38f)
                drawTbtSoftBloomAndCore(canvas, cx + s * 0.96f, cy - s * 0.38f, 90f, s * 0.48f, coreW)
            }
            TbtDirection.LEFT -> {
                pathA.moveTo(cx + s * 0.36f, cy + s * 0.94f)
                pathA.lineTo(cx + s * 0.36f, cy + s * 0.06f)
                pathA.quadTo(cx + s * 0.36f, cy - s * 0.38f, cx - s * 0.08f, cy - s * 0.38f)
                pathA.lineTo(cx - s * 0.46f, cy - s * 0.38f)
                drawTbtSoftBloomAndCore(canvas, cx - s * 0.96f, cy - s * 0.38f, -90f, s * 0.48f, coreW)
            }
            TbtDirection.SLIGHT_RIGHT -> {
                pathA.moveTo(cx - s * 0.28f, cy + s * 0.94f)
                pathA.lineTo(cx - s * 0.28f, cy + s * 0.24f)
                pathA.quadTo(cx - s * 0.28f, cy - s * 0.06f, cx - s * 0.02f, cy - s * 0.30f)
                pathA.lineTo(cx + s * 0.40f, cy - s * 0.66f)
                drawTbtSoftBloomAndCore(canvas, cx + s * 0.78f, cy - s * 0.98f, 45f, s * 0.46f, coreW)
            }
            TbtDirection.SLIGHT_LEFT -> {
                pathA.moveTo(cx + s * 0.28f, cy + s * 0.94f)
                pathA.lineTo(cx + s * 0.28f, cy + s * 0.24f)
                pathA.quadTo(cx + s * 0.28f, cy - s * 0.06f, cx + s * 0.02f, cy - s * 0.30f)
                pathA.lineTo(cx - s * 0.40f, cy - s * 0.66f)
                drawTbtSoftBloomAndCore(canvas, cx - s * 0.78f, cy - s * 0.98f, -45f, s * 0.46f, coreW)
            }
            TbtDirection.SHARP_RIGHT -> {
                pathA.moveTo(cx - s * 0.34f, cy + s * 0.94f)
                pathA.lineTo(cx - s * 0.34f, cy - s * 0.46f)
                pathA.quadTo(cx - s * 0.34f, cy - s * 0.78f, cx - s * 0.02f, cy - s * 0.46f)
                pathA.lineTo(cx + s * 0.44f, cy + s * 0.08f)
                drawTbtSoftBloomAndCore(canvas, cx + s * 0.80f, cy + s * 0.46f, 135f, s * 0.46f, coreW)
            }
            TbtDirection.SHARP_LEFT -> {
                pathA.moveTo(cx + s * 0.34f, cy + s * 0.94f)
                pathA.lineTo(cx + s * 0.34f, cy - s * 0.46f)
                pathA.quadTo(cx + s * 0.34f, cy - s * 0.78f, cx + s * 0.02f, cy - s * 0.46f)
                pathA.lineTo(cx - s * 0.44f, cy + s * 0.08f)
                drawTbtSoftBloomAndCore(canvas, cx - s * 0.80f, cy + s * 0.46f, -135f, s * 0.46f, coreW)
            }
            TbtDirection.UTURN_LEFT -> {
                pathA.moveTo(cx + s * 0.42f, cy + s * 0.92f)
                pathA.lineTo(cx + s * 0.42f, cy - s * 0.16f)
                rectB.set(cx - s * 0.42f, cy - s * 0.80f, cx + s * 0.42f, cy + s * 0.04f)
                pathA.arcTo(rectB, 0f, -180f)
                pathA.lineTo(cx - s * 0.42f, cy + s * 0.34f)
                drawTbtSoftBloomAndCore(canvas, cx - s * 0.42f, cy + s * 0.84f, 180f, s * 0.45f, coreW)
            }
            TbtDirection.UTURN_RIGHT -> {
                pathA.moveTo(cx - s * 0.42f, cy + s * 0.92f)
                pathA.lineTo(cx - s * 0.42f, cy - s * 0.16f)
                rectB.set(cx - s * 0.42f, cy - s * 0.80f, cx + s * 0.42f, cy + s * 0.04f)
                pathA.arcTo(rectB, 180f, 180f)
                pathA.lineTo(cx + s * 0.42f, cy + s * 0.34f)
                drawTbtSoftBloomAndCore(canvas, cx + s * 0.42f, cy + s * 0.84f, 180f, s * 0.45f, coreW)
            }
            TbtDirection.ROUNDABOUT -> {
                // Soft bloom passes (alphas 16, 24, 34)
                drawCircleLineBloom(canvas, cx, cy, s, coreW)
                canvas.drawCircle(cx, cy - s * 0.08f, s * 0.45f, tbtCorePaint)
                canvas.drawLine(cx, cy + s * 0.94f, cx, cy + s * 0.38f, tbtCorePaint)
                drawArrowHead(canvas, cx + s * 0.45f, cy - s * 0.56f, 45f, s * 0.35f, true, tbtHeadFillPaint)
            }
            TbtDirection.DEST -> {
                tbtGlowPaint.alpha = 18
                tbtGlowPaint.strokeWidth = coreW * 2.1f
                canvas.drawCircle(cx, cy, s * 0.58f, tbtGlowPaint)
                tbtGlowPaint.alpha = 32
                tbtGlowPaint.strokeWidth = coreW * 1.45f
                canvas.drawCircle(cx, cy, s * 0.58f, tbtGlowPaint)
                canvas.drawCircle(cx, cy, s * 0.58f, tbtCorePaint)
                canvas.drawCircle(cx, cy, s * 0.22f, tbtHeadFillPaint)
            }
            TbtDirection.NONE -> Unit
        }
    }

    private fun drawCircleLineBloom(canvas: Canvas, cx: Float, cy: Float, s: Float, coreW: Float) {
        tbtGlowPaint.strokeWidth = coreW * 2.15f
        tbtGlowPaint.alpha = 16
        canvas.drawCircle(cx, cy - s * 0.08f, s * 0.45f, tbtGlowPaint)
        canvas.drawLine(cx, cy + s * 0.94f, cx, cy + s * 0.38f, tbtGlowPaint)

        tbtGlowPaint.strokeWidth = coreW * 1.65f
        tbtGlowPaint.alpha = 24
        canvas.drawCircle(cx, cy - s * 0.08f, s * 0.45f, tbtGlowPaint)
        canvas.drawLine(cx, cy + s * 0.94f, cx, cy + s * 0.38f, tbtGlowPaint)

        tbtGlowPaint.strokeWidth = coreW * 1.28f
        tbtGlowPaint.alpha = 34
        canvas.drawCircle(cx, cy - s * 0.08f, s * 0.45f, tbtGlowPaint)
        canvas.drawLine(cx, cy + s * 0.94f, cx, cy + s * 0.38f, tbtGlowPaint)
    }

    private fun drawTbtSoftBloomAndCore(
        canvas: Canvas,
        tipX: Float,
        tipY: Float,
        angleDeg: Float,
        headSize: Float,
        coreW: Float
    ) {
        // Soft multi-pass ambient light bloom (zero harsh outline)
        tbtGlowPaint.strokeWidth = coreW * 2.15f
        tbtGlowPaint.alpha = 16
        canvas.drawPath(pathA, tbtGlowPaint)

        tbtGlowPaint.strokeWidth = coreW * 1.65f
        tbtGlowPaint.alpha = 24
        canvas.drawPath(pathA, tbtGlowPaint)

        tbtGlowPaint.strokeWidth = coreW * 1.28f
        tbtGlowPaint.alpha = 34
        canvas.drawPath(pathA, tbtGlowPaint)

        // Crisp gradient-filled core
        canvas.drawPath(pathA, tbtCorePaint)
        drawArrowHead(canvas, tipX, tipY, angleDeg, headSize, true, tbtHeadFillPaint)
    }

    private fun drawArrowHead(
        canvas: Canvas,
        tipX: Float,
        tipY: Float,
        angleDeg: Float,
        size: Float,
        softHalo: Boolean,
        fillPaint: Paint
    ) {
        canvas.save()
        canvas.translate(tipX, tipY)
        canvas.rotate(angleDeg)
        pathHead.reset()
        pathHead.moveTo(0f, 0f)
        pathHead.lineTo(-size * 0.78f, size * 0.96f)
        pathHead.lineTo(size * 0.78f, size * 0.96f)
        pathHead.close()
        if (softHalo) {
            canvas.save()
            canvas.scale(1.16f, 1.16f, 0f, size * 0.62f)
            tbtHeadGlowPaint.alpha = 28
            canvas.drawPath(pathHead, tbtHeadGlowPaint)
            canvas.restore()
        }
        canvas.drawPath(pathHead, fillPaint)
        canvas.restore()
    }

    private fun drawLaneGuidanceBar(canvas: Canvas, lanes: List<LaneInfo>, w: Float, h: Float) {
        val count = minOf(lanes.size, 8)
        if (count <= 0) return

        val zoneCenterX = w * 0.25f
        val laneH = h * 0.19f
        val laneW = minOf(w * 0.090f, (w * 0.42f) / count)
        val totalW = laneW * count
        val startX = zoneCenterX - totalW * 0.5f
        val topY = h * 0.655f
        val botY = topY + laneH

        val baseRecW = maxOf(5.5f, laneW * 0.088f)
        val baseDimW = maxOf(4.2f, laneW * 0.068f)
        val barH = (3.5f * density).coerceIn(4f, 12f)
        laneDividerPaint.strokeWidth = maxOf(1.2f, density * 0.6f)

        for (i in 0 until count) {
            val lane = lanes[i]
            val lx = startX + i * laneW
            val cx = lx + laneW * 0.5f
            val cy = topY + laneH * 0.44f
            val isCompound = lane.dirs.size > 1
            val scale = minOf(laneW, laneH) * 0.30f

            // Reduce stroke thickness by 15% for compound multi-direction lanes
            val strokeW = (if (lane.recommended) baseRecW else baseDimW) * (if (isCompound) 0.85f else 1.0f)
            val stroke = if (lane.recommended) laneRecPaint else laneDimPaint
            val fill = if (lane.recommended) laneRecFill else laneDimFill
            stroke.strokeWidth = strokeW

            val hasStraight = lane.dirs.contains("STRAIGHT")
            val hasLeft = lane.dirs.contains("LEFT") || lane.dirs.contains("SLIGHT_LEFT")
            val hasRight = lane.dirs.contains("RIGHT") || lane.dirs.contains("SLIGHT_RIGHT")

            if (lane.recommended) {
                laneRecGlowPaint.strokeWidth = strokeW * 1.80f
                laneRecGlowPaint.alpha = 18
                for (d in lane.dirs) {
                    val ox = compoundStemOffset(d, hasStraight, hasLeft, hasRight, scale)
                    drawLaneDirArrow(canvas, d, cx + ox, cy, scale, isCompound, laneRecGlowPaint, laneRecGlowPaint)
                }
                laneRecGlowPaint.strokeWidth = strokeW * 1.35f
                laneRecGlowPaint.alpha = 28
                for (d in lane.dirs) {
                    val ox = compoundStemOffset(d, hasStraight, hasLeft, hasRight, scale)
                    drawLaneDirArrow(canvas, d, cx + ox, cy, scale, isCompound, laneRecGlowPaint, laneRecGlowPaint)
                }
            }

            for (d in lane.dirs) {
                val ox = compoundStemOffset(d, hasStraight, hasLeft, hasRight, scale)
                drawLaneDirArrow(canvas, d, cx + ox, cy, scale, isCompound, stroke, fill)
            }

            // Sleek rounded underline indicator bar (no [ ] brackets)
            if (lane.recommended) {
                val barW = laneW * 0.56f
                val barLeft = cx - barW * 0.5f
                val barTop = botY - barH - h * 0.012f
                rectA.set(barLeft, barTop, barLeft + barW, barTop + barH)
                canvas.drawRoundRect(rectA, barH * 0.5f, barH * 0.5f, laneBarPaint)
            }

            if (i > 0) {
                canvas.drawLine(lx, topY + laneH * 0.14f, lx, botY - laneH * 0.18f, laneDividerPaint)
            }
        }
    }

    private fun compoundStemOffset(
        dir: String,
        hasStraight: Boolean,
        hasLeft: Boolean,
        hasRight: Boolean,
        s: Float
    ): Float {
        if (hasStraight && hasLeft && !hasRight) {
            return s * 0.24f // Shared right trunk; LEFT bends cleanly left away from STRAIGHT
        }
        if (hasStraight && hasRight && !hasLeft) {
            return -s * 0.24f // Shared left trunk; RIGHT bends cleanly right away from STRAIGHT
        }
        if (!hasStraight && hasLeft && hasRight) {
            return if (dir.contains("LEFT")) -s * 0.12f else s * 0.12f
        }
        return 0f
    }

    private fun drawLaneDirArrow(
        canvas: Canvas,
        dir: String,
        cx: Float,
        cy: Float,
        s: Float,
        isCompound: Boolean,
        stroke: Paint,
        fill: Paint
    ) {
        val stemBot = cy + s * 1.00f
        val headSize = s * (if (isCompound) 0.39f else 0.44f)
        when (dir) {
            "STRAIGHT" -> {
                canvas.drawLine(cx, stemBot, cx, cy - s * 0.58f, stroke)
                drawArrowHead(canvas, cx, cy - s * 0.96f, 0f, headSize, false, fill)
            }
            "LEFT" -> {
                val tipX = if (isCompound) cx - s * 0.96f else cx - s * 0.84f
                val turnY = if (isCompound) cy + s * 0.02f else cy - s * 0.20f
                val stemX = if (isCompound) cx else cx + s * 0.16f
                pathA.reset()
                pathA.moveTo(stemX, stemBot)
                pathA.lineTo(stemX, turnY + s * 0.28f)
                pathA.quadTo(stemX, turnY, stemX - s * 0.28f, turnY)
                pathA.lineTo(tipX + headSize * 0.80f, turnY)
                canvas.drawPath(pathA, stroke)
                drawArrowHead(canvas, tipX, turnY, -90f, headSize, false, fill)
            }
            "RIGHT" -> {
                val tipX = if (isCompound) cx + s * 0.96f else cx + s * 0.84f
                val turnY = if (isCompound) cy + s * 0.02f else cy - s * 0.20f
                val stemX = if (isCompound) cx else cx - s * 0.16f
                pathA.reset()
                pathA.moveTo(stemX, stemBot)
                pathA.lineTo(stemX, turnY + s * 0.28f)
                pathA.quadTo(stemX, turnY, stemX + s * 0.28f, turnY)
                pathA.lineTo(tipX - headSize * 0.80f, turnY)
                canvas.drawPath(pathA, stroke)
                drawArrowHead(canvas, tipX, turnY, 90f, headSize, false, fill)
            }
            "SLIGHT_LEFT" -> {
                val stemX = if (isCompound) cx else cx + s * 0.18f
                pathA.reset()
                pathA.moveTo(stemX, stemBot)
                pathA.lineTo(stemX, cy + s * 0.22f)
                pathA.lineTo(cx - s * 0.44f, cy - s * 0.48f)
                canvas.drawPath(pathA, stroke)
                drawArrowHead(canvas, cx - s * 0.70f, cy - s * 0.76f, -40f, headSize, false, fill)
            }
            "SLIGHT_RIGHT" -> {
                val stemX = if (isCompound) cx else cx - s * 0.18f
                pathA.reset()
                pathA.moveTo(stemX, stemBot)
                pathA.lineTo(stemX, cy + s * 0.22f)
                pathA.lineTo(cx + s * 0.44f, cy - s * 0.48f)
                canvas.drawPath(pathA, stroke)
                drawArrowHead(canvas, cx + s * 0.70f, cy - s * 0.76f, 40f, headSize, false, fill)
            }
            "UTURN" -> {
                pathA.reset()
                pathA.moveTo(cx + s * 0.30f, stemBot)
                pathA.lineTo(cx + s * 0.30f, cy - s * 0.16f)
                rectB.set(cx - s * 0.34f, cy - s * 0.74f, cx + s * 0.30f, cy + s * 0.04f)
                pathA.arcTo(rectB, 0f, -180f)
                pathA.lineTo(cx - s * 0.34f, cy + s * 0.38f)
                canvas.drawPath(pathA, stroke)
                drawArrowHead(canvas, cx - s * 0.34f, cy + s * 0.76f, 180f, headSize * 0.92f, false, fill)
            }
        }
    }

    private fun drawSpeedZone(canvas: Canvas, t: TelemetryData?, w: Float, h: Float, thermalLevel: ThermalLevel) {
        val zoneCx = w * 0.75f
        val speedKmh = t?.speedKmh ?: 0
        val camLimit = t?.camLimit ?: 0

        if (theme.showArcGauge) {
            drawSpeedArcGauge(canvas, zoneCx, h * 0.37f, h * 0.365f, speedKmh)
        }

        // Tight-tracked speed digits + km/h aligned strictly on the same baseline
        speedPaint.textSize = h * 0.305f
        unitPaint.textSize = h * 0.068f
        val speedStr = if (t == null) "--" else speedKmh.toString()
        speedPaint.color = when {
            t == null -> Color.rgb(92, 92, 100)
            camLimit > 0 && speedKmh > camLimit -> Color.rgb(255, 59, 48)
            camLimit > 0 && speedKmh >= camLimit - 5 -> Color.rgb(255, 193, 7)
            thermalLevel == ThermalLevel.CRITICAL -> applyAlpha(theme.speedColor, 0xD8)
            else -> theme.speedColor
        }
        val speedCx = w * 0.715f
        val speedBaselineY = h * 0.405f
        canvas.drawText(speedStr, speedCx, speedBaselineY, speedPaint)
        val halfSpeedW = speedPaint.measureText(speedStr) * 0.5f
        canvas.drawText("km/h", speedCx + halfSpeedW + w * 0.010f, speedBaselineY, unitPaint)

        if (t != null && camLimit > 0) {
            drawCameraRow(canvas, t, zoneCx, h * 0.545f, h)
        }
    }

    private fun drawSpeedArcGauge(canvas: Canvas, cx: Float, cy: Float, radius: Float, speedKmh: Int) {
        val outerR = radius * 1.13f
        arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius)

        val railW = maxOf(4f, radius * 0.028f)
        val activeW = maxOf(6.5f, radius * 0.044f)
        arcOuterPaint.strokeWidth = railW * 0.7f
        arcTrackPaint.strokeWidth = railW
        arcGlowPaint.strokeWidth = activeW * 1.85f
        arcActivePaint.strokeWidth = activeW
        arcAccentPaint.strokeWidth = activeW * 1.10f

        rectA.set(cx - outerR, cy - outerR, cx + outerR, cy + outerR)
        canvas.drawArc(rectA, 150f, 60f, false, arcOuterPaint)
        canvas.drawArc(rectA, -30f, 60f, false, arcOuterPaint)

        canvas.drawArc(arcRect, 146f, 68f, false, arcTrackPaint)
        canvas.drawArc(arcRect, -34f, 68f, false, arcTrackPaint)

        val frac = (speedKmh / 160f).coerceIn(0f, 1f)
        val leftSweep = (frac * 1.35f).coerceAtMost(1f) * 68f
        val rightSweep = ((frac - 0.5f) * 2f).coerceIn(0f, 1f) * 68f

        if (leftSweep > 1f) {
            canvas.drawArc(arcRect, 214f - leftSweep, leftSweep, false, arcGlowPaint)
            canvas.drawArc(arcRect, 214f - leftSweep, leftSweep, false, arcActivePaint)
        }
        canvas.drawArc(arcRect, 146f, 15f, false, arcAccentPaint)

        if (rightSweep > 1f) {
            canvas.drawArc(arcRect, -34f, rightSweep, false, arcGlowPaint)
            canvas.drawArc(arcRect, -34f, rightSweep, false, arcActivePaint)
        }
    }

    private fun drawCameraRow(canvas: Canvas, t: TelemetryData, centerX: Float, centerY: Float, h: Float) {
        val signR = h * 0.068f
        val iconSize = h * 0.068f
        val gap = h * 0.056f // Even generous spacing between limit sign, icon, and distance
        val distText = if (t.camDistM > 0) formatCompactDistance(t.camDistM) else ""
        camDistPaint.textSize = h * 0.070f
        val distW = if (distText.isNotEmpty()) camDistPaint.measureText(distText) else 0f
        val sectionGap = if (t.camSection) h * 0.032f else 0f
        val sectionW = if (t.camSection) h * 0.115f else 0f

        val totalW = signR * 2f + gap + iconSize + (if (distW > 0f) gap + distW else 0f) + sectionGap + sectionW
        var x = centerX - totalW * 0.5f

        // 1. Speed limit circular sign
        val signCx = x + signR
        camRingPaint.strokeWidth = maxOf(4.5f, signR * 0.21f)
        canvas.drawCircle(signCx, centerY, signR, camFillPaint)
        canvas.drawCircle(signCx, centerY, signR, camRingPaint)
        camLimitPaint.textSize = signR * 1.04f
        val limitBase = centerY - (camLimitPaint.descent() + camLimitPaint.ascent()) * 0.5f
        canvas.drawText(t.camLimit.toString(), signCx, limitBase, camLimitPaint)
        x += signR * 2f + gap

        // 2. Simple modern flat vector speed camera icon
        drawFlatCameraIcon(canvas, x, centerY - iconSize * 0.5f, iconSize)
        x += iconSize + gap

        // 3. Remaining distance
        if (distW > 0f) {
            val dBase = centerY - (camDistPaint.descent() + camDistPaint.ascent()) * 0.5f
            canvas.drawText(distText, x, dBase, camDistPaint)
            x += distW + sectionGap
        }

        // 4. Compact section-speed pill
        if (t.camSection) {
            val pillH = h * 0.056f
            val py = centerY - pillH * 0.5f
            rectA.set(x, py, x + sectionW, py + pillH)
            canvas.drawRoundRect(rectA, pillH * 0.36f, pillH * 0.36f, badgeBgPaint)
            badgeTextPaint.textSize = pillH * 0.55f
            val ty = centerY - (badgeTextPaint.descent() + badgeTextPaint.ascent()) * 0.5f
            canvas.drawText("구간", x + sectionW * 0.5f, ty, badgeTextPaint)
        }
    }

    private fun drawFlatCameraIcon(canvas: Canvas, left: Float, top: Float, size: Float) {
        val cx = left + size * 0.50f
        val cy = top + size * 0.42f
        val strokeW = maxOf(2.2f, size * 0.085f)
        camIconStrokePaint.strokeWidth = strokeW

        // Simple rounded rectangular camera housing
        rectB.set(cx - size * 0.40f, cy - size * 0.25f, cx + size * 0.40f, cy + size * 0.25f)
        canvas.drawRoundRect(rectB, size * 0.12f, size * 0.12f, camIconFillPaint)

        // Clean top viewfinder/flash bump
        rectB.set(cx - size * 0.18f, cy - size * 0.37f, cx + size * 0.12f, cy - size * 0.24f)
        canvas.drawRoundRect(rectB, size * 0.05f, size * 0.05f, camIconFillPaint)

        // Dark lens cutout + crisp inner specular dot
        camFillPaint.color = Color.BLACK
        canvas.drawCircle(cx, cy, size * 0.145f, camFillPaint)
        canvas.drawCircle(cx, cy, size * 0.055f, camIconFillPaint)

        // Minimal straight vertical stand + base
        canvas.drawLine(cx, cy + size * 0.25f, cx, top + size * 0.90f, camIconStrokePaint)
        canvas.drawLine(cx - size * 0.22f, top + size * 0.90f, cx + size * 0.22f, top + size * 0.90f, camIconStrokePaint)
    }

    private fun drawMediaZone(canvas: Canvas, media: MediaData, w: Float, h: Float, hideArtForHeat: Boolean) {
        val leftX = w * 0.585f
        val rightX = w * 0.92f
        val artSize = h * 0.145f
        val artTop = h * 0.71f
        val artBot = artTop + artSize
        val cornerR = artSize * 0.18f
        val oneDp = maxOf(1f, density)

        if (theme.showMediaBorder) {
            // Ultra-thin 1dp, 15% alpha outline for Continental theme
            mediaBorderPaint.strokeWidth = oneDp
            rectA.set(leftX - h * 0.032f, artTop - h * 0.025f, rightX + h * 0.025f, artBot + h * 0.025f)
            canvas.drawRoundRect(rectA, h * 0.028f, h * 0.028f, mediaBorderPaint)
        } else {
            rightHDividerPaint.strokeWidth = maxOf(1.0f, density * 0.6f)
            canvas.drawLine(w * 0.56f, h * 0.655f, w * 0.94f, h * 0.655f, rightHDividerPaint)
        }

        var textX = leftX
        if (!hideArtForHeat) {
            val bmp = media.artwork
            rectA.set(leftX, artTop, leftX + artSize, artBot)
            if (bmp != null && !bmp.isRecycled) {
                artClipPath.reset()
                artClipPath.addRoundRect(rectA, cornerR, cornerR, Path.Direction.CW)
                canvas.save()
                canvas.clipPath(artClipPath)
                artPaint.colorFilter = if (artDimMode == HudPrefs.ART_MODE_DIM_DESAT) dimDesatFilter else null
                artPaint.alpha = if (artDimMode == HudPrefs.ART_MODE_DIM_DESAT) 205 else 255
                canvas.drawBitmap(bmp, null, rectA, artPaint)
                canvas.restore()
            } else {
                canvas.drawRoundRect(rectA, cornerR, cornerR, artPlaceholderFill)
                drawMusicNoteIcon(canvas, rectA)
            }
            artBorderPaint.strokeWidth = oneDp
            canvas.drawRoundRect(rectA, cornerR, cornerR, artBorderPaint)
            textX = leftX + artSize + w * 0.022f
        }

        val maxTextW = (rightX - textX).coerceAtLeast(80f)
        mediaTitlePaint.textSize = h * 0.056f
        mediaArtistPaint.textSize = h * 0.044f

        val title = TextUtils.ellipsize(media.title, mediaTitlePaint, maxTextW, TextUtils.TruncateAt.END).toString()
        val artist = TextUtils.ellipsize(media.artist, mediaArtistPaint, maxTextW, TextUtils.TruncateAt.END).toString()

        if (title.isNotEmpty()) {
            canvas.drawText(title, textX, artTop + artSize * 0.44f, mediaTitlePaint)
        }
        if (artist.isNotEmpty()) {
            canvas.drawText(artist, textX, artTop + artSize * 0.84f, mediaArtistPaint)
        }
    }

    private fun drawMusicNoteIcon(canvas: Canvas, r: RectF) {
        val cx = r.centerX()
        val cy = r.centerY()
        val s = r.width() * 0.28f
        notePath.reset()
        notePath.moveTo(cx - s * 0.2f, cy + s * 0.45f)
        notePath.lineTo(cx - s * 0.2f, cy - s * 0.55f)
        notePath.lineTo(cx + s * 0.55f, cy - s * 0.72f)
        notePath.lineTo(cx + s * 0.55f, cy + s * 0.25f)
        camIconStrokePaint.strokeWidth = maxOf(3f, s * 0.22f)
        canvas.drawPath(notePath, camIconStrokePaint)
        canvas.drawCircle(cx - s * 0.42f, cy + s * 0.50f, s * 0.26f, camIconFillPaint)
        canvas.drawCircle(cx + s * 0.32f, cy + s * 0.30f, s * 0.26f, camIconFillPaint)
    }

    private fun drawThermalBadge(canvas: Canvas, thermal: ThermalPowerState, w: Float, h: Float) {
        val label = if (thermal.thermalLevel == ThermalLevel.CRITICAL) {
            "%.0f°C HOT".format(thermal.tempC)
        } else {
            "%.0f°C SAFE".format(thermal.tempC)
        }
        val pillW = h * 0.24f
        val pillH = h * 0.062f
        val right = w * 0.96f
        val top = h * 0.045f
        rectA.set(right - pillW, top, right, top + pillH)
        badgeBgPaint.color = if (thermal.thermalLevel == ThermalLevel.CRITICAL) {
            Color.rgb(220, 40, 40)
        } else {
            Color.rgb(200, 120, 0)
        }
        canvas.drawRoundRect(rectA, pillH * 0.35f, pillH * 0.35f, badgeBgPaint)
        badgeTextPaint.textSize = pillH * 0.55f
        val ty = top + pillH * 0.5f - (badgeTextPaint.descent() + badgeTextPaint.ascent()) * 0.5f
        canvas.drawText(label, right - pillW * 0.5f, ty, badgeTextPaint)
        badgeBgPaint.color = Color.rgb(220, 52, 46)
    }

    private fun formatCompactDistance(meters: Int): String {
        return if (meters >= 1000) {
            val km = meters / 1000f
            if (km >= 10f) "${km.toInt()}km" else "%.1fkm".format(km)
        } else {
            "${meters}m"
        }
    }

    private fun applyAlpha(color: Int, alpha: Int): Int {
        return (color and 0x00FFFFFF) or ((alpha and 0xFF) shl 24)
    }

    companion object {
        private const val STALE_TIMEOUT_MS = 3000L
    }
}
