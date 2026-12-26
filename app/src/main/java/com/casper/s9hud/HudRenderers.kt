package com.casper.s9hud

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint

/**
 * Zero-GC modular Canvas renderers aligned 1:1 to the 5 uploaded Galaxy S9 HUD reference mockups:
 * - Fixed left-column speed anchor (30% / 40% / 30% grid inside Safe Area)
 * - Scene 1: Free Drive (road/district, car-speedo SCC + steering-lanes LFA, battery icon + %, regen + green HOLD)
 * - Scene 2: Navigation TBT (limit + avg, Lv/SCC, thick left arrow + cyan 300 m + crossroad, 4 curved lane arrows + ETA)
 * - Scene 3: Night + Alerts (overspeed red, left BCW edge glow, top-left green turn arrow, dark rounded media card, call pill)
 * - Scene 4: R-gear PDW (amber [R] 후진 badge, detailed SUV top-view + front green / rear tiered red-amber arcs + 35 cm)
 * - Scene 5: P-gear Trip Summary (cyan pill [P] 주행 요약, 4 cols with top value+unit & bottom label, bottom divider + battery)
 *
 * Typography guarantees:
 * - Tabular numerals ("tnum") on every numeric paint
 * - Korean letter spacing 0.03em on Korean label paints
 * - No bottom-right watermark icon
 */
class HudRenderers(private val density: Float) {

    private val colors = ResolvedHudColors()
    private val laneGuidanceRenderer = LaneGuidanceRenderer()
    private var rx: Float = HudPrefs.RATIO_120
    private var currentStyle: HudDesignStyle = HudDesignStyle.GENESIS_SCULPT
    private val rectA = RectF()
    private val rectB = RectF()
    private val path = Path()
    private val clipPath = Path()

    // Cached BCW vertical edge gradients (rebuilt only when width or color changes)
    private var cachedW = 0f
    private var cachedH = 0f
    private var cachedBcwColor = 0
    private var bcwLeftShader: LinearGradient? = null
    private var bcwRightShader: LinearGradient? = null

    // Cached style shaders (rebuilt only when bounds or colors change)
    private var cachedTbtTop = -1f
    private var cachedTbtBot = -1f
    private var cachedTbtStart = 0
    private var cachedTbtEnd = 0
    private var tbtShader: LinearGradient? = null

    private var cachedDivL = -1f
    private var cachedDivR = -1f
    private var cachedDivColor = 0
    private var cachedDivCenter = false
    private var divShader: LinearGradient? = null

    private var cachedRimTop = -1f
    private var cachedRimBot = -1f
    private var cachedRimTopCol = 0
    private var cachedRimBotCol = 0
    private var cardRimShader: LinearGradient? = null

    // Anti-flicker hysteresis state for speed-based TBT TTC imminent highlight
    private var lastImminentDir: TbtDirection? = null
    private var lastImminentEv: Int = -1
    private var lastImminentSide: Int = -1
    private var lastImminentRoad: String = ""
    private var lastImminentDistM: Int = -1

    // --- Pre-allocated Paints (zero allocation in onDraw) ---
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val numPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        fontFeatureSettings = "tnum"
        letterSpacing = -0.02f
    }
    private val speedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
        textAlign = Paint.Align.RIGHT
        fontFeatureSettings = "tnum"
        letterSpacing = -0.04f
    }
    private val speedSculptPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.RIGHT
        fontFeatureSettings = "tnum"
        letterSpacing = -0.03f
    }
    private val speedEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        textAlign = Paint.Align.RIGHT
        fontFeatureSettings = "tnum"
        letterSpacing = -0.045f
    }
    private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.LEFT
    }
    private val unitLightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        textAlign = Paint.Align.LEFT
    }
    private val tbtGradPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val tbtFillGradPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val glowStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val cardRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val dividerGradPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val koTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        letterSpacing = 0.03f
    }
    private val koBoldPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        letterSpacing = 0.025f
    }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    fun render(canvas: Canvas, state: HudUiState, w: Float, h: Float, blinkOn: Boolean) {
        if (w <= 0f || h <= 0f) return
        colors.applyBlend(state.nightBlend, state.nightBrightnessRatio, state.designStyle)
        currentStyle = state.designStyle
        rx = HudPrefs.snapAnamorphicRatio(state.anamorphicRatio)
        applyTextScaleX(rx)

        // Responsive unit: S9 landscape height ≈ 360dp (HD+ 720p => u = 2.0f exact 2:1 integer scale)
        val u = h / 360f

        // Safe Area: Top/Bottom 3.5%, Left/Right 3% (minimizes empty bands while avoiding extreme film edge)
        val safeL = w * 0.03f
        val safeR = w * 0.97f
        val safeT = h * 0.035f
        val safeB = h * 0.965f
        val safeW = safeR - safeL
        val safeH = safeB - safeT

        // Bottom EV / ADAS status bar band
        val botBarH = 44f * u
        val botBarTop = safeB - botBarH
        val botBarCy = botBarTop + botBarH * 0.5f
        val mainB = botBarTop - 6f * u
        val mainH = mainB - safeT

        // 29% / 42% / 29% Grid inside Safe Area
        val col1L = safeL
        val col1R = safeL + safeW * 0.29f
        val col2L = col1R
        val col2R = col2L + safeW * 0.42f
        val col3L = col2R
        val col3R = safeR

        // Real OLED black background
        canvas.drawColor(colors.background)

        // Standby after P-gear 5s trip summary expires
        if (state.mode == HudScreenMode.STANDBY) {
            return
        }

        // Media popup card spans Center + Right columns (hidden on P-gear Trip Summary & R-gear PDW parking)
        val mediaShowing = state.mode != HudScreenMode.TRIP_SUMMARY &&
            state.mode != HudScreenMode.PDW_PARKING &&
            state.mediaPopup.visible &&
            state.mediaPopup.alpha > 0.01f
        val mediaCardH = 68f * u
        val mediaCardTop = mainB - mediaCardH - 2f * u

        // Scene 5: P-gear Trip Summary
        if (state.mode == HudScreenMode.TRIP_SUMMARY) {
            drawTripSummary(canvas, state.tripSummary, safeL, safeR, safeT, safeB, safeW, safeH, u)
            drawOverlays(canvas, state, w, h, safeT, col1L, col2L, col3R, safeB, u, blinkOn)
            return
        }

        // Fixed Anchor Left Column (Scenes 2, 3, 4; Free Drive swaps to large Camera Alert)
        val speedRightX = col1L + (col1R - col1L) * 0.72f
        val speedBaselineY = safeT + mainH * 0.50f
        val infoRowY = speedBaselineY + 72f * u

        if (state.mode == HudScreenMode.FREE_DRIVE) {
            drawLeftFreeDriveCamera(canvas, state.camera, col1L, col1R, safeT, mainB, u)
        } else {
            drawLeftSpeedAnchor(
                canvas = canvas,
                state = state,
                colL = col1L,
                colR = col1R,
                speedRightX = speedRightX,
                speedBaselineY = speedBaselineY,
                infoRowY = infoRowY,
                u = u
            )
        }

        // Center & Right Columns depend on mode
        when (state.mode) {
            HudScreenMode.FREE_DRIVE -> {
                drawCenterFreeDrive(canvas, state, col2L, col2R, safeT, mainB, mediaShowing, mediaCardTop, u)
            }
            HudScreenMode.NAVIGATION_TBT -> {
                val resolvedManeuver = ManeuverResolver.resolve(state.nav)
                // Split remaining 71% into Center (36% Lane Guidance + ETA) & Right (35% TBT + Next Turn)
                val navCenterL = col1R
                val navCenterR = col1R + safeW * 0.36f
                val navRightL = navCenterR
                val navRightR = safeR

                // Center: 30-degree low-angle 2.5D lane guidance + ETA strictly above the wide media card
                val laneTop = if (mediaShowing) safeT + 2f * u else safeT + 6f * u
                val laneBot = if (mediaShowing) mediaCardTop - 30f * u else mainB - 42f * u
                val etaCy = if (mediaShowing) mediaCardTop - 14f * u else mainB - 20f * u
                drawRightNavInfo(
                    canvas = canvas,
                    nav = state.nav,
                    resolved = resolvedManeuver,
                    colL = navCenterL,
                    colR = navCenterR,
                    laneTop = laneTop,
                    laneBot = laneBot,
                    infoRowY = etaCy,
                    u = u,
                    blinkOn = blinkOn,
                    nightBlend = state.nightBlend,
                    nightRatio = state.nightBrightnessRatio,
                    anamorphicRatio = rx
                )

                // Right: Primary TBT Arrow + Distance + Road + Next/3rd Turn
                val tbtRowCy = if (mediaShowing) safeT + 50f * u else safeT + mainH * 0.30f
                val tbtInfoY = if (mediaShowing) safeT + 124f * u else safeT + mainH * 0.62f
                val maxNextCy = if (mediaShowing) mediaCardTop - 18f * u else mainB - 22f * u
                drawCenterTbtNav(
                    canvas = canvas,
                    nav = state.nav,
                    resolved = resolvedManeuver,
                    speedKmh = state.speedKmh,
                    ttcSec = state.tbtTtcSec,
                    colL = navRightL,
                    colR = navRightR,
                    rowCy = tbtRowCy,
                    infoRowY = tbtInfoY,
                    compactForMedia = mediaShowing,
                    maxNextCy = maxNextCy,
                    u = u
                )
            }
            HudScreenMode.PDW_PARKING -> {
                drawCenterPdwVehicle(canvas, state.pdw, col2L, col2R, safeT, mainB, mainH, u)
            }
            else -> Unit
        }

        // Dedicated Bottom EV & ADAS Bar (visible across FREE_DRIVE, NAVIGATION_TBT, PDW_PARKING)
        drawBottomEvAdasBar(canvas, state, safeL, safeR, botBarTop, botBarCy, u)

        // Event Overlays (BCW edge glow, turn signal arrows, wide Center+Right media card, incoming call)
        drawOverlays(canvas, state, w, h, safeT, col1L, col2L, col3R, mainB, u, blinkOn)
    }

    /**
     * Film Attachment Alignment Mode:
     * Pure #FFFFFF border hugging exact physical screen edges (0..w, 0..h) +
     * corner L-brackets + internal grid + center crosshair + dashed safe-area guide.
     */
    fun drawFilmAlignmentGrid(canvas: Canvas, w: Float, h: Float, anamorphicRatio: Float = HudPrefs.RATIO_120) {
        val ratio = HudPrefs.snapAnamorphicRatio(anamorphicRatio)
        rx = ratio
        applyTextScaleX(ratio)
        val u = h / 360f
        canvas.drawColor(0xFF000000.toInt())

        // Outer full-bleed #FFFFFF border hugging exact screen edges (snapped to even px)
        val borderSw = snapStrokePx(4.5f * u, 4)
        strokePaint.color = 0xFFFFFFFF.toInt()
        strokePaint.strokeWidth = borderSw
        val half = borderSw * 0.5f
        canvas.drawRect(half, half, w - half, h - half, strokePaint)

        // Thick corner L-brackets
        val cornerLen = (34f * u).coerceAtLeast(24f)
        strokePaint.strokeWidth = snapStrokePx(8f * u, 6)
        // Top-left
        canvas.drawLine(half, half, cornerLen, half, strokePaint)
        canvas.drawLine(half, half, half, cornerLen, strokePaint)
        // Top-right
        canvas.drawLine(w - cornerLen, half, w - half, half, strokePaint)
        canvas.drawLine(w - half, half, w - half, cornerLen, strokePaint)
        // Bottom-left
        canvas.drawLine(half, h - half, cornerLen, h - half, strokePaint)
        canvas.drawLine(half, h - cornerLen, half, h - half, strokePaint)
        // Bottom-right
        canvas.drawLine(w - cornerLen, h - half, w - half, h - half, strokePaint)
        canvas.drawLine(w - half, h - cornerLen, w - half, h - half, strokePaint)

        // Internal 8 x 4 alignment grid
        strokePaint.color = 0xAAFFFFFF.toInt()
        strokePaint.strokeWidth = snapStrokePx(1.8f * u, 2)
        val cols = 8
        val rows = 4
        for (i in 1 until cols) {
            val x = w * (i.toFloat() / cols)
            canvas.drawLine(x, half, x, h - half, strokePaint)
        }
        for (j in 1 until rows) {
            val y = h * (j.toFloat() / rows)
            canvas.drawLine(half, y, w - half, y, strokePaint)
        }

        // Center bright fluorescent green crosshair & anamorphic circle (renders as exact circle in windshield reflection)
        val cx = w * 0.5f
        val cy = h * 0.5f
        strokePaint.color = 0xFF00FF66.toInt()
        strokePaint.strokeWidth = snapStrokePx(3.0f * u, 2)
        canvas.drawLine(cx, half, cx, h - half, strokePaint)
        canvas.drawLine(half, cy, w - half, cy, strokePaint)
        val circleR = 44f * u
        strokePaint.strokeWidth = snapStrokePx(4.0f * u, 4)
        rectA.set(cx - circleR * ratio, cy - circleR, cx + circleR * ratio, cy + circleR)
        canvas.drawOval(rectA, strokePaint)
        // Inner reference ring (half radius)
        val innerR = 20f * u
        strokePaint.strokeWidth = snapStrokePx(2.0f * u, 2)
        rectA.set(cx - innerR * ratio, cy - innerR, cx + innerR * ratio, cy + innerR)
        canvas.drawOval(rectA, strokePaint)

        // Inner HUD safe-area guide box (amber)
        strokePaint.color = 0xFFFFBF00.toInt()
        strokePaint.strokeWidth = snapStrokePx(2.2f * u, 2)
        rectA.set(w * 0.03f, h * 0.035f, w * 0.97f, h * 0.965f)
        canvas.drawRect(rectA, strokePaint)

        // High-contrast label inside box showing active preset & virtual height
        fillPaint.color = 0xCC000000.toInt()
        val label = "필름 정렬 · ${HudPrefs.formatAnamorphicLabel(ratio)} · ${w.toInt()}×${h.toInt()} (가상 ${(h * ratio).toInt()}px)"
        koBoldPaint.textSize = 16.5f * u
        val maxLblW = w * 0.84f
        val measuredLbl = koBoldPaint.measureText(label)
        if (measuredLbl > maxLblW) {
            koBoldPaint.textSize = computeAutoFitTextSize(measuredLbl, maxLblW, 16.5f * u, 11f * u)
        }
        koBoldPaint.textAlign = Paint.Align.CENTER
        val tw = koBoldPaint.measureText(label) + 28f * u
        val th = 30f * u
        rectB.set(cx - tw * 0.5f, h * 0.17f - th * 0.5f, cx + tw * 0.5f, h * 0.17f + th * 0.5f)
        canvas.drawRoundRect(rectB, 8f * u, 8f * u, fillPaint)
        koBoldPaint.color = 0xFFFFFFFF.toInt()
        val ty = rectB.centerY() - (koBoldPaint.descent() + koBoldPaint.ascent()) * 0.5f
        canvas.drawText(label, cx, ty, koBoldPaint)
    }

    // =========================================================================
    // Dedicated Bottom EV & ADAS Status Bar (FREE_DRIVE / TBT / PDW)
    // =========================================================================

    private fun drawBottomEvAdasBar(
        canvas: Canvas,
        state: HudUiState,
        safeL: Float,
        safeR: Float,
        barTop: Float,
        barCy: Float,
        u: Float
    ) {
        // Top divider above bottom EV & ADAS bar
        when (currentStyle) {
            HudDesignStyle.CLASSIC -> {
                strokePaint.color = HudColorPalette.withAlpha(colors.divider, 180)
                strokePaint.strokeWidth = (1.6f * u).coerceAtLeast(1.2f)
                canvas.drawLine(safeL, barTop, safeR, barTop, strokePaint)
            }
            HudDesignStyle.BMW_EDGE -> {
                ensureDividerShader(safeL, safeR, HudColorPalette.withAlpha(colors.secondary, 130), centerWeighted = false)
                dividerGradPaint.shader = divShader
                dividerGradPaint.strokeWidth = (1.2f * u).coerceAtLeast(1f)
                canvas.drawLine(safeL, barTop, safeR, barTop, dividerGradPaint)
                dividerGradPaint.shader = null
            }
            HudDesignStyle.GENESIS_SCULPT -> {
                ensureDividerShader(safeL, safeR, HudColorPalette.withAlpha(colors.secondary, 115), centerWeighted = true)
                dividerGradPaint.shader = divShader
                dividerGradPaint.strokeWidth = (1.4f * u).coerceAtLeast(1f)
                canvas.drawLine(safeL, barTop, safeR, barTop, dividerGradPaint)
                dividerGradPaint.shader = null
            }
            HudDesignStyle.MBUX_AR -> {
                strokePaint.color = HudColorPalette.withAlpha(colors.secondary, 125)
                strokePaint.strokeWidth = (1.3f * u).coerceAtLeast(1f)
                canvas.drawLine(safeL, barTop, safeR, barTop, strokePaint)
                // Technical ruler downward ticks every ~22u
                strokePaint.color = HudColorPalette.withAlpha(colors.secondary, 78)
                strokePaint.strokeWidth = (1.0f * u).coerceAtLeast(1f)
                var tx = safeL + 12f * u
                var tickIdx = 0
                while (tx < safeR - 8f * u) {
                    val tickH = if (tickIdx % 5 == 0) 5.5f * u else 3.0f * u
                    canvas.drawLine(tx, barTop, tx, barTop + tickH, strokePaint)
                    tx += 22f * u
                    tickIdx++
                }
            }
            HudDesignStyle.CARPLAY_SOFT -> {
                strokePaint.color = HudColorPalette.withAlpha(colors.secondary, 68)
                strokePaint.strokeWidth = (1.2f * u).coerceAtLeast(1f)
                canvas.drawLine(safeL, barTop, safeR, barTop, strokePaint)
            }
        }

        var x = safeL + 6f * u
        val yText = run {
            koBoldPaint.textSize = 17f * u
            barCy - (koBoldPaint.descent() + koBoldPaint.ascent()) * 0.5f
        }

        // 1) Regen level / i-Pedal
        val regenActive = state.ev.isIPedal || state.ev.regenLevel > 0
        val regenCol = if (state.ev.isIPedal) colors.accent else if (regenActive) colors.primary else colors.secondary
        drawRegenIcon(canvas, x + 11f * u, barCy, 11.5f * u, regenCol)
        koBoldPaint.textSize = 17.5f * u
        koBoldPaint.color = regenCol
        koBoldPaint.textAlign = Paint.Align.LEFT
        val regenLabel = state.ev.regenLabel()
        canvas.drawText(regenLabel, x + 27f * u, yText, koBoldPaint)
        x += 27f * u + koBoldPaint.measureText(regenLabel) + 22f * u

        // 2) ADAS Icons: LFA (steering wheel + lanes), SCC (car + speedo + set speed), HOLD badge
        val dimControlCol = HudColorPalette.withAlpha(colors.inactiveLane, 92)
        val lfaColor = if (state.adas.lfaActive) colors.activeGreen else dimControlCol
        val lfaR = 12.5f * u
        drawLfaWheelIcon(canvas, x + lfaR * 1.15f, barCy, lfaR, lfaColor)
        x += lfaR * 2.4f + 16f * u

        val sccColor = if (state.adas.sccActive) colors.accent else dimControlCol
        val sccR = 13.0f * u
        drawSccCarIcon(canvas, x + sccR, barCy, sccR, sccColor)
        x += sccR * 2.1f + 6f * u
        if (state.adas.sccSetSpeedKmh > 0) {
            numPaint.textSize = 19f * u
            numPaint.color = sccColor
            numPaint.textAlign = Paint.Align.LEFT
            val spdStr = state.adas.sccSetSpeedKmh.toString()
            val sy = barCy - (numPaint.descent() + numPaint.ascent()) * 0.5f
            canvas.drawText(spdStr, x, sy, numPaint)
            x += numPaint.measureText(spdStr) + 16f * u
        } else {
            x += 10f * u
        }

        val holdActive = state.ev.autoHold == AutoHoldState.ACTIVE
        val holdColor = when (state.ev.autoHold) {
            AutoHoldState.ACTIVE -> colors.activeGreen
            AutoHoldState.STANDBY -> colors.secondary
            AutoHoldState.OFF -> dimControlCol
        }
        drawStatusPill(
            canvas = canvas,
            label = "HOLD",
            left = x,
            cy = barCy,
            active = holdActive,
            activeColor = holdColor,
            u = u
        )

        // 3) Right-aligned EV Battery % & Remaining Range km
        val pct = state.ev.batteryPct
        val pctStr = if (pct != null) "$pct%" else "--%"
        val rangeStr = if (state.ev.rangeKm != null) "${state.ev.rangeKm} km" else "-- km"

        val iconW = 36f * u
        val iconH = 18f * u
        numPaint.textSize = 20f * u
        val pctW = numPaint.measureText(pctStr)
        koBoldPaint.textSize = 17.5f * u
        val rangeW = koBoldPaint.measureText(rangeStr)
        val totalRightW = iconW + 9f * u + pctW + 10f * u + rangeW
        val rx = safeR - 6f * u - totalRightW

        drawBatteryOutlineIcon(
            canvas = canvas,
            left = rx,
            top = barCy - iconH * 0.5f,
            w = iconW,
            h = iconH,
            pct = pct ?: 0,
            alpha = 1f
        )

        numPaint.color = if (pct != null && pct <= 15) colors.dangerRed else colors.primary
        numPaint.textAlign = Paint.Align.LEFT
        val pctY = barCy - (numPaint.descent() + numPaint.ascent()) * 0.5f
        canvas.drawText(pctStr, rx + iconW + 9f * u, pctY, numPaint)

        koBoldPaint.color = colors.secondary
        koBoldPaint.textAlign = Paint.Align.LEFT
        val rngY = barCy - (koBoldPaint.descent() + koBoldPaint.ascent()) * 0.5f
        canvas.drawText(rangeStr, rx + iconW + 9f * u + pctW + 10f * u, rngY, koBoldPaint)
    }

    private fun drawStatusPill(
        canvas: Canvas,
        label: String,
        left: Float,
        cy: Float,
        active: Boolean,
        activeColor: Int,
        u: Float
    ): Float {
        koBoldPaint.textSize = 15.5f * u
        val padH = 12f * u
        val pillW = koBoldPaint.measureText(label) + padH * 2f
        val pillH = if (currentStyle == HudDesignStyle.CARPLAY_SOFT) 29f * u else 27f * u
        val col = if (active) activeColor else HudColorPalette.withAlpha(colors.inactiveLane, 92)
        rectA.set(left, cy - pillH * 0.5f, left + pillW, cy + pillH * 0.5f)
        val rad = when (currentStyle) {
            HudDesignStyle.GENESIS_SCULPT, HudDesignStyle.CARPLAY_SOFT -> pillH * 0.5f
            HudDesignStyle.BMW_EDGE -> 5f * u
            HudDesignStyle.MBUX_AR -> 6f * u
            HudDesignStyle.CLASSIC -> 7f * u
        }
        drawStyledPillContainer(canvas, rectA, rad, col, active, 1f)
        koBoldPaint.color = col
        koBoldPaint.textAlign = Paint.Align.CENTER
        val ty = rectA.centerY() - (koBoldPaint.descent() + koBoldPaint.ascent()) * 0.5f
        canvas.drawText(label, rectA.centerX(), ty, koBoldPaint)
        return pillW
    }

    // =========================================================================
    // Fixed Anchor Left Column (Scenes 1–4)
    // =========================================================================

    private fun drawLeftSpeedAnchor(
        canvas: Canvas,
        state: HudUiState,
        colL: Float,
        colR: Float,
        speedRightX: Float,
        speedBaselineY: Float,
        infoRowY: Float,
        u: Float
    ) {
        val speedText = if (state.isLiveDataStale && !state.isDebugSimulation) "--" else state.speedKmh.toString()
        val speedColor = if (state.isOverspeed) colors.dangerRed else colors.primary

        // Current speed (116dp Tabular Figures; typeface tuned per design style; auto-fit 3-digit speeds)
        val activeSpeedPaint = when (currentStyle) {
            HudDesignStyle.BMW_EDGE -> speedEdgePaint
            HudDesignStyle.GENESIS_SCULPT -> speedSculptPaint
            else -> speedPaint
        }
        var spdSize = if (currentStyle == HudDesignStyle.BMW_EDGE) 144f * u else 138f * u
        activeSpeedPaint.textSize = spdSize
        val maxSpdW = (speedRightX - colL).coerceAtLeast(80f * u)
        val measuredSpdW = activeSpeedPaint.measureText(speedText)
        if (measuredSpdW > maxSpdW) {
            spdSize *= (maxSpdW / measuredSpdW)
            activeSpeedPaint.textSize = spdSize
        }
        activeSpeedPaint.color = speedColor
        canvas.drawText(speedText, speedRightX, speedBaselineY, activeSpeedPaint)

        // "km/h" unit (24dp, secondary color) baseline-aligned
        val activeUnitPaint = if (currentStyle == HudDesignStyle.BMW_EDGE || currentStyle == HudDesignStyle.GENESIS_SCULPT) {
            unitLightPaint
        } else {
            unitPaint
        }
        activeUnitPaint.textSize = 24f * u
        activeUnitPaint.color = colors.secondary
        canvas.drawText("km/h", speedRightX + 10f * u, speedBaselineY - 4f * u, activeUnitPaint)

        // MBUX AR signature technical chamfered bracket underline below speedometer
        if (currentStyle == HudDesignStyle.MBUX_AR) {
            val ulCol = if (state.isOverspeed) colors.dangerRed else colors.cautionAmber
            val ulL = colL + 10f * u
            val ulR = (speedRightX + 62f * u).coerceAtMost(colR - 6f * u)
            val ulY = speedBaselineY + 13f * u
            glowStrokePaint.color = HudColorPalette.withAlpha(ulCol, 52)
            glowStrokePaint.strokeWidth = 4.6f * u
            path.reset()
            path.moveTo(ulL, ulY - 5f * u)
            path.lineTo(ulL + 8f * u, ulY)
            path.lineTo(ulR - 8f * u, ulY)
            path.lineTo(ulR, ulY - 5f * u)
            canvas.drawPath(path, glowStrokePaint)
            strokePaint.color = HudColorPalette.withAlpha(ulCol, 220)
            strokePaint.strokeWidth = 1.6f * u
            canvas.drawPath(path, strokePaint)
            // 4 fine precision tick marks on right end
            strokePaint.color = HudColorPalette.withAlpha(ulCol, 190)
            strokePaint.strokeWidth = 1.2f * u
            for (i in 0 until 4) {
                val tx = ulR - 14f * u - i * 6.5f * u
                canvas.drawLine(tx, ulY + 1.5f * u, tx, ulY + 5.5f * u, strokePaint)
            }
        }

        val rowStartX = colL + 8f * u

        // Scene 4: Amber tinted [R] outline badge + "후진"
        if (state.mode == HudScreenMode.PDW_PARKING && state.gear == GearState.R) {
            drawGearBadgeRow(
                canvas = canvas,
                badgeChar = "R",
                label = "후진",
                strokeColor = colors.cautionAmber,
                fillColor = HudColorPalette.withAlpha(colors.cautionAmber, 38),
                startX = rowStartX,
                centerY = infoRowY,
                stadiumPill = false,
                u = u
            )
            return
        }

        // Enlarged Speed Limit Sign (reflects as exact circle on windshield) + Speed Cam
        if (state.camera.limitKmh > 0) {
            val signR = 34f * u
            val signRx = signR * rx
            val signCx = rowStartX + signRx
            val signCy = infoRowY
            drawStyledSpeedLimitSign(canvas, signCx, signCy, signR, state.camera.limitKmh, u)

            if (state.camera.distM > 0 || state.camera.isSection) {
                val sectionOverLimit = state.camera.isSection &&
                    state.camera.limitKmh > 0 &&
                    state.camera.sectionAvgKmh > state.camera.limitKmh
                val camAlertColor = if (sectionOverLimit) colors.dangerRed else colors.cautionAmber
                val camIconS = 30f * u
                val camX = signCx + signRx + 16f * u
                drawMountedSpeedCamIcon(canvas, camX, signCy, camIconS, camAlertColor)

                val label = if (state.camera.isSection && state.camera.sectionAvgKmh > 0) {
                    "평균 ${state.camera.sectionAvgKmh}"
                } else {
                    formatCompactDist(state.camera.distM)
                }
                val textX = camX + camIconS * 0.65f * rx + 6f * u
                val maxLabelW = (colR - textX - 2f * u).coerceAtLeast(48f * u)
                numPaint.color = camAlertColor
                numPaint.textAlign = Paint.Align.LEFT
                numPaint.textSize = 32f * u
                val measured = numPaint.measureText(label)
                numPaint.textSize = computeAutoFitTextSize(measured, maxLabelW, 32f * u, 16f * u)
                val textY = signCy - (numPaint.descent() + numPaint.ascent()) * 0.5f
                canvas.drawText(label, textX, textY, numPaint)
            }
        }
    }

    private fun drawStyledSpeedLimitSign(
        canvas: Canvas,
        signCx: Float,
        signCy: Float,
        signR: Float,
        limitKmh: Int,
        u: Float
    ) {
        val signRx = signR * rx
        val ringScale = (signR / 23f / u).coerceIn(1.0f, 1.85f)
        fillPaint.color = colors.primary
        rectA.set(signCx - signRx, signCy - signR, signCx + signRx, signCy + signR)
        canvas.drawOval(rectA, fillPaint)
        when (currentStyle) {
            HudDesignStyle.CLASSIC -> {
                strokePaint.color = colors.dangerRed
                val ringSw = snapStrokePx(6.0f * u * ringScale, 4)
                strokePaint.strokeWidth = ringSw
                val ringInset = ringSw * 0.5f
                rectA.set(signCx - signRx + ringInset, signCy - signR + ringInset, signCx + signRx - ringInset, signCy + signR - ringInset)
                canvas.drawOval(rectA, strokePaint)
            }
            HudDesignStyle.BMW_EDGE -> {
                strokePaint.color = colors.dangerRed
                val ringSw = snapStrokePx(4.5f * u * ringScale, 4)
                strokePaint.strokeWidth = ringSw
                val ringInset = ringSw * 0.5f
                rectA.set(signCx - signRx + ringInset, signCy - signR + ringInset, signCx + signRx - ringInset, signCy + signR - ringInset)
                canvas.drawOval(rectA, strokePaint)
                strokePaint.color = 0x28000000
                strokePaint.strokeWidth = (1.4f * u).coerceAtLeast(1f)
                val innerInset = ringSw + 0.8f * u
                rectA.set(signCx - signRx + innerInset, signCy - signR + innerInset, signCx + signRx - innerInset, signCy + signR - innerInset)
                canvas.drawOval(rectA, strokePaint)
            }
            HudDesignStyle.GENESIS_SCULPT -> {
                val outerSw = snapStrokePx(6.2f * u * ringScale, 4)
                strokePaint.color = HudColorPalette.scaleRgb(colors.dangerRed, 0.72f)
                strokePaint.strokeWidth = outerSw
                val outerInset = outerSw * 0.5f
                rectA.set(signCx - signRx + outerInset, signCy - signR + outerInset, signCx + signRx - outerInset, signCy + signR - outerInset)
                canvas.drawOval(rectA, strokePaint)
                val innerSw = snapStrokePx(3.6f * u * ringScale, 2)
                strokePaint.color = colors.dangerRed
                strokePaint.strokeWidth = innerSw
                val innerInset = outerInset + 1.0f * u * ringScale
                rectA.set(signCx - signRx + innerInset, signCy - signR + innerInset, signCx + signRx - innerInset, signCy + signR - innerInset)
                canvas.drawOval(rectA, strokePaint)
            }
            HudDesignStyle.MBUX_AR -> {
                strokePaint.color = HudColorPalette.withAlpha(colors.secondary, 100)
                strokePaint.strokeWidth = (1.5f * u).coerceAtLeast(1.2f)
                rectA.set(signCx - signRx, signCy - signR, signCx + signRx, signCy + signR)
                canvas.drawOval(rectA, strokePaint)
                strokePaint.color = colors.dangerRed
                val ringSw = snapStrokePx(5.4f * u * ringScale, 4)
                strokePaint.strokeWidth = ringSw
                val ringInset = ringSw * 0.5f + 0.8f * u
                rectA.set(signCx - signRx + ringInset, signCy - signR + ringInset, signCx + signRx - ringInset, signCy + signR - ringInset)
                canvas.drawOval(rectA, strokePaint)
            }
            HudDesignStyle.CARPLAY_SOFT -> {
                strokePaint.color = colors.dangerRed
                val ringSw = snapStrokePx(5.0f * u * ringScale, 4)
                strokePaint.strokeWidth = ringSw
                val ringInset = ringSw * 0.5f
                rectA.set(signCx - signRx + ringInset, signCy - signR + ringInset, signCx + signRx - ringInset, signCy + signR - ringInset)
                canvas.drawOval(rectA, strokePaint)
            }
        }
        val numText = limitKmh.toString()
        val baseNumSize = signR * 0.94f
        numPaint.textSize = if (numText.length >= 3) baseNumSize * 0.82f else baseNumSize
        numPaint.color = 0xFF000000.toInt()
        numPaint.textAlign = Paint.Align.CENTER
        val limY = signCy - (numPaint.descent() + numPaint.ascent()) * 0.5f
        canvas.drawText(numText, signCx, limY, numPaint)
    }

    /** Free Drive Left Column: enlarged speed-limit sign + prominent enforcement camera alert */
    private fun drawLeftFreeDriveCamera(
        canvas: Canvas,
        cam: SpeedCameraInfo,
        colL: Float,
        colR: Float,
        safeT: Float,
        mainB: Float,
        u: Float
    ) {
        val hasLimit = cam.limitKmh > 0
        val hasAlert = cam.distM > 0 || cam.isSection
        if (!hasLimit && !hasAlert) return

        val colW = (colR - colL).coerceAtLeast(80f * u)
        val cx = (colL + colR) * 0.5f
        val mainH = mainB - safeT
        val label = if (cam.isSection && cam.sectionAvgKmh > 0) {
            "평균 ${cam.sectionAvgKmh}"
        } else {
            formatCompactDist(cam.distM)
        }

        val sectionOverLimit = cam.isSection && cam.limitKmh > 0 && cam.sectionAvgKmh > cam.limitKmh
        val camAlertColor = if (sectionOverLimit) colors.dangerRed else colors.cautionAmber

        if (hasLimit) {
            val signR = 52f * u
            val signCy = safeT + mainH * 0.34f
            drawStyledSpeedLimitSign(canvas, cx, signCy, signR, cam.limitKmh, u)

            if (hasAlert) {
                val camIconS = 38f * u
                val gap = 10f * u
                val maxW = colW - 8f * u
                numPaint.textSize = 38f * u
                val iconSpan = camIconS * rx
                val rawLabelW = numPaint.measureText(label)
                val fitSize = computeAutoFitTextSize(rawLabelW, (maxW - iconSpan - gap).coerceAtLeast(48f * u), 38f * u, 22f * u)
                numPaint.textSize = fitSize
                val labelW = numPaint.measureText(label)
                val totalW = iconSpan + gap + labelW
                val startX = cx - totalW * 0.5f
                val camRowY = signCy + signR + 40f * u

                drawMountedSpeedCamIcon(canvas, startX + iconSpan * 0.5f, camRowY, camIconS, camAlertColor)
                numPaint.color = camAlertColor
                numPaint.textAlign = Paint.Align.LEFT
                val textY = camRowY - (numPaint.descent() + numPaint.ascent()) * 0.5f
                canvas.drawText(label, startX + iconSpan + gap, textY, numPaint)

                if (cam.isSection && cam.sectionAvgKmh > 0 && cam.distM > 0) {
                    val remText = formatRemainDist(cam.distM)
                    numPaint.color = colors.secondary
                    numPaint.textAlign = Paint.Align.CENTER
                    drawAutoFitCenteredText(canvas, remText, cx, camRowY + 32f * u, maxW, 20f * u, 13f * u, numPaint)
                }
            }
        } else {
            val camIconS = 42f * u
            val gap = 12f * u
            val maxW = colW - 8f * u
            numPaint.textSize = 40f * u
            val iconSpan = camIconS * rx
            val rawLabelW = numPaint.measureText(label)
            val fitSize = computeAutoFitTextSize(rawLabelW, (maxW - iconSpan - gap).coerceAtLeast(52f * u), 40f * u, 22f * u)
            numPaint.textSize = fitSize
            val labelW = numPaint.measureText(label)
            val totalW = iconSpan + gap + labelW
            val startX = cx - totalW * 0.5f
            val rowCy = safeT + mainH * 0.50f

            drawMountedSpeedCamIcon(canvas, startX + iconSpan * 0.5f, rowCy, camIconS, camAlertColor)
            numPaint.color = camAlertColor
            numPaint.textAlign = Paint.Align.LEFT
            val textY = rowCy - (numPaint.descent() + numPaint.ascent()) * 0.5f
            canvas.drawText(label, startX + iconSpan + gap, textY, numPaint)

            if (cam.isSection && cam.sectionAvgKmh > 0 && cam.distM > 0) {
                val remText = formatRemainDist(cam.distM)
                numPaint.color = colors.secondary
                numPaint.textAlign = Paint.Align.CENTER
                drawAutoFitCenteredText(canvas, remText, cx, rowCy + 32f * u, maxW, 20f * u, 13f * u, numPaint)
            }
        }
    }

    private fun drawGearBadgeRow(
        canvas: Canvas,
        badgeChar: String,
        label: String,
        strokeColor: Int,
        fillColor: Int,
        startX: Float,
        centerY: Float,
        stadiumPill: Boolean,
        u: Float
    ) {
        val boxW = if (stadiumPill) 62f * u else 40f * u
        val boxH = 38f * u
        val radius = if (stadiumPill) boxH * 0.5f else 9f * u

        rectA.set(startX, centerY - boxH * 0.5f, startX + boxW, centerY + boxH * 0.5f)
        val badgeAlpha = ((strokeColor ushr 24) and 0xFF) / 255f
        if (currentStyle == HudDesignStyle.CLASSIC) {
            fillPaint.color = fillColor
            canvas.drawRoundRect(rectA, radius, radius, fillPaint)
            strokePaint.color = strokeColor
            strokePaint.strokeWidth = 2.8f * u
            canvas.drawRoundRect(rectA, radius, radius, strokePaint)
        } else {
            drawStyledPillContainer(canvas, rectA, radius, strokeColor, isActive = true, alpha = badgeAlpha)
        }

        numPaint.textSize = 24f * u
        numPaint.color = strokeColor
        numPaint.textAlign = Paint.Align.CENTER
        val charY = centerY - (numPaint.descent() + numPaint.ascent()) * 0.5f
        canvas.drawText(badgeChar, rectA.centerX(), charY, numPaint)

        koBoldPaint.textSize = 26f * u
        koBoldPaint.color = if (stadiumPill) HudColorPalette.withAlpha(colors.primary, (strokeColor ushr 24) and 0xFF) else strokeColor
        koBoldPaint.textAlign = Paint.Align.LEFT
        val lblY = centerY - (koBoldPaint.descent() + koBoldPaint.ascent()) * 0.5f
        canvas.drawText(label, rectA.right + 14f * u, lblY, koBoldPaint)
    }

    // =========================================================================
    // Scene 1: Free Drive (Center + Right)
    // =========================================================================

    private fun drawCenterFreeDrive(
        canvas: Canvas,
        state: HudUiState,
        colL: Float,
        colR: Float,
        safeT: Float,
        mainB: Float,
        mediaShowing: Boolean,
        mediaCardTop: Float,
        u: Float
    ) {
        val cx = (colL + colR) * 0.5f
        val colW = (colR - colL).coerceAtLeast(100f * u)
        val mainH = mainB - safeT

        // Optional road name · district above big center speed (NEVER show "자유 주행")
        val roadLoc = state.formattedRoadLocation()
        if (roadLoc.isNotEmpty()) {
            koBoldPaint.color = colors.secondary
            koBoldPaint.textAlign = Paint.Align.CENTER
            drawAutoFitCenteredText(canvas, roadLoc, cx, safeT + 18f * u, colW + 40f * u, 23f * u, 13f * u, koBoldPaint)
        }

        // Large centered speedometer
        val speedText = if (state.isLiveDataStale && !state.isDebugSimulation) "--" else state.speedKmh.toString()
        val speedColor = if (state.isOverspeed) colors.dangerRed else colors.primary
        val activeSpeedPaint = when (currentStyle) {
            HudDesignStyle.BMW_EDGE -> speedEdgePaint
            HudDesignStyle.GENESIS_SCULPT -> speedSculptPaint
            else -> speedPaint
        }
        val activeUnitPaint = if (currentStyle == HudDesignStyle.BMW_EDGE || currentStyle == HudDesignStyle.GENESIS_SCULPT) {
            unitLightPaint
        } else {
            unitPaint
        }

        val baseSpdSize = if (mediaShowing) 152f * u else 178f * u
        val unitSize = 27f * u
        val gap = 10f * u
        activeSpeedPaint.textSize = baseSpdSize
        activeUnitPaint.textSize = unitSize
        var spdW = activeSpeedPaint.measureText(speedText)
        val unitW = activeUnitPaint.measureText("km/h")
        val maxTotalW = colW + 32f * u
        if (spdW + gap + unitW > maxTotalW) {
            val fitSpdW = (maxTotalW - gap - unitW).coerceAtLeast(80f * u)
            activeSpeedPaint.textSize = computeAutoFitTextSize(spdW, fitSpdW, baseSpdSize, 96f * u)
            spdW = activeSpeedPaint.measureText(speedText)
        }
        val totalW = spdW + gap + unitW
        val groupL = cx - totalW * 0.5f
        val speedRightX = groupL + spdW
        val speedBaselineY = if (mediaShowing) (mediaCardTop - 22f * u) else (safeT + mainH * 0.68f)

        activeSpeedPaint.color = speedColor
        canvas.drawText(speedText, speedRightX, speedBaselineY, activeSpeedPaint)

        activeUnitPaint.color = colors.secondary
        canvas.drawText("km/h", speedRightX + gap, speedBaselineY - 4f * u, activeUnitPaint)

        // MBUX AR signature technical chamfered bracket underline below centered speed
        if (currentStyle == HudDesignStyle.MBUX_AR) {
            val ulCol = if (state.isOverspeed) colors.dangerRed else colors.cautionAmber
            val ulL = groupL - 8f * u
            val ulR = groupL + totalW + 8f * u
            val ulY = speedBaselineY + 13f * u
            glowStrokePaint.color = HudColorPalette.withAlpha(ulCol, 52)
            glowStrokePaint.strokeWidth = 4.6f * u
            path.reset()
            path.moveTo(ulL, ulY - 5f * u)
            path.lineTo(ulL + 8f * u, ulY)
            path.lineTo(ulR - 8f * u, ulY)
            path.lineTo(ulR, ulY - 5f * u)
            canvas.drawPath(path, glowStrokePaint)
            strokePaint.color = HudColorPalette.withAlpha(ulCol, 220)
            strokePaint.strokeWidth = 1.6f * u
            canvas.drawPath(path, strokePaint)
            strokePaint.color = HudColorPalette.withAlpha(ulCol, 190)
            strokePaint.strokeWidth = 1.2f * u
            for (i in 0 until 4) {
                val tx = ulR - 14f * u - i * 6.5f * u
                canvas.drawLine(tx, ulY + 1.5f * u, tx, ulY + 5.5f * u, strokePaint)
            }
        }
    }

    // =========================================================================
    // Scene 2 & 3: Navigation TBT (Center + Right)
    // =========================================================================

    private fun drawCenterTbtNav(
        canvas: Canvas,
        nav: TbtNavInfo,
        resolved: ResolvedManeuver,
        speedKmh: Int,
        ttcSec: Int,
        colL: Float,
        colR: Float,
        rowCy: Float,
        infoRowY: Float,
        compactForMedia: Boolean,
        maxNextCy: Float,
        u: Float
    ) {
        val cx = (colL + colR) * 0.5f
        val maxW = (colR - colL) - 6f * u

        // Main TBT Arrow (76dp when wide media card shown, else 88dp) + distance value + inline unit
        val arrowSize = if (compactForMedia) 76f * u else 88f * u
        val distM = nav.distanceM.coerceAtLeast(0)
        val sameNav = nav.direction == lastImminentDir &&
            nav.tbtEv == lastImminentEv &&
            nav.tbtSide == lastImminentSide &&
            nav.crossroadName == lastImminentRoad
        val (rawImminent, barMaxDistM) = computeTbtImminent(speedKmh, distM, ttcSec)
        val isImminent: Boolean
        if (distM <= 0) {
            lastImminentDir = null
            lastImminentEv = -1
            lastImminentSide = -1
            lastImminentRoad = ""
            lastImminentDistM = -1
            isImminent = false
        } else {
            val heldImminent = sameNav && lastImminentDistM > 0 && distM <= lastImminentDistM + 120
            isImminent = rawImminent || heldImminent
            if (isImminent) {
                lastImminentDir = nav.direction
                lastImminentEv = nav.tbtEv
                lastImminentSide = nav.tbtSide
                lastImminentRoad = nav.crossroadName
                lastImminentDistM = distM
            } else if (!sameNav) {
                lastImminentDir = null
                lastImminentEv = -1
                lastImminentSide = -1
                lastImminentRoad = ""
                lastImminentDistM = -1
            }
        }
        val useAmber = isImminent || resolved.isCautionAccent
        val arrowColor = if (useAmber) colors.cautionAmber else colors.primary
        val distColor = if (useAmber) colors.cautionAmber else colors.accent
        val (distNum, distUnit) = splitDistanceParts(distM)

        var distNumSize = if (compactForMedia) 58f * u else 66f * u
        var distUnitSize = if (compactForMedia) 25f * u else 28f * u
        var effArrowSize = arrowSize
        val gap1 = 7f * u
        val gap2 = 4f * u
        numPaint.textSize = distNumSize
        var numW = numPaint.measureText(distNum)
        koBoldPaint.textSize = distUnitSize
        var unitW = koBoldPaint.measureText(distUnit)
        var totalW = effArrowSize * rx + gap1 + numW + gap2 + unitW
        if (totalW > maxW && totalW > 0f) {
            val fit = (maxW / totalW).coerceAtLeast(0.68f)
            distNumSize *= fit
            distUnitSize *= fit
            effArrowSize *= fit
            numPaint.textSize = distNumSize
            numW = numPaint.measureText(distNum)
            koBoldPaint.textSize = distUnitSize
            unitW = koBoldPaint.measureText(distUnit)
            totalW = effArrowSize * rx + gap1 + numW + gap2 + unitW
        }
        val arrowSpanW = effArrowSize * rx
        val startX = cx - totalW * 0.5f

        drawManeuverIcon(canvas, nav, resolved, startX + arrowSpanW * 0.5f, rowCy, effArrowSize, arrowColor)

        // Restore numPaint/koBoldPaint textSize after icon helpers (e.g., roundabout exit number)
        numPaint.textSize = distNumSize
        koBoldPaint.textSize = distUnitSize

        val textStartX = startX + arrowSpanW + gap1
        val baselineY = rowCy + 24f * u
        numPaint.color = distColor
        numPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(distNum, textStartX, baselineY, numPaint)

        koBoldPaint.color = distColor
        koBoldPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(distUnit, textStartX + numW + gap2, baselineY - 2f * u, koBoldPaint)

        // Remaining-distance gauge bar when within dynamic TTC distance (floor 300m)
        if (distM in 1..barMaxDistM) {
            val barW = (numW + gap2 + unitW).coerceAtLeast(88f * u)
            val barT = baselineY + 9f * u
            val frac = (distM.toFloat() / barMaxDistM.toFloat()).coerceIn(0.03f, 1f)
            drawCenterDistanceGauge(canvas, textStartX, barT, barW, frac, distColor, u)
        }

        // Optional compact pill badge for facility / special transport (clear of 300m gauge bar)
        var roadCenterY = infoRowY
        if (resolved.badgeText.isNotEmpty()) {
            val badgeColor = if (resolved.isCautionAccent) colors.cautionAmber else colors.accent
            koBoldPaint.textSize = if (compactForMedia) 13.5f * u else 14.5f * u
            val bw = koBoldPaint.measureText(resolved.badgeText) + 18f * u
            val bh = if (compactForMedia) 20f * u else 22f * u
            val badgeCy = if (compactForMedia) infoRowY - 14f * u else infoRowY - 12f * u
            rectA.set(cx - bw * 0.5f, badgeCy - bh * 0.5f, cx + bw * 0.5f, badgeCy + bh * 0.5f)
            drawStyledPillContainer(canvas, rectA, bh * 0.5f, badgeColor, isActive = true, alpha = 1f)
            koBoldPaint.color = badgeColor
            koBoldPaint.textAlign = Paint.Align.CENTER
            val by = rectA.centerY() - (koBoldPaint.descent() + koBoldPaint.ascent()) * 0.5f
            canvas.drawText(resolved.badgeText, cx, by, koBoldPaint)
            roadCenterY = if (compactForMedia) infoRowY + 12f * u else infoRowY + 22f * u
        }

        // Full crossroad / direction name below (auto-fit font size, NO ellipsis)
        val fullRoad = nav.crossroadName.trim()
        if (fullRoad.isNotEmpty()) {
            koBoldPaint.color = colors.primary
            koBoldPaint.textAlign = Paint.Align.CENTER
            val roadBaseSize = if (compactForMedia) 25f * u else 31f * u
            drawAutoFitCenteredText(canvas, fullRoad, cx, roadCenterY, maxW + 12f * u, roadBaseSize, 13.5f * u, koBoldPaint)
        }

        // Secondary (Next) Turn + Distance compact row directly below primary TBT
        if (nav.nextDir != TbtDirection.NONE) {
            val rawNextCy = roadCenterY + (if (fullRoad.isNotEmpty()) (if (compactForMedia) 30f * u else 40f * u) else 10f * u)
            val nextCy = rawNextCy.coerceAtMost(maxNextCy)
            val iconS = 32f * u
            val nextDistLabel = if (nav.nextDistM > 0) "다음 ${formatCompactDist(nav.nextDistM)}" else "다음"
            koBoldPaint.textSize = 20f * u
            val nextTxtW = koBoldPaint.measureText(nextDistLabel)
            val hasThird = nav.thirdDir != TbtDirection.NONE
            val thirdDistLabel = if (hasThird && nav.thirdDistM > 0) formatCompactDist(nav.thirdDistM) else ""
            val thirdExtraW = if (hasThird) {
                40f * u + (if (thirdDistLabel.isNotEmpty()) koBoldPaint.measureText(thirdDistLabel) + 6f * u else 0f)
            } else {
                0f
            }
            val pillW = (iconS + 8f * u + nextTxtW + thirdExtraW + 22f * u).coerceAtMost(maxW)
            val pillH = if (currentStyle == HudDesignStyle.CARPLAY_SOFT) 35f * u else 33f * u
            rectA.set(cx - pillW * 0.5f, nextCy - pillH * 0.5f, cx + pillW * 0.5f, nextCy + pillH * 0.5f)
            drawStyledPillContainer(canvas, rectA, pillH * 0.5f, colors.secondary, isActive = false, alpha = 1f)

            var nx = rectA.left + 11f * u
            drawTbtArrow(canvas, nav.nextDir, nx + iconS * 0.5f, nextCy, iconS, colors.secondary)
            nx += iconS + 6f * u
            koBoldPaint.textSize = 20f * u
            koBoldPaint.color = colors.primary
            koBoldPaint.textAlign = Paint.Align.LEFT
            val nty = nextCy - (koBoldPaint.descent() + koBoldPaint.ascent()) * 0.5f
            canvas.drawText(nextDistLabel, nx, nty, koBoldPaint)
            if (hasThird) {
                nx += nextTxtW + 8f * u
                koBoldPaint.color = colors.secondary
                canvas.drawText("›", nx, nty, koBoldPaint)
                drawTbtArrow(canvas, nav.thirdDir, nx + 20f * u, nextCy, 22f * u, colors.secondary)
                if (thirdDistLabel.isNotEmpty()) {
                    koBoldPaint.textSize = 16.5f * u
                    koBoldPaint.color = colors.secondary
                    canvas.drawText(thirdDistLabel, nx + 34f * u, nty, koBoldPaint)
                }
            }
        }
    }

    private fun drawManeuverIcon(
        canvas: Canvas,
        nav: TbtNavInfo,
        resolved: ResolvedManeuver,
        cx: Float,
        cy: Float,
        s: Float,
        color: Int
    ) {
        if (resolved.useFacilityAsPrimaryIcon) {
            drawFacilityIcon(canvas, resolved.facility, cx, cy, s, color)
            return
        }
        when (resolved.kind) {
            HudManeuverKind.DEPART -> drawDepartIcon(canvas, cx, cy, s, color)
            HudManeuverKind.STRAIGHT, HudManeuverKind.NONE -> drawTbtArrow(canvas, TbtDirection.STRAIGHT, cx, cy, s, color)
            HudManeuverKind.SLIGHT_LEFT -> drawForkIcon(canvas, cx, cy, s, isLeft = true, color = color)
            HudManeuverKind.SLIGHT_RIGHT -> drawForkIcon(canvas, cx, cy, s, isLeft = false, color = color)
            HudManeuverKind.TURN_LEFT -> drawTbtArrow(canvas, TbtDirection.LEFT, cx, cy, s, color)
            HudManeuverKind.TURN_RIGHT -> drawTbtArrow(canvas, TbtDirection.RIGHT, cx, cy, s, color)
            HudManeuverKind.SHARP_LEFT -> drawSharpTurnIcon(canvas, cx, cy, s, isLeft = true, color = color)
            HudManeuverKind.SHARP_RIGHT -> drawSharpTurnIcon(canvas, cx, cy, s, isLeft = false, color = color)
            HudManeuverKind.UTURN_LEFT -> drawTbtArrow(canvas, TbtDirection.UTURN_LEFT, cx, cy, s, color)
            HudManeuverKind.UTURN_RIGHT -> drawTbtArrow(canvas, TbtDirection.UTURN_RIGHT, cx, cy, s, color)
            HudManeuverKind.ON_RAMP_LEFT -> drawOnRampIcon(canvas, cx, cy, s, isLeft = true, color = color)
            HudManeuverKind.ON_RAMP_RIGHT -> drawOnRampIcon(canvas, cx, cy, s, isLeft = false, color = color)
            HudManeuverKind.ON_RAMP_STRAIGHT -> drawOnRampIcon(canvas, cx, cy, s, isLeft = false, color = color)
            HudManeuverKind.OFF_RAMP_LEFT -> drawOffRampIcon(canvas, cx, cy, s, isLeft = true, color = color)
            HudManeuverKind.OFF_RAMP_RIGHT -> drawOffRampIcon(canvas, cx, cy, s, isLeft = false, color = color)
            HudManeuverKind.OFF_RAMP_STRAIGHT -> drawOffRampIcon(canvas, cx, cy, s, isLeft = false, color = color)
            HudManeuverKind.FORK_LEFT -> drawForkIcon(canvas, cx, cy, s, isLeft = true, color = color)
            HudManeuverKind.FORK_RIGHT -> drawForkIcon(canvas, cx, cy, s, isLeft = false, color = color)
            HudManeuverKind.MERGE_LEFT -> drawMergeIcon(canvas, cx, cy, s, fromLeft = true, color = color)
            HudManeuverKind.MERGE_RIGHT -> drawMergeIcon(canvas, cx, cy, s, fromLeft = false, color = color)
            HudManeuverKind.MERGE_CENTER -> drawMergeIcon(canvas, cx, cy, s, fromLeft = false, color = color)
            HudManeuverKind.ROUNDABOUT_ENTER,
            HudManeuverKind.ROUNDABOUT_EXIT,
            HudManeuverKind.ROUNDABOUT_ENTER_AND_EXIT -> drawRoundaboutIcon(canvas, nav, resolved.isRoundaboutCw, cx, cy, s, color)
            HudManeuverKind.FERRY_BOAT -> drawFerryBoatIcon(canvas, cx, cy, s, color)
            HudManeuverKind.FERRY_TRAIN -> drawFerryTrainIcon(canvas, cx, cy, s, color)
            HudManeuverKind.DEST_STRAIGHT -> drawDestinationIcon(canvas, cx, cy, s, side = 0, color = color)
            HudManeuverKind.DEST_LEFT -> drawDestinationIcon(canvas, cx, cy, s, side = 1, color = color)
            HudManeuverKind.DEST_RIGHT -> drawDestinationIcon(canvas, cx, cy, s, side = 2, color = color)
        }
    }

    /**
     * Roundabout rendering priority (CCW default for Korea right-hand traffic; mirror only if CW):
     * 1) r_ang > 0: bold radial exit arrow at angle (90=3 o'clock, 180=12, 270=9, 360=6)
     * 2) r_ang == 0 && r_exit > 0: large bold exit number centered inside ring
     * 3) both 0: resolve fallback angle from cluster code, else generic CCW roundabout icon
     */
    private fun drawRoundaboutIcon(
        canvas: Canvas,
        nav: TbtNavInfo,
        isCw: Boolean,
        cx: Float,
        cy: Float,
        s: Float,
        color: Int
    ) {
        val effAngle = when {
            nav.roundaboutAngle > 0 -> nav.roundaboutAngle
            nav.roundaboutExit > 0 -> 0
            else -> roundaboutAngleFromCode(nav.tbtCode)
        }
        val ringR = s * 0.25f
        val ringRx = ringR * rx
        val ringCy = cy + s * 0.02f
        val sw = snapStrokePx(s * 0.115f, 4)
        val dimColor = HudColorPalette.withAlpha(colors.secondary, 95)

        canvas.save()
        if (isCw) {
            canvas.scale(-1f, 1f, cx, cy)
        }

        // Entry stem from bottom (6 o'clock) into the ring
        val topY = cy - s * 0.44f
        val botY = cy + s * 0.44f
        path.reset()
        path.moveTo(cx, botY)
        path.lineTo(cx, ringCy + ringR)
        drawStyledStrokePath(canvas, path, sw, color, topY, botY)

        // Base dim CCW anamorphic ring (oval in physical px -> circle in reflection)
        strokePaint.color = dimColor
        strokePaint.strokeWidth = sw
        rectA.set(cx - ringRx, ringCy - ringR, cx + ringRx, ringCy + ringR)
        canvas.drawOval(rectA, strokePaint)

        when {
            effAngle > 0 -> {
                val sweep = -effAngle.coerceIn(1, 360).toFloat()
                rectA.set(cx - ringRx, ringCy - ringR, cx + ringRx, ringCy + ringR)
                path.reset()
                path.addArc(rectA, 90f, sweep)
                drawStyledStrokePath(canvas, path, sw, color, topY, botY)

                val exitDeg = 90f - effAngle
                val exitRad = Math.toRadians(exitDeg.toDouble())
                val cosA = Math.cos(exitRad).toFloat()
                val sinA = Math.sin(exitRad).toFloat()
                val x1 = cx + cosA * ringRx
                val y1 = ringCy + sinA * ringR
                val x2 = cx + cosA * (ringR + s * 0.19f) * rx
                val y2 = ringCy + sinA * (ringR + s * 0.19f)
                path.reset()
                path.moveTo(x1, y1)
                path.lineTo(x2, y2)
                drawStyledStrokePath(canvas, path, sw, color, topY, botY)
                drawStyledArrowHead(canvas, cx + cosA * (ringR + s * 0.25f) * rx, ringCy + sinA * (ringR + s * 0.25f), exitDeg + 90f, s * 0.20f, color, topY, botY)
            }
            nav.roundaboutExit > 0 -> {
                rectA.set(cx - ringRx, ringCy - ringR, cx + ringRx, ringCy + ringR)
                path.reset()
                path.addOval(rectA, Path.Direction.CW)
                drawStyledStrokePath(canvas, path, sw, color, topY, botY)
                canvas.restore()

                numPaint.textSize = s * 0.34f
                numPaint.color = color
                numPaint.textAlign = Paint.Align.CENTER
                val ty = ringCy - (numPaint.descent() + numPaint.ascent()) * 0.5f
                canvas.drawText(nav.roundaboutExit.toString(), cx, ty, numPaint)
                return
            }
            else -> {
                rectA.set(cx - ringRx, ringCy - ringR, cx + ringRx, ringCy + ringR)
                path.reset()
                path.addArc(rectA, 90f, -240f)
                drawStyledStrokePath(canvas, path, sw, color, topY, botY)
                drawStyledArrowHead(canvas, cx, ringCy - ringR - s * 0.08f, -90f, s * 0.18f, color, topY, botY)
            }
        }
        canvas.restore()
    }

    /** Depart: starting node + bold straight-up arrow */
    private fun drawDepartIcon(canvas: Canvas, cx: Float, cy: Float, s: Float, color: Int) {
        val sw = snapStrokePx(s * 0.13f, 4)
        val topY = cy - s * 0.42f
        val botY = cy + s * 0.38f
        fillPaint.color = color
        rectA.set(cx - s * 0.10f * rx, cy + s * 0.20f, cx + s * 0.10f * rx, cy + s * 0.40f)
        canvas.drawOval(rectA, fillPaint)
        path.reset()
        path.moveTo(cx, cy + s * 0.24f)
        path.lineTo(cx, cy - s * 0.20f)
        drawStyledStrokePath(canvas, path, sw, color, topY, botY)
        drawStyledArrowHead(canvas, cx, cy - s * 0.40f, 0f, s * 0.25f, color, topY, botY)
    }

    /** Sharp turn (135° acute bend — clearly sharper than 90° TURN) */
    private fun drawSharpTurnIcon(canvas: Canvas, cx: Float, cy: Float, s: Float, isLeft: Boolean, color: Int) {
        val dir = if (isLeft) -1f else 1f
        val sw = snapStrokePx(s * 0.165f, 4)
        val sx = s * rx
        val topY = cy - s * 0.42f
        val botY = cy + s * 0.38f
        path.reset()
        path.moveTo(cx - dir * sx * 0.18f, cy + s * 0.38f)
        path.lineTo(cx - dir * sx * 0.18f, cy - s * 0.16f)
        path.quadTo(cx - dir * sx * 0.18f, cy - s * 0.40f, cx + dir * sx * 0.06f, cy - s * 0.18f)
        path.lineTo(cx + dir * sx * 0.28f, cy + s * 0.10f)
        drawStyledStrokePath(canvas, path, sw, color, topY, botY)
        drawStyledArrowHead(canvas, cx + dir * sx * 0.38f, cy + s * 0.23f, dir * 135f, s * 0.25f, color, topY, botY)
    }

    /** On-ramp: dimmed vertical mainline + bright diagonal merging-in arrow from side */
    private fun drawOnRampIcon(canvas: Canvas, cx: Float, cy: Float, s: Float, isLeft: Boolean, color: Int) {
        val dir = if (isLeft) -1f else 1f
        val sx = s * rx
        val mainX = cx - dir * sx * 0.14f
        val dimMain = HudColorPalette.withAlpha(colors.secondary, 108)
        val topY = cy - s * 0.42f
        val botY = cy + s * 0.38f

        strokePaint.color = dimMain
        strokePaint.strokeWidth = snapStrokePx(s * 0.11f, 2)
        canvas.drawLine(mainX, cy + s * 0.38f, mainX, cy - s * 0.28f, strokePaint)

        path.reset()
        path.moveTo(cx + dir * sx * 0.34f, cy + s * 0.38f)
        path.lineTo(mainX, cy - s * 0.02f)
        path.lineTo(mainX, cy - s * 0.24f)
        drawStyledStrokePath(canvas, path, snapStrokePx(s * 0.165f, 4), color, topY, botY)
        drawStyledArrowHead(canvas, mainX, cy - s * 0.40f, 0f, s * 0.23f, color, topY, botY)
    }

    /** Off-ramp: dimmed straight mainline + bright 45° diagonal exit arrow */
    private fun drawOffRampIcon(canvas: Canvas, cx: Float, cy: Float, s: Float, isLeft: Boolean, color: Int) {
        val dir = if (isLeft) -1f else 1f
        val sx = s * rx
        val swMain = snapStrokePx(s * 0.115f, 2)
        val swExit = snapStrokePx(s * 0.165f, 4)
        val dimMain = HudColorPalette.withAlpha(colors.secondary, 108)
        val stemX = cx - dir * sx * 0.14f
        val topY = cy - s * 0.42f
        val botY = cy + s * 0.38f

        strokePaint.color = dimMain
        strokePaint.strokeWidth = swMain
        canvas.drawLine(stemX, cy + s * 0.38f, stemX, cy - s * 0.24f, strokePaint)
        fillPaint.color = dimMain
        drawArrowHead(canvas, stemX, cy - s * 0.38f, 0f, s * 0.16f)

        path.reset()
        path.moveTo(stemX, cy + s * 0.38f)
        path.lineTo(stemX, cy + s * 0.08f)
        path.quadTo(stemX, cy - s * 0.06f, stemX + dir * sx * 0.16f, cy - s * 0.18f)
        path.lineTo(stemX + dir * sx * 0.34f, cy - s * 0.32f)
        drawStyledStrokePath(canvas, path, swExit, color, topY, botY)
        drawStyledArrowHead(canvas, stemX + dir * sx * 0.44f, cy - s * 0.40f, dir * 48f, s * 0.23f, color, topY, botY)
    }

    /** Fork / Keep: symmetric Y-split with dimmed alternate branch + bright 45° taken branch */
    private fun drawForkIcon(canvas: Canvas, cx: Float, cy: Float, s: Float, isLeft: Boolean, color: Int) {
        val dir = if (isLeft) -1f else 1f
        val sx = s * rx
        val swAlt = snapStrokePx(s * 0.115f, 2)
        val swAct = snapStrokePx(s * 0.165f, 4)
        val dimAlt = HudColorPalette.withAlpha(colors.secondary, 108)
        val topY = cy - s * 0.40f
        val botY = cy + s * 0.38f

        strokePaint.color = dimAlt
        strokePaint.strokeWidth = swAlt
        path.reset()
        path.moveTo(cx, cy + s * 0.38f)
        path.lineTo(cx, cy + s * 0.04f)
        path.lineTo(cx - dir * sx * 0.28f, cy - s * 0.24f)
        canvas.drawPath(path, strokePaint)
        fillPaint.color = dimAlt
        drawArrowHead(canvas, cx - dir * sx * 0.36f, cy - s * 0.33f, -dir * 45f, s * 0.17f)

        path.reset()
        path.moveTo(cx, cy + s * 0.38f)
        path.lineTo(cx, cy + s * 0.04f)
        path.lineTo(cx + dir * sx * 0.30f, cy - s * 0.26f)
        drawStyledStrokePath(canvas, path, swAct, color, topY, botY)
        drawStyledArrowHead(canvas, cx + dir * sx * 0.39f, cy - s * 0.36f, dir * 45f, s * 0.23f, color, topY, botY)
    }

    /** Merge: dimmed alternate stream converging into bright single upward arrow */
    private fun drawMergeIcon(canvas: Canvas, cx: Float, cy: Float, s: Float, fromLeft: Boolean, color: Int) {
        val dir = if (fromLeft) -1f else 1f
        val sx = s * rx
        val dimLane = HudColorPalette.withAlpha(colors.secondary, 108)
        val topY = cy - s * 0.42f
        val botY = cy + s * 0.36f

        strokePaint.color = dimLane
        strokePaint.strokeWidth = snapStrokePx(s * 0.105f, 2)
        path.reset()
        path.moveTo(cx - dir * sx * 0.26f, cy + s * 0.36f)
        path.lineTo(cx, cy + s * 0.04f)
        canvas.drawPath(path, strokePaint)

        path.reset()
        path.moveTo(cx + dir * sx * 0.26f, cy + s * 0.36f)
        path.lineTo(cx, cy + s * 0.04f)
        path.lineTo(cx, cy - s * 0.22f)
        drawStyledStrokePath(canvas, path, snapStrokePx(s * 0.165f, 4), color, topY, botY)
        drawStyledArrowHead(canvas, cx, cy - s * 0.39f, 0f, s * 0.24f, color, topY, botY)
    }

    /** Ferry boat: clean hull + cabin + twin waves */
    private fun drawFerryBoatIcon(canvas: Canvas, cx: Float, cy: Float, s: Float, color: Int) {
        val sw = (s * 0.085f).coerceAtLeast(2.2f)
        strokePaint.color = color
        strokePaint.strokeWidth = sw
        fillPaint.color = color

        // Cabin
        rectA.set(cx - s * 0.22f, cy - s * 0.24f, cx + s * 0.22f, cy - s * 0.02f)
        canvas.drawRoundRect(rectA, s * 0.06f, s * 0.06f, strokePaint)
        // Smokestack
        canvas.drawLine(cx, cy - s * 0.24f, cx, cy - s * 0.36f, strokePaint)
        // Hull
        path.reset()
        path.moveTo(cx - s * 0.36f, cy + s * 0.02f)
        path.lineTo(cx + s * 0.36f, cy + s * 0.02f)
        path.lineTo(cx + s * 0.26f, cy + s * 0.20f)
        path.lineTo(cx - s * 0.26f, cy + s * 0.20f)
        path.close()
        canvas.drawPath(path, fillPaint)
        // Twin waves (zero array allocation)
        val wy1 = cy + s * 0.30f
        path.reset()
        path.moveTo(cx - s * 0.36f, wy1)
        path.quadTo(cx - s * 0.18f, wy1 - s * 0.06f, cx, wy1)
        path.quadTo(cx + s * 0.18f, wy1 + s * 0.06f, cx + s * 0.36f, wy1)
        canvas.drawPath(path, strokePaint)

        val wy2 = cy + s * 0.40f
        path.reset()
        path.moveTo(cx - s * 0.36f, wy2)
        path.quadTo(cx - s * 0.18f, wy2 - s * 0.06f, cx, wy2)
        path.quadTo(cx + s * 0.18f, wy2 + s * 0.06f, cx + s * 0.36f, wy2)
        canvas.drawPath(path, strokePaint)
    }

    /** Ferry train (car-shuttle rail transport): locomotive cab + twin rail tracks */
    private fun drawFerryTrainIcon(canvas: Canvas, cx: Float, cy: Float, s: Float, color: Int) {
        val sw = (s * 0.085f).coerceAtLeast(2.2f)
        strokePaint.color = color
        strokePaint.strokeWidth = sw
        fillPaint.color = color

        // Train body
        rectA.set(cx - s * 0.24f, cy - s * 0.34f, cx + s * 0.24f, cy + s * 0.18f)
        canvas.drawRoundRect(rectA, s * 0.10f, s * 0.10f, strokePaint)
        // Windshield
        rectB.set(cx - s * 0.16f, cy - s * 0.24f, cx + s * 0.16f, cy - s * 0.06f)
        canvas.drawRoundRect(rectB, s * 0.04f, s * 0.04f, fillPaint)
        // Headlights
        canvas.drawCircle(cx - s * 0.12f, cy + s * 0.08f, s * 0.045f, fillPaint)
        canvas.drawCircle(cx + s * 0.12f, cy + s * 0.08f, s * 0.045f, fillPaint)
        // Diverging rails + sleeper ties
        canvas.drawLine(cx - s * 0.16f, cy + s * 0.20f, cx - s * 0.28f, cy + s * 0.42f, strokePaint)
        canvas.drawLine(cx + s * 0.16f, cy + s * 0.20f, cx + s * 0.28f, cy + s * 0.42f, strokePaint)
        canvas.drawLine(cx - s * 0.24f, cy + s * 0.30f, cx + s * 0.24f, cy + s * 0.30f, strokePaint)
        canvas.drawLine(cx - s * 0.30f, cy + s * 0.40f, cx + s * 0.30f, cy + s * 0.40f, strokePaint)
    }

    /** Destination target pin with optional left/right side chevron */
    private fun drawDestinationIcon(canvas: Canvas, cx: Float, cy: Float, s: Float, side: Int, color: Int) {
        val sw = (s * 0.095f).coerceAtLeast(2.4f)
        strokePaint.color = color
        strokePaint.strokeWidth = sw
        fillPaint.color = color
        val pinX = if (side == 1) cx - s * 0.08f else if (side == 2) cx + s * 0.08f else cx

        // Pin silhouette
        path.reset()
        path.moveTo(pinX, cy + s * 0.38f)
        path.cubicTo(pinX - s * 0.34f, cy + s * 0.04f, pinX - s * 0.32f, cy - s * 0.34f, pinX, cy - s * 0.34f)
        path.cubicTo(pinX + s * 0.32f, cy - s * 0.34f, pinX + s * 0.34f, cy + s * 0.04f, pinX, cy + s * 0.38f)
        path.close()
        canvas.drawPath(path, strokePaint)
        canvas.drawCircle(pinX, cy - s * 0.06f, s * 0.11f, fillPaint)

        // Side chevron indicator for DEST_LEFT (1) / DEST_RIGHT (2)
        if (side == 1 || side == 2) {
            val dir = if (side == 1) -1f else 1f
            val chevX = cx + dir * s * 0.38f
            drawArrowHead(canvas, chevX, cy + s * 0.06f, if (side == 1) -90f else 90f, s * 0.14f)
        }
    }

    /** Road-facility primary icons for straight-through exceptions */
    private fun drawFacilityIcon(canvas: Canvas, facility: HudFacilityTag, cx: Float, cy: Float, s: Float, color: Int) {
        val sw = (s * 0.095f).coerceAtLeast(2.4f)
        strokePaint.color = color
        strokePaint.strokeWidth = sw
        fillPaint.color = color
        when (facility) {
            HudFacilityTag.RAIL_CROSSING -> {
                // Warning X crossbuck + bottom rails
                canvas.drawLine(cx - s * 0.30f, cy - s * 0.30f, cx + s * 0.30f, cy + s * 0.14f, strokePaint)
                canvas.drawLine(cx + s * 0.30f, cy - s * 0.30f, cx - s * 0.30f, cy + s * 0.14f, strokePaint)
                canvas.drawLine(cx - s * 0.32f, cy + s * 0.28f, cx + s * 0.32f, cy + s * 0.28f, strokePaint)
                canvas.drawLine(cx - s * 0.20f, cy + s * 0.18f, cx - s * 0.20f, cy + s * 0.38f, strokePaint)
                canvas.drawLine(cx + s * 0.20f, cy + s * 0.18f, cx + s * 0.20f, cy + s * 0.38f, strokePaint)
            }
            HudFacilityTag.TOLLGATE -> {
                // Overhead toll gantry arch + straight upward arrow
                canvas.drawLine(cx - s * 0.36f, cy - s * 0.16f, cx + s * 0.36f, cy - s * 0.16f, strokePaint)
                canvas.drawLine(cx - s * 0.32f, cy - s * 0.16f, cx - s * 0.32f, cy + s * 0.34f, strokePaint)
                canvas.drawLine(cx + s * 0.32f, cy - s * 0.16f, cx + s * 0.32f, cy + s * 0.34f, strokePaint)
                canvas.drawLine(cx, cy + s * 0.36f, cx, cy - s * 0.04f, strokePaint)
                drawArrowHead(canvas, cx, cy - s * 0.34f, 0f, s * 0.20f)
            }
            HudFacilityTag.UNDERPASS -> {
                // Flat overhead bridge deck + downward dipping chevron arrow
                canvas.drawLine(cx - s * 0.38f, cy - s * 0.22f, cx + s * 0.38f, cy - s * 0.22f, strokePaint)
                canvas.drawLine(cx, cy - s * 0.04f, cx, cy + s * 0.24f, strokePaint)
                drawArrowHead(canvas, cx, cy + s * 0.40f, 180f, s * 0.22f)
            }
            HudFacilityTag.OVERPASS -> {
                // Elevated arch deck + pillars + upward arrow
                path.reset()
                path.moveTo(cx - s * 0.38f, cy + s * 0.16f)
                path.quadTo(cx, cy - s * 0.22f, cx + s * 0.38f, cy + s * 0.16f)
                canvas.drawPath(path, strokePaint)
                canvas.drawLine(cx - s * 0.24f, cy + s * 0.04f, cx - s * 0.24f, cy + s * 0.34f, strokePaint)
                canvas.drawLine(cx + s * 0.24f, cy + s * 0.04f, cx + s * 0.24f, cy + s * 0.34f, strokePaint)
                drawArrowHead(canvas, cx, cy - s * 0.32f, 0f, s * 0.20f)
            }
            HudFacilityTag.TUNNEL -> {
                // Semicircular tunnel portal + upward road arrow
                rectA.set(cx - s * 0.34f, cy - s * 0.28f, cx + s * 0.34f, cy + s * 0.40f)
                canvas.drawArc(rectA, 180f, 180f, false, strokePaint)
                canvas.drawLine(cx - s * 0.34f, cy + s * 0.06f, cx - s * 0.34f, cy + s * 0.36f, strokePaint)
                canvas.drawLine(cx + s * 0.34f, cy + s * 0.06f, cx + s * 0.34f, cy + s * 0.36f, strokePaint)
                canvas.drawLine(cx, cy + s * 0.36f, cx, cy + s * 0.02f, strokePaint)
                drawArrowHead(canvas, cx, cy - s * 0.14f, 0f, s * 0.18f)
            }
            else -> drawTbtArrow(canvas, TbtDirection.STRAIGHT, cx, cy, s, color)
        }
    }

    private fun drawRightNavInfo(
        canvas: Canvas,
        nav: TbtNavInfo,
        resolved: ResolvedManeuver,
        colL: Float,
        colR: Float,
        laneTop: Float,
        laneBot: Float,
        infoRowY: Float,
        u: Float,
        blinkOn: Boolean,
        nightBlend: Float,
        nightRatio: Float,
        anamorphicRatio: Float
    ) {
        val cx = (colL + colR) * 0.5f
        val availW = (colR - colL) - 8f * u

        // 30-degree low-angle 2.5D perspective lane carpet & color-coded ramp/fork presets
        if (laneGuidanceRenderer.shouldDraw(nav, resolved)) {
            laneGuidanceRenderer.draw(
                canvas = canvas,
                nav = nav,
                resolved = resolved,
                colors = colors,
                left = colL + 6f * u,
                top = laneTop,
                right = colR - 4f * u,
                bottom = laneBot,
                u = u,
                blinkOn = blinkOn,
                nightBlend = nightBlend,
                nightRatio = nightRatio,
                anamorphicRatio = anamorphicRatio,
                designStyle = currentStyle
            )
        }

        // Bottom: ETA · Remaining distance (auto-fit, NO ellipsis)
        val hasEta = nav.etaText.isNotEmpty()
        val hasRemain = nav.totalRemainDistM > 0
        if (hasEta || hasRemain) {
            val etaLine = when {
                hasEta && hasRemain -> "${nav.etaText} · ${formatRemainDist(nav.totalRemainDistM)}"
                hasEta -> nav.etaText
                else -> formatRemainDist(nav.totalRemainDistM)
            }
            koTextPaint.color = colors.secondary
            koTextPaint.textAlign = Paint.Align.CENTER
            drawAutoFitCenteredText(canvas, etaLine, cx, infoRowY, availW, 23f * u, 12.5f * u, koTextPaint)
        }
    }

    // =========================================================================
    // Scene 4: R-gear Low-speed PDW Parking Sensor
    // =========================================================================

    private fun drawCenterPdwVehicle(
        canvas: Canvas,
        pdw: PdwSensorState,
        colL: Float,
        colR: Float,
        safeT: Float,
        safeB: Float,
        safeH: Float,
        u: Float
    ) {
        val cx = (colL + colR) * 0.5f
        val cy = safeT + safeH * 0.48f

        // Detailed compact SUV top-view line art (matching mockup 4)
        val carW = 74f * u
        val carH = 152f * u
        val left = cx - carW * 0.5f
        val right = cx + carW * 0.5f
        val top = cy - carH * 0.5f
        val bottom = cy + carH * 0.5f

        strokePaint.color = colors.secondary
        strokePaint.strokeWidth = 2.4f * u

        // Outer body contour (slightly tapered hood/tail)
        path.reset()
        path.moveTo(left + 14f * u, top)
        path.lineTo(right - 14f * u, top)
        path.quadTo(right, top + 2f * u, right, top + 22f * u)
        path.lineTo(right, bottom - 18f * u)
        path.quadTo(right, bottom, right - 14f * u, bottom)
        path.lineTo(left + 14f * u, bottom)
        path.quadTo(left, bottom, left, bottom - 18f * u)
        path.lineTo(left, top + 22f * u)
        path.quadTo(left, top + 2f * u, left + 14f * u, top)
        path.close()
        canvas.drawPath(path, strokePaint)

        // Side mirrors
        strokePaint.strokeWidth = 1.8f * u
        canvas.drawLine(left - 8f * u, top + 40f * u, left, top + 43f * u, strokePaint)
        canvas.drawLine(left - 8f * u, top + 40f * u, left - 6f * u, top + 47f * u, strokePaint)
        canvas.drawLine(right + 8f * u, top + 40f * u, right, top + 43f * u, strokePaint)
        canvas.drawLine(right + 8f * u, top + 40f * u, right + 6f * u, top + 47f * u, strokePaint)

        // Windshield
        path.reset()
        path.moveTo(left + 10f * u, top + 28f * u)
        path.quadTo(cx, top + 20f * u, right - 10f * u, top + 28f * u)
        path.lineTo(right - 13f * u, top + 48f * u)
        path.quadTo(cx, top + 42f * u, left + 13f * u, top + 48f * u)
        path.close()
        canvas.drawPath(path, strokePaint)

        // Roof panel lines
        strokePaint.strokeWidth = 1.5f * u
        canvas.drawLine(left + 14f * u, top + 49f * u, left + 14f * u, bottom - 30f * u, strokePaint)
        canvas.drawLine(right - 14f * u, top + 49f * u, right - 14f * u, bottom - 30f * u, strokePaint)

        // Rear glass
        path.reset()
        path.moveTo(left + 13f * u, bottom - 30f * u)
        path.lineTo(right - 13f * u, bottom - 30f * u)
        path.lineTo(right - 11f * u, bottom - 14f * u)
        path.quadTo(cx, bottom - 10f * u, left + 11f * u, bottom - 14f * u)
        path.close()
        canvas.drawPath(path, strokePaint)

        // Small red rear tail-light hints
        strokePaint.color = HudColorPalette.withAlpha(colors.dangerRed, 200)
        strokePaint.strokeWidth = 2.6f * u
        canvas.drawLine(left + 6f * u, bottom - 5f * u, left + 18f * u, bottom - 3f * u, strokePaint)
        canvas.drawLine(right - 18f * u, bottom - 3f * u, right - 6f * u, bottom - 5f * u, strokePaint)

        // Front green concentric arcs
        if (pdw.frontCenter != PdwZoneLevel.NONE) {
            drawConcentricArcZone(canvas, cx, top + 26f * u, 244f, 52f, 2, pdw.frontCenter, 54f * u, 13f * u, u)
        }

        // Rear-left tiered danger/caution arcs (matching mockup 4: red inner + amber outer)
        if (pdw.rearLeft != PdwZoneLevel.NONE) {
            val arcCy = bottom - 32f * u
            val baseR = 54f * u
            strokePaint.strokeWidth = 4.6f * u
            if (pdw.rearLeft == PdwZoneLevel.DANGER_RED) {
                strokePaint.color = colors.dangerRed
                rectB.set(cx - baseR, arcCy - baseR, cx + baseR, arcCy + baseR)
                canvas.drawArc(rectB, 122f, 36f, false, strokePaint)
                val r2 = baseR + 13f * u
                rectB.set(cx - r2, arcCy - r2, cx + r2, arcCy + r2)
                canvas.drawArc(rectB, 122f, 36f, false, strokePaint)
                strokePaint.color = colors.cautionAmber
                val r3 = baseR + 26f * u
                rectB.set(cx - r3, arcCy - r3, cx + r3, arcCy + r3)
                canvas.drawArc(rectB, 122f, 36f, false, strokePaint)
            } else {
                drawConcentricArcZone(canvas, cx, arcCy, 122f, 36f, 2, pdw.rearLeft, baseR, 13f * u, u)
            }
        }

        // Rear-center close danger arc
        if (pdw.rearCenter != PdwZoneLevel.NONE) {
            val rings = if (pdw.rearCenter == PdwZoneLevel.SAFE_GREEN) 2 else 1
            drawConcentricArcZone(canvas, cx, bottom - 32f * u, 70f, 40f, rings, pdw.rearCenter, 54f * u, 13f * u, u)
        }

        // Rear-right 3-ring amber/status arcs
        if (pdw.rearRight != PdwZoneLevel.NONE) {
            val rings = when (pdw.rearRight) {
                PdwZoneLevel.SAFE_GREEN -> 3
                PdwZoneLevel.CAUTION_AMBER -> 3
                PdwZoneLevel.DANGER_RED -> 2
                PdwZoneLevel.NONE -> 0
            }
            drawConcentricArcZone(canvas, cx, bottom - 32f * u, 22f, 36f, rings, pdw.rearRight, 54f * u, 13f * u, u)
        }

        // Minimum distance readout ("35 cm")
        if (pdw.minDistanceCm > 0) {
            val minColor = when {
                pdw.minDistanceCm <= 45 -> colors.dangerRed
                pdw.minDistanceCm <= 90 -> colors.cautionAmber
                else -> colors.activeGreen
            }
            numPaint.textSize = 30f * u
            numPaint.color = minColor
            numPaint.textAlign = Paint.Align.CENTER
            canvas.drawText("${pdw.minDistanceCm} cm", cx, (bottom + 54f * u).coerceAtMost(safeB - 10f * u), numPaint)
        }
    }

    private fun drawConcentricArcZone(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        startAngle: Float,
        sweepAngle: Float,
        rings: Int,
        level: PdwZoneLevel,
        baseRadius: Float,
        step: Float,
        u: Float
    ) {
        val col = when (level) {
            PdwZoneLevel.SAFE_GREEN -> colors.activeGreen
            PdwZoneLevel.CAUTION_AMBER -> colors.cautionAmber
            PdwZoneLevel.DANGER_RED -> colors.dangerRed
            PdwZoneLevel.NONE -> return
        }
        strokePaint.color = col
        strokePaint.strokeWidth = 4.6f * u
        for (i in 0 until rings) {
            val r = baseRadius + i * step
            rectB.set(cx - r, cy - r, cx + r, cy + r)
            canvas.drawArc(rectB, startAngle, sweepAngle, false, strokePaint)
        }
    }

    // =========================================================================
    // Scene 5: P-gear Trip Summary (Matching mockup 5)
    // =========================================================================

    private fun drawTripSummary(
        canvas: Canvas,
        s: TripSummaryState,
        safeL: Float,
        safeR: Float,
        safeT: Float,
        safeB: Float,
        safeW: Float,
        safeH: Float,
        u: Float
    ) {
        val alpha = s.fadeAlpha.coerceIn(0f, 1f)
        if (alpha <= 0.01f) return
        val cx = (safeL + safeR) * 0.5f

        // Top center: cyan stadium-pill [P] + "주행 요약"
        koBoldPaint.textSize = 28f * u
        val headerLabelW = koBoldPaint.measureText("주행 요약")
        val headerTotalW = 62f * u + 14f * u + headerLabelW
        drawGearBadgeRow(
            canvas = canvas,
            badgeChar = "P",
            label = "주행 요약",
            strokeColor = HudColorPalette.scaleAlpha(colors.accent, alpha),
            fillColor = HudColorPalette.scaleAlpha(HudColorPalette.withAlpha(colors.accent, 34), alpha),
            startX = cx - headerTotalW * 0.5f,
            centerY = safeT + safeH * 0.14f,
            stadiumPill = true,
            u = u
        )

        // Middle 4 columns: TOP = big bold tabular value + inline unit, BOTTOM = Korean label
        val rowBaseY = safeT + safeH * 0.53f
        val colW = safeW * 0.25f
        val labels = TRIP_LABELS
        val values = arrayOf(
            "%.1f".format(s.distanceKm),
            "${s.durationMin}",
            "%.1f".format(s.avgEfficiencyKmPerKwh),
            if (s.consumedBatteryPct > 0) "-${s.consumedBatteryPct}" else "0"
        )
        val units = TRIP_UNITS
        val valueColors = intArrayOf(
            colors.primary,
            colors.primary,
            colors.accent,
            colors.primary
        )

        strokePaint.color = HudColorPalette.scaleAlpha(colors.divider, alpha)
        strokePaint.strokeWidth = 1.8f * u
        for (i in 1..3) {
            val dx = safeL + colW * i
            canvas.drawLine(dx, rowBaseY - 46f * u, dx, rowBaseY + 38f * u, strokePaint)
        }

        for (i in 0..3) {
            val colCx = safeL + colW * (i + 0.5f)
            numPaint.textSize = 54f * u
            val valW = numPaint.measureText(values[i])
            koTextPaint.textSize = 22f * u
            val unitW = koTextPaint.measureText(units[i])
            val startX = colCx - (valW + unitW) * 0.5f

            numPaint.color = HudColorPalette.scaleAlpha(valueColors[i], alpha)
            numPaint.textAlign = Paint.Align.LEFT
            canvas.drawText(values[i], startX, rowBaseY, numPaint)

            koTextPaint.color = HudColorPalette.scaleAlpha(
                if (i == 2) colors.accent else colors.secondary,
                alpha
            )
            koTextPaint.textAlign = Paint.Align.LEFT
            canvas.drawText(units[i], startX + valW, rowBaseY - 2f * u, koTextPaint)

            koTextPaint.textSize = 22f * u
            koTextPaint.color = HudColorPalette.scaleAlpha(colors.secondary, alpha)
            koTextPaint.textAlign = Paint.Align.CENTER
            canvas.drawText(labels[i], colCx, rowBaseY + 36f * u, koTextPaint)
        }

        // Bottom horizontal divider + mini battery icon + "72% · 226 km"
        val divY = safeT + safeH * 0.80f
        canvas.drawLine(cx - safeW * 0.14f, divY, cx + safeW * 0.14f, divY, strokePaint)

        val botY = safeT + safeH * 0.93f
        val remText = "${s.remainingBatteryPct}% · ${s.remainingRangeKm} km"
        numPaint.textSize = 25f * u
        numPaint.color = HudColorPalette.scaleAlpha(colors.secondary, alpha)
        numPaint.textAlign = Paint.Align.LEFT
        val tw = numPaint.measureText(remText)
        val iconW = 34f * u
        val iconH = 16f * u
        val startX = cx - (iconW + 10f * u + tw) * 0.5f
        drawBatteryOutlineIcon(canvas, startX, botY - iconH * 0.5f - 4f * u, iconW, iconH, s.remainingBatteryPct, alpha)
        canvas.drawText(remText, startX + iconW + 10f * u, botY + 2f * u, numPaint)
    }

    // =========================================================================
    // Scene 3: Event Overlays (BCW, Turn Signal, Media Card, Incoming Call)
    // =========================================================================

    private fun drawOverlays(
        canvas: Canvas,
        state: HudUiState,
        w: Float,
        h: Float,
        safeT: Float,
        col1L: Float,
        col3L: Float,
        col3R: Float,
        safeB: Float,
        u: Float,
        blinkOn: Boolean
    ) {
        // BCW vertical Edge Glow hugging screen edges (pulse opacity so warning never disappears completely)
        if (state.bcw.anyActive) {
            val pulseAlpha = if (blinkOn) 230 else 95
            ensureBcwShaders(w, h, colors.dangerRed)
            val edgeW = w * 0.055f
            fillPaint.alpha = pulseAlpha
            if (state.bcw.leftActive && bcwLeftShader != null) {
                fillPaint.shader = bcwLeftShader
                canvas.drawRect(0f, 0f, edgeW, h, fillPaint)
            }
            if (state.bcw.rightActive && bcwRightShader != null) {
                fillPaint.shader = bcwRightShader
                canvas.drawRect(w - edgeW, 0f, w, h, fillPaint)
            }
            fillPaint.shader = null
            fillPaint.alpha = 255
        }

        // Top inner corner blinking green turn signal arrows (matching mockup 3 position)
        if (state.turnSignal != TurnSignalState.OFF && blinkOn) {
            val ty = safeT + 14f * u
            val arrowS = 32f * u
            if (state.turnSignal == TurnSignalState.LEFT || state.turnSignal == TurnSignalState.HAZARD) {
                drawTurnSignalArrow(canvas, col1L + 26f * u, ty, arrowS, isLeft = true, colors.activeGreen)
            }
            if (state.turnSignal == TurnSignalState.RIGHT || state.turnSignal == TurnSignalState.HAZARD) {
                drawTurnSignalArrow(canvas, col3R - 26f * u, ty, arrowS, isLeft = false, colors.activeGreen)
            }
        }

        // Wide Center+Right dark rounded media card (hidden on P-gear Trip Summary & R-gear PDW parking)
        if (state.mode != HudScreenMode.TRIP_SUMMARY &&
            state.mode != HudScreenMode.PDW_PARKING &&
            state.mediaPopup.visible &&
            state.mediaPopup.alpha > 0.01f
        ) {
            drawMediaPopupCard(canvas, state.mediaPopup, col3L, col3R, safeT, safeB, u)
        }

        // Top-center incoming call popup (3s transient)
        if (state.incomingCall.visible && state.incomingCall.alpha > 0.01f) {
            drawIncomingCallPopup(canvas, state.incomingCall, w * 0.5f, safeT + 4f * u, u)
        }
    }

    private fun drawMediaPopupCard(
        canvas: Canvas,
        media: MediaPopupState,
        colL: Float,
        colR: Float,
        safeT: Float,
        safeB: Float,
        u: Float
    ) {
        val alpha = media.alpha.coerceIn(0f, 1f)
        val cardL = colL + 12f * u
        val cardR = colR + 8f * u
        val cardH = 68f * u
        // Anchor wide Center+Right media card cleanly above the bottom EV/ADAS bar
        val cardCy = safeB - cardH * 0.5f - 2f * u
        rectA.set(cardL, cardCy - cardH * 0.5f, cardR, cardCy + cardH * 0.5f)

        val cardRad = when (currentStyle) {
            HudDesignStyle.BMW_EDGE -> 10f * u
            HudDesignStyle.GENESIS_SCULPT -> 14f * u
            HudDesignStyle.MBUX_AR -> 12f * u
            HudDesignStyle.CARPLAY_SOFT -> 15f * u
            HudDesignStyle.CLASSIC -> 12f * u
        }
        when (currentStyle) {
            HudDesignStyle.CLASSIC -> {
                fillPaint.color = HudColorPalette.scaleAlpha(colors.popupBg, alpha)
                canvas.drawRoundRect(rectA, cardRad, cardRad, fillPaint)
                strokePaint.color = HudColorPalette.scaleAlpha(colors.popupBorder, alpha)
                strokePaint.strokeWidth = 1.6f * u
                canvas.drawRoundRect(rectA, cardRad, cardRad, strokePaint)
            }
            HudDesignStyle.BMW_EDGE -> {
                fillPaint.color = HudColorPalette.scaleAlpha(HudColorPalette.withAlpha(colors.popupBg, 224), alpha)
                canvas.drawRoundRect(rectA, cardRad, cardRad, fillPaint)
                strokePaint.color = HudColorPalette.scaleAlpha(HudColorPalette.withAlpha(colors.secondary, 88), alpha)
                strokePaint.strokeWidth = 1.2f * u
                canvas.drawRoundRect(rectA, cardRad, cardRad, strokePaint)
            }
            HudDesignStyle.GENESIS_SCULPT -> {
                val charcoal = HudColorPalette.lerpColor(colors.popupBg, colors.divider, 0.38f)
                fillPaint.color = HudColorPalette.scaleAlpha(HudColorPalette.withAlpha(charcoal, 236), alpha)
                canvas.drawRoundRect(rectA, cardRad, cardRad, fillPaint)
            }
            HudDesignStyle.MBUX_AR -> {
                fillPaint.color = HudColorPalette.scaleAlpha(HudColorPalette.withAlpha(colors.popupBg, 236), alpha)
                canvas.drawRoundRect(rectA, cardRad, cardRad, fillPaint)
                ensureCardRimShader(
                    rectA.top, rectA.bottom,
                    HudColorPalette.scaleAlpha(HudColorPalette.withAlpha(colors.secondary, 145), alpha),
                    HudColorPalette.scaleAlpha(HudColorPalette.withAlpha(colors.divider, 180), alpha)
                )
                cardRimPaint.shader = cardRimShader
                cardRimPaint.strokeWidth = 1.5f * u
                canvas.drawRoundRect(rectA, cardRad, cardRad, cardRimPaint)
                cardRimPaint.shader = null
            }
            HudDesignStyle.CARPLAY_SOFT -> {
                val matte = HudColorPalette.lerpColor(colors.popupBg, colors.divider, 0.26f)
                fillPaint.color = HudColorPalette.scaleAlpha(HudColorPalette.withAlpha(matte, 240), alpha)
                canvas.drawRoundRect(rectA, cardRad, cardRad, fillPaint)
            }
        }

        val artS = 56f * u
        val artL = cardL + 10f * u
        val artT = cardCy - artS * 0.5f
        rectB.set(artL, artT, artL + artS, artT + artS)
        val bmp = media.artwork
        if (bmp != null && !bmp.isRecycled) {
            canvas.save()
            clipPath.reset()
            clipPath.addRoundRect(rectB, 10f * u, 10f * u, Path.Direction.CW)
            canvas.clipPath(clipPath)
            bitmapPaint.alpha = (alpha * 255).toInt()
            canvas.drawBitmap(bmp, null, rectB, bitmapPaint)
            bitmapPaint.alpha = 255
            canvas.restore()
        } else {
            fillPaint.color = HudColorPalette.scaleAlpha(colors.divider, alpha)
            canvas.drawRoundRect(rectB, 10f * u, 10f * u, fillPaint)
        }

        val textX = artL + artS + 14f * u
        val maxW = (cardR - 14f * u - textX).coerceAtLeast(60f * u)

        koBoldPaint.color = HudColorPalette.scaleAlpha(colors.primary, alpha)
        koBoldPaint.textAlign = Paint.Align.LEFT
        drawAutoFitText(canvas, media.title, textX, cardCy - 5f * u, maxW, 21f * u, 12f * u, koBoldPaint)

        koTextPaint.color = HudColorPalette.scaleAlpha(colors.secondary, alpha)
        koTextPaint.textAlign = Paint.Align.LEFT
        drawAutoFitText(canvas, media.artist, textX, cardCy + 19f * u, maxW, 16.5f * u, 11f * u, koTextPaint)
    }

    private fun drawIncomingCallPopup(
        canvas: Canvas,
        call: IncomingCallState,
        cx: Float,
        topY: Float,
        u: Float
    ) {
        val alpha = call.alpha.coerceIn(0f, 1f)
        val label = listOf(call.callerName, call.phoneNumber).filter { it.isNotBlank() }.joinToString(" · ")
        val text = "수신 전화  $label"
        koBoldPaint.textSize = 20f * u
        val tw = koBoldPaint.measureText(text)
        val pillW = tw + 36f * u
        val pillH = 38f * u
        rectA.set(cx - pillW * 0.5f, topY, cx + pillW * 0.5f, topY + pillH)
        if (currentStyle == HudDesignStyle.CLASSIC) {
            fillPaint.color = HudColorPalette.scaleAlpha(colors.popupBg, alpha)
            canvas.drawRoundRect(rectA, pillH * 0.5f, pillH * 0.5f, fillPaint)
            strokePaint.color = HudColorPalette.scaleAlpha(colors.activeGreen, alpha)
            strokePaint.strokeWidth = 2.2f * u
            canvas.drawRoundRect(rectA, pillH * 0.5f, pillH * 0.5f, strokePaint)
        } else {
            drawStyledPillContainer(canvas, rectA, pillH * 0.5f, colors.activeGreen, isActive = true, alpha = alpha)
        }

        koBoldPaint.color = HudColorPalette.scaleAlpha(colors.primary, alpha)
        koBoldPaint.textAlign = Paint.Align.CENTER
        val ty = rectA.centerY() - (koBoldPaint.descent() + koBoldPaint.ascent()) * 0.5f
        canvas.drawText(text, cx, ty, koBoldPaint)
    }

    // =========================================================================
    // Crisp Vector Icons matching Reference Mockups
    // =========================================================================

    private fun drawTbtArrow(canvas: Canvas, dir: TbtDirection, cx: Float, cy: Float, s: Float, color: Int) {
        val sw = snapStrokePx(s * 0.195f, 4) // Even-px bold daytime windshield reflection stroke
        val r = s * 0.36f
        val rX = r * rx
        val topY = cy - r
        val botY = cy + r

        path.reset()
        when (dir) {
            TbtDirection.STRAIGHT, TbtDirection.NONE -> {
                path.moveTo(cx, cy + r)
                path.lineTo(cx, cy - r * 0.42f)
                drawStyledStrokePath(canvas, path, sw, color, topY, botY)
                drawStyledArrowHead(canvas, cx, cy - r * 0.96f, 0f, s * 0.27f, color, topY, botY)
            }
            TbtDirection.LEFT, TbtDirection.SHARP_LEFT -> {
                path.moveTo(cx + rX * 0.34f, cy + r)
                path.lineTo(cx + rX * 0.34f, cy - r * 0.05f)
                path.quadTo(cx + rX * 0.34f, cy - r * 0.42f, cx, cy - r * 0.42f)
                path.lineTo(cx - rX * 0.42f, cy - r * 0.42f)
                drawStyledStrokePath(canvas, path, sw, color, topY, botY)
                drawStyledArrowHead(canvas, cx - rX * 0.96f, cy - r * 0.42f, -90f, s * 0.27f, color, topY, botY)
            }
            TbtDirection.RIGHT, TbtDirection.SHARP_RIGHT -> {
                path.moveTo(cx - rX * 0.34f, cy + r)
                path.lineTo(cx - rX * 0.34f, cy - r * 0.05f)
                path.quadTo(cx - rX * 0.34f, cy - r * 0.42f, cx, cy - r * 0.42f)
                path.lineTo(cx + rX * 0.42f, cy - r * 0.42f)
                drawStyledStrokePath(canvas, path, sw, color, topY, botY)
                drawStyledArrowHead(canvas, cx + rX * 0.96f, cy - r * 0.42f, 90f, s * 0.27f, color, topY, botY)
            }
            TbtDirection.SLIGHT_LEFT -> {
                path.moveTo(cx + rX * 0.28f, cy + r)
                path.lineTo(cx + rX * 0.28f, cy + r * 0.1f)
                path.lineTo(cx - rX * 0.42f, cy - r * 0.52f)
                drawStyledStrokePath(canvas, path, sw, color, topY, botY)
                drawStyledArrowHead(canvas, cx - rX * 0.72f, cy - r * 0.82f, -45f, s * 0.26f, color, topY, botY)
            }
            TbtDirection.SLIGHT_RIGHT -> {
                path.moveTo(cx - rX * 0.28f, cy + r)
                path.lineTo(cx - rX * 0.28f, cy + r * 0.1f)
                path.lineTo(cx + rX * 0.42f, cy - r * 0.52f)
                drawStyledStrokePath(canvas, path, sw, color, topY, botY)
                drawStyledArrowHead(canvas, cx + rX * 0.72f, cy - r * 0.82f, 45f, s * 0.26f, color, topY, botY)
            }
            TbtDirection.UTURN_LEFT, TbtDirection.UTURN_RIGHT -> {
                val sign = if (dir == TbtDirection.UTURN_RIGHT) -1f else 1f
                path.moveTo(cx + sign * rX * 0.45f, cy + r)
                path.lineTo(cx + sign * rX * 0.45f, cy - r * 0.25f)
                path.arcTo(
                    cx - rX * 0.45f, cy - r * 0.85f,
                    cx + rX * 0.45f, cy + r * 0.05f,
                    if (sign > 0) 0f else 180f,
                    if (sign > 0) -180f else 180f,
                    false
                )
                path.lineTo(cx - sign * rX * 0.45f, cy + r * 0.35f)
                drawStyledStrokePath(canvas, path, sw, color, topY, botY)
                drawStyledArrowHead(canvas, cx - sign * rX * 0.45f, cy + r * 0.78f, 180f, s * 0.26f, color, topY, botY)
            }
            TbtDirection.ROUNDABOUT -> {
                rectA.set(cx - rX * 0.58f, cy - r * 0.58f, cx + rX * 0.58f, cy + r * 0.58f)
                path.addOval(rectA, Path.Direction.CW)
                drawStyledStrokePath(canvas, path, sw, color, topY, botY)
                drawStyledArrowHead(canvas, cx, cy - r * 0.92f, 0f, s * 0.22f, color, topY, botY)
            }
            TbtDirection.FERRY_BOAT -> drawFerryBoatIcon(canvas, cx, cy, s, color)
            TbtDirection.FERRY_TRAIN -> drawFerryTrainIcon(canvas, cx, cy, s, color)
            TbtDirection.DEST -> {
                strokePaint.color = color
                strokePaint.strokeWidth = sw
                fillPaint.color = color
                rectA.set(cx - rX * 0.45f, cy - r * 0.45f, cx + rX * 0.45f, cy + r * 0.45f)
                canvas.drawOval(rectA, strokePaint)
                rectA.set(cx - rX * 0.20f, cy - r * 0.20f, cx + rX * 0.20f, cy + r * 0.20f)
                canvas.drawOval(rectA, fillPaint)
            }
        }
    }

    private fun drawStyledStrokePath(
        canvas: Canvas,
        p: Path,
        sw: Float,
        color: Int,
        topY: Float,
        botY: Float
    ) {
        when (currentStyle) {
            HudDesignStyle.CLASSIC -> {
                strokePaint.color = color
                strokePaint.strokeWidth = sw
                canvas.drawPath(p, strokePaint)
            }
            HudDesignStyle.BMW_EDGE -> {
                val botCol = HudColorPalette.scaleRgb(color, 0.68f)
                val topCol = HudColorPalette.lerpColor(color, colors.primary, 0.16f)
                ensureTbtShader(botY, topY, botCol, topCol)
                tbtGradPaint.shader = tbtShader
                tbtGradPaint.strokeWidth = sw
                canvas.drawPath(p, tbtGradPaint)
                tbtGradPaint.shader = null
            }
            HudDesignStyle.GENESIS_SCULPT -> {
                glowStrokePaint.color = HudColorPalette.withAlpha(color, 38)
                glowStrokePaint.strokeWidth = sw * 1.35f
                canvas.drawPath(p, glowStrokePaint)
                val botCol = HudColorPalette.scaleRgb(color, 0.70f)
                val topCol = HudColorPalette.lerpColor(color, colors.primary, 0.24f)
                ensureTbtShader(botY, topY, botCol, topCol)
                tbtGradPaint.shader = tbtShader
                tbtGradPaint.strokeWidth = sw
                canvas.drawPath(p, tbtGradPaint)
                tbtGradPaint.shader = null
            }
            HudDesignStyle.MBUX_AR -> {
                // 3-layer AR-HUD stroke: outer halo -> mid halo -> vivid rim -> crisp white inner core
                glowStrokePaint.color = HudColorPalette.withAlpha(color, 34)
                glowStrokePaint.strokeWidth = sw * 1.72f
                canvas.drawPath(p, glowStrokePaint)
                glowStrokePaint.color = HudColorPalette.withAlpha(color, 72)
                glowStrokePaint.strokeWidth = sw * 1.26f
                canvas.drawPath(p, glowStrokePaint)
                strokePaint.color = color
                strokePaint.strokeWidth = sw
                canvas.drawPath(p, strokePaint)
                strokePaint.color = colors.primary
                strokePaint.strokeWidth = (sw * 0.40f).coerceAtLeast(1.8f)
                canvas.drawPath(p, strokePaint)
            }
            HudDesignStyle.CARPLAY_SOFT -> {
                strokePaint.color = color
                strokePaint.strokeWidth = snapStrokePx(sw * 1.08f, 4)
                canvas.drawPath(p, strokePaint)
            }
        }
    }

    private fun drawStyledArrowHead(
        canvas: Canvas,
        tipX: Float,
        tipY: Float,
        angleDeg: Float,
        size: Float,
        color: Int,
        topY: Float,
        botY: Float
    ) {
        val rad = Math.toRadians(angleDeg.toDouble())
        val cosA = Math.cos(rad).toFloat()
        val sinA = Math.sin(rad).toFloat()
        val lx = -size * 0.78f
        val ly = size * 0.96f
        val rxPt = size * 0.78f
        val ryPt = size * 0.96f
        path.reset()
        path.moveTo(tipX, tipY)
        path.lineTo(tipX + (lx * cosA - ly * sinA) * rx, tipY + (lx * sinA + ly * cosA))
        if (currentStyle == HudDesignStyle.BMW_EDGE) {
            // Subtle crisp geometric notch at base of arrowhead
            val nx = 0f
            val ny = size * 0.74f
            path.lineTo(tipX + (nx * cosA - ny * sinA) * rx, tipY + (nx * sinA + ny * cosA))
        }
        path.lineTo(tipX + (rxPt * cosA - ryPt * sinA) * rx, tipY + (rxPt * sinA + ryPt * cosA))
        path.close()

        when (currentStyle) {
            HudDesignStyle.CLASSIC -> {
                fillPaint.color = color
                canvas.drawPath(path, fillPaint)
            }
            HudDesignStyle.BMW_EDGE -> {
                val botCol = HudColorPalette.scaleRgb(color, 0.68f)
                val topCol = HudColorPalette.lerpColor(color, colors.primary, 0.16f)
                ensureTbtShader(botY, topY, botCol, topCol)
                tbtFillGradPaint.shader = tbtShader
                canvas.drawPath(path, tbtFillGradPaint)
                tbtFillGradPaint.shader = null
            }
            HudDesignStyle.GENESIS_SCULPT -> {
                glowStrokePaint.color = HudColorPalette.withAlpha(color, 36)
                glowStrokePaint.strokeWidth = (size * 0.28f).coerceAtLeast(2f)
                canvas.drawPath(path, glowStrokePaint)
                val botCol = HudColorPalette.scaleRgb(color, 0.70f)
                val topCol = HudColorPalette.lerpColor(color, colors.primary, 0.24f)
                ensureTbtShader(botY, topY, botCol, topCol)
                tbtFillGradPaint.shader = tbtShader
                canvas.drawPath(path, tbtFillGradPaint)
                tbtFillGradPaint.shader = null
            }
            HudDesignStyle.MBUX_AR -> {
                // Soft glow + vibrant rim + bright white inner core
                glowStrokePaint.color = HudColorPalette.withAlpha(color, 44)
                glowStrokePaint.strokeWidth = (size * 0.34f).coerceAtLeast(2.4f)
                canvas.drawPath(path, glowStrokePaint)
                fillPaint.color = color
                canvas.drawPath(path, fillPaint)
                strokePaint.color = color
                strokePaint.strokeWidth = (size * 0.14f).coerceAtLeast(1.4f)
                canvas.drawPath(path, strokePaint)
                // Inner white core triangle
                val sc = 0.46f
                val midX = tipX + (0f * cosA - (size * 0.62f) * sinA) * rx
                val midY = tipY + (0f * sinA + (size * 0.62f) * cosA)
                path.reset()
                path.moveTo(tipX + (midX - tipX) * (1f - sc) - 0.12f * (midX - tipX), tipY + (midY - tipY) * (1f - sc) - 0.12f * (midY - tipY))
                path.lineTo(
                    midX + ((lx * sc) * cosA - (ly * sc * 0.55f) * sinA) * rx,
                    midY + ((lx * sc) * sinA + (ly * sc * 0.55f) * cosA)
                )
                path.lineTo(
                    midX + ((rxPt * sc) * cosA - (ryPt * sc * 0.55f) * sinA) * rx,
                    midY + ((rxPt * sc) * sinA + (ryPt * sc * 0.55f) * cosA)
                )
                path.close()
                fillPaint.color = colors.primary
                canvas.drawPath(path, fillPaint)
            }
            HudDesignStyle.CARPLAY_SOFT -> {
                fillPaint.color = color
                canvas.drawPath(path, fillPaint)
                strokePaint.color = color
                strokePaint.strokeWidth = (size * 0.24f).coerceAtLeast(2f)
                canvas.drawPath(path, strokePaint)
            }
        }
    }

    private fun drawCenterDistanceGauge(
        canvas: Canvas,
        left: Float,
        top: Float,
        barW: Float,
        frac: Float,
        distColor: Int,
        u: Float
    ) {
        when (currentStyle) {
            HudDesignStyle.CLASSIC -> {
                val barH = 4.5f * u
                rectA.set(left, top, left + barW, top + barH)
                fillPaint.color = HudColorPalette.withAlpha(colors.divider, 210)
                canvas.drawRoundRect(rectA, barH * 0.5f, barH * 0.5f, fillPaint)
                rectB.set(left, top, left + barW * frac, top + barH)
                fillPaint.color = distColor
                canvas.drawRoundRect(rectB, barH * 0.5f, barH * 0.5f, fillPaint)
            }
            HudDesignStyle.BMW_EDGE -> {
                val barH = 5.0f * u
                rectA.set(left, top, left + barW, top + barH)
                fillPaint.color = HudColorPalette.withAlpha(colors.divider, 185)
                canvas.drawRoundRect(rectA, barH * 0.5f, barH * 0.5f, fillPaint)
                rectB.set(left, top, left + barW * frac, top + barH)
                fillPaint.color = distColor
                canvas.drawRoundRect(rectB, barH * 0.5f, barH * 0.5f, fillPaint)
                // 12 fine precision vertical tick notches
                strokePaint.color = HudColorPalette.withAlpha(colors.background, 210)
                strokePaint.strokeWidth = (1.1f * u).coerceAtLeast(1f)
                for (i in 1..11) {
                    val tx = left + barW * (i / 12f)
                    canvas.drawLine(tx, top, tx, top + barH, strokePaint)
                }
                strokePaint.color = HudColorPalette.withAlpha(colors.secondary, 110)
                strokePaint.strokeWidth = (1.0f * u).coerceAtLeast(1f)
                canvas.drawRoundRect(rectA, barH * 0.5f, barH * 0.5f, strokePaint)
            }
            HudDesignStyle.GENESIS_SCULPT -> {
                val barH = 4.5f * u
                rectA.set(left, top, left + barW, top + barH)
                fillPaint.color = HudColorPalette.withAlpha(colors.divider, 210)
                canvas.drawRoundRect(rectA, barH * 0.5f, barH * 0.5f, fillPaint)
                val endX = left + barW * frac
                rectB.set(left, top, endX, top + barH)
                val barBotCol = HudColorPalette.scaleRgb(distColor, 0.72f)
                val barTopCol = HudColorPalette.lerpColor(distColor, colors.primary, 0.18f)
                ensureTbtShader(top + barH, top, barBotCol, barTopCol)
                tbtFillGradPaint.shader = tbtShader
                canvas.drawRoundRect(rectB, barH * 0.5f, barH * 0.5f, tbtFillGradPaint)
                tbtFillGradPaint.shader = null
            }
            HudDesignStyle.MBUX_AR -> {
                val barH = 4.8f * u
                rectA.set(left, top, left + barW, top + barH)
                fillPaint.color = HudColorPalette.withAlpha(colors.divider, 195)
                canvas.drawRoundRect(rectA, barH * 0.5f, barH * 0.5f, fillPaint)
                rectB.set(left, top, left + barW * frac, top + barH)
                fillPaint.color = distColor
                canvas.drawRoundRect(rectB, barH * 0.5f, barH * 0.5f, fillPaint)
                // Thin technical ruler line directly underneath with 5 small downward ticks
                val ry = top + barH + 2.5f * u
                strokePaint.color = HudColorPalette.withAlpha(colors.secondary, 115)
                strokePaint.strokeWidth = (1.0f * u).coerceAtLeast(1f)
                canvas.drawLine(left, ry, left + barW, ry, strokePaint)
                for (i in 0..4) {
                    val tx = left + barW * (i / 4f)
                    canvas.drawLine(tx, ry, tx, ry + 3.5f * u, strokePaint)
                }
            }
            HudDesignStyle.CARPLAY_SOFT -> {
                val barH = 7.2f * u
                rectA.set(left, top, left + barW, top + barH)
                fillPaint.color = HudColorPalette.withAlpha(colors.divider, 190)
                canvas.drawRoundRect(rectA, barH * 0.5f, barH * 0.5f, fillPaint)
                rectB.set(left, top, left + barW * frac, top + barH)
                fillPaint.color = distColor
                canvas.drawRoundRect(rectB, barH * 0.5f, barH * 0.5f, fillPaint)
            }
        }
    }

    private fun drawStyledPillContainer(
        canvas: Canvas,
        rect: RectF,
        cornerRadius: Float,
        accentColor: Int,
        isActive: Boolean,
        alpha: Float
    ) {
        when (currentStyle) {
            HudDesignStyle.CLASSIC -> {
                val fillA = if (isActive) 42 else 130
                val baseFill = if (isActive) accentColor else colors.divider
                fillPaint.color = HudColorPalette.scaleAlpha(HudColorPalette.withAlpha(baseFill, fillA), alpha)
                canvas.drawRoundRect(rect, cornerRadius, cornerRadius, fillPaint)
                strokePaint.color = HudColorPalette.scaleAlpha(if (isActive) accentColor else HudColorPalette.withAlpha(colors.secondary, 150), alpha)
                strokePaint.strokeWidth = if (isActive) 2.2f * (rect.height() / 27f).coerceIn(0.8f, 1.8f) else 1.5f
                canvas.drawRoundRect(rect, cornerRadius, cornerRadius, strokePaint)
            }
            HudDesignStyle.BMW_EDGE -> {
                val bg = if (isActive) HudColorPalette.lerpColor(colors.popupBg, accentColor, 0.14f) else colors.popupBg
                fillPaint.color = HudColorPalette.scaleAlpha(HudColorPalette.withAlpha(bg, 222), alpha)
                canvas.drawRoundRect(rect, cornerRadius, cornerRadius, fillPaint)
                strokePaint.color = HudColorPalette.scaleAlpha(if (isActive) accentColor else HudColorPalette.withAlpha(colors.secondary, 105), alpha)
                strokePaint.strokeWidth = (rect.height() * 0.045f).coerceAtLeast(1.2f)
                canvas.drawRoundRect(rect, cornerRadius, cornerRadius, strokePaint)
            }
            HudDesignStyle.GENESIS_SCULPT -> {
                // Borderless soft dark charcoal fill (zero stroke)
                val charcoal = if (isActive) {
                    HudColorPalette.lerpColor(colors.popupBg, accentColor, 0.24f)
                } else {
                    HudColorPalette.lerpColor(colors.popupBg, colors.divider, 0.40f)
                }
                fillPaint.color = HudColorPalette.scaleAlpha(HudColorPalette.withAlpha(charcoal, 236), alpha)
                canvas.drawRoundRect(rect, cornerRadius, cornerRadius, fillPaint)
            }
            HudDesignStyle.MBUX_AR -> {
                // Glossy dark fill + vertical metallic gradient rim stroke
                val bg = if (isActive) HudColorPalette.lerpColor(colors.popupBg, accentColor, 0.16f) else colors.popupBg
                fillPaint.color = HudColorPalette.scaleAlpha(HudColorPalette.withAlpha(bg, 235), alpha)
                canvas.drawRoundRect(rect, cornerRadius, cornerRadius, fillPaint)
                val topRim = if (isActive) accentColor else HudColorPalette.withAlpha(colors.secondary, 155)
                val botRim = if (isActive) HudColorPalette.scaleRgb(accentColor, 0.55f) else HudColorPalette.withAlpha(colors.divider, 185)
                ensureCardRimShader(rect.top, rect.bottom, HudColorPalette.scaleAlpha(topRim, alpha), HudColorPalette.scaleAlpha(botRim, alpha))
                cardRimPaint.shader = cardRimShader
                cardRimPaint.strokeWidth = (rect.height() * 0.05f).coerceAtLeast(1.4f)
                canvas.drawRoundRect(rect, cornerRadius, cornerRadius, cardRimPaint)
                cardRimPaint.shader = null
            }
            HudDesignStyle.CARPLAY_SOFT -> {
                // Borderless matte dark glass fill (zero stroke)
                val matte = if (isActive) {
                    HudColorPalette.lerpColor(colors.popupBg, accentColor, 0.22f)
                } else {
                    HudColorPalette.lerpColor(colors.popupBg, colors.divider, 0.28f)
                }
                fillPaint.color = HudColorPalette.scaleAlpha(HudColorPalette.withAlpha(matte, 240), alpha)
                canvas.drawRoundRect(rect, cornerRadius, cornerRadius, fillPaint)
            }
        }
    }

    private fun drawArrowHead(canvas: Canvas, tipX: Float, tipY: Float, angleDeg: Float, size: Float) {
        val rad = Math.toRadians(angleDeg.toDouble())
        val cosA = Math.cos(rad).toFloat()
        val sinA = Math.sin(rad).toFloat()
        val lx = -size * 0.78f
        val ly = size * 0.96f
        val rxPt = size * 0.78f
        val ryPt = size * 0.96f
        path.reset()
        path.moveTo(tipX, tipY)
        path.lineTo(tipX + (lx * cosA - ly * sinA) * rx, tipY + (lx * sinA + ly * cosA))
        path.lineTo(tipX + (rxPt * cosA - ryPt * sinA) * rx, tipY + (rxPt * sinA + ryPt * cosA))
        path.close()
        canvas.drawPath(path, fillPaint)
    }

    private fun drawTurnSignalArrow(canvas: Canvas, cx: Float, cy: Float, s: Float, isLeft: Boolean, color: Int) {
        val dir = if (isLeft) -1f else 1f
        val sx = s * rx
        fillPaint.color = color
        path.reset()
        path.moveTo(cx + dir * sx * 0.56f, cy - s * 0.19f)
        path.lineTo(cx - dir * sx * 0.04f, cy - s * 0.19f)
        path.lineTo(cx - dir * sx * 0.04f, cy - s * 0.48f)
        path.lineTo(cx - dir * sx * 0.56f, cy)
        path.lineTo(cx - dir * sx * 0.04f, cy + s * 0.48f)
        path.lineTo(cx - dir * sx * 0.04f, cy + s * 0.19f)
        path.lineTo(cx + dir * sx * 0.56f, cy + s * 0.19f)
        path.close()
        canvas.drawPath(path, fillPaint)
    }

    /** Mounted slanted enforcement camera icon tuned per design style */
    private fun drawMountedSpeedCamIcon(canvas: Canvas, cx: Float, cy: Float, s: Float, color: Int) {
        fillPaint.color = color
        strokePaint.color = color
        strokePaint.strokeWidth = snapStrokePx(s * (if (currentStyle == HudDesignStyle.BMW_EDGE) 0.11f else 0.14f), 2)
        val sx = s * rx
        val bodyRad = when (currentStyle) {
            HudDesignStyle.BMW_EDGE -> s * 0.03f
            HudDesignStyle.CARPLAY_SOFT -> s * 0.13f
            else -> s * 0.08f
        }

        canvas.save()
        canvas.translate(cx - sx * 0.05f, cy - s * 0.14f)
        canvas.rotate(-12f)
        rectA.set(-sx * 0.45f, -s * 0.24f, sx * 0.30f, s * 0.22f)
        canvas.drawRoundRect(rectA, bodyRad, bodyRad, fillPaint)
        if (currentStyle == HudDesignStyle.MBUX_AR) {
            strokePaint.color = HudColorPalette.lerpColor(color, colors.primary, 0.45f)
            strokePaint.strokeWidth = (s * 0.06f).coerceAtLeast(1f)
            canvas.drawLine(-sx * 0.42f, -s * 0.24f, sx * 0.28f, -s * 0.24f, strokePaint)
            strokePaint.color = color
            strokePaint.strokeWidth = snapStrokePx(s * 0.14f, 2)
        } else if (currentStyle == HudDesignStyle.GENESIS_SCULPT) {
            // Subtle lens cutout hint
            fillPaint.color = colors.background
            rectB.set(-sx * 0.02f, -s * 0.10f, sx * 0.18f, s * 0.08f)
            canvas.drawOval(rectB, fillPaint)
            fillPaint.color = color
        }
        path.reset()
        path.moveTo(sx * 0.30f, -s * 0.12f)
        path.lineTo(sx * 0.50f, -s * 0.22f)
        path.lineTo(sx * 0.50f, s * 0.18f)
        path.lineTo(sx * 0.30f, s * 0.10f)
        path.close()
        canvas.drawPath(path, fillPaint)
        canvas.restore()

        canvas.drawLine(cx - sx * 0.08f, cy + s * 0.08f, cx - sx * 0.08f, cy + s * 0.44f, strokePaint)
        canvas.drawLine(cx - sx * 0.42f, cy + s * 0.44f, cx - sx * 0.08f, cy + s * 0.44f, strokePaint)
    }

    /** SCC icon tuned per design style */
    private fun drawSccCarIcon(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        val rX = r * rx
        when (currentStyle) {
            HudDesignStyle.BMW_EDGE, HudDesignStyle.MBUX_AR -> {
                // European precision circular speedo dial with radial ticks + needle
                strokePaint.color = color
                strokePaint.strokeWidth = snapStrokePx(r * (if (currentStyle == HudDesignStyle.BMW_EDGE) 0.13f else 0.16f), 2)
                rectA.set(cx - rX * 0.85f, cy - r * 0.78f, cx + rX * 0.85f, cy + r * 0.92f)
                canvas.drawArc(rectA, 135f, 270f, false, strokePaint)
                val ticks = if (currentStyle == HudDesignStyle.MBUX_AR) 6 else 5
                strokePaint.strokeWidth = (r * 0.11f).coerceAtLeast(1.2f)
                for (i in 0 until ticks) {
                    val deg = 140f + i * (260f / (ticks - 1))
                    val rad = Math.toRadians(deg.toDouble())
                    val ca = Math.cos(rad).toFloat()
                    val sa = Math.sin(rad).toFloat()
                    canvas.drawLine(
                        cx + ca * rX * 0.56f, cy + r * 0.06f + sa * r * 0.56f,
                        cx + ca * rX * 0.78f, cy + r * 0.06f + sa * r * 0.78f,
                        strokePaint
                    )
                }
                strokePaint.strokeWidth = snapStrokePx(r * 0.16f, 2)
                canvas.drawLine(cx, cy + r * 0.10f, cx + rX * 0.42f, cy - r * 0.34f, strokePaint)
                fillPaint.color = color
                rectB.set(cx - rX * 0.14f, cy - r * 0.04f, cx + rX * 0.14f, cy + r * 0.24f)
                canvas.drawOval(rectB, fillPaint)
            }
            HudDesignStyle.CARPLAY_SOFT -> {
                // Clean rounded dial gauge + mini rounded front car silhouette
                strokePaint.color = color
                strokePaint.strokeWidth = snapStrokePx(r * 0.18f, 2)
                rectA.set(cx - rX * 0.86f, cy - r * 0.80f, cx + rX * 0.86f, cy + r * 0.82f)
                canvas.drawArc(rectA, 165f, 210f, false, strokePaint)
                canvas.drawLine(cx, cy + r * 0.02f, cx + rX * 0.34f, cy - r * 0.38f, strokePaint)
                fillPaint.color = color
                rectB.set(cx - rX * 0.44f, cy + r * 0.22f, cx + rX * 0.44f, cy + r * 0.72f)
                canvas.drawRoundRect(rectB, r * 0.22f, r * 0.22f, fillPaint)
            }
            else -> {
                // CLASSIC & GENESIS_SCULPT: refined Hyundai car silhouette + clean speedo arc + needle
                strokePaint.color = color
                strokePaint.strokeWidth = snapStrokePx(r * 0.18f, 2)
                fillPaint.color = color
                path.reset()
                path.moveTo(cx - rX * 0.85f, cy + r * 0.1f)
                path.lineTo(cx - rX * 0.55f, cy - r * 0.55f)
                path.lineTo(cx + rX * 0.30f, cy - r * 0.55f)
                path.lineTo(cx + rX * 0.55f, cy - r * 0.15f)
                canvas.drawPath(path, strokePaint)
                rectA.set(cx - rX * 0.65f, cy - r * 0.20f, cx + rX * 0.45f, cy + r * 0.85f)
                canvas.drawArc(rectA, 180f, 180f, false, strokePaint)
                canvas.drawLine(cx - rX * 0.10f, cy + r * 0.36f, cx + rX * 0.22f, cy + r * 0.05f, strokePaint)
                canvas.drawLine(cx + rX * 0.65f, cy - r * 0.45f, cx + rX * 0.90f, cy - r * 0.28f, strokePaint)
            }
        }
    }

    /** Steering wheel between lane lines icon for LFA tuned per design style */
    private fun drawLfaWheelIcon(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        val rX = r * rx
        strokePaint.color = color
        strokePaint.strokeWidth = snapStrokePx(r * (if (currentStyle == HudDesignStyle.BMW_EDGE) 0.14f else 0.17f), 2)

        when (currentStyle) {
            HudDesignStyle.GENESIS_SCULPT -> {
                // Smooth lanes + sculpted wheel with center hub & curved lower spokes
                canvas.drawLine(cx - rX * 0.96f, cy - r * 0.72f, cx - rX * 1.18f, cy + r * 0.72f, strokePaint)
                canvas.drawLine(cx + rX * 0.96f, cy - r * 0.72f, cx + rX * 1.18f, cy + r * 0.72f, strokePaint)
                rectA.set(cx - rX * 0.66f, cy - r * 0.66f, cx + rX * 0.66f, cy + r * 0.66f)
                canvas.drawOval(rectA, strokePaint)
                path.reset()
                path.moveTo(cx - rX * 0.56f, cy - r * 0.06f)
                path.quadTo(cx, cy + r * 0.10f, cx + rX * 0.56f, cy - r * 0.06f)
                canvas.drawPath(path, strokePaint)
                canvas.drawLine(cx, cy + r * 0.04f, cx, cy + r * 0.64f, strokePaint)
                fillPaint.color = color
                rectB.set(cx - rX * 0.18f, cy - r * 0.16f, cx + rX * 0.18f, cy + r * 0.20f)
                canvas.drawOval(rectB, fillPaint)
            }
            HudDesignStyle.MBUX_AR -> {
                // Sporty flat-bottom wheel + bright tapered lanes
                canvas.drawLine(cx - rX * 0.92f, cy - r * 0.74f, cx - rX * 1.24f, cy + r * 0.74f, strokePaint)
                canvas.drawLine(cx + rX * 0.92f, cy - r * 0.74f, cx + rX * 1.24f, cy + r * 0.74f, strokePaint)
                rectA.set(cx - rX * 0.68f, cy - r * 0.68f, cx + rX * 0.68f, cy + r * 0.68f)
                canvas.drawArc(rectA, 128f, 284f, false, strokePaint)
                canvas.drawLine(cx - rX * 0.42f, cy + r * 0.54f, cx + rX * 0.42f, cy + r * 0.54f, strokePaint)
                canvas.drawLine(cx - rX * 0.60f, cy - r * 0.06f, cx + rX * 0.60f, cy - r * 0.06f, strokePaint)
                canvas.drawLine(cx, cy - r * 0.06f, cx, cy + r * 0.54f, strokePaint)
            }
            else -> {
                // CLASSIC, BMW_EDGE (thinner precision), CARPLAY_SOFT (soft rounded)
                canvas.drawLine(cx - rX * 0.95f, cy - r * 0.72f, cx - rX * 1.18f, cy + r * 0.72f, strokePaint)
                canvas.drawLine(cx + rX * 0.95f, cy - r * 0.72f, cx + rX * 1.18f, cy + r * 0.72f, strokePaint)
                rectA.set(cx - rX * 0.66f, cy - r * 0.66f, cx + rX * 0.66f, cy + r * 0.66f)
                canvas.drawOval(rectA, strokePaint)
                canvas.drawLine(cx - rX * 0.58f, cy - r * 0.04f, cx + rX * 0.58f, cy - r * 0.04f, strokePaint)
                canvas.drawLine(cx, cy - r * 0.04f, cx, cy + r * 0.64f, strokePaint)
            }
        }
    }

    /** Circular arrows with lightning bolt icon for Regen Level tuned per design style */
    private fun drawRegenIcon(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        val rX = r * rx
        strokePaint.color = color
        strokePaint.strokeWidth = snapStrokePx(r * (if (currentStyle == HudDesignStyle.BMW_EDGE) 0.14f else 0.18f), 2)
        fillPaint.color = color

        rectA.set(cx - rX * 0.85f, cy - r * 0.85f, cx + rX * 0.85f, cy + r * 0.85f)
        if (currentStyle == HudDesignStyle.GENESIS_SCULPT || currentStyle == HudDesignStyle.BMW_EDGE) {
            // Dual-arc recycle loop
            canvas.drawArc(rectA, -155f, 125f, false, strokePaint)
            canvas.drawArc(rectA, 25f, 125f, false, strokePaint)
        } else {
            canvas.drawArc(rectA, -35f, 250f, false, strokePaint)
        }

        path.reset()
        path.moveTo(cx + rX * 0.08f, cy - r * 0.48f)
        path.lineTo(cx - rX * 0.28f, cy + r * 0.06f)
        path.lineTo(cx + rX * 0.04f, cy + r * 0.06f)
        path.lineTo(cx - rX * 0.10f, cy + r * 0.50f)
        path.lineTo(cx + rX * 0.30f, cy - r * 0.08f)
        path.lineTo(cx - rX * 0.02f, cy - r * 0.08f)
        path.close()
        canvas.drawPath(path, fillPaint)
    }

    private fun drawBatteryOutlineIcon(
        canvas: Canvas,
        left: Float,
        top: Float,
        w: Float,
        h: Float,
        pct: Int,
        alpha: Float
    ) {
        val effW = w * rx
        val termW = 3.5f * rx
        val bodyR = left + effW - termW - 1.5f
        val bodyRad = when (currentStyle) {
            HudDesignStyle.CARPLAY_SOFT -> h * 0.28f
            HudDesignStyle.GENESIS_SCULPT -> h * 0.22f
            HudDesignStyle.BMW_EDGE -> h * 0.14f
            else -> h * 0.20f
        }
        rectA.set(left, top, bodyR, top + h)
        strokePaint.color = HudColorPalette.scaleAlpha(colors.secondary, alpha)
        strokePaint.strokeWidth = snapStrokePx(2.0f, 2)
        canvas.drawRoundRect(rectA, bodyRad, bodyRad, strokePaint)

        fillPaint.color = HudColorPalette.scaleAlpha(colors.secondary, alpha)
        rectB.set(bodyR + 1.5f, top + h * 0.28f, left + effW, top + h * 0.72f)
        val termRad = if (currentStyle == HudDesignStyle.CARPLAY_SOFT) 2.6f else 1.5f
        canvas.drawRoundRect(rectB, termRad, termRad, fillPaint)

        val frac = (pct / 100f).coerceIn(0f, 1f)
        if (frac <= 0.02f) return
        val pad = 3.0f
        val fillMaxW = (bodyR - left - pad * 2f).coerceAtLeast(1f)
        val fillColor = HudColorPalette.scaleAlpha(
            if (pct <= 15) colors.dangerRed else colors.accent,
            alpha
        )
        fillPaint.color = fillColor

        when (currentStyle) {
            HudDesignStyle.BMW_EDGE, HudDesignStyle.MBUX_AR -> {
                val segs = if (currentStyle == HudDesignStyle.MBUX_AR) 5 else 4
                val gap = 2.0f
                val cellW = (fillMaxW - gap * (segs - 1)) / segs
                val litCount = kotlin.math.ceil((frac * segs).toDouble()).toInt().coerceIn(1, segs)
                for (i in 0 until segs) {
                    val cx0 = left + pad + i * (cellW + gap)
                    rectB.set(cx0, top + pad, cx0 + cellW, top + h - pad)
                    fillPaint.color = if (i < litCount) fillColor else HudColorPalette.scaleAlpha(HudColorPalette.withAlpha(colors.divider, 140), alpha)
                    canvas.drawRoundRect(rectB, 1.5f, 1.5f, fillPaint)
                }
            }
            else -> {
                val fillRad = if (currentStyle == HudDesignStyle.CARPLAY_SOFT) h * 0.16f else h * 0.10f
                rectB.set(left + pad, top + pad, left + pad + fillMaxW * frac, top + h - pad)
                canvas.drawRoundRect(rectB, fillRad, fillRad, fillPaint)
            }
        }
    }

    private fun applyTextScaleX(ratio: Float) {
        speedPaint.textScaleX = ratio
        speedSculptPaint.textScaleX = ratio
        speedEdgePaint.textScaleX = ratio
        unitPaint.textScaleX = ratio
        unitLightPaint.textScaleX = ratio
        numPaint.textScaleX = ratio
        koTextPaint.textScaleX = ratio
        koBoldPaint.textScaleX = ratio
    }

    private fun drawAutoFitText(
        canvas: Canvas,
        text: String,
        x: Float,
        baselineY: Float,
        maxW: Float,
        baseSize: Float,
        minSize: Float,
        paint: Paint
    ) {
        if (text.isEmpty()) return
        paint.textSize = baseSize
        val measured = paint.measureText(text)
        paint.textSize = computeAutoFitTextSize(measured, maxW, baseSize, minSize)
        canvas.drawText(text, x, baselineY, paint)
    }

    private fun drawAutoFitCenteredText(
        canvas: Canvas,
        text: String,
        x: Float,
        centerY: Float,
        maxW: Float,
        baseSize: Float,
        minSize: Float,
        paint: Paint
    ) {
        if (text.isEmpty()) return
        paint.textSize = baseSize
        val measured = paint.measureText(text)
        paint.textSize = computeAutoFitTextSize(measured, maxW, baseSize, minSize)
        val y = centerY - (paint.descent() + paint.ascent()) * 0.5f
        canvas.drawText(text, x, y, paint)
    }

    private fun ensureBcwShaders(w: Float, h: Float, baseColor: Int) {
        if (cachedW == w && cachedH == h && cachedBcwColor == baseColor && bcwLeftShader != null) return
        cachedW = w
        cachedH = h
        cachedBcwColor = baseColor
        val edgeW = w * 0.055f
        val transparent = HudColorPalette.withAlpha(baseColor, 0)
        val strong = HudColorPalette.withAlpha(baseColor, 225)
        bcwLeftShader = LinearGradient(0f, 0f, edgeW, 0f, strong, transparent, Shader.TileMode.CLAMP)
        bcwRightShader = LinearGradient(w - edgeW, 0f, w, 0f, transparent, strong, Shader.TileMode.CLAMP)
    }

    private fun ensureTbtShader(botY: Float, topY: Float, startColor: Int, endColor: Int) {
        if (tbtShader != null &&
            cachedTbtBot == botY &&
            cachedTbtTop == topY &&
            cachedTbtStart == startColor &&
            cachedTbtEnd == endColor
        ) {
            return
        }
        cachedTbtBot = botY
        cachedTbtTop = topY
        cachedTbtStart = startColor
        cachedTbtEnd = endColor
        tbtShader = LinearGradient(0f, botY, 0f, topY, startColor, endColor, Shader.TileMode.CLAMP)
    }

    private fun ensureDividerShader(left: Float, right: Float, color: Int, centerWeighted: Boolean) {
        if (divShader != null &&
            cachedDivL == left &&
            cachedDivR == right &&
            cachedDivColor == color &&
            cachedDivCenter == centerWeighted
        ) {
            return
        }
        cachedDivL = left
        cachedDivR = right
        cachedDivColor = color
        cachedDivCenter = centerWeighted
        val transparent = HudColorPalette.withAlpha(color, 0)
        divShader = if (centerWeighted) {
            LinearGradient(
                left, 0f, right, 0f,
                intArrayOf(transparent, color, transparent),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        } else {
            LinearGradient(
                left, 0f, right, 0f,
                intArrayOf(color, color, transparent),
                floatArrayOf(0f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
        }
    }

    private fun ensureCardRimShader(top: Float, bot: Float, topColor: Int, botColor: Int) {
        if (cardRimShader != null &&
            cachedRimTop == top &&
            cachedRimBot == bot &&
            cachedRimTopCol == topColor &&
            cachedRimBotCol == botColor
        ) {
            return
        }
        cachedRimTop = top
        cachedRimBot = bot
        cachedRimTopCol = topColor
        cachedRimBotCol = botColor
        cardRimShader = LinearGradient(0f, top, 0f, bot, topColor, botColor, Shader.TileMode.CLAMP)
    }

    private fun splitDistanceParts(meters: Int): Pair<String, String> =
        formatQuantizedDistanceParts(meters)

    private fun formatCompactDist(meters: Int): String {
        val (n, u) = splitDistanceParts(meters)
        return "$n $u"
    }

    private fun formatRemainDist(meters: Int): String {
        val m = meters.coerceAtLeast(0)
        return if (m >= 1000) {
            val tenths = (m + 50) / 100
            "${tenths / 10}.${tenths % 10} km"
        } else {
            "$m m"
        }
    }

    companion object {
        private val TRIP_LABELS = arrayOf("주행 거리", "소요 시간", "평균 전비", "소모 배터리")
        private val TRIP_UNITS = arrayOf(" km", " 분", " km/kWh", " %")
        /**
         * Speed-linked TBT imminent highlight & gauge bar range:
         * - Imminent when remaining distance <= 100m OR (speed >= 20 km/h && dist <= speed * ttcSec).
         * - Gauge bar ceiling = max(300m, speed * ttcSec).
         */
        fun computeTbtImminent(speedKmh: Int, distM: Int, ttcSec: Int): Pair<Boolean, Int> {
            val safeTtc = if (ttcSec >= 45) 60 else 30
            val vMps = speedKmh.coerceAtLeast(0) / 3.6f
            val ttcDistM = (vMps * safeTtc).toInt()
            val barMaxDistM = maxOf(300, ttcDistM)
            val isImminent = (distM in 1..100) || (speedKmh >= 20 && distM in 1..ttcDistM)
            return isImminent to barMaxDistM
        }

        /**
         * Distance quantization UX rules:
         * - >= 1000m: "1.2 km" (integer >= 10km)
         * - 100..999m: rounded to 10m steps ("350 m")
         * - < 100m: rounded to 5m steps ("40 m", floor 5m when > 0)
         */
        fun formatQuantizedDistanceParts(meters: Int): Pair<String, String> {
            val m = meters.coerceAtLeast(0)
            return when {
                m >= 1000 -> {
                    if (m >= 10000) {
                        "${m / 1000}" to "km"
                    } else {
                        val tenths = (m + 50) / 100
                        if (tenths >= 100) "${tenths / 10}" to "km" else "${tenths / 10}.${tenths % 10}" to "km"
                    }
                }
                m >= 100 -> {
                    val q = ((m + 5) / 10) * 10
                    if (q >= 1000) "1.0" to "km" else q.toString() to "m"
                }
                m > 0 -> {
                    val q = (((m + 2) / 5) * 5).coerceAtLeast(5)
                    q.toString() to "m"
                }
                else -> "0" to "m"
            }
        }

        fun computeAutoFitTextSize(measuredWidth: Float, maxWidth: Float, baseSize: Float, minSize: Float): Float {
            if (measuredWidth <= 0f || maxWidth <= 0f || measuredWidth <= maxWidth) return baseSize
            return (baseSize * (maxWidth / measuredWidth)).coerceAtLeast(minSize)
        }

        /**
         * Snaps stroke widths to integer even pixels (>= minEvenPx) to reduce Pentile OLED edge blur.
         */
        fun snapStrokePx(rawPx: Float, minEvenPx: Int = 2): Float {
            val even = ((Math.round(rawPx * 0.5f)) * 2).coerceAtLeast(minEvenPx)
            return even.toFloat()
        }

        fun truncateRoadLabel(raw: String, maxChars: Int = 10): String {
            val s = raw.trim()
            if (s.length <= maxChars) return s
            return s.substring(0, (maxChars - 1).coerceAtLeast(1)) + "…"
        }

        fun roundaboutAngleFromCode(code: Int): Int {
            return when (code) {
                96, 192 -> 180
                97, 193 -> 135
                99, 195 -> 90
                100, 196 -> 45
                102, 198 -> 360
                103, 199 -> 315
                105, 201 -> 270
                106, 202 -> 225
                else -> 0
            }
        }
    }
}
