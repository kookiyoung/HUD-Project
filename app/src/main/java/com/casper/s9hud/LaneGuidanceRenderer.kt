package com.casper.s9hud

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface

/**
 * Color-coded road surface guide lines (Korean highway pink / green / sky-blue / orange / yellow).
 */
enum class RoadGuideColor(
    val label: String,
    val dayColor: Int,
    val nightBaseColor: Int
) {
    NONE("", 0, 0),
    PINK("분홍 유도선", 0xFFFF40A8.toInt(), 0xFFFF52B2.toInt()),
    GREEN("녹색 유도선", 0xFF00FF66.toInt(), 0xFF00E676.toInt()),
    SKY("하늘 유도선", 0xFF00E5FF.toInt(), 0xFF29D4FF.toInt()),
    ORANGE("주황 유도선", 0xFFFF9100.toInt(), 0xFFFF9E2C.toInt()),
    YELLOW("노랑 유도선", 0xFFFFEA00.toInt(), 0xFFFFE53B.toInt())
}

object RoadGuideColorResolver {
    fun resolve(explicitToken: String?, roadText: String?): RoadGuideColor {
        val tok = explicitToken?.trim()?.uppercase().orEmpty()
        if (tok.isNotEmpty()) {
            when (tok) {
                "PINK", "MAGENTA", "HOTPINK" -> return RoadGuideColor.PINK
                "GREEN", "LIME" -> return RoadGuideColor.GREEN
                "SKY", "SKY_BLUE", "CYAN", "BLUE", "AQUA" -> return RoadGuideColor.SKY
                "ORANGE" -> return RoadGuideColor.ORANGE
                "YELLOW" -> return RoadGuideColor.YELLOW
            }
        }
        val text = roadText?.trim().orEmpty()
        if (text.isEmpty()) return RoadGuideColor.NONE
        val lower = text.lowercase()
        val hasGuideWord = text.contains("유도선") || text.contains("주행선") || text.contains("라인") ||
            text.contains("유도")

        return when {
            text.contains("분홍") || text.contains("핑크") || lower.contains("pink") -> RoadGuideColor.PINK
            text.contains("연두색") || text.contains("초록색") || text.contains("녹색선") ||
                text.contains("녹색 유도") || text.contains("녹색유도") ||
                text.contains("연두 유도") || text.contains("초록 유도") ||
                (hasGuideWord && (text.contains("녹색") || text.contains("연두") || text.contains("초록"))) -> RoadGuideColor.GREEN
            text.contains("하늘색") || text.contains("파란색") || text.contains("파랑색") ||
                text.contains("청색선") || text.contains("청색 유도") ||
                text.contains("하늘 유도") || text.contains("파랑 유도") ||
                (hasGuideWord && (text.contains("하늘") || text.contains("파란") || text.contains("파랑") || text.contains("청색"))) -> RoadGuideColor.SKY
            text.contains("주황색") || text.contains("오렌지색") || text.contains("주황 유도") -> RoadGuideColor.ORANGE
            text.contains("노란색") || text.contains("노랑색") || text.contains("황색 유도") || text.contains("노랑 유도") -> RoadGuideColor.YELLOW
            else -> RoadGuideColor.NONE
        }
    }

    fun resolveDisplayColor(guideColor: RoadGuideColor, nightBlend: Float, nightRatio: Float): Int {
        if (guideColor == RoadGuideColor.NONE) return 0
        val nightScaled = HudColorPalette.scaleRgb(guideColor.nightBaseColor, nightRatio.coerceIn(0.45f, 0.90f))
        return HudColorPalette.lerpColor(guideColor.dayColor, nightScaled, nightBlend)
    }
}

/**
 * Pure Kotlin maneuver-to-lane-preset matcher (100% JUnit testable, zero Android deps).
 * Combines AA maneuver type, recommended lane positions, and remaining distance to show
 * the 30-degree low-angle 2.5D lane carpet and curved ramp/fork presets only near intersections.
 */
enum class LaneVisualPreset {
    PERSPECTIVE_CARPET,
    EXIT_RIGHT_CURVE,
    EXIT_LEFT_CURVE,
    MERGE_RIGHT,
    MERGE_LEFT
}

data class LaneVisualPlan(
    val preset: LaneVisualPreset,
    val exitStage: Int,
    val progressFraction: Float,
    val isImminentAmber: Boolean,
    val activeLaneIndices: List<Int>,
    val guideColor: RoadGuideColor = RoadGuideColor.NONE
)

object LanePresetMatcher {
    const val EXIT_PRESET_MAX_DIST_M = 400
    const val LANE_CARPET_MAX_DIST_M = 500

    fun shouldShow(nav: TbtNavInfo, resolved: ResolvedManeuver): Boolean {
        if (nav.distanceM !in 1..LANE_CARPET_MAX_DIST_M) return false
        if (nav.lanes.isNotEmpty()) return true
        if (nav.distanceM !in 1..EXIT_PRESET_MAX_DIST_M) return false
        return when (resolved.kind) {
            HudManeuverKind.OFF_RAMP_RIGHT,
            HudManeuverKind.OFF_RAMP_LEFT,
            HudManeuverKind.FORK_RIGHT,
            HudManeuverKind.FORK_LEFT,
            HudManeuverKind.ON_RAMP_RIGHT,
            HudManeuverKind.ON_RAMP_LEFT,
            HudManeuverKind.MERGE_RIGHT,
            HudManeuverKind.MERGE_LEFT -> true
            else -> false
        }
    }

    fun match(nav: TbtNavInfo, resolved: ResolvedManeuver): LaneVisualPlan {
        val lanes = nav.lanes
        val activeIndices = if (lanes.isEmpty()) {
            emptyList()
        } else {
            lanes.indices.filter { lanes[it].recommended }
        }

        val hasRightRec = when {
            lanes.isEmpty() -> true
            activeIndices.isEmpty() -> lanes.last().dirs.any {
                it == "RIGHT" || it == "SLIGHT_RIGHT" || it == "SHARP_RIGHT"
            }
            else -> activeIndices.any { it >= lanes.size / 2 }
        }
        val hasLeftRec = when {
            lanes.isEmpty() -> true
            activeIndices.isEmpty() -> lanes.first().dirs.any {
                it == "LEFT" || it == "SLIGHT_LEFT" || it == "SHARP_LEFT"
            }
            else -> activeIndices.any { it < (lanes.size + 1) / 2 }
        }

        val withinExitRange = nav.distanceM in 1..EXIT_PRESET_MAX_DIST_M
        val preset = if (withinExitRange) {
            when (resolved.kind) {
                HudManeuverKind.OFF_RAMP_RIGHT,
                HudManeuverKind.FORK_RIGHT -> {
                    if (hasRightRec) LaneVisualPreset.EXIT_RIGHT_CURVE else LaneVisualPreset.PERSPECTIVE_CARPET
                }
                HudManeuverKind.OFF_RAMP_LEFT,
                HudManeuverKind.FORK_LEFT -> {
                    if (hasLeftRec) LaneVisualPreset.EXIT_LEFT_CURVE else LaneVisualPreset.PERSPECTIVE_CARPET
                }
                HudManeuverKind.SLIGHT_RIGHT -> {
                    if (lanes.size >= 2 && hasRightRec) LaneVisualPreset.EXIT_RIGHT_CURVE else LaneVisualPreset.PERSPECTIVE_CARPET
                }
                HudManeuverKind.SLIGHT_LEFT -> {
                    if (lanes.size >= 2 && hasLeftRec) LaneVisualPreset.EXIT_LEFT_CURVE else LaneVisualPreset.PERSPECTIVE_CARPET
                }
                HudManeuverKind.ON_RAMP_RIGHT,
                HudManeuverKind.MERGE_RIGHT -> LaneVisualPreset.MERGE_RIGHT
                HudManeuverKind.ON_RAMP_LEFT,
                HudManeuverKind.MERGE_LEFT -> LaneVisualPreset.MERGE_LEFT
                else -> LaneVisualPreset.PERSPECTIVE_CARPET
            }
        } else {
            LaneVisualPreset.PERSPECTIVE_CARPET
        }

        val (stage, progress, isAmber) = computeExitProximity(nav.distanceM)
        val guideColor = RoadGuideColorResolver.resolve(nav.guideColor, nav.crossroadName)
        return LaneVisualPlan(
            preset = preset,
            exitStage = stage,
            progressFraction = progress,
            isImminentAmber = isAmber,
            activeLaneIndices = activeIndices,
            guideColor = guideColor
        )
    }

    /**
     * Distance-based exit timing progression (400m -> 200m -> 50m):
     * - >400m or 0: stage 0, 0.20, green
     * - 201..400m:  stage 1, 0.35..0.70, green emphasized
     * - 51..200m:   stage 2, 0.72..0.97, bright amber (#FFB800)
     * - 1..50m:     stage 3, 1.00, max-intensity amber + chevron pulse
     */
    fun computeExitProximity(distanceM: Int): Triple<Int, Float, Boolean> {
        return when {
            distanceM in 1..50 -> Triple(3, 1.0f, true)
            distanceM in 51..200 -> {
                val frac = 0.72f + ((200 - distanceM).toFloat() / 150f) * 0.25f
                Triple(2, frac.coerceIn(0.72f, 0.97f), true)
            }
            distanceM in 201..400 -> {
                val frac = 0.35f + ((400 - distanceM).toFloat() / 200f) * 0.35f
                Triple(1, frac.coerceIn(0.35f, 0.70f), false)
            }
            else -> Triple(0, 0.20f, false)
        }
    }
}

/**
 * Zero-GC 30-degree low-angle 2.5D perspective lane carpet & curved ramp/fork preset Canvas renderer
 * tuned for Galaxy S9 pure #000000 windshield reflection HUD.
 */
class LaneGuidanceRenderer {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val ribbonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
    }
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        letterSpacing = 0.02f
    }
    private val roadSurfacePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val roadEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val chevronFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val chevronHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val pathAlt = Path()
    private val rectA = RectF()
    private val rectB = RectF()

    // Cached vertical ribbon gradient
    private var cachedGradTop = -1f
    private var cachedGradBot = -1f
    private var cachedGradColor = 0
    private var cachedGradAlphaTop = -1
    private var cachedGradAlphaBot = -1
    private var ribbonShader: LinearGradient? = null

    // Cached horizon-faded road surface shader
    private var cachedRoadTop = -1f
    private var cachedRoadBot = -1f
    private var cachedRoadColor = 0
    private var cachedRoadAlphaBot = -1
    private var roadSurfaceShader: LinearGradient? = null

    // Cached horizon-faded road edge shader
    private var cachedEdgeTop = -1f
    private var cachedEdgeBot = -1f
    private var cachedEdgeColor = 0
    private var cachedEdgeAlphaBot = -1
    private var roadEdgeShader: LinearGradient? = null

    // Cached sculpted exit curve gradient
    private var cachedExitBot = -1f
    private var cachedExitTop = -1f
    private var cachedExitStartCol = 0
    private var cachedExitEndCol = 0
    private var exitCurveShader: LinearGradient? = null

    private var rx: Float = HudPrefs.RATIO_120

    fun shouldDraw(nav: TbtNavInfo, resolved: ResolvedManeuver): Boolean {
        return LanePresetMatcher.shouldShow(nav, resolved)
    }

    fun draw(
        canvas: Canvas,
        nav: TbtNavInfo,
        resolved: ResolvedManeuver,
        colors: ResolvedHudColors,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        u: Float,
        blinkOn: Boolean,
        nightBlend: Float = 0f,
        nightRatio: Float = HudColorPalette.DEFAULT_NIGHT_RATIO,
        anamorphicRatio: Float = HudPrefs.RATIO_120,
        designStyle: HudDesignStyle = HudDesignStyle.GENESIS_SCULPT
    ) {
        if (!shouldDraw(nav, resolved)) return
        val w = right - left
        val h = bottom - top
        if (w < 40f * u || h < 36f * u) return

        rx = HudPrefs.snapAnamorphicRatio(anamorphicRatio)
        badgePaint.textScaleX = rx

        val plan = LanePresetMatcher.match(nav, resolved)
        // Preserve explicit color-coded road guide lines (pink/green/sky/orange/yellow) even when imminent
        val accentColor = if (plan.guideColor != RoadGuideColor.NONE) {
            RoadGuideColorResolver.resolveDisplayColor(plan.guideColor, nightBlend, nightRatio)
        } else if (plan.isImminentAmber) {
            colors.cautionAmber
        } else {
            colors.activeGreen
        }
        val effectiveTop = if (plan.guideColor != RoadGuideColor.NONE) {
            drawGuideColorBadge(
                canvas, plan.guideColor.label, accentColor, colors,
                (left + right) * 0.5f, top + 1f * u, u, designStyle
            )
            top + (if (designStyle == HudDesignStyle.CARPLAY_SOFT) 22f * u else 20f * u)
        } else {
            top
        }

        when (plan.preset) {
            LaneVisualPreset.PERSPECTIVE_CARPET -> drawPerspectiveCarpet(
                canvas, nav.lanes, plan, accentColor, colors, left, effectiveTop, right, bottom, u, designStyle
            )
            LaneVisualPreset.EXIT_RIGHT_CURVE -> drawExitCurvePreset(
                canvas, isLeft = false, nav.lanes, plan, accentColor, colors, left, effectiveTop, right, bottom, u, blinkOn, designStyle
            )
            LaneVisualPreset.EXIT_LEFT_CURVE -> drawExitCurvePreset(
                canvas, isLeft = true, nav.lanes, plan, accentColor, colors, left, effectiveTop, right, bottom, u, blinkOn, designStyle
            )
            LaneVisualPreset.MERGE_RIGHT -> drawMergePreset(
                canvas, fromLeft = false, nav.lanes, plan, accentColor, colors, left, effectiveTop, right, bottom, u, designStyle
            )
            LaneVisualPreset.MERGE_LEFT -> drawMergePreset(
                canvas, fromLeft = true, nav.lanes, plan, accentColor, colors, left, effectiveTop, right, bottom, u, designStyle
            )
        }
    }

    private fun drawGuideColorBadge(
        canvas: Canvas,
        label: String,
        guideCol: Int,
        colors: ResolvedHudColors,
        cx: Float,
        topY: Float,
        u: Float,
        designStyle: HudDesignStyle
    ) {
        badgePaint.textSize = 12.5f * u
        val textW = badgePaint.measureText(label)
        val dotR = 4.2f * u
        val pillW = dotR * 2f * rx + 7f * u + textW + 18f * u
        val pillH = if (designStyle == HudDesignStyle.CARPLAY_SOFT) 22f * u else 20f * u
        rectA.set(cx - pillW * 0.5f, topY, cx + pillW * 0.5f, topY + pillH)

        when (designStyle) {
            HudDesignStyle.CLASSIC -> {
                fillPaint.color = HudColorPalette.withAlpha(guideCol, 42)
                canvas.drawRoundRect(rectA, pillH * 0.5f, pillH * 0.5f, fillPaint)
                strokePaint.color = guideCol
                strokePaint.strokeWidth = 1.6f * u
                canvas.drawRoundRect(rectA, pillH * 0.5f, pillH * 0.5f, strokePaint)
            }
            HudDesignStyle.BMW_EDGE -> {
                fillPaint.color = HudColorPalette.withAlpha(colors.popupBg, 225)
                canvas.drawRoundRect(rectA, pillH * 0.5f, pillH * 0.5f, fillPaint)
                strokePaint.color = guideCol
                strokePaint.strokeWidth = 1.4f * u
                canvas.drawRoundRect(rectA, pillH * 0.5f, pillH * 0.5f, strokePaint)
            }
            HudDesignStyle.GENESIS_SCULPT -> {
                val charcoal = HudColorPalette.lerpColor(colors.popupBg, colors.divider, 0.35f)
                fillPaint.color = HudColorPalette.withAlpha(charcoal, 235)
                canvas.drawRoundRect(rectA, pillH * 0.5f, pillH * 0.5f, fillPaint)
            }
            HudDesignStyle.MBUX_AR -> {
                fillPaint.color = HudColorPalette.withAlpha(colors.popupBg, 235)
                canvas.drawRoundRect(rectA, pillH * 0.5f, pillH * 0.5f, fillPaint)
                glowPaint.color = HudColorPalette.withAlpha(guideCol, 45)
                glowPaint.strokeWidth = 3.6f * u
                canvas.drawRoundRect(rectA, pillH * 0.5f, pillH * 0.5f, glowPaint)
                strokePaint.color = guideCol
                strokePaint.strokeWidth = 1.4f * u
                canvas.drawRoundRect(rectA, pillH * 0.5f, pillH * 0.5f, strokePaint)
            }
            HudDesignStyle.CARPLAY_SOFT -> {
                val matte = HudColorPalette.lerpColor(colors.popupBg, colors.divider, 0.25f)
                fillPaint.color = HudColorPalette.withAlpha(matte, 242)
                canvas.drawRoundRect(rectA, pillH * 0.5f, pillH * 0.5f, fillPaint)
            }
        }

        val dotCx = rectA.left + 9f * u + dotR * rx
        val dotCy = rectA.centerY()
        if (designStyle == HudDesignStyle.BMW_EDGE) {
            strokePaint.color = HudColorPalette.withAlpha(guideCol, 90)
            strokePaint.strokeWidth = 1.8f * u
            val glowR = dotR + 1.8f * u
            rectB.set(dotCx - glowR * rx, dotCy - glowR, dotCx + glowR * rx, dotCy + glowR)
            canvas.drawOval(rectB, strokePaint)
        }
        fillPaint.color = guideCol
        rectB.set(dotCx - dotR * rx, dotCy - dotR, dotCx + dotR * rx, dotCy + dotR)
        canvas.drawOval(rectB, fillPaint)
        badgePaint.color = colors.primary
        badgePaint.textAlign = Paint.Align.LEFT
        val ty = rectA.centerY() - (badgePaint.descent() + badgePaint.ascent()) * 0.5f
        canvas.drawText(label, dotCx + dotR * rx + 6f * u, ty, badgePaint)
    }

    private fun drawPerspectiveCarpet(
        canvas: Canvas,
        lanes: List<LaneInfo>,
        plan: LaneVisualPlan,
        accentColor: Int,
        colors: ResolvedHudColors,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        u: Float,
        designStyle: HudDesignStyle
    ) {
        if (lanes.isEmpty()) return
        val count = lanes.size.coerceIn(1, 7)
        val cx = (left + right) * 0.5f
        val boxW = right - left
        val boxH = bottom - top

        // 30-degree low-angle trapezoid geometry (wide near base, strong ~3.3:1 vanishing point convergence)
        val roadBot = bottom - 10f * u
        val roadH = minOf(boxH - 14f * u, 168f * u).coerceAtLeast(36f * u)
        val roadTop = (roadBot - roadH).coerceAtLeast(top + 2f * u)
        val botW = (boxW * (if (count <= 2) 0.78f else 0.98f)).coerceAtMost(count * 68f * u)
        val topW = botW * LOW_ANGLE_TOP_RATIO
        val topL = cx - topW * 0.5f
        val topR = cx + topW * 0.5f
        val botL = cx - botW * 0.5f
        val botR = cx + botW * 0.5f

        val fadeHorizon = designStyle == HudDesignStyle.BMW_EDGE || designStyle == HudDesignStyle.GENESIS_SCULPT

        // Subtle horizon hairline (only CLASSIC & MBUX_AR; omitted on sculpted/soft/edge fades)
        if (designStyle == HudDesignStyle.CLASSIC || designStyle == HudDesignStyle.MBUX_AR) {
            strokePaint.color = HudColorPalette.withAlpha(colors.secondary, if (designStyle == HudDesignStyle.MBUX_AR) 54 else 44)
            strokePaint.strokeWidth = (1.2f * u).coerceAtLeast(1f)
            canvas.drawLine(topL - 10f * u, roadTop, topR + 10f * u, roadTop, strokePaint)
        }

        // Road asphalt plane
        path.reset()
        path.moveTo(topL, roadTop)
        path.lineTo(topR, roadTop)
        path.lineTo(botR, roadBot)
        path.lineTo(botL, roadBot)
        path.close()
        when (designStyle) {
            HudDesignStyle.CLASSIC -> {
                roadSurfacePaint.shader = null
                roadSurfacePaint.color = HudColorPalette.withAlpha(colors.secondary, 24)
            }
            HudDesignStyle.BMW_EDGE -> {
                ensureRoadSurfaceShader(roadTop, roadBot, HudColorPalette.lerpColor(colors.popupBg, colors.secondary, 0.18f), 115)
                roadSurfacePaint.shader = roadSurfaceShader
            }
            HudDesignStyle.GENESIS_SCULPT -> {
                ensureRoadSurfaceShader(roadTop, roadBot, HudColorPalette.lerpColor(colors.popupBg, colors.secondary, 0.22f), 155)
                roadSurfacePaint.shader = roadSurfaceShader
            }
            HudDesignStyle.MBUX_AR -> {
                roadSurfacePaint.shader = null
                roadSurfacePaint.color = HudColorPalette.withAlpha(HudColorPalette.lerpColor(colors.popupBg, colors.divider, 0.42f), 185)
            }
            HudDesignStyle.CARPLAY_SOFT -> {
                roadSurfacePaint.shader = null
                roadSurfacePaint.color = HudColorPalette.withAlpha(HudColorPalette.lerpColor(colors.popupBg, colors.divider, 0.32f), 210)
            }
        }
        canvas.drawPath(path, roadSurfacePaint)
        roadSurfacePaint.shader = null

        // Highlighted lane ribbons (drawn behind arrows & dashed dividers)
        val anyRec = plan.activeLaneIndices.isNotEmpty()
        val ribbonAlphaBot = when (plan.exitStage) {
            3 -> 225
            2 -> 195
            1 -> 165
            else -> 138
        }
        val ribbonAlphaTop = when {
            designStyle == HudDesignStyle.CARPLAY_SOFT -> 215
            designStyle == HudDesignStyle.BMW_EDGE -> 30
            designStyle == HudDesignStyle.GENESIS_SCULPT -> 24
            plan.exitStage == 3 -> 72
            plan.exitStage == 2 -> 56
            plan.exitStage == 1 -> 42
            else -> 28
        }
        ensureRibbonShader(roadTop, roadBot, accentColor, ribbonAlphaTop, if (designStyle == HudDesignStyle.CARPLAY_SOFT) 245 else ribbonAlphaBot)

        for (i in 0 until count) {
            val lane = lanes[i]
            val highlighted = lane.recommended || !anyRec
            if (!highlighted) continue
            val t0 = i.toFloat() / count
            val t1 = (i + 1).toFloat() / count
            val lt0 = lerp(topL, topR, t0) + 0.8f * u
            val lt1 = lerp(topL, topR, t1) - 0.8f * u
            val lb0 = lerp(botL, botR, t0) + 2.2f * u
            val lb1 = lerp(botL, botR, t1) - 2.2f * u

            path.reset()
            path.moveTo(lt0, roadTop)
            path.lineTo(lt1, roadTop)
            path.lineTo(lb1, roadBot)
            path.lineTo(lb0, roadBot)
            path.close()
            if (designStyle == HudDesignStyle.CARPLAY_SOFT) {
                ribbonPaint.shader = null
                ribbonPaint.color = HudColorPalette.withAlpha(accentColor, 200)
            } else {
                ribbonPaint.shader = ribbonShader
            }
            canvas.drawPath(path, ribbonPaint)
            ribbonPaint.shader = null

            if (designStyle == HudDesignStyle.BMW_EDGE) {
                // Crisp thin lane side edges
                strokePaint.color = HudColorPalette.withAlpha(accentColor, 210)
                strokePaint.strokeWidth = 1.4f * u
                canvas.drawLine(lb0, roadBot, lt0, roadTop, strokePaint)
                canvas.drawLine(lb1, roadBot, lt1, roadTop, strokePaint)
                // 3 perspective-scaled upward chevrons inside recommended lane
                val laneFrac = (i + 0.5f) / count
                val lxTop = lerp(topL, topR, laneFrac)
                val lxBot = lerp(botL, botR, laneFrac)
                for (c in 0 until 3) {
                    val ct = when (c) {
                        0 -> 0.82f
                        1 -> 0.56f
                        else -> 0.34f
                    }
                    val cxPt = lerp(lxBot, lxTop, 1f - ct)
                    val cyPt = lerp(roadTop, roadBot, ct)
                    val scale = lerp(0.45f, 1.0f, ct)
                    val cw = (lb1 - lb0) * 0.28f * scale
                    drawFlatChevron(canvas, cxPt, cyPt, 0f, cw, 5.5f * u * scale, colors.primary, 2.0f * u * scale)
                }
            } else if (designStyle == HudDesignStyle.MBUX_AR) {
                // 4 stacked 3D extruded upward chevron blocks ascending each recommended lane
                val laneFrac = (i + 0.5f) / count
                val lxTop = lerp(topL, topR, laneFrac)
                val lxBot = lerp(botL, botR, laneFrac)
                for (c in 0 until 4) {
                    val ct = when (c) {
                        0 -> 0.84f
                        1 -> 0.64f
                        2 -> 0.45f
                        else -> 0.28f
                    }
                    val cxPt = lerp(lxBot, lxTop, 1f - ct)
                    val cyPt = lerp(roadTop, roadBot, ct)
                    val scale = lerp(0.40f, 1.0f, ct)
                    val cSize = minOf((lb1 - lb0) * 0.30f, 12f * u) * scale
                    draw3dChevronBlock(canvas, cxPt, cyPt, 0f, cSize, accentColor, colors.primary, u, scale)
                }
            } else {
                // Solid rounded bottom anchor bar
                fillPaint.color = accentColor
                val barH = if (designStyle == HudDesignStyle.CARPLAY_SOFT) 6.5f * u else 5.0f * u
                rectA.set(lb0 + 1.5f * u, roadBot - barH, lb1 - 1.5f * u, roadBot)
                val rad = if (designStyle == HudDesignStyle.GENESIS_SCULPT || designStyle == HudDesignStyle.CARPLAY_SOFT) barH * 0.5f else 2.5f * u
                canvas.drawRoundRect(rectA, rad, rad, fillPaint)
            }
        }

        // Nonlinear 30-degree perspective dashes (minimal/soft for CARPLAY_SOFT)
        val dashAlpha = when (designStyle) {
            HudDesignStyle.CARPLAY_SOFT -> 48
            HudDesignStyle.GENESIS_SCULPT -> 78
            HudDesignStyle.BMW_EDGE -> 92
            else -> 98
        }
        drawPerspectiveDashes(
            canvas = canvas,
            topL = topL,
            topR = topR,
            botL = botL,
            botR = botR,
            roadTop = roadTop,
            roadBot = roadBot,
            laneCount = count,
            color = HudColorPalette.withAlpha(colors.secondary, dashAlpha),
            u = u
        )

        // Outer solid perspective road boundaries
        val edgeBaseColor = when (designStyle) {
            HudDesignStyle.CARPLAY_SOFT -> HudColorPalette.withAlpha(colors.secondary, 84)
            HudDesignStyle.MBUX_AR -> HudColorPalette.withAlpha(colors.secondary, 150)
            else -> HudColorPalette.withAlpha(colors.secondary, 132)
        }
        roadEdgePaint.strokeWidth = HudRenderers.snapStrokePx(2.6f * u, 2)
        if (fadeHorizon) {
            ensureRoadEdgeShader(roadTop, roadBot, colors.secondary, if (designStyle == HudDesignStyle.GENESIS_SCULPT) 128 else 140)
            roadEdgePaint.shader = roadEdgeShader
        } else {
            roadEdgePaint.shader = null
            roadEdgePaint.color = edgeBaseColor
        }
        canvas.drawLine(botL, roadBot, topL, roadTop, roadEdgePaint)
        canvas.drawLine(botR, roadBot, topR, roadTop, roadEdgePaint)
        roadEdgePaint.shader = null

        // 30-degree surface-projected arrows lying flat along the road slope
        val laneBotW = botW / count
        val arrowS = minOf(laneBotW * 0.90f, roadH * 0.72f, 54f * u).coerceAtLeast(20f * u)
        val arrowFracY = 0.68f
        val arrowCy = lerp(roadTop, roadBot, arrowFracY)
        val dimColor = HudColorPalette.withAlpha(colors.inactiveLane, if (designStyle == HudDesignStyle.CARPLAY_SOFT) 88 else 74)

        for (i in 0 until count) {
            val lane = lanes[i]
            val highlighted = lane.recommended || !anyRec
            // On BMW_EDGE and MBUX_AR recommended lanes already carry bold chevrons; draw non-rec arrows + subtle top arrow
            if (highlighted && (designStyle == HudDesignStyle.MBUX_AR || designStyle == HudDesignStyle.BMW_EDGE)) {
                continue
            }
            val frac = (i + 0.5f) / count
            val xTop = lerp(topL, topR, frac)
            val xBot = lerp(botL, botR, frac)
            val lcx = lerp(xTop, xBot, arrowFracY)
            val tiltSkew = ((xTop - xBot) / roadH) * 0.62f
            val arrowColor = if (highlighted) colors.primary else dimColor
            val maxDirs = minOf(lane.dirs.size, 3)

            if (maxDirs <= 1) {
                val dir = mapLaneDirToken(lane.dirs.firstOrNull())
                drawSurfaceProjectedArrow(canvas, dir, lcx, arrowCy, arrowS, tiltSkew, arrowColor, highlighted, u)
            } else {
                val spread = (laneBotW * 0.19f).coerceAtMost(9f * u)
                for (dIdx in 0 until maxDirs) {
                    val dir = mapLaneDirToken(lane.dirs[dIdx])
                    val offsetX = (dIdx - (maxDirs - 1) * 0.5f) * spread
                    val subSize = arrowS * (if (dIdx == 0) 0.84f else 0.72f)
                    val subCol = if (highlighted && dIdx == 0) colors.primary
                    else if (highlighted) HudColorPalette.withAlpha(colors.primary, 210)
                    else dimColor
                    drawSurfaceProjectedArrow(
                        canvas, dir, lcx + offsetX, arrowCy, subSize, tiltSkew, subCol, highlighted && dIdx == 0, u
                    )
                }
            }
        }

        // Bottom distance progression bar when approaching maneuver (<= 400m)
        if (plan.exitStage > 0) {
            drawProgressBar(canvas, botL, botR, roadBot + 4.5f * u, 4.8f * u, plan.progressFraction, accentColor, colors, u, designStyle)
        }
    }

    private fun drawExitCurvePreset(
        canvas: Canvas,
        isLeft: Boolean,
        lanes: List<LaneInfo>,
        plan: LaneVisualPlan,
        accentColor: Int,
        colors: ResolvedHudColors,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        u: Float,
        blinkOn: Boolean,
        designStyle: HudDesignStyle
    ) {
        val boxW = right - left
        val boxH = bottom - top
        val dirSign = if (isLeft) -1f else 1f
        val cx = (left + right) * 0.5f

        // 30-degree low-angle mainline road shifted opposite to exit curve
        val roadBot = bottom - 10f * u
        val roadH = minOf(boxH - 14f * u, 164f * u).coerceAtLeast(36f * u)
        val roadTop = (roadBot - roadH).coerceAtLeast(top + 2f * u)

        val mainCx = cx - dirSign * boxW * 0.16f
        val mainBotW = boxW * 0.60f
        val mainTopW = mainBotW * LOW_ANGLE_TOP_RATIO
        val mTopL = mainCx - mainTopW * 0.5f
        val mTopR = mainCx + mainTopW * 0.5f
        val mBotL = mainCx - mainBotW * 0.5f
        val mBotR = mainCx + mainBotW * 0.5f

        val fadeHorizon = designStyle == HudDesignStyle.BMW_EDGE || designStyle == HudDesignStyle.GENESIS_SCULPT

        // Curve anchor coordinates shared by all styles
        val startX = if (isLeft) lerp(mBotL, mBotR, 0.20f) else lerp(mBotL, mBotR, 0.80f)
        val startY = roadBot - 2f * u
        val ctrl1X = startX + dirSign * boxW * 0.03f
        val ctrl1Y = lerp(roadBot, roadTop, 0.44f)
        val ctrl2X = startX + dirSign * boxW * 0.24f
        val ctrl2Y = lerp(roadBot, roadTop, 0.64f)
        val endX = (cx + dirSign * boxW * 0.43f).coerceIn(left + 14f * u, right - 14f * u)
        val endY = roadTop + roadH * 0.34f

        // Subtle horizon line (CLASSIC & MBUX_AR only)
        if (designStyle == HudDesignStyle.CLASSIC || designStyle == HudDesignStyle.MBUX_AR) {
            strokePaint.color = HudColorPalette.withAlpha(colors.secondary, if (designStyle == HudDesignStyle.MBUX_AR) 50 else 40)
            strokePaint.strokeWidth = (1.2f * u).coerceAtLeast(1f)
            canvas.drawLine(mTopL - 12f * u, roadTop, mTopR + 12f * u, roadTop, strokePaint)
        }

        // Branching dark asphalt exit shoulder behind the curve (GENESIS_SCULPT & MBUX_AR)
        if (designStyle == HudDesignStyle.GENESIS_SCULPT || designStyle == HudDesignStyle.MBUX_AR) {
            val shoulderHalfBot = 24f * u
            val shoulderHalfTop = 10f * u
            pathAlt.reset()
            pathAlt.moveTo(startX - shoulderHalfBot * 0.7f, startY)
            pathAlt.cubicTo(
                ctrl1X - shoulderHalfBot * 0.6f, ctrl1Y - 4f * u,
                ctrl2X - shoulderHalfTop * 0.8f, ctrl2Y - 4f * u,
                endX - dirSign * 4f * u, endY - shoulderHalfTop * 1.1f
            )
            pathAlt.lineTo(endX + dirSign * 8f * u, endY + shoulderHalfTop * 1.1f)
            pathAlt.cubicTo(
                ctrl2X + shoulderHalfTop * 1.1f, ctrl2Y + shoulderHalfTop * 1.0f,
                ctrl1X + shoulderHalfBot * 0.9f, ctrl1Y + shoulderHalfBot * 0.25f,
                startX + shoulderHalfBot * 1.0f, startY
            )
            pathAlt.close()
            roadSurfacePaint.shader = null
            roadSurfacePaint.color = HudColorPalette.withAlpha(
                HudColorPalette.lerpColor(colors.popupBg, colors.divider, 0.48f),
                if (designStyle == HudDesignStyle.GENESIS_SCULPT) 165 else 150
            )
            canvas.drawPath(pathAlt, roadSurfacePaint)
        }

        // 1) Mainline low-angle trapezoid
        path.reset()
        path.moveTo(mTopL, roadTop)
        path.lineTo(mTopR, roadTop)
        path.lineTo(mBotR, roadBot)
        path.lineTo(mBotL, roadBot)
        path.close()
        when (designStyle) {
            HudDesignStyle.CLASSIC -> {
                roadSurfacePaint.shader = null
                roadSurfacePaint.color = HudColorPalette.withAlpha(colors.secondary, 18)
            }
            HudDesignStyle.BMW_EDGE -> {
                ensureRoadSurfaceShader(roadTop, roadBot, HudColorPalette.lerpColor(colors.popupBg, colors.secondary, 0.16f), 115)
                roadSurfacePaint.shader = roadSurfaceShader
            }
            HudDesignStyle.GENESIS_SCULPT -> {
                ensureRoadSurfaceShader(roadTop, roadBot, HudColorPalette.lerpColor(colors.popupBg, colors.secondary, 0.24f), 160)
                roadSurfacePaint.shader = roadSurfaceShader
            }
            HudDesignStyle.MBUX_AR -> {
                roadSurfacePaint.shader = null
                roadSurfacePaint.color = HudColorPalette.withAlpha(HudColorPalette.lerpColor(colors.popupBg, colors.divider, 0.44f), 185)
            }
            HudDesignStyle.CARPLAY_SOFT -> {
                roadSurfacePaint.shader = null
                roadSurfacePaint.color = HudColorPalette.withAlpha(HudColorPalette.lerpColor(colors.popupBg, colors.divider, 0.32f), 210)
            }
        }
        canvas.drawPath(path, roadSurfacePaint)
        roadSurfacePaint.shader = null

        val dimLine = HudColorPalette.withAlpha(colors.inactiveLane, if (designStyle == HudDesignStyle.CARPLAY_SOFT) 88 else 76)
        roadEdgePaint.strokeWidth = HudRenderers.snapStrokePx(2.2f * u, 2)
        if (fadeHorizon) {
            ensureRoadEdgeShader(roadTop, roadBot, colors.secondary, if (designStyle == HudDesignStyle.GENESIS_SCULPT) 110 else 130)
            roadEdgePaint.shader = roadEdgeShader
        } else {
            roadEdgePaint.shader = null
            roadEdgePaint.color = dimLine
        }
        canvas.drawLine(mBotL, roadBot, mTopL, roadTop, roadEdgePaint)
        canvas.drawLine(mBotR, roadBot, mTopR, roadTop, roadEdgePaint)
        roadEdgePaint.shader = null

        // Center dashes — intentionally omitted on CARPLAY_SOFT for ultra-clean matte surface
        if (designStyle != HudDesignStyle.CARPLAY_SOFT) {
            val mainLaneCount = (lanes.size.coerceIn(2, 5) - 1).coerceAtLeast(2)
            drawPerspectiveDashes(
                canvas = canvas,
                topL = mTopL,
                topR = mTopR,
                botL = mBotL,
                botR = mBotR,
                roadTop = roadTop,
                roadBot = roadBot,
                laneCount = mainLaneCount,
                color = HudColorPalette.withAlpha(colors.inactiveLane, if (designStyle == HudDesignStyle.GENESIS_SCULPT) 64 else 70),
                u = u
            )
        }

        // Low-angle dimmed straight-through mainline arrow
        val mainFrac = if (isLeft) 0.68f else 0.32f
        val dimXTop = lerp(mTopL, mTopR, mainFrac)
        val dimXBot = lerp(mBotL, mBotR, mainFrac)
        val dimArrowCx = lerp(dimXTop, dimXBot, 0.64f)
        val dimSkew = ((dimXTop - dimXBot) / roadH) * 0.58f
        drawSurfaceProjectedArrow(
            canvas, TbtDirection.STRAIGHT, dimArrowCx, lerp(roadTop, roadBot, 0.64f),
            minOf(roadH * 0.58f, 42f * u), dimSkew, dimLine, false, u
        )

        // 2) Exit curve ribbon — distinct visual signature per design style
        val exitHalfBot = 15.5f * u
        val exitHalfTop = 5.2f * u
        buildTaperedCurvePath(pathAlt, startX, startY, ctrl1X, ctrl1Y, ctrl2X, ctrl2Y, endX, endY, dirSign, exitHalfBot, exitHalfTop)
        path.reset()
        path.moveTo(startX, startY - 1.5f * u)
        path.cubicTo(ctrl1X, ctrl1Y, ctrl2X, ctrl2Y, endX - dirSign * 6f * u, endY + 2f * u)

        val headAngle = if (isLeft) -66f else 66f
        val coreSw = when (plan.exitStage) {
            3 -> 11.5f * u
            2 -> 10.2f * u
            1 -> 9.0f * u
            else -> 8.2f * u
        }

        when (designStyle) {
            HudDesignStyle.CLASSIC -> {
                val glowAlpha = when (plan.exitStage) {
                    3 -> if (blinkOn) 128 else 82
                    2 -> 96
                    1 -> 68
                    else -> 46
                }
                fillPaint.color = HudColorPalette.withAlpha(accentColor, glowAlpha)
                canvas.drawPath(pathAlt, fillPaint)
                strokePaint.color = accentColor
                strokePaint.strokeWidth = HudRenderers.snapStrokePx(coreSw, 4)
                canvas.drawPath(path, strokePaint)
                if (plan.exitStage >= 2) {
                    strokePaint.color = HudColorPalette.withAlpha(colors.primary, if (plan.exitStage == 3 && !blinkOn) 195 else 255)
                    strokePaint.strokeWidth = (coreSw * 0.36f).coerceAtLeast(2.2f)
                    canvas.drawPath(path, strokePaint)
                }
                fillPaint.color = accentColor
                canvas.save()
                canvas.translate(endX + dirSign * 3f * u, endY - 1.5f * u)
                canvas.scale(1.0f, 0.72f)
                drawArrowHead(canvas, 0f, 0f, headAngle, 20f * u)
                canvas.restore()
                if (plan.exitStage == 3) {
                    val chevAlpha = if (blinkOn) 255 else 135
                    strokePaint.color = HudColorPalette.withAlpha(colors.primary, chevAlpha)
                    strokePaint.strokeWidth = 2.8f * u
                    drawExitChevron(canvas, endX - dirSign * 22f * u, endY + 8f * u, isLeft, 7.0f * u)
                }
            }

            HudDesignStyle.BMW_EDGE -> {
                // Translucent exit ribbon bordered by crisp bright 2.0u side edges + 5 foreshortened chevrons
                fillPaint.color = HudColorPalette.withAlpha(accentColor, if (plan.exitStage == 3 && blinkOn) 126 else 96)
                canvas.drawPath(pathAlt, fillPaint)
                strokePaint.color = HudColorPalette.withAlpha(accentColor, 240)
                strokePaint.strokeWidth = 2.0f * u
                canvas.drawPath(pathAlt, strokePaint)

                // 5 foreshortened bright chevrons along the cubic Bezier
                val chevCol = if (plan.exitStage == 3 && blinkOn) colors.primary else HudColorPalette.lerpColor(accentColor, colors.primary, 0.55f)
                for (k in 0 until BMW_EXIT_TS.size) {
                    val t = BMW_EXIT_TS[k]
                    val px = evalCubic(startX, ctrl1X, ctrl2X, endX, t)
                    val py = evalCubic(startY, ctrl1Y, ctrl2Y, endY, t)
                    val ang = evalCubicAngleDeg(startX, startY, ctrl1X, ctrl1Y, ctrl2X, ctrl2Y, endX, endY, t)
                    val sc = (1f - t * 0.50f)
                    drawFlatChevron(canvas, px, py, ang, 7.8f * u * sc * rx, 5.2f * u * sc, chevCol, (2.6f * u * sc).coerceAtLeast(1.4f))
                }
                // Precision arrowhead at exit tip
                fillPaint.color = accentColor
                canvas.save()
                canvas.translate(endX + dirSign * 4f * u, endY - 1.5f * u)
                canvas.scale(1.0f, 0.72f)
                drawArrowHead(canvas, 0f, 0f, headAngle, 17f * u)
                canvas.restore()
            }

            HudDesignStyle.GENESIS_SCULPT -> {
                // Soft concentric glow passes + smooth luminous gradient S-curve + bright upper highlight edge
                glowPaint.color = HudColorPalette.withAlpha(accentColor, if (plan.exitStage == 3 && blinkOn) 44 else 32)
                glowPaint.strokeWidth = 20f * u
                canvas.drawPath(path, glowPaint)
                glowPaint.color = HudColorPalette.withAlpha(accentColor, if (plan.exitStage == 3 && blinkOn) 86 else 64)
                glowPaint.strokeWidth = 13f * u
                canvas.drawPath(path, glowPaint)

                val endCol = HudColorPalette.lerpColor(accentColor, colors.primary, 0.28f)
                ensureExitCurveShader(startY, endY, accentColor, endCol)
                ribbonPaint.shader = exitCurveShader
                canvas.drawPath(pathAlt, ribbonPaint)
                ribbonPaint.shader = null

                // Crisp bright core curve stroke
                glowPaint.color = HudColorPalette.lerpColor(accentColor, colors.primary, 0.42f)
                glowPaint.strokeWidth = (coreSw * 0.42f).coerceAtLeast(2.4f)
                canvas.drawPath(path, glowPaint)

                // Sleek sculpted arrowhead
                fillPaint.color = endCol
                canvas.save()
                canvas.translate(endX + dirSign * 4f * u, endY - 1.5f * u)
                canvas.scale(1.0f, 0.72f)
                drawArrowHead(canvas, 0f, 0f, headAngle, 21f * u)
                canvas.restore()
            }

            HudDesignStyle.MBUX_AR -> {
                // Subtle track underneath stacked AR blocks
                fillPaint.color = HudColorPalette.withAlpha(accentColor, 34)
                canvas.drawPath(pathAlt, fillPaint)
                // 6 stacked 3D extruded AR chevron blocks along the curve
                for (k in 0 until MBUX_EXIT_TS.size) {
                    val t = MBUX_EXIT_TS[k]
                    val px = evalCubic(startX, ctrl1X, ctrl2X, endX, t)
                    val py = evalCubic(startY, ctrl1Y, ctrl2Y, endY, t)
                    val ang = evalCubicAngleDeg(startX, startY, ctrl1X, ctrl1Y, ctrl2X, ctrl2Y, endX, endY, t)
                    val sc = (1f - t * 0.46f)
                    val litCol = if (plan.exitStage == 3 && blinkOn && k >= 4) {
                        HudColorPalette.lerpColor(accentColor, colors.primary, 0.35f)
                    } else {
                        accentColor
                    }
                    draw3dChevronBlock(canvas, px, py, ang, 10.5f * u * sc, litCol, colors.primary, u, sc)
                }
            }

            HudDesignStyle.CARPLAY_SOFT -> {
                // Bold 100%-opaque solid flat tapering exit ribbon + clean rounded arrowhead
                fillPaint.color = accentColor
                canvas.drawPath(pathAlt, fillPaint)
                strokePaint.color = accentColor
                strokePaint.strokeWidth = HudRenderers.snapStrokePx(coreSw * 1.12f, 4)
                canvas.drawPath(path, strokePaint)
                canvas.save()
                canvas.translate(endX + dirSign * 3.5f * u, endY - 1.5f * u)
                canvas.scale(1.0f, 0.76f)
                drawRoundedArrowHead(canvas, 0f, 0f, headAngle, 20f * u, accentColor)
                canvas.restore()
            }
        }

        // Bottom lane-position indicator segments matching actual lane count (except MBUX_AR/BMW_EDGE where progress bar carries ticks)
        val segCount = lanes.size.coerceIn(0, 7)
        if (segCount >= 2 && designStyle == HudDesignStyle.CLASSIC) {
            val anyRec = lanes.any { it.recommended }
            val segW = (mainBotW / segCount) - 3f * u
            for (i in 0 until segCount) {
                val rec = lanes[i].recommended || !anyRec
                val sx = mBotL + (mainBotW * i / segCount) + 1.5f * u
                fillPaint.color = if (rec) accentColor else HudColorPalette.withAlpha(colors.inactiveLane, 68)
                rectA.set(sx, roadBot - 4.5f * u, sx + segW.coerceAtLeast(4f * u), roadBot)
                canvas.drawRoundRect(rectA, 2f * u, 2f * u, fillPaint)
            }
        }

        // 3) Distance progression gauge bar (400m -> 200m -> 50m)
        drawProgressBar(canvas, left + 8f * u, right - 8f * u, roadBot + 4.8f * u, 5.0f * u, plan.progressFraction, accentColor, colors, u, designStyle)
    }

    private fun drawMergePreset(
        canvas: Canvas,
        fromLeft: Boolean,
        lanes: List<LaneInfo>,
        plan: LaneVisualPlan,
        accentColor: Int,
        colors: ResolvedHudColors,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        u: Float,
        designStyle: HudDesignStyle
    ) {
        val boxW = right - left
        val boxH = bottom - top
        val dirSign = if (fromLeft) -1f else 1f
        val cx = (left + right) * 0.5f

        val roadBot = bottom - 10f * u
        val roadH = minOf(boxH - 14f * u, 146f * u).coerceAtLeast(36f * u)
        val roadTop = (roadBot - roadH).coerceAtLeast(top + 2f * u)

        val mainCx = cx - dirSign * boxW * 0.10f
        val mainBotW = boxW * 0.54f
        val mainTopW = mainBotW * LOW_ANGLE_TOP_RATIO
        val mTopL = mainCx - mainTopW * 0.5f
        val mTopR = mainCx + mainTopW * 0.5f
        val mBotL = mainCx - mainBotW * 0.5f
        val mBotR = mainCx + mainBotW * 0.5f

        val fadeHorizon = designStyle == HudDesignStyle.BMW_EDGE || designStyle == HudDesignStyle.GENESIS_SCULPT

        // Mainline road trapezoid
        path.reset()
        path.moveTo(mTopL, roadTop)
        path.lineTo(mTopR, roadTop)
        path.lineTo(mBotR, roadBot)
        path.lineTo(mBotL, roadBot)
        path.close()
        when (designStyle) {
            HudDesignStyle.BMW_EDGE -> {
                ensureRoadSurfaceShader(roadTop, roadBot, HudColorPalette.lerpColor(colors.popupBg, colors.secondary, 0.16f), 115)
                roadSurfacePaint.shader = roadSurfaceShader
            }
            HudDesignStyle.GENESIS_SCULPT -> {
                ensureRoadSurfaceShader(roadTop, roadBot, HudColorPalette.lerpColor(colors.popupBg, colors.secondary, 0.24f), 160)
                roadSurfacePaint.shader = roadSurfaceShader
            }
            HudDesignStyle.CARPLAY_SOFT -> {
                roadSurfacePaint.shader = null
                roadSurfacePaint.color = HudColorPalette.withAlpha(HudColorPalette.lerpColor(colors.popupBg, colors.divider, 0.32f), 210)
            }
            else -> {
                roadSurfacePaint.shader = null
                roadSurfacePaint.color = HudColorPalette.withAlpha(colors.secondary, if (designStyle == HudDesignStyle.MBUX_AR) 34 else 18)
            }
        }
        canvas.drawPath(path, roadSurfacePaint)
        roadSurfacePaint.shader = null

        val dimLine = HudColorPalette.withAlpha(colors.inactiveLane, if (designStyle == HudDesignStyle.CARPLAY_SOFT) 88 else 76)
        roadEdgePaint.strokeWidth = HudRenderers.snapStrokePx(2.2f * u, 2)
        if (fadeHorizon) {
            ensureRoadEdgeShader(roadTop, roadBot, colors.secondary, 120)
            roadEdgePaint.shader = roadEdgeShader
        } else {
            roadEdgePaint.shader = null
            roadEdgePaint.color = dimLine
        }
        canvas.drawLine(mBotL, roadBot, mTopL, roadTop, roadEdgePaint)
        canvas.drawLine(mBotR, roadBot, mTopR, roadTop, roadEdgePaint)
        roadEdgePaint.shader = null

        // Bright converging low-angle merge curve from side into mainline
        val startX = (cx + dirSign * boxW * 0.38f).coerceIn(left + 12f * u, right - 12f * u)
        val startY = roadBot - 2f * u
        val ctrl1X = startX - dirSign * boxW * 0.04f
        val ctrl1Y = lerp(roadBot, roadTop, 0.42f)
        val ctrl2X = mainCx + dirSign * boxW * 0.14f
        val ctrl2Y = lerp(roadBot, roadTop, 0.64f)
        val endX = mainCx
        val endY = roadTop + roadH * 0.28f

        path.reset()
        path.moveTo(startX, startY)
        path.cubicTo(ctrl1X, ctrl1Y, ctrl2X, ctrl2Y, endX, endY)

        when (designStyle) {
            HudDesignStyle.CLASSIC -> {
                strokePaint.color = HudColorPalette.withAlpha(accentColor, 88)
                strokePaint.strokeWidth = 15.5f * u
                canvas.drawPath(path, strokePaint)
                strokePaint.color = accentColor
                strokePaint.strokeWidth = 8.8f * u
                canvas.drawPath(path, strokePaint)
                fillPaint.color = accentColor
                canvas.save()
                canvas.translate(endX, roadTop + 5f * u)
                canvas.scale(1.0f, 0.66f)
                drawArrowHead(canvas, 0f, 0f, 0f, 18f * u)
                canvas.restore()
            }
            HudDesignStyle.BMW_EDGE -> {
                glowPaint.color = HudColorPalette.withAlpha(accentColor, 82)
                glowPaint.strokeWidth = 14f * u
                canvas.drawPath(path, glowPaint)
                strokePaint.color = accentColor
                strokePaint.strokeWidth = 2.0f * u
                canvas.drawPath(path, strokePaint)
                for (k in 0 until BMW_MERGE_TS.size) {
                    val t = BMW_MERGE_TS[k]
                    val px = evalCubic(startX, ctrl1X, ctrl2X, endX, t)
                    val py = evalCubic(startY, ctrl1Y, ctrl2Y, endY, t)
                    val ang = evalCubicAngleDeg(startX, startY, ctrl1X, ctrl1Y, ctrl2X, ctrl2Y, endX, endY, t)
                    val sc = (1f - t * 0.48f)
                    drawFlatChevron(canvas, px, py, ang, 7.2f * u * sc * rx, 5.0f * u * sc, colors.primary, (2.2f * u * sc).coerceAtLeast(1.4f))
                }
                fillPaint.color = accentColor
                canvas.save()
                canvas.translate(endX, roadTop + 5f * u)
                canvas.scale(1.0f, 0.66f)
                drawArrowHead(canvas, 0f, 0f, 0f, 16f * u)
                canvas.restore()
            }
            HudDesignStyle.GENESIS_SCULPT -> {
                glowPaint.color = HudColorPalette.withAlpha(accentColor, 34)
                glowPaint.strokeWidth = 20f * u
                canvas.drawPath(path, glowPaint)
                glowPaint.color = HudColorPalette.withAlpha(accentColor, 68)
                glowPaint.strokeWidth = 13f * u
                canvas.drawPath(path, glowPaint)
                val endCol = HudColorPalette.lerpColor(accentColor, colors.primary, 0.28f)
                ensureExitCurveShader(startY, endY, accentColor, endCol)
                glowPaint.shader = exitCurveShader
                glowPaint.strokeWidth = 9.0f * u
                canvas.drawPath(path, glowPaint)
                glowPaint.shader = null
                fillPaint.color = endCol
                canvas.save()
                canvas.translate(endX, roadTop + 5f * u)
                canvas.scale(1.0f, 0.66f)
                drawArrowHead(canvas, 0f, 0f, 0f, 19f * u)
                canvas.restore()
            }
            HudDesignStyle.MBUX_AR -> {
                glowPaint.color = HudColorPalette.withAlpha(accentColor, 38)
                glowPaint.strokeWidth = 14f * u
                canvas.drawPath(path, glowPaint)
                for (k in 0 until MBUX_MERGE_TS.size) {
                    val t = MBUX_MERGE_TS[k]
                    val px = evalCubic(startX, ctrl1X, ctrl2X, endX, t)
                    val py = evalCubic(startY, ctrl1Y, ctrl2Y, endY, t)
                    val ang = evalCubicAngleDeg(startX, startY, ctrl1X, ctrl1Y, ctrl2X, ctrl2Y, endX, endY, t)
                    val sc = (1f - t * 0.45f)
                    draw3dChevronBlock(canvas, px, py, ang, 10.0f * u * sc, accentColor, colors.primary, u, sc)
                }
            }
            HudDesignStyle.CARPLAY_SOFT -> {
                strokePaint.color = accentColor
                strokePaint.strokeWidth = HudRenderers.snapStrokePx(11.5f * u, 4)
                canvas.drawPath(path, strokePaint)
                canvas.save()
                canvas.translate(endX, roadTop + 4f * u)
                canvas.scale(1.0f, 0.72f)
                drawRoundedArrowHead(canvas, 0f, 0f, 0f, 19f * u, accentColor)
                canvas.restore()
            }
        }

        if (plan.exitStage > 0 || lanes.isNotEmpty()) {
            drawProgressBar(canvas, left + 8f * u, right - 8f * u, roadBot + 4.8f * u, 4.8f * u, plan.progressFraction, accentColor, colors, u, designStyle)
        }
    }

    /**
     * Draws true perspective lane dashes: short & thin near horizon, long & thick near bottom edge.
     */
    private fun drawPerspectiveDashes(
        canvas: Canvas,
        topL: Float,
        topR: Float,
        botL: Float,
        botR: Float,
        roadTop: Float,
        roadBot: Float,
        laneCount: Int,
        color: Int,
        u: Float
    ) {
        if (laneCount < 2) return
        dashPaint.color = color
        val segs = 4
        for (i in 1 until laneCount) {
            val frac = i.toFloat() / laneCount
            val xTop = lerp(topL, topR, frac)
            val xBot = lerp(botL, botR, frac)
            for (s in 0 until segs) {
                val u0 = (s * 2f + 0.3f) / (segs * 2f)
                val u1 = (s * 2f + 1.35f) / (segs * 2f)
                // Quadratic depth mapping compresses dashes toward horizon (30-degree foreshortening)
                val t0 = u0 * u0
                val t1 = u1 * u1
                val y0 = lerp(roadTop, roadBot, t0)
                val y1 = lerp(roadTop, roadBot, t1)
                val x0 = lerp(xTop, xBot, t0)
                val x1 = lerp(xTop, xBot, t1)
                dashPaint.strokeWidth = lerp(1.0f * u, 2.5f * u, (t0 + t1) * 0.5f).coerceAtLeast(1.0f)
                canvas.drawLine(x0, y0, x1, y1, dashPaint)
            }
        }
    }

    private fun drawProgressBar(
        canvas: Canvas,
        l: Float,
        r: Float,
        topY: Float,
        barH: Float,
        fraction: Float,
        fillColor: Int,
        colors: ResolvedHudColors,
        u: Float,
        designStyle: HudDesignStyle
    ) {
        val f = fraction.coerceIn(0.05f, 1f)
        when (designStyle) {
            HudDesignStyle.CLASSIC -> {
                val radius = barH * 0.5f
                rectA.set(l, topY, r, topY + barH)
                fillPaint.color = HudColorPalette.withAlpha(colors.inactiveLane, 68)
                canvas.drawRoundRect(rectA, radius, radius, fillPaint)
                rectB.set(l, topY, lerp(l, r, f), topY + barH)
                fillPaint.color = fillColor
                canvas.drawRoundRect(rectB, radius, radius, fillPaint)
                if (f >= 0.72f) {
                    strokePaint.color = HudColorPalette.withAlpha(colors.primary, 150)
                    strokePaint.strokeWidth = (1.1f * u).coerceAtLeast(1f)
                    canvas.drawRoundRect(rectB, radius, radius, strokePaint)
                }
            }
            HudDesignStyle.BMW_EDGE -> {
                val h = 5.0f * u
                val radius = h * 0.5f
                rectA.set(l, topY, r, topY + h)
                fillPaint.color = HudColorPalette.withAlpha(colors.inactiveLane, 56)
                canvas.drawRoundRect(rectA, radius, radius, fillPaint)
                rectB.set(l, topY, lerp(l, r, f), topY + h)
                fillPaint.color = fillColor
                canvas.drawRoundRect(rectB, radius, radius, fillPaint)
                // 12 precision vertical tick notches
                strokePaint.color = HudColorPalette.withAlpha(colors.background, 200)
                strokePaint.strokeWidth = (1.1f * u).coerceAtLeast(1f)
                for (i in 1..11) {
                    val tx = lerp(l, r, i / 12f)
                    canvas.drawLine(tx, topY, tx, topY + h, strokePaint)
                }
                strokePaint.color = HudColorPalette.withAlpha(colors.secondary, 110)
                strokePaint.strokeWidth = (1.0f * u).coerceAtLeast(1f)
                canvas.drawRoundRect(rectA, radius, radius, strokePaint)
            }
            HudDesignStyle.GENESIS_SCULPT -> {
                val h = 4.8f * u
                val radius = h * 0.5f
                rectA.set(l, topY, r, topY + h)
                fillPaint.color = HudColorPalette.withAlpha(colors.divider, 210)
                canvas.drawRoundRect(rectA, radius, radius, fillPaint)
                rectB.set(l, topY, lerp(l, r, f), topY + h)
                fillPaint.color = fillColor
                canvas.drawRoundRect(rectB, radius, radius, fillPaint)
            }
            HudDesignStyle.MBUX_AR -> {
                // 5 distinct rounded pill segments
                val segs = 5
                val gap = 4f * u
                val totalW = (r - l).coerceAtLeast(20f * u)
                val segW = (totalW - gap * (segs - 1)) / segs
                val h = 5.2f * u
                val rad = h * 0.5f
                val litCount = kotlin.math.ceil((f * segs).toDouble()).toInt().coerceIn(1, segs)
                for (i in 0 until segs) {
                    val sx = l + i * (segW + gap)
                    rectA.set(sx, topY, sx + segW, topY + h)
                    fillPaint.color = if (i < litCount) fillColor else HudColorPalette.withAlpha(colors.divider, 195)
                    canvas.drawRoundRect(rectA, rad, rad, fillPaint)
                }
            }
            HudDesignStyle.CARPLAY_SOFT -> {
                val h = 7.2f * u
                val radius = h * 0.5f
                rectA.set(l, topY - 1f * u, r, topY - 1f * u + h)
                fillPaint.color = HudColorPalette.withAlpha(colors.divider, 190)
                canvas.drawRoundRect(rectA, radius, radius, fillPaint)
                rectB.set(l, topY - 1f * u, lerp(l, r, f), topY - 1f * u + h)
                fillPaint.color = fillColor
                canvas.drawRoundRect(rectB, radius, radius, fillPaint)
            }
        }
    }

    private fun buildTaperedCurvePath(
        out: Path,
        startX: Float,
        startY: Float,
        ctrl1X: Float,
        ctrl1Y: Float,
        ctrl2X: Float,
        ctrl2Y: Float,
        endX: Float,
        endY: Float,
        dirSign: Float,
        halfBot: Float,
        halfTop: Float
    ) {
        out.reset()
        out.moveTo(startX - halfBot, startY)
        out.cubicTo(
            ctrl1X - halfBot * 0.82f, ctrl1Y,
            ctrl2X - halfTop * 0.90f, ctrl2Y,
            endX - dirSign * halfTop * 0.4f, endY - halfTop * 0.7f
        )
        out.lineTo(endX + dirSign * halfTop * 0.6f, endY + halfTop * 0.7f)
        out.cubicTo(
            ctrl2X + halfTop * 1.0f, ctrl2Y + halfTop * 0.6f,
            ctrl1X + halfBot * 0.82f, ctrl1Y + halfBot * 0.16f,
            startX + halfBot, startY
        )
        out.close()
    }

    private fun drawFlatChevron(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        angleDeg: Float,
        halfW: Float,
        halfH: Float,
        color: Int,
        sw: Float
    ) {
        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(angleDeg)
        strokePaint.color = color
        strokePaint.strokeWidth = sw
        path.reset()
        path.moveTo(-halfW, halfH)
        path.lineTo(0f, -halfH)
        path.lineTo(halfW, halfH)
        canvas.drawPath(path, strokePaint)
        canvas.restore()
    }

    private fun draw3dChevronBlock(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        angleDeg: Float,
        s: Float,
        bodyColor: Int,
        highlightBase: Int,
        u: Float,
        scale: Float
    ) {
        val hw = s * rx
        val hh = s * 0.68f
        val thick = s * 0.50f
        val extY = (3.0f * u * scale).coerceAtLeast(1.5f)

        canvas.save()
        canvas.translate(cx, cy)
        // (a) 3D darker extruded base shifted +3.0u * scale in Y
        canvas.save()
        canvas.translate(0f, extY)
        canvas.rotate(angleDeg)
        buildChevronBlockPath(path, hw, hh, thick)
        chevronFillPaint.color = HudColorPalette.scaleRgb(bodyColor, 0.45f)
        canvas.drawPath(path, chevronFillPaint)
        canvas.restore()

        // (b) Solid bright chevron polygon
        canvas.rotate(angleDeg)
        buildChevronBlockPath(path, hw, hh, thick)
        chevronFillPaint.color = bodyColor
        canvas.drawPath(path, chevronFillPaint)

        // (c) Crisp light leading-edge highlight
        chevronHighlightPaint.color = HudColorPalette.lerpColor(bodyColor, highlightBase, 0.45f)
        chevronHighlightPaint.strokeWidth = (1.6f * u * scale).coerceAtLeast(1.0f)
        path.reset()
        path.moveTo(-hw, hh * 0.25f)
        path.lineTo(0f, -hh)
        path.lineTo(hw, hh * 0.25f)
        canvas.drawPath(path, chevronHighlightPaint)
        canvas.restore()
    }

    private fun buildChevronBlockPath(out: Path, hw: Float, hh: Float, thick: Float) {
        out.reset()
        out.moveTo(-hw, hh * 0.25f)
        out.lineTo(0f, -hh)
        out.lineTo(hw, hh * 0.25f)
        out.lineTo(hw, hh * 0.25f + thick)
        out.lineTo(0f, -hh + thick)
        out.lineTo(-hw, hh * 0.25f + thick)
        out.close()
    }

    private fun drawRoundedArrowHead(canvas: Canvas, tipX: Float, tipY: Float, angleDeg: Float, size: Float, color: Int) {
        canvas.save()
        canvas.translate(tipX, tipY)
        canvas.rotate(angleDeg)
        path.reset()
        path.moveTo(0f, 0f)
        path.lineTo(-size * 0.72f, size * 0.90f)
        path.lineTo(size * 0.72f, size * 0.90f)
        path.close()
        fillPaint.color = color
        canvas.drawPath(path, fillPaint)
        strokePaint.color = color
        strokePaint.strokeWidth = (size * 0.22f).coerceAtLeast(2f)
        canvas.drawPath(path, strokePaint)
        canvas.restore()
    }

    private fun drawSurfaceProjectedArrow(
        canvas: Canvas,
        dir: TbtDirection,
        cx: Float,
        cy: Float,
        s: Float,
        tiltSkew: Float,
        color: Int,
        boldActive: Boolean,
        u: Float
    ) {
        canvas.save()
        canvas.translate(cx, cy)
        // Tilt into vanishing point, apply anamorphic X ratio & 30-degree vertical foreshorten (vector path only)
        canvas.skew(tiltSkew.coerceIn(-0.42f, 0.42f), 0f)
        canvas.scale(rx, ARROW_VERTICAL_FORESHORTEN)
        drawLaneArrow(canvas, dir, 0f, 0f, s, color, boldActive, u)
        canvas.restore()
    }

    private fun drawLaneArrow(
        canvas: Canvas,
        dir: TbtDirection,
        cx: Float,
        cy: Float,
        s: Float,
        color: Int,
        boldActive: Boolean,
        u: Float
    ) {
        val swRatio = if (boldActive) 0.225f else 0.17f
        val sw = (s * swRatio).coerceAtLeast(if (boldActive) 3.8f * u else 2.4f * u)
        strokePaint.color = color
        strokePaint.strokeWidth = sw
        fillPaint.color = color
        val r = s * 0.40f

        path.reset()
        when (dir) {
            TbtDirection.STRAIGHT, TbtDirection.NONE -> {
                canvas.drawLine(cx, cy + r, cx, cy - r * 0.34f, strokePaint)
                drawArrowHead(canvas, cx, cy - r * 0.98f, 0f, s * 0.33f)
            }
            TbtDirection.LEFT, TbtDirection.SHARP_LEFT -> {
                path.moveTo(cx + r * 0.30f, cy + r)
                path.lineTo(cx + r * 0.30f, cy - r * 0.04f)
                path.quadTo(cx + r * 0.30f, cy - r * 0.40f, cx - r * 0.06f, cy - r * 0.40f)
                path.lineTo(cx - r * 0.44f, cy - r * 0.40f)
                canvas.drawPath(path, strokePaint)
                drawArrowHead(canvas, cx - r * 0.94f, cy - r * 0.40f, -90f, s * 0.31f)
            }
            TbtDirection.RIGHT, TbtDirection.SHARP_RIGHT -> {
                path.moveTo(cx - r * 0.30f, cy + r)
                path.lineTo(cx - r * 0.30f, cy - r * 0.04f)
                path.quadTo(cx - r * 0.30f, cy - r * 0.40f, cx + r * 0.06f, cy - r * 0.40f)
                path.lineTo(cx + r * 0.44f, cy - r * 0.40f)
                canvas.drawPath(path, strokePaint)
                drawArrowHead(canvas, cx + r * 0.94f, cy - r * 0.40f, 90f, s * 0.31f)
            }
            TbtDirection.SLIGHT_LEFT -> {
                path.moveTo(cx + r * 0.24f, cy + r)
                path.lineTo(cx + r * 0.24f, cy + r * 0.14f)
                path.lineTo(cx - r * 0.38f, cy - r * 0.48f)
                canvas.drawPath(path, strokePaint)
                drawArrowHead(canvas, cx - r * 0.72f, cy - r * 0.82f, -45f, s * 0.30f)
            }
            TbtDirection.SLIGHT_RIGHT -> {
                path.moveTo(cx - r * 0.24f, cy + r)
                path.lineTo(cx - r * 0.24f, cy + r * 0.14f)
                path.lineTo(cx + r * 0.38f, cy - r * 0.48f)
                canvas.drawPath(path, strokePaint)
                drawArrowHead(canvas, cx + r * 0.72f, cy - r * 0.82f, 45f, s * 0.30f)
            }
            TbtDirection.UTURN_LEFT, TbtDirection.UTURN_RIGHT -> {
                val sign = if (dir == TbtDirection.UTURN_RIGHT) -1f else 1f
                path.moveTo(cx + sign * r * 0.42f, cy + r)
                path.lineTo(cx + sign * r * 0.42f, cy - r * 0.20f)
                path.arcTo(
                    cx - r * 0.42f, cy - r * 0.78f,
                    cx + r * 0.42f, cy + r * 0.06f,
                    if (sign > 0) 0f else 180f,
                    if (sign > 0) -180f else 180f,
                    false
                )
                path.lineTo(cx - sign * r * 0.42f, cy + r * 0.34f)
                canvas.drawPath(path, strokePaint)
                drawArrowHead(canvas, cx - sign * r * 0.42f, cy + r * 0.76f, 180f, s * 0.28f)
            }
            else -> {
                canvas.drawLine(cx, cy + r, cx, cy - r * 0.34f, strokePaint)
                drawArrowHead(canvas, cx, cy - r * 0.98f, 0f, s * 0.33f)
            }
        }
    }

    private fun drawExitChevron(canvas: Canvas, cx: Float, cy: Float, isLeft: Boolean, s: Float) {
        val d = if (isLeft) -1f else 1f
        path.reset()
        path.moveTo(cx - d * s * 0.4f, cy - s * 0.6f)
        path.lineTo(cx + d * s * 0.5f, cy)
        path.lineTo(cx - d * s * 0.4f, cy + s * 0.6f)
        canvas.drawPath(path, strokePaint)
    }

    private fun drawArrowHead(canvas: Canvas, tipX: Float, tipY: Float, angleDeg: Float, size: Float) {
        canvas.save()
        canvas.translate(tipX, tipY)
        canvas.rotate(angleDeg)
        path.reset()
        path.moveTo(0f, 0f)
        path.lineTo(-size * 0.80f, size * 0.98f)
        path.lineTo(size * 0.80f, size * 0.98f)
        path.close()
        canvas.drawPath(path, fillPaint)
        canvas.restore()
    }

    private fun ensureRibbonShader(topY: Float, botY: Float, color: Int, alphaTop: Int, alphaBot: Int) {
        if (ribbonShader != null &&
            cachedGradTop == topY &&
            cachedGradBot == botY &&
            cachedGradColor == color &&
            cachedGradAlphaTop == alphaTop &&
            cachedGradAlphaBot == alphaBot
        ) {
            return
        }
        cachedGradTop = topY
        cachedGradBot = botY
        cachedGradColor = color
        cachedGradAlphaTop = alphaTop
        cachedGradAlphaBot = alphaBot
        ribbonShader = LinearGradient(
            0f, botY, 0f, topY,
            HudColorPalette.withAlpha(color, alphaBot),
            HudColorPalette.withAlpha(color, alphaTop),
            Shader.TileMode.CLAMP
        )
    }

    private fun ensureRoadSurfaceShader(topY: Float, botY: Float, color: Int, alphaBot: Int) {
        if (roadSurfaceShader != null &&
            cachedRoadTop == topY &&
            cachedRoadBot == botY &&
            cachedRoadColor == color &&
            cachedRoadAlphaBot == alphaBot
        ) {
            return
        }
        cachedRoadTop = topY
        cachedRoadBot = botY
        cachedRoadColor = color
        cachedRoadAlphaBot = alphaBot
        roadSurfaceShader = LinearGradient(
            0f, topY, 0f, botY,
            HudColorPalette.withAlpha(color, 0),
            HudColorPalette.withAlpha(color, alphaBot),
            Shader.TileMode.CLAMP
        )
    }

    private fun ensureRoadEdgeShader(topY: Float, botY: Float, color: Int, alphaBot: Int) {
        if (roadEdgeShader != null &&
            cachedEdgeTop == topY &&
            cachedEdgeBot == botY &&
            cachedEdgeColor == color &&
            cachedEdgeAlphaBot == alphaBot
        ) {
            return
        }
        cachedEdgeTop = topY
        cachedEdgeBot = botY
        cachedEdgeColor = color
        cachedEdgeAlphaBot = alphaBot
        roadEdgeShader = LinearGradient(
            0f, topY, 0f, botY,
            HudColorPalette.withAlpha(color, 0),
            HudColorPalette.withAlpha(color, alphaBot),
            Shader.TileMode.CLAMP
        )
    }

    private fun ensureExitCurveShader(botY: Float, topY: Float, startColor: Int, endColor: Int) {
        if (exitCurveShader != null &&
            cachedExitBot == botY &&
            cachedExitTop == topY &&
            cachedExitStartCol == startColor &&
            cachedExitEndCol == endColor
        ) {
            return
        }
        cachedExitBot = botY
        cachedExitTop = topY
        cachedExitStartCol = startColor
        cachedExitEndCol = endColor
        exitCurveShader = LinearGradient(
            0f, botY, 0f, topY,
            startColor,
            endColor,
            Shader.TileMode.CLAMP
        )
    }

    private fun mapLaneDirToken(token: String?): TbtDirection {
        return when (token?.trim()?.uppercase()) {
            "LEFT" -> TbtDirection.LEFT
            "SLIGHT_LEFT" -> TbtDirection.SLIGHT_LEFT
            "SHARP_LEFT" -> TbtDirection.SHARP_LEFT
            "RIGHT" -> TbtDirection.RIGHT
            "SLIGHT_RIGHT" -> TbtDirection.SLIGHT_RIGHT
            "SHARP_RIGHT" -> TbtDirection.SHARP_RIGHT
            "UTURN", "UTURN_LEFT" -> TbtDirection.UTURN_LEFT
            "UTURN_RIGHT" -> TbtDirection.UTURN_RIGHT
            else -> TbtDirection.STRAIGHT
        }
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    companion object {
        // Strong ~30-degree viewing angle: far horizon is 30% of near base width
        private const val LOW_ANGLE_TOP_RATIO = 0.30f
        // Vertical foreshortening so arrows appear laid flat on the 30-degree road plane
        private const val ARROW_VERTICAL_FORESHORTEN = 0.56f
        private val BMW_EXIT_TS = floatArrayOf(0.14f, 0.32f, 0.50f, 0.68f, 0.85f)
        private val MBUX_EXIT_TS = floatArrayOf(0.12f, 0.27f, 0.42f, 0.57f, 0.72f, 0.87f)
        private val BMW_MERGE_TS = floatArrayOf(0.18f, 0.40f, 0.62f, 0.82f)
        private val MBUX_MERGE_TS = floatArrayOf(0.14f, 0.32f, 0.50f, 0.68f, 0.86f)

        fun evalCubic(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float {
            val u = 1f - t
            return u * u * u * p0 + 3f * u * u * t * p1 + 3f * u * t * t * p2 + t * t * t * p3
        }

        fun evalCubicDeriv(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float {
            val u = 1f - t
            return 3f * u * u * (p1 - p0) + 6f * u * t * (p2 - p1) + 3f * t * t * (p3 - p2)
        }

        /**
         * Returns tangent angle in degrees where 0 = straight up, +90 = right, -90 = left.
         */
        fun evalCubicAngleDeg(
            x0: Float, y0: Float, x1: Float, y1: Float,
            x2: Float, y2: Float, x3: Float, y3: Float,
            t: Float
        ): Float {
            val dx = evalCubicDeriv(x0, x1, x2, x3, t)
            val dy = evalCubicDeriv(y0, y1, y2, y3, t)
            return Math.toDegrees(kotlin.math.atan2(dx.toDouble(), (-dy).toDouble())).toFloat()
        }
    }
}
