package com.casper.s9hud

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils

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

    // Anti-flicker hysteresis state for speed-based TBT TTC imminent highlight
    private var lastImminentKey: String = ""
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
    private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.LEFT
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
        colors.applyBlend(state.nightBlend, state.nightBrightnessRatio)

        // Responsive unit: S9 landscape height ≈ 360dp
        val u = h / 360f

        // Safe Area: Top 10%, Bottom 9% (reserving bottom strip for EV & ADAS bar), Left/Right 5%
        val safeL = w * 0.05f
        val safeR = w * 0.95f
        val safeT = h * 0.10f
        val safeB = h * 0.91f
        val safeW = safeR - safeL
        val safeH = safeB - safeT

        // Bottom EV / ADAS status bar band
        val botBarH = 44f * u
        val botBarTop = safeB - botBarH
        val botBarCy = botBarTop + botBarH * 0.5f
        val mainB = botBarTop - 6f * u
        val mainH = mainB - safeT

        // 30% / 40% / 30% Grid inside Safe Area
        val col1L = safeL
        val col1R = safeL + safeW * 0.30f
        val col2L = col1R
        val col2R = col2L + safeW * 0.40f
        val col3L = col2R
        val col3R = safeR

        // Real OLED black background
        canvas.drawColor(colors.background)

        // Standby after P-gear 5s trip summary expires
        if (state.mode == HudScreenMode.STANDBY) {
            return
        }

        // Scene 5: P-gear Trip Summary
        if (state.mode == HudScreenMode.TRIP_SUMMARY) {
            drawTripSummary(canvas, state.tripSummary, safeL, safeR, safeT, safeB, safeW, safeH, u)
            drawOverlays(canvas, state, w, h, safeT, col1L, col3L, col3R, safeB, u, blinkOn)
            return
        }

        // Fixed Anchor Left Column (Scenes 1, 2, 3, 4 — identical X/Y across modes!)
        val speedRightX = col1L + (col1R - col1L) * 0.68f
        val speedBaselineY = safeT + mainH * 0.54f
        val infoRowY = speedBaselineY + 46f * u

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

        // Center & Right Columns depend on mode
        when (state.mode) {
            HudScreenMode.FREE_DRIVE -> {
                drawCenterFreeDrive(canvas, state, col2L, col2R, speedBaselineY, infoRowY, u)
                if (state.freeDriveLanes.isNotEmpty()) {
                    drawLanesRow(
                        canvas = canvas,
                        lanes = state.freeDriveLanes,
                        cx = (col3L + col3R) * 0.5f,
                        cy = speedBaselineY - 18f * u,
                        availW = (col3R - col3L) - 8f * u,
                        u = u
                    )
                }
            }
            HudScreenMode.NAVIGATION_TBT -> {
                drawCenterTbtNav(
                    canvas = canvas,
                    nav = state.nav,
                    speedKmh = state.speedKmh,
                    ttcSec = state.tbtTtcSec,
                    colL = col2L,
                    colR = col2R,
                    rowCy = speedBaselineY - 26f * u,
                    infoRowY = infoRowY - 6f * u,
                    u = u
                )
                val mediaShowing = state.mediaPopup.visible && state.mediaPopup.alpha > 0.01f
                val rightLanesCy = if (mediaShowing) speedBaselineY - 38f * u else speedBaselineY - 26f * u
                val rightEtaCy = if (mediaShowing) speedBaselineY + 24f * u else infoRowY - 4f * u
                // Always display lane guidance & ETA cleanly above the persistent media card
                drawRightNavInfo(canvas, state.nav, col3L, col3R, rightLanesCy, rightEtaCy, u)
            }
            HudScreenMode.PDW_PARKING -> {
                drawCenterPdwVehicle(canvas, state.pdw, col2L, col2R, safeT, mainB, mainH, u)
            }
            else -> Unit
        }

        // Dedicated Bottom EV & ADAS Bar (visible across FREE_DRIVE, NAVIGATION_TBT, PDW_PARKING)
        drawBottomEvAdasBar(canvas, state, safeL, safeR, botBarTop, botBarCy, u)

        // Event Overlays (BCW edge glow, turn signal arrows, media popup card, incoming call)
        drawOverlays(canvas, state, w, h, safeT, col1L, col3L, col3R, mainB, u, blinkOn)
    }

    /**
     * Film Attachment Alignment Mode:
     * Pure #FFFFFF border hugging exact physical screen edges (0..w, 0..h) +
     * corner L-brackets + internal grid + center crosshair + dashed safe-area guide.
     */
    fun drawFilmAlignmentGrid(canvas: Canvas, w: Float, h: Float) {
        val u = h / 360f
        canvas.drawColor(0xFF000000.toInt())

        // Outer full-bleed #FFFFFF border hugging exact screen edges
        val borderSw = (4.5f * u).coerceAtLeast(4f)
        strokePaint.color = 0xFFFFFFFF.toInt()
        strokePaint.strokeWidth = borderSw
        val half = borderSw * 0.5f
        canvas.drawRect(half, half, w - half, h - half, strokePaint)

        // Thick corner L-brackets
        val cornerLen = (34f * u).coerceAtLeast(24f)
        strokePaint.strokeWidth = (8f * u).coerceAtLeast(6f)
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
        strokePaint.strokeWidth = (1.6f * u).coerceAtLeast(1.5f)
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

        // Center bright fluorescent green crosshair & target ring
        val cx = w * 0.5f
        val cy = h * 0.5f
        strokePaint.color = 0xFF00FF66.toInt()
        strokePaint.strokeWidth = (2.8f * u).coerceAtLeast(2.5f)
        canvas.drawLine(cx, half, cx, h - half, strokePaint)
        canvas.drawLine(half, cy, w - half, cy, strokePaint)
        canvas.drawCircle(cx, cy, 24f * u, strokePaint)

        // Inner HUD safe-area guide box (amber)
        strokePaint.color = 0xFFFFC400.toInt()
        strokePaint.strokeWidth = (2.2f * u).coerceAtLeast(2f)
        rectA.set(w * 0.05f, h * 0.10f, w * 0.95f, h * 0.91f)
        canvas.drawRect(rectA, strokePaint)

        // High-contrast label inside box
        fillPaint.color = 0xCC000000.toInt()
        val label = "필름 부착 정렬 모드  ·  최외곽 백색선 = 스마트폰 화면 끝"
        koBoldPaint.textSize = 18f * u
        koBoldPaint.textAlign = Paint.Align.CENTER
        val tw = koBoldPaint.measureText(label) + 28f * u
        val th = 30f * u
        rectB.set(cx - tw * 0.5f, h * 0.16f - th * 0.5f, cx + tw * 0.5f, h * 0.16f + th * 0.5f)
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
        // Subtle hairline divider above bottom bar
        strokePaint.color = HudColorPalette.withAlpha(colors.divider, 180)
        strokePaint.strokeWidth = (1.6f * u).coerceAtLeast(1.2f)
        canvas.drawLine(safeL, barTop, safeR, barTop, strokePaint)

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
        val lfaColor = if (state.adas.lfaActive) colors.activeGreen else colors.inactiveLane
        val lfaR = 12.5f * u
        drawLfaWheelIcon(canvas, x + lfaR * 1.15f, barCy, lfaR, lfaColor)
        x += lfaR * 2.4f + 16f * u

        val sccColor = if (state.adas.sccActive) colors.accent else colors.inactiveLane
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
            AutoHoldState.OFF -> colors.inactiveLane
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
        val pillH = 27f * u
        val col = if (active) activeColor else colors.inactiveLane
        rectA.set(left, cy - pillH * 0.5f, left + pillW, cy + pillH * 0.5f)
        if (active) {
            fillPaint.color = HudColorPalette.withAlpha(col, 42)
            canvas.drawRoundRect(rectA, 7f * u, 7f * u, fillPaint)
            strokePaint.strokeWidth = 2.4f * u
        } else {
            strokePaint.strokeWidth = 1.5f * u
        }
        strokePaint.color = col
        canvas.drawRoundRect(rectA, 7f * u, 7f * u, strokePaint)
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

        // Current speed (116dp ExtraBold/Black, Tabular Figures; auto-fit 3-digit speeds cleanly)
        var spdSize = 116f * u
        speedPaint.textSize = spdSize
        val maxSpdW = (speedRightX - colL).coerceAtLeast(80f * u)
        val measuredSpdW = speedPaint.measureText(speedText)
        if (measuredSpdW > maxSpdW) {
            spdSize *= (maxSpdW / measuredSpdW)
            speedPaint.textSize = spdSize
        }
        speedPaint.color = speedColor
        canvas.drawText(speedText, speedRightX, speedBaselineY, speedPaint)

        // "km/h" unit (22dp, secondary color) baseline-aligned
        unitPaint.textSize = 22f * u
        unitPaint.color = colors.secondary
        canvas.drawText("km/h", speedRightX + 10f * u, speedBaselineY - 4f * u, unitPaint)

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

        // Speed Limit Sign (white circle + thick red ring + black bold digits) + Speed Cam
        if (state.camera.limitKmh > 0) {
            val signR = 23f * u // 46dp diameter (slightly bolder)
            val signCx = rowStartX + signR
            val signCy = infoRowY

            // White-filled interior with thick red outer ring (Korean road sign style)
            fillPaint.color = colors.primary
            canvas.drawCircle(signCx, signCy, signR, fillPaint)
            strokePaint.color = colors.dangerRed
            strokePaint.strokeWidth = 5.4f * u
            canvas.drawCircle(signCx, signCy, signR - 2.7f * u, strokePaint)

            numPaint.textSize = 22f * u
            numPaint.color = 0xFF000000.toInt()
            numPaint.textAlign = Paint.Align.CENTER
            val limY = signCy - (numPaint.descent() + numPaint.ascent()) * 0.5f
            canvas.drawText(state.camera.limitKmh.toString(), signCx, limY, numPaint)

            if (state.camera.distM > 0 || state.camera.isSection) {
                val camX = signCx + signR + 24f * u
                drawMountedSpeedCamIcon(canvas, camX, signCy, 20f * u, colors.cautionAmber)

                numPaint.textSize = 23f * u
                numPaint.color = colors.cautionAmber
                numPaint.textAlign = Paint.Align.LEFT
                val label = if (state.camera.isSection && state.camera.sectionAvgKmh > 0) {
                    "평균 ${state.camera.sectionAvgKmh}"
                } else {
                    formatCompactDist(state.camera.distM)
                }
                val textY = signCy - (numPaint.descent() + numPaint.ascent()) * 0.5f
                canvas.drawText(label, camX + 16f * u, textY, numPaint)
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
        fillPaint.color = fillColor
        canvas.drawRoundRect(rectA, radius, radius, fillPaint)
        strokePaint.color = strokeColor
        strokePaint.strokeWidth = 2.8f * u
        canvas.drawRoundRect(rectA, radius, radius, strokePaint)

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
        topBaselineY: Float,
        infoRowY: Float,
        u: Float
    ) {
        val cx = (colL + colR) * 0.5f
        val maxW = (colR - colL) - 12f * u

        // Top: Road name · District (pure #FFFFFF bold for crisp daytime reflection)
        val roadLoc = state.formattedRoadLocation().ifEmpty { "자유 주행" }
        koBoldPaint.textSize = 27f * u
        koBoldPaint.color = colors.primary
        koBoldPaint.textAlign = Paint.Align.CENTER
        val ellipsized = TextUtils.ellipsize(roadLoc, koBoldPaint, maxW + 18f * u, TextUtils.TruncateAt.END).toString()
        canvas.drawText(ellipsized, cx, topBaselineY - 12f * u, koBoldPaint)

        // Optional hint below road name when ahead intersection lanes are present in Free Drive
        if (state.freeDriveLanes.isNotEmpty()) {
            koBoldPaint.textSize = 16f * u
            koBoldPaint.color = colors.accent
            canvas.drawText("전방 교차로 차로 안내", cx, infoRowY - 6f * u, koBoldPaint)
        }
    }

    private fun drawRightEvStatus(
        canvas: Canvas,
        ev: EvStatusInfo,
        colL: Float,
        colR: Float,
        topRowCy: Float,
        botRowCy: Float,
        u: Float,
        showRegen: Boolean
    ) {
        val cx = (colL + colR) * 0.5f

        // Single-line battery outline icon + bold XX% + secondary XXX km (matching mockups 1 & 4)
        val pct = ev.batteryPct
        val pctStr = if (pct != null) "$pct%" else "--%"
        val rangeStr = if (ev.rangeKm != null) "${ev.rangeKm} km" else "-- km"

        val iconW = 38f * u
        val iconH = 19f * u
        numPaint.textSize = 24f * u
        val pctW = numPaint.measureText(pctStr)
        koTextPaint.textSize = 20f * u
        val rangeW = koTextPaint.measureText(rangeStr)
        val gap1 = 10f * u
        val gap2 = 12f * u
        val topStartX = cx - (iconW + gap1 + pctW + gap2 + rangeW) * 0.5f

        drawBatteryOutlineIcon(
            canvas = canvas,
            left = topStartX,
            top = topRowCy - iconH * 0.5f,
            w = iconW,
            h = iconH,
            pct = pct ?: 0,
            alpha = 1f
        )

        numPaint.color = colors.primary
        numPaint.textAlign = Paint.Align.LEFT
        val pctY = topRowCy - (numPaint.descent() + numPaint.ascent()) * 0.5f
        canvas.drawText(pctStr, topStartX + iconW + gap1, pctY, numPaint)

        koTextPaint.color = colors.secondary
        koTextPaint.textAlign = Paint.Align.LEFT
        val rngY = topRowCy - (koTextPaint.descent() + koTextPaint.ascent()) * 0.5f
        canvas.drawText(rangeStr, topStartX + iconW + gap1 + pctW + gap2, rngY, koTextPaint)

        // Bottom: Regen + HOLD (green outline pill when ACTIVE, plain muted text when STANDBY/OFF)
        val isHoldActive = ev.autoHold == AutoHoldState.ACTIVE
        val holdColor = when (ev.autoHold) {
            AutoHoldState.ACTIVE -> colors.activeGreen
            AutoHoldState.STANDBY -> colors.secondary
            AutoHoldState.OFF -> colors.inactiveLane
        }

        val badgeW = 66f * u
        val badgeH = 30f * u

        if (showRegen) {
            val regenLabel = ev.regenLabel()
            koBoldPaint.textSize = 21f * u
            val regenW = 28f * u + koBoldPaint.measureText(regenLabel)
            val gap = 18f * u
            val botStartX = cx - (regenW + gap + badgeW) * 0.5f

            drawRegenIcon(canvas, botStartX + 11f * u, botRowCy, 11.5f * u, colors.secondary)
            koBoldPaint.color = colors.secondary
            koBoldPaint.textAlign = Paint.Align.LEFT
            val regenY = botRowCy - (koBoldPaint.descent() + koBoldPaint.ascent()) * 0.5f
            canvas.drawText(regenLabel, botStartX + 28f * u, regenY, koBoldPaint)

            drawHoldBadge(canvas, botStartX + regenW + gap, botRowCy - badgeH * 0.5f, badgeW, badgeH, isHoldActive, holdColor, u)
        } else {
            drawHoldBadge(canvas, cx - badgeW * 0.5f, botRowCy - badgeH * 0.5f, badgeW, badgeH, isHoldActive, holdColor, u)
        }
    }

    private fun drawHoldBadge(
        canvas: Canvas,
        left: Float,
        top: Float,
        w: Float,
        h: Float,
        active: Boolean,
        color: Int,
        u: Float
    ) {
        rectA.set(left, top, left + w, top + h)
        if (active) {
            fillPaint.color = HudColorPalette.withAlpha(color, 26)
            canvas.drawRoundRect(rectA, 6f * u, 6f * u, fillPaint)
            strokePaint.color = color
            strokePaint.strokeWidth = 2.0f * u
            canvas.drawRoundRect(rectA, 6f * u, 6f * u, strokePaint)
        }
        koBoldPaint.textSize = 18f * u
        koBoldPaint.color = color
        koBoldPaint.textAlign = Paint.Align.CENTER
        val holdY = rectA.centerY() - (koBoldPaint.descent() + koBoldPaint.ascent()) * 0.5f
        canvas.drawText("HOLD", rectA.centerX(), holdY, koBoldPaint)
    }

    // =========================================================================
    // Scene 2 & 3: Navigation TBT (Center + Right)
    // =========================================================================

    private fun drawCenterTbtNav(
        canvas: Canvas,
        nav: TbtNavInfo,
        speedKmh: Int,
        ttcSec: Int,
        colL: Float,
        colR: Float,
        rowCy: Float,
        infoRowY: Float,
        u: Float
    ) {
        val cx = (colL + colR) * 0.5f
        val maxW = (colR - colL) - 10f * u
        val resolved = ManeuverResolver.resolve(nav)

        // Main TBT Arrow (82dp) + distance value + inline unit
        val arrowSize = 82f * u
        val distM = nav.distanceM.coerceAtLeast(0)
        val navKey = "${nav.direction.name}|${nav.tbtEv}|${nav.tbtSide}|${nav.crossroadName}"
        val (rawImminent, barMaxDistM) = computeTbtImminent(speedKmh, distM, ttcSec)
        val isImminent: Boolean
        if (distM <= 0) {
            lastImminentKey = ""
            lastImminentDistM = -1
            isImminent = false
        } else {
            val heldImminent = (navKey == lastImminentKey && lastImminentDistM > 0 && distM <= lastImminentDistM + 120)
            isImminent = rawImminent || heldImminent
            if (isImminent) {
                lastImminentKey = navKey
                lastImminentDistM = distM
            } else if (navKey != lastImminentKey) {
                lastImminentKey = ""
                lastImminentDistM = -1
            }
        }
        val useAmber = isImminent || resolved.isCautionAccent
        val arrowColor = if (useAmber) colors.cautionAmber else colors.primary
        val distColor = if (useAmber) colors.cautionAmber else colors.accent
        val (distNum, distUnit) = splitDistanceParts(distM)

        numPaint.textSize = 62f * u
        val numW = numPaint.measureText(distNum)
        koBoldPaint.textSize = 28f * u
        val unitW = koBoldPaint.measureText(distUnit)
        val gap1 = 10f * u
        val gap2 = 6f * u
        val totalW = arrowSize + gap1 + numW + gap2 + unitW
        val startX = cx - totalW * 0.5f

        drawManeuverIcon(canvas, nav, resolved, startX + arrowSize * 0.5f, rowCy, arrowSize, arrowColor)

        // Restore numPaint/koBoldPaint textSize after icon helpers (e.g., roundabout exit number)
        numPaint.textSize = 62f * u
        koBoldPaint.textSize = 28f * u

        val textStartX = startX + arrowSize + gap1
        val baselineY = rowCy + 20f * u
        numPaint.color = distColor
        numPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(distNum, textStartX, baselineY, numPaint)

        koBoldPaint.color = distColor
        koBoldPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(distUnit, textStartX + numW + gap2, baselineY - 2f * u, koBoldPaint)

        // Thin remaining-distance gauge bar when within dynamic TTC distance (floor 300m)
        if (distM in 1..barMaxDistM) {
            val barW = (numW + gap2 + unitW).coerceAtLeast(88f * u)
            val barH = 4.5f * u
            val barT = baselineY + 9f * u
            rectA.set(textStartX, barT, textStartX + barW, barT + barH)
            fillPaint.color = HudColorPalette.withAlpha(colors.divider, 210)
            canvas.drawRoundRect(rectA, barH * 0.5f, barH * 0.5f, fillPaint)
            val frac = (distM.toFloat() / barMaxDistM.toFloat()).coerceIn(0.03f, 1f)
            rectB.set(textStartX, barT, textStartX + barW * frac, barT + barH)
            fillPaint.color = distColor
            canvas.drawRoundRect(rectB, barH * 0.5f, barH * 0.5f, fillPaint)
        }

        // Optional compact pill badge for facility / special transport (clear of 300m gauge bar)
        var roadCenterY = infoRowY
        if (resolved.badgeText.isNotEmpty()) {
            val badgeColor = if (resolved.isCautionAccent) colors.cautionAmber else colors.accent
            koBoldPaint.textSize = 14.5f * u
            val bw = koBoldPaint.measureText(resolved.badgeText) + 18f * u
            val bh = 22f * u
            val badgeCy = infoRowY - 12f * u
            rectA.set(cx - bw * 0.5f, badgeCy - bh * 0.5f, cx + bw * 0.5f, badgeCy + bh * 0.5f)
            fillPaint.color = HudColorPalette.withAlpha(badgeColor, 34)
            canvas.drawRoundRect(rectA, bh * 0.5f, bh * 0.5f, fillPaint)
            strokePaint.color = badgeColor
            strokePaint.strokeWidth = 1.6f * u
            canvas.drawRoundRect(rectA, bh * 0.5f, bh * 0.5f, strokePaint)
            koBoldPaint.color = badgeColor
            koBoldPaint.textAlign = Paint.Align.CENTER
            val by = rectA.centerY() - (koBoldPaint.descent() + koBoldPaint.ascent()) * 0.5f
            canvas.drawText(resolved.badgeText, cx, by, koBoldPaint)
            roadCenterY = infoRowY + 22f * u
        }

        // Crossroad / road name below (1-line concise <=10 chars)
        val conciseRoad = truncateRoadLabel(nav.crossroadName, 10)
        if (conciseRoad.isNotEmpty()) {
            koBoldPaint.textSize = 28f * u
            koBoldPaint.color = colors.primary
            koBoldPaint.textAlign = Paint.Align.CENTER
            val label = TextUtils.ellipsize(conciseRoad, koBoldPaint, maxW, TextUtils.TruncateAt.END).toString()
            val lblY = roadCenterY - (koBoldPaint.descent() + koBoldPaint.ascent()) * 0.5f
            canvas.drawText(label, cx, lblY, koBoldPaint)
        }

        // Secondary (Next) Turn + Distance compact row directly below primary TBT
        if (nav.nextDir != TbtDirection.NONE) {
            val nextCy = roadCenterY + (if (conciseRoad.isNotEmpty()) 36f * u else 10f * u)
            val iconS = 28f * u
            val nextDistLabel = if (nav.nextDistM > 0) "다음 ${formatCompactDist(nav.nextDistM)}" else "다음"
            koBoldPaint.textSize = 18.5f * u
            val nextTxtW = koBoldPaint.measureText(nextDistLabel)
            val hasThird = nav.thirdDir != TbtDirection.NONE
            val thirdDistLabel = if (hasThird && nav.thirdDistM > 0) formatCompactDist(nav.thirdDistM) else ""
            val thirdExtraW = if (hasThird) {
                40f * u + (if (thirdDistLabel.isNotEmpty()) koBoldPaint.measureText(thirdDistLabel) + 6f * u else 0f)
            } else {
                0f
            }
            val pillW = (iconS + 8f * u + nextTxtW + thirdExtraW + 22f * u).coerceAtMost(maxW)
            val pillH = 30f * u
            rectA.set(cx - pillW * 0.5f, nextCy - pillH * 0.5f, cx + pillW * 0.5f, nextCy + pillH * 0.5f)
            fillPaint.color = HudColorPalette.withAlpha(colors.divider, 130)
            canvas.drawRoundRect(rectA, pillH * 0.5f, pillH * 0.5f, fillPaint)
            strokePaint.color = HudColorPalette.withAlpha(colors.secondary, 150)
            strokePaint.strokeWidth = 1.6f * u
            canvas.drawRoundRect(rectA, pillH * 0.5f, pillH * 0.5f, strokePaint)

            var nx = rectA.left + 11f * u
            drawTbtArrow(canvas, nav.nextDir, nx + iconS * 0.5f, nextCy, iconS, colors.secondary)
            nx += iconS + 6f * u
            koBoldPaint.textSize = 18.5f * u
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
        val ringCy = cy + s * 0.02f
        val sw = (s * 0.11f).coerceAtLeast(2.4f)
        val dimColor = HudColorPalette.withAlpha(colors.secondary, 95)

        canvas.save()
        if (isCw) {
            canvas.scale(-1f, 1f, cx, cy)
        }

        // Entry stem from bottom (6 o'clock) into the ring
        strokePaint.color = color
        strokePaint.strokeWidth = sw
        canvas.drawLine(cx, cy + s * 0.44f, cx, ringCy + ringR, strokePaint)

        // Base dim CCW ring
        strokePaint.color = dimColor
        strokePaint.strokeWidth = sw
        canvas.drawCircle(cx, ringCy, ringR, strokePaint)

        when {
            effAngle > 0 -> {
                val sweep = -effAngle.coerceIn(1, 360).toFloat()
                rectA.set(cx - ringR, ringCy - ringR, cx + ringR, ringCy + ringR)
                strokePaint.color = color
                strokePaint.strokeWidth = sw
                canvas.drawArc(rectA, 90f, sweep, false, strokePaint)

                val exitDeg = 90f - effAngle
                val exitRad = Math.toRadians(exitDeg.toDouble())
                val cosA = Math.cos(exitRad).toFloat()
                val sinA = Math.sin(exitRad).toFloat()
                val x1 = cx + cosA * ringR
                val y1 = ringCy + sinA * ringR
                val x2 = cx + cosA * (ringR + s * 0.19f)
                val y2 = ringCy + sinA * (ringR + s * 0.19f)
                canvas.drawLine(x1, y1, x2, y2, strokePaint)
                fillPaint.color = color
                drawArrowHead(canvas, cx + cosA * (ringR + s * 0.25f), ringCy + sinA * (ringR + s * 0.25f), exitDeg + 90f, s * 0.20f)
            }
            nav.roundaboutExit > 0 -> {
                strokePaint.color = color
                strokePaint.strokeWidth = sw
                canvas.drawCircle(cx, ringCy, ringR, strokePaint)
                canvas.restore()

                numPaint.textSize = s * 0.34f
                numPaint.color = color
                numPaint.textAlign = Paint.Align.CENTER
                val ty = ringCy - (numPaint.descent() + numPaint.ascent()) * 0.5f
                canvas.drawText(nav.roundaboutExit.toString(), cx, ty, numPaint)
                return
            }
            else -> {
                rectA.set(cx - ringR, ringCy - ringR, cx + ringR, ringCy + ringR)
                strokePaint.color = color
                strokePaint.strokeWidth = sw
                canvas.drawArc(rectA, 90f, -240f, false, strokePaint)
                fillPaint.color = color
                drawArrowHead(canvas, cx, ringCy - ringR - s * 0.08f, -90f, s * 0.18f)
            }
        }
        canvas.restore()
    }

    /** Depart: starting node + bold straight-up arrow */
    private fun drawDepartIcon(canvas: Canvas, cx: Float, cy: Float, s: Float, color: Int) {
        val sw = (s * 0.13f).coerceAtLeast(2.4f)
        fillPaint.color = color
        strokePaint.color = color
        strokePaint.strokeWidth = sw
        canvas.drawCircle(cx, cy + s * 0.30f, s * 0.10f, fillPaint)
        canvas.drawLine(cx, cy + s * 0.24f, cx, cy - s * 0.20f, strokePaint)
        drawArrowHead(canvas, cx, cy - s * 0.40f, 0f, s * 0.25f)
    }

    /** Sharp turn (135° acute bend — clearly sharper than 90° TURN) */
    private fun drawSharpTurnIcon(canvas: Canvas, cx: Float, cy: Float, s: Float, isLeft: Boolean, color: Int) {
        val dir = if (isLeft) -1f else 1f
        val sw = (s * 0.14f).coerceAtLeast(2.6f)
        strokePaint.color = color
        strokePaint.strokeWidth = sw
        fillPaint.color = color
        path.reset()
        path.moveTo(cx - dir * s * 0.18f, cy + s * 0.38f)
        path.lineTo(cx - dir * s * 0.18f, cy - s * 0.16f)
        path.quadTo(cx - dir * s * 0.18f, cy - s * 0.40f, cx + dir * s * 0.06f, cy - s * 0.18f)
        path.lineTo(cx + dir * s * 0.28f, cy + s * 0.10f)
        canvas.drawPath(path, strokePaint)
        drawArrowHead(canvas, cx + dir * s * 0.38f, cy + s * 0.23f, dir * 135f, s * 0.25f)
    }

    /** On-ramp: dimmed vertical mainline + bright diagonal merging-in arrow from side */
    private fun drawOnRampIcon(canvas: Canvas, cx: Float, cy: Float, s: Float, isLeft: Boolean, color: Int) {
        val dir = if (isLeft) -1f else 1f
        val mainX = cx - dir * s * 0.14f
        val dimMain = HudColorPalette.withAlpha(colors.secondary, 108)

        strokePaint.color = dimMain
        strokePaint.strokeWidth = (s * 0.11f).coerceAtLeast(2.2f)
        canvas.drawLine(mainX, cy + s * 0.38f, mainX, cy - s * 0.28f, strokePaint)

        strokePaint.color = color
        strokePaint.strokeWidth = (s * 0.14f).coerceAtLeast(2.6f)
        path.reset()
        path.moveTo(cx + dir * s * 0.34f, cy + s * 0.38f)
        path.lineTo(mainX, cy - s * 0.02f)
        path.lineTo(mainX, cy - s * 0.24f)
        canvas.drawPath(path, strokePaint)
        fillPaint.color = color
        drawArrowHead(canvas, mainX, cy - s * 0.40f, 0f, s * 0.23f)
    }

    /** Off-ramp: dimmed straight mainline + bright 45° diagonal exit arrow */
    private fun drawOffRampIcon(canvas: Canvas, cx: Float, cy: Float, s: Float, isLeft: Boolean, color: Int) {
        val dir = if (isLeft) -1f else 1f
        val swMain = (s * 0.11f).coerceAtLeast(2.2f)
        val swExit = (s * 0.14f).coerceAtLeast(2.6f)
        val dimMain = HudColorPalette.withAlpha(colors.secondary, 108)
        val stemX = cx - dir * s * 0.14f

        strokePaint.color = dimMain
        strokePaint.strokeWidth = swMain
        canvas.drawLine(stemX, cy + s * 0.38f, stemX, cy - s * 0.24f, strokePaint)
        fillPaint.color = dimMain
        drawArrowHead(canvas, stemX, cy - s * 0.38f, 0f, s * 0.16f)

        strokePaint.color = color
        strokePaint.strokeWidth = swExit
        path.reset()
        path.moveTo(stemX, cy + s * 0.38f)
        path.lineTo(stemX, cy + s * 0.08f)
        path.quadTo(stemX, cy - s * 0.06f, stemX + dir * s * 0.16f, cy - s * 0.18f)
        path.lineTo(stemX + dir * s * 0.34f, cy - s * 0.32f)
        canvas.drawPath(path, strokePaint)
        fillPaint.color = color
        drawArrowHead(canvas, stemX + dir * s * 0.44f, cy - s * 0.40f, dir * 48f, s * 0.23f)
    }

    /** Fork / Keep: symmetric Y-split with dimmed alternate branch + bright 45° taken branch */
    private fun drawForkIcon(canvas: Canvas, cx: Float, cy: Float, s: Float, isLeft: Boolean, color: Int) {
        val dir = if (isLeft) -1f else 1f
        val swAlt = (s * 0.11f).coerceAtLeast(2.2f)
        val swAct = (s * 0.14f).coerceAtLeast(2.6f)
        val dimAlt = HudColorPalette.withAlpha(colors.secondary, 108)

        strokePaint.color = dimAlt
        strokePaint.strokeWidth = swAlt
        path.reset()
        path.moveTo(cx, cy + s * 0.38f)
        path.lineTo(cx, cy + s * 0.04f)
        path.lineTo(cx - dir * s * 0.28f, cy - s * 0.24f)
        canvas.drawPath(path, strokePaint)
        fillPaint.color = dimAlt
        drawArrowHead(canvas, cx - dir * s * 0.36f, cy - s * 0.33f, -dir * 45f, s * 0.17f)

        strokePaint.color = color
        strokePaint.strokeWidth = swAct
        path.reset()
        path.moveTo(cx, cy + s * 0.38f)
        path.lineTo(cx, cy + s * 0.04f)
        path.lineTo(cx + dir * s * 0.30f, cy - s * 0.26f)
        canvas.drawPath(path, strokePaint)
        fillPaint.color = color
        drawArrowHead(canvas, cx + dir * s * 0.39f, cy - s * 0.36f, dir * 45f, s * 0.23f)
    }

    /** Merge: dimmed alternate stream converging into bright single upward arrow */
    private fun drawMergeIcon(canvas: Canvas, cx: Float, cy: Float, s: Float, fromLeft: Boolean, color: Int) {
        val dir = if (fromLeft) -1f else 1f
        val dimLane = HudColorPalette.withAlpha(colors.secondary, 108)

        strokePaint.color = dimLane
        strokePaint.strokeWidth = (s * 0.105f).coerceAtLeast(2.2f)
        path.reset()
        path.moveTo(cx - dir * s * 0.26f, cy + s * 0.36f)
        path.lineTo(cx, cy + s * 0.04f)
        canvas.drawPath(path, strokePaint)

        strokePaint.color = color
        strokePaint.strokeWidth = (s * 0.14f).coerceAtLeast(2.6f)
        path.reset()
        path.moveTo(cx + dir * s * 0.26f, cy + s * 0.36f)
        path.lineTo(cx, cy + s * 0.04f)
        path.lineTo(cx, cy - s * 0.22f)
        canvas.drawPath(path, strokePaint)
        fillPaint.color = color
        drawArrowHead(canvas, cx, cy - s * 0.39f, 0f, s * 0.24f)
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
        // Twin waves
        for (wy in floatArrayOf(cy + s * 0.30f, cy + s * 0.40f)) {
            path.reset()
            path.moveTo(cx - s * 0.36f, wy)
            path.quadTo(cx - s * 0.18f, wy - s * 0.06f, cx, wy)
            path.quadTo(cx + s * 0.18f, wy + s * 0.06f, cx + s * 0.36f, wy)
            canvas.drawPath(path, strokePaint)
        }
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
        colL: Float,
        colR: Float,
        topRowCy: Float,
        infoRowY: Float,
        u: Float
    ) {
        val cx = (colL + colR) * 0.5f
        val availW = (colR - colL) - 8f * u

        // Large clean lane guidance arrows (auto-hidden when empty, no extra underline bars)
        if (nav.lanes.isNotEmpty()) {
            drawLanesRow(canvas, nav.lanes, cx, topRowCy, availW, u)
        }

        // Bottom: ETA · Remaining distance (keep 1 decimal for km >= 10, e.g., 12.4 km)
        val etaParts = ArrayList<String>(2)
        if (nav.etaText.isNotEmpty()) etaParts.add(nav.etaText)
        if (nav.totalRemainDistM > 0) etaParts.add(formatRemainDist(nav.totalRemainDistM))
        if (etaParts.isNotEmpty()) {
            koTextPaint.textSize = 22f * u
            koTextPaint.color = colors.secondary
            koTextPaint.textAlign = Paint.Align.CENTER
            val txt = TextUtils.ellipsize(
                etaParts.joinToString(" · "),
                koTextPaint,
                availW,
                TextUtils.TruncateAt.END
            ).toString()
            val etaY = infoRowY - (koTextPaint.descent() + koTextPaint.ascent()) * 0.5f
            canvas.drawText(txt, cx, etaY, koTextPaint)
        }
    }

    private fun drawLanesRow(
        canvas: Canvas,
        lanes: List<LaneInfo>,
        cx: Float,
        cy: Float,
        availW: Float,
        u: Float
    ) {
        val count = lanes.size.coerceAtMost(7)
        val laneW = (availW / count).coerceAtMost(50f * u)
        val totalW = laneW * count
        val startX = cx - totalW * 0.5f
        val arrowS = 44f * u

        val anyRec = lanes.any { it.recommended }
        for (i in 0 until count) {
            val lane = lanes[i]
            val lcx = startX + laneW * (i + 0.5f)
            // High-contrast UX: recommended = pure white + fluorescent green underline; non-recommended = muted 38%
            // If no lane is flagged recommended, render all lanes clearly in bright secondary so guidance is always readable.
            val highlighted = lane.recommended || !anyRec
            val color = if (highlighted) colors.primary else HudColorPalette.withAlpha(colors.inactiveLane, 98)
            val primaryDir = lane.dirs.firstOrNull().orEmpty()
            val tbtDir = when (primaryDir) {
                "LEFT" -> TbtDirection.LEFT
                "SLIGHT_LEFT" -> TbtDirection.SLIGHT_LEFT
                "RIGHT" -> TbtDirection.RIGHT
                "SLIGHT_RIGHT" -> TbtDirection.SLIGHT_RIGHT
                "UTURN", "UTURN_LEFT" -> TbtDirection.UTURN_LEFT
                else -> TbtDirection.STRAIGHT
            }
            drawTbtArrow(canvas, tbtDir, lcx, cy, arrowS, color)
            if (lane.dirs.size > 1) {
                val secDir = when (lane.dirs[1]) {
                    "LEFT" -> TbtDirection.LEFT
                    "RIGHT" -> TbtDirection.RIGHT
                    else -> TbtDirection.STRAIGHT
                }
                drawTbtArrow(canvas, secDir, lcx + 7f * u, cy + 2f * u, arrowS * 0.72f, color)
            }
            if (lane.recommended) {
                fillPaint.color = colors.activeGreen
                rectA.set(lcx - laneW * 0.36f, cy + arrowS * 0.55f, lcx + laneW * 0.36f, cy + arrowS * 0.55f + 5.2f * u)
                canvas.drawRoundRect(rectA, 2.6f * u, 2.6f * u, fillPaint)
            }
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
        val carW = 66f * u
        val carH = 132f * u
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
            drawConcentricArcZone(canvas, cx, top + 26f * u, 244f, 52f, 2, pdw.frontCenter, 48f * u, 13f * u, u)
        }

        // Rear-left tiered danger/caution arcs (matching mockup 4: red inner + amber outer)
        if (pdw.rearLeft != PdwZoneLevel.NONE) {
            val arcCy = bottom - 32f * u
            val baseR = 48f * u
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
            drawConcentricArcZone(canvas, cx, bottom - 32f * u, 70f, 40f, rings, pdw.rearCenter, 52f * u, 13f * u, u)
        }

        // Rear-right 3-ring amber/status arcs
        if (pdw.rearRight != PdwZoneLevel.NONE) {
            val rings = when (pdw.rearRight) {
                PdwZoneLevel.SAFE_GREEN -> 3
                PdwZoneLevel.CAUTION_AMBER -> 3
                PdwZoneLevel.DANGER_RED -> 2
                PdwZoneLevel.NONE -> 0
            }
            drawConcentricArcZone(canvas, cx, bottom - 32f * u, 22f, 36f, rings, pdw.rearRight, 48f * u, 13f * u, u)
        }

        // Minimum distance readout ("35 cm")
        if (pdw.minDistanceCm > 0) {
            val minColor = when {
                pdw.minDistanceCm <= 45 -> colors.dangerRed
                pdw.minDistanceCm <= 90 -> colors.cautionAmber
                else -> colors.activeGreen
            }
            numPaint.textSize = 26f * u
            numPaint.color = minColor
            numPaint.textAlign = Paint.Align.CENTER
            canvas.drawText("${pdw.minDistanceCm} cm", cx, bottom + 50f * u, numPaint)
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
        val labels = arrayOf("주행 거리", "소요 시간", "평균 전비", "소모 배터리")
        val values = arrayOf(
            "%.1f".format(s.distanceKm),
            "${s.durationMin}",
            "%.1f".format(s.avgEfficiencyKmPerKwh),
            if (s.consumedBatteryPct > 0) "-${s.consumedBatteryPct}" else "0"
        )
        val units = arrayOf(" km", " 분", " km/kWh", " %")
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
            numPaint.textSize = 46f * u
            val valW = numPaint.measureText(values[i])
            koTextPaint.textSize = 19f * u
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

            koTextPaint.textSize = 19f * u
            koTextPaint.color = HudColorPalette.scaleAlpha(colors.secondary, alpha)
            koTextPaint.textAlign = Paint.Align.CENTER
            canvas.drawText(labels[i], colCx, rowBaseY + 34f * u, koTextPaint)
        }

        // Bottom horizontal divider + mini battery icon + "72% · 226 km"
        val divY = safeT + safeH * 0.80f
        canvas.drawLine(cx - safeW * 0.14f, divY, cx + safeW * 0.14f, divY, strokePaint)

        val botY = safeT + safeH * 0.93f
        val remText = "${s.remainingBatteryPct}% · ${s.remainingRangeKm} km"
        numPaint.textSize = 22f * u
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

        // Right-column dark rounded media popup card (3~5s transient)
        if (state.mediaPopup.visible && state.mediaPopup.alpha > 0.01f) {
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
        val cardL = colL + 10f * u
        val cardR = colR + 14f * u
        val cardH = 54f * u
        // Anchor media card cleanly below lane guidance & ETA above the bottom EV/ADAS bar
        val cardCy = safeB - cardH * 0.5f - 3f * u
        rectA.set(cardL, cardCy - cardH * 0.5f, cardR, cardCy + cardH * 0.5f)

        fillPaint.color = HudColorPalette.scaleAlpha(colors.popupBg, alpha)
        canvas.drawRoundRect(rectA, 12f * u, 12f * u, fillPaint)
        strokePaint.color = HudColorPalette.scaleAlpha(colors.popupBorder, alpha)
        strokePaint.strokeWidth = 1.6f * u
        canvas.drawRoundRect(rectA, 12f * u, 12f * u, strokePaint)

        val artS = 42f * u
        val artL = cardL + 10f * u
        val artT = cardCy - artS * 0.5f
        rectB.set(artL, artT, artL + artS, artT + artS)
        val bmp = media.artwork
        if (bmp != null && !bmp.isRecycled) {
            canvas.save()
            clipPath.reset()
            clipPath.addRoundRect(rectB, 8f * u, 8f * u, Path.Direction.CW)
            canvas.clipPath(clipPath)
            bitmapPaint.alpha = (alpha * 255).toInt()
            canvas.drawBitmap(bmp, null, rectB, bitmapPaint)
            bitmapPaint.alpha = 255
            canvas.restore()
        } else {
            fillPaint.color = HudColorPalette.scaleAlpha(colors.divider, alpha)
            canvas.drawRoundRect(rectB, 8f * u, 8f * u, fillPaint)
        }

        val textX = artL + artS + 10f * u
        val maxW = (cardR - 10f * u - textX).coerceAtLeast(40f * u)

        koBoldPaint.textSize = 15.5f * u
        koBoldPaint.color = HudColorPalette.scaleAlpha(colors.primary, alpha)
        koBoldPaint.textAlign = Paint.Align.LEFT
        val title = TextUtils.ellipsize(media.title, koBoldPaint, maxW, TextUtils.TruncateAt.END).toString()
        canvas.drawText(title, textX, cardCy - 3f * u, koBoldPaint)

        koTextPaint.textSize = 13f * u
        koTextPaint.color = HudColorPalette.scaleAlpha(colors.secondary, alpha)
        koTextPaint.textAlign = Paint.Align.LEFT
        val artist = TextUtils.ellipsize(media.artist, koTextPaint, maxW, TextUtils.TruncateAt.END).toString()
        canvas.drawText(artist, textX, cardCy + 16f * u, koTextPaint)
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

        fillPaint.color = HudColorPalette.scaleAlpha(colors.popupBg, alpha)
        canvas.drawRoundRect(rectA, pillH * 0.5f, pillH * 0.5f, fillPaint)
        strokePaint.color = HudColorPalette.scaleAlpha(colors.activeGreen, alpha)
        strokePaint.strokeWidth = 2.2f * u
        canvas.drawRoundRect(rectA, pillH * 0.5f, pillH * 0.5f, strokePaint)

        koBoldPaint.color = HudColorPalette.scaleAlpha(colors.primary, alpha)
        koBoldPaint.textAlign = Paint.Align.CENTER
        val ty = rectA.centerY() - (koBoldPaint.descent() + koBoldPaint.ascent()) * 0.5f
        canvas.drawText(text, cx, ty, koBoldPaint)
    }

    // =========================================================================
    // Crisp Vector Icons matching Reference Mockups
    // =========================================================================

    private fun drawTbtArrow(canvas: Canvas, dir: TbtDirection, cx: Float, cy: Float, s: Float, color: Int) {
        val sw = (s * 0.175f).coerceAtLeast(3.0f) // ~20% bolder stroke for windshield reflection
        strokePaint.color = color
        strokePaint.strokeWidth = sw
        fillPaint.color = color
        val r = s * 0.36f

        path.reset()
        when (dir) {
            TbtDirection.STRAIGHT, TbtDirection.NONE -> {
                canvas.drawLine(cx, cy + r, cx, cy - r * 0.42f, strokePaint)
                drawArrowHead(canvas, cx, cy - r * 0.96f, 0f, s * 0.27f)
            }
            TbtDirection.LEFT, TbtDirection.SHARP_LEFT -> {
                path.moveTo(cx + r * 0.34f, cy + r)
                path.lineTo(cx + r * 0.34f, cy - r * 0.05f)
                path.quadTo(cx + r * 0.34f, cy - r * 0.42f, cx, cy - r * 0.42f)
                path.lineTo(cx - r * 0.42f, cy - r * 0.42f)
                canvas.drawPath(path, strokePaint)
                drawArrowHead(canvas, cx - r * 0.96f, cy - r * 0.42f, -90f, s * 0.27f)
            }
            TbtDirection.RIGHT, TbtDirection.SHARP_RIGHT -> {
                path.moveTo(cx - r * 0.34f, cy + r)
                path.lineTo(cx - r * 0.34f, cy - r * 0.05f)
                path.quadTo(cx - r * 0.34f, cy - r * 0.42f, cx, cy - r * 0.42f)
                path.lineTo(cx + r * 0.42f, cy - r * 0.42f)
                canvas.drawPath(path, strokePaint)
                drawArrowHead(canvas, cx + r * 0.96f, cy - r * 0.42f, 90f, s * 0.27f)
            }
            TbtDirection.SLIGHT_LEFT -> {
                path.moveTo(cx + r * 0.28f, cy + r)
                path.lineTo(cx + r * 0.28f, cy + r * 0.1f)
                path.lineTo(cx - r * 0.42f, cy - r * 0.52f)
                canvas.drawPath(path, strokePaint)
                drawArrowHead(canvas, cx - r * 0.72f, cy - r * 0.82f, -45f, s * 0.26f)
            }
            TbtDirection.SLIGHT_RIGHT -> {
                path.moveTo(cx - r * 0.28f, cy + r)
                path.lineTo(cx - r * 0.28f, cy + r * 0.1f)
                path.lineTo(cx + r * 0.42f, cy - r * 0.52f)
                canvas.drawPath(path, strokePaint)
                drawArrowHead(canvas, cx + r * 0.72f, cy - r * 0.82f, 45f, s * 0.26f)
            }
            TbtDirection.UTURN_LEFT, TbtDirection.UTURN_RIGHT -> {
                val sign = if (dir == TbtDirection.UTURN_RIGHT) -1f else 1f
                path.moveTo(cx + sign * r * 0.45f, cy + r)
                path.lineTo(cx + sign * r * 0.45f, cy - r * 0.25f)
                path.arcTo(
                    cx - r * 0.45f, cy - r * 0.85f,
                    cx + r * 0.45f, cy + r * 0.05f,
                    if (sign > 0) 0f else 180f,
                    if (sign > 0) -180f else 180f,
                    false
                )
                path.lineTo(cx - sign * r * 0.45f, cy + r * 0.35f)
                canvas.drawPath(path, strokePaint)
                drawArrowHead(canvas, cx - sign * r * 0.45f, cy + r * 0.78f, 180f, s * 0.26f)
            }
            TbtDirection.ROUNDABOUT -> {
                canvas.drawCircle(cx, cy, r * 0.58f, strokePaint)
                drawArrowHead(canvas, cx, cy - r * 0.92f, 0f, s * 0.22f)
            }
            TbtDirection.FERRY_BOAT -> drawFerryBoatIcon(canvas, cx, cy, s, color)
            TbtDirection.FERRY_TRAIN -> drawFerryTrainIcon(canvas, cx, cy, s, color)
            TbtDirection.DEST -> {
                canvas.drawCircle(cx, cy, r * 0.45f, strokePaint)
                canvas.drawCircle(cx, cy, r * 0.20f, fillPaint)
            }
        }
    }

    private fun drawArrowHead(canvas: Canvas, tipX: Float, tipY: Float, angleDeg: Float, size: Float) {
        canvas.save()
        canvas.translate(tipX, tipY)
        canvas.rotate(angleDeg)
        path.reset()
        path.moveTo(0f, 0f)
        path.lineTo(-size * 0.78f, size * 0.96f)
        path.lineTo(size * 0.78f, size * 0.96f)
        path.close()
        canvas.drawPath(path, fillPaint)
        canvas.restore()
    }

    private fun drawTurnSignalArrow(canvas: Canvas, cx: Float, cy: Float, s: Float, isLeft: Boolean, color: Int) {
        val dir = if (isLeft) -1f else 1f
        fillPaint.color = color
        path.reset()
        path.moveTo(cx + dir * s * 0.56f, cy - s * 0.19f)
        path.lineTo(cx - dir * s * 0.04f, cy - s * 0.19f)
        path.lineTo(cx - dir * s * 0.04f, cy - s * 0.48f)
        path.lineTo(cx - dir * s * 0.56f, cy)
        path.lineTo(cx - dir * s * 0.04f, cy + s * 0.48f)
        path.lineTo(cx - dir * s * 0.04f, cy + s * 0.19f)
        path.lineTo(cx + dir * s * 0.56f, cy + s * 0.19f)
        path.close()
        canvas.drawPath(path, fillPaint)
    }

    /** Mounted slanted enforcement camera icon matching mockups 1, 2, 3 */
    private fun drawMountedSpeedCamIcon(canvas: Canvas, cx: Float, cy: Float, s: Float, color: Int) {
        fillPaint.color = color
        strokePaint.color = color
        strokePaint.strokeWidth = s * 0.13f

        // Camera body tilted slightly down-right
        canvas.save()
        canvas.translate(cx - s * 0.05f, cy - s * 0.14f)
        canvas.rotate(-12f)
        rectA.set(-s * 0.45f, -s * 0.24f, s * 0.30f, s * 0.22f)
        canvas.drawRoundRect(rectA, s * 0.08f, s * 0.08f, fillPaint)
        path.reset()
        path.moveTo(s * 0.30f, -s * 0.12f)
        path.lineTo(s * 0.50f, -s * 0.22f)
        path.lineTo(s * 0.50f, s * 0.18f)
        path.lineTo(s * 0.30f, s * 0.10f)
        path.close()
        canvas.drawPath(path, fillPaint)
        canvas.restore()

        // L-shaped pole mount
        canvas.drawLine(cx - s * 0.08f, cy + s * 0.08f, cx - s * 0.08f, cy + s * 0.44f, strokePaint)
        canvas.drawLine(cx - s * 0.42f, cy + s * 0.44f, cx - s * 0.08f, cy + s * 0.44f, strokePaint)
    }

    /** Car silhouette with speedometer arc icon for SCC */
    private fun drawSccCarIcon(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        strokePaint.color = color
        strokePaint.strokeWidth = r * 0.17f
        fillPaint.color = color

        // Upper roof/car arc
        path.reset()
        path.moveTo(cx - r * 0.85f, cy + r * 0.1f)
        path.lineTo(cx - r * 0.55f, cy - r * 0.55f)
        path.lineTo(cx + r * 0.30f, cy - r * 0.55f)
        path.lineTo(cx + r * 0.55f, cy - r * 0.15f)
        canvas.drawPath(path, strokePaint)

        // Speedometer semicircle + needle
        rectA.set(cx - r * 0.65f, cy - r * 0.20f, cx + r * 0.45f, cy + r * 0.85f)
        canvas.drawArc(rectA, 180f, 180f, false, strokePaint)
        canvas.drawLine(cx - r * 0.10f, cy + r * 0.36f, cx + r * 0.22f, cy + r * 0.05f, strokePaint)
        // Small tick mark on top-right
        canvas.drawLine(cx + r * 0.65f, cy - r * 0.45f, cx + r * 0.90f, cy - r * 0.28f, strokePaint)
    }

    /** Steering wheel between lane lines icon for LFA */
    private fun drawLfaWheelIcon(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        strokePaint.color = color
        strokePaint.strokeWidth = r * 0.16f

        // Left & right lane boundary lines
        canvas.drawLine(cx - r * 0.95f, cy - r * 0.72f, cx - r * 1.18f, cy + r * 0.72f, strokePaint)
        canvas.drawLine(cx + r * 0.95f, cy - r * 0.72f, cx + r * 1.18f, cy + r * 0.72f, strokePaint)

        // Steering wheel circle + spokes
        canvas.drawCircle(cx, cy, r * 0.66f, strokePaint)
        canvas.drawLine(cx - r * 0.58f, cy - r * 0.04f, cx + r * 0.58f, cy - r * 0.04f, strokePaint)
        canvas.drawLine(cx, cy - r * 0.04f, cx, cy + r * 0.64f, strokePaint)
    }

    /** Circular arrows with lightning bolt icon for Regen Level */
    private fun drawRegenIcon(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        strokePaint.color = color
        strokePaint.strokeWidth = r * 0.17f
        fillPaint.color = color

        rectA.set(cx - r * 0.85f, cy - r * 0.85f, cx + r * 0.85f, cy + r * 0.85f)
        canvas.drawArc(rectA, -35f, 250f, false, strokePaint)

        // Lightning bolt inside
        path.reset()
        path.moveTo(cx + r * 0.08f, cy - r * 0.48f)
        path.lineTo(cx - r * 0.28f, cy + r * 0.06f)
        path.lineTo(cx + r * 0.04f, cy + r * 0.06f)
        path.lineTo(cx - r * 0.10f, cy + r * 0.50f)
        path.lineTo(cx + r * 0.30f, cy - r * 0.08f)
        path.lineTo(cx - r * 0.02f, cy - r * 0.08f)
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
        val termW = 3.5f
        val bodyR = left + w - termW - 1.5f
        rectA.set(left, top, bodyR, top + h)
        strokePaint.color = HudColorPalette.scaleAlpha(colors.secondary, alpha)
        strokePaint.strokeWidth = 2.0f
        canvas.drawRoundRect(rectA, h * 0.20f, h * 0.20f, strokePaint)

        fillPaint.color = HudColorPalette.scaleAlpha(colors.secondary, alpha)
        rectB.set(bodyR + 1.5f, top + h * 0.28f, left + w, top + h * 0.72f)
        canvas.drawRoundRect(rectB, 1.5f, 1.5f, fillPaint)

        val frac = (pct / 100f).coerceIn(0f, 1f)
        if (frac > 0.02f) {
            val pad = 3.0f
            val fillMaxW = (bodyR - left - pad * 2f).coerceAtLeast(1f)
            fillPaint.color = HudColorPalette.scaleAlpha(
                if (pct <= 15) colors.dangerRed else colors.accent,
                alpha
            )
            rectB.set(left + pad, top + pad, left + pad + fillMaxW * frac, top + h - pad)
            canvas.drawRoundRect(rectB, h * 0.10f, h * 0.10f, fillPaint)
        }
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

    private fun splitDistanceParts(meters: Int): Pair<String, String> =
        formatQuantizedDistanceParts(meters)

    private fun formatCompactDist(meters: Int): String {
        val (n, u) = splitDistanceParts(meters)
        return "$n $u"
    }

    private fun formatRemainDist(meters: Int): String {
        val m = meters.coerceAtLeast(0)
        return if (m >= 1000) {
            "%.1f km".format(m / 1000f)
        } else {
            "$m m"
        }
    }

    companion object {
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
                    val km = m / 1000f
                    (if (km >= 10f) "${km.toInt()}" else "%.1f".format(km)) to "km"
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
