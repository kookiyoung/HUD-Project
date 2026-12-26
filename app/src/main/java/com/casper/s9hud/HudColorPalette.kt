package com.casper.s9hud

import android.graphics.Color

/**
 * Exact Day / Night color tokens (Spec Section 2) with Zero-GC linear interpolation
 * for smooth 1.0~1.5s ambient-light transitions.
 */
data class HudPaletteTokens(
    val background: Int,
    val primary: Int,
    val accent: Int,
    val secondary: Int,
    val inactiveLane: Int,
    val activeGreen: Int,
    val cautionAmber: Int,
    val dangerRed: Int,
    val divider: Int,
    val popupBg: Int,
    val popupBorder: Int
)

class ResolvedHudColors {
    var background: Int = HudColorPalette.DAY.background
    var primary: Int = HudColorPalette.DAY.primary
    var accent: Int = HudColorPalette.DAY.accent
    var secondary: Int = HudColorPalette.DAY.secondary
    var inactiveLane: Int = HudColorPalette.DAY.inactiveLane
    var activeGreen: Int = HudColorPalette.DAY.activeGreen
    var cautionAmber: Int = HudColorPalette.DAY.cautionAmber
    var dangerRed: Int = HudColorPalette.DAY.dangerRed
    var divider: Int = HudColorPalette.DAY.divider
    var popupBg: Int = HudColorPalette.DAY.popupBg
    var popupBorder: Int = HudColorPalette.DAY.popupBorder

    fun applyBlend(nightBlend: Float, nightValueRatio: Float = HudColorPalette.DEFAULT_NIGHT_RATIO) {
        HudColorPalette.interpolateInto(nightBlend, nightValueRatio, this)
    }
}

object HudColorPalette {
    const val DEFAULT_NIGHT_RATIO = 0.70f

    // High photopic luminous efficiency Day palette (100% peak brightness on windshield reflection)
    val DAY = HudPaletteTokens(
        background = 0xFF000000.toInt(),
        primary = 0xFFFFFFFF.toInt(),      // Pure White (#FFFFFF)
        accent = 0xFF76FF03.toInt(),       // Fluorescent Lime-Green (#76FF03)
        secondary = 0xFFE8F0F5.toInt(),    // Crisp high-visibility near-white
        inactiveLane = 0xFF607D8B.toInt(),
        activeGreen = 0xFF00FF66.toInt(),  // Vivid Fluorescent Green (#00FF66)
        cautionAmber = 0xFFFFC400.toInt(), // Bright Amber (#FFC400)
        dangerRed = 0xFFFF2A2A.toInt(),    // Crisp Alert Red
        divider = 0xFF37474F.toInt(),
        popupBg = 0xE60C1116.toInt(),
        popupBorder = 0xFF455A64.toInt()
    )

    // BMW-style ~605nm warm orange Night base palette (protects scotopic night vision & cuts windshield blue glare)
    val NIGHT_BMW_ORANGE_BASE = HudPaletteTokens(
        background = 0xFF000000.toInt(),
        primary = 0xFFFF8C1A.toInt(),      // BMW warm orange (at 70% = #B26212)
        accent = 0xFFFFB84D.toInt(),       // Warm amber-gold for normal TBT distance / SCC / battery bar
        secondary = 0xFFD97E26.toInt(),    // Muted amber for units, ETA, next turn, range
        inactiveLane = 0xFF6E421B.toInt(), // Dark amber, zero cold blue glare
        activeGreen = 0xFF00E676.toInt(),  // Emerald green for LFA / HOLD / rec lane underline
        cautionAmber = 0xFFFFE27A.toInt(), // High-luminance warm gold-cream for TTC imminent TBT & camera
        dangerRed = 0xFFFF1E2D.toInt(),    // Vivid crimson red (distinct from orange)
        divider = 0xFF5C3818.toInt(),
        popupBg = 0xE6100A06.toInt(),
        popupBorder = 0xFF7A4A1E.toInt()
    )

    // Default Night palette = BMW warm orange scaled to 70% (hardware screenBrightness stays 100%)
    val NIGHT = scaledTokens(NIGHT_BMW_ORANGE_BASE, DEFAULT_NIGHT_RATIO)

    @Volatile
    private var cachedRatio: Float = -1f
    @Volatile
    private var cachedCustomNight: HudPaletteTokens? = null

    fun scaledTokens(base: HudPaletteTokens, ratio: Float): HudPaletteTokens {
        val f = ratio.coerceIn(0.30f, 0.90f)
        return HudPaletteTokens(
            background = 0xFF000000.toInt(),
            primary = scaleRgb(base.primary, f),
            accent = scaleRgb(base.accent, f),
            secondary = scaleRgb(base.secondary, f),
            inactiveLane = scaleRgb(base.inactiveLane, f),
            activeGreen = scaleRgb(base.activeGreen, f),
            cautionAmber = scaleRgb(base.cautionAmber, f),
            dangerRed = scaleRgb(base.dangerRed, (f + 0.08f).coerceAtMost(0.95f)),
            divider = scaleRgb(base.divider, f),
            popupBg = base.popupBg,
            popupBorder = scaleRgb(base.popupBorder, f)
        )
    }

    fun scaleRgb(color: Int, factor: Float): Int {
        val a = (color ushr 24) and 0xFF
        val f = factor.coerceIn(0f, 1f)
        val r = (((color ushr 16) and 0xFF) * f).toInt().coerceIn(0, 255)
        val g = (((color ushr 8) and 0xFF) * f).toInt().coerceIn(0, 255)
        val b = ((color and 0xFF) * f).toInt().coerceIn(0, 255)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun interpolateInto(nightBlend: Float, out: ResolvedHudColors) {
        interpolateInto(nightBlend, DEFAULT_NIGHT_RATIO, out)
    }

    fun interpolateInto(nightBlend: Float, nightValueRatio: Float, out: ResolvedHudColors) {
        val t = nightBlend.coerceIn(0f, 1f)
        val night = if (kotlin.math.abs(nightValueRatio - DEFAULT_NIGHT_RATIO) < 0.005f) {
            NIGHT
        } else {
            val cached = cachedCustomNight
            if (cached != null && kotlin.math.abs(nightValueRatio - cachedRatio) < 0.005f) {
                cached
            } else {
                scaledTokens(NIGHT_BMW_ORANGE_BASE, nightValueRatio).also {
                    cachedRatio = nightValueRatio
                    cachedCustomNight = it
                }
            }
        }
        out.background = 0xFF000000.toInt()
        out.primary = lerpColor(DAY.primary, night.primary, t)
        out.accent = lerpColor(DAY.accent, night.accent, t)
        out.secondary = lerpColor(DAY.secondary, night.secondary, t)
        out.inactiveLane = lerpColor(DAY.inactiveLane, night.inactiveLane, t)
        out.activeGreen = lerpColor(DAY.activeGreen, night.activeGreen, t)
        out.cautionAmber = lerpColor(DAY.cautionAmber, night.cautionAmber, t)
        out.dangerRed = lerpColor(DAY.dangerRed, night.dangerRed, t)
        out.divider = lerpColor(DAY.divider, night.divider, t)
        out.popupBg = lerpColor(DAY.popupBg, night.popupBg, t)
        out.popupBorder = lerpColor(DAY.popupBorder, night.popupBorder, t)
    }

    fun lerpColor(start: Int, end: Int, fraction: Float): Int {
        val t = fraction.coerceIn(0f, 1f)
        val a = ((start ushr 24) and 0xFF) + ((((end ushr 24) and 0xFF) - ((start ushr 24) and 0xFF)) * t).toInt()
        val r = ((start ushr 16) and 0xFF) + ((((end ushr 16) and 0xFF) - ((start ushr 16) and 0xFF)) * t).toInt()
        val g = ((start ushr 8) and 0xFF) + ((((end ushr 8) and 0xFF) - ((start ushr 8) and 0xFF)) * t).toInt()
        val b = (start and 0xFF) + (((end and 0xFF) - (start and 0xFF)) * t).toInt()
        return (a.coerceIn(0, 255) shl 24) or
            (r.coerceIn(0, 255) shl 16) or
            (g.coerceIn(0, 255) shl 8) or
            b.coerceIn(0, 255)
    }

    fun withAlpha(color: Int, alpha: Int): Int {
        return (color and 0x00FFFFFF) or ((alpha.coerceIn(0, 255)) shl 24)
    }

    fun scaleAlpha(color: Int, factor: Float): Int {
        val origA = (color ushr 24) and 0xFF
        val newA = (origA * factor.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        return (color and 0x00FFFFFF) or (newA shl 24)
    }
}
