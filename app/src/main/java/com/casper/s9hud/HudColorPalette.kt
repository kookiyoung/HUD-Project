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

    fun applyBlend(
        nightBlend: Float,
        nightValueRatio: Float = HudColorPalette.DEFAULT_NIGHT_RATIO,
        designStyle: HudDesignStyle = HudDesignStyle.CLASSIC
    ) {
        HudColorPalette.interpolateInto(nightBlend, nightValueRatio, this, designStyle)
    }
}

object HudColorPalette {
    const val DEFAULT_NIGHT_RATIO = 0.70f

    // High photopic luminous efficiency Day baseline (CLASSIC · kept for Before/After A/B comparison)
    val DAY = HudPaletteTokens(
        background = 0xFF000000.toInt(),
        primary = 0xFFFFFFFF.toInt(),      // Pure White (#FFFFFF)
        accent = 0xFF76FF03.toInt(),       // Fluorescent Lime-Green (#76FF03)
        secondary = 0xFFE8F0F5.toInt(),    // Crisp high-visibility near-white
        inactiveLane = 0xFFCFD8DC.toInt(), // Rendered at alpha 0.25~0.35 for high contrast vs active ribbon
        activeGreen = 0xFF00FF66.toInt(),  // Vivid Fluorescent Green (#00FF66)
        cautionAmber = 0xFFFFBF00.toInt(), // Bright Amber (#FFBF00, Pentile OLED tuned)
        dangerRed = 0xFFFF2A2A.toInt(),    // Crisp Alert Red
        divider = 0xFF37474F.toInt(),
        popupBg = 0xE60C1116.toInt(),
        popupBorder = 0xFF455A64.toInt()
    )

    // Mode A — BMW × Tiffany & Co. (Pure White + Tiffany Robin-Egg Luminous + Jade Green Max + 18K Gold + Ruby)
    val DAY_BMW_TIFFANY = HudPaletteTokens(
        background = 0xFF000000.toInt(),
        primary = 0xFFFFFFFF.toInt(),
        accent = 0xFF66F7E8.toInt(),       // Tiffany Robin-Egg Luminous (G=247)
        secondary = 0xFFE6ECEB.toInt(),    // Pearl Platinum
        inactiveLane = 0xFFC5D0CF.toInt(),
        activeGreen = 0xFF10FF9C.toInt(),  // Jade Emerald (G=255)
        cautionAmber = 0xFFFF5E1A.toInt(), // BMW Valencia Orange B44 (HUD-tuned)
        dangerRed = 0xFFE8364F.toInt(),    // Cartier Ruby Red
        divider = 0xFF283536.toInt(),
        popupBg = 0xE60B1213.toInt(),
        popupBorder = 0xFF3A4E50.toInt()
    )

    // Mode B [Default] — Genesis × Rolex Emerald & Hermès Feu Red / Brushed Champagne Gold
    val DAY_GENESIS_HERMES = HudPaletteTokens(
        background = 0xFF000000.toInt(),
        primary = 0xFFFFFFFF.toInt(),
        accent = 0xFF2CFF9A.toInt(),       // Rolex Imperial Emerald-Mint (G=255)
        secondary = 0xFFECE9E2.toInt(),    // Warm Ivory Silver
        inactiveLane = 0xFFCFCAC0.toInt(),
        activeGreen = 0xFF00FF85.toInt(),  // Imperial Emerald (G=255)
        cautionAmber = 0xFFF6C567.toInt(), // 24K Brushed Champagne Gold
        dangerRed = 0xFFF3472B.toInt(),    // Hermès Feu Vermilion Red
        divider = 0xFF2F3033.toInt(),
        popupBg = 0xE6111214.toInt(),
        popupBorder = 0xFF47484C.toInt()
    )

    // Mode C — MBUX AR × Bottega Veneta Parakeet Green & Hermès Orange / Rouge Casaque
    val DAY_MBUX_BOTTEGA = HudPaletteTokens(
        background = 0xFF000000.toInt(),
        primary = 0xFFFFFFFF.toInt(),
        accent = 0xFF3BFF7C.toInt(),       // Bottega Luminous Parakeet Green (G=255)
        secondary = 0xFFEAE6DF.toInt(),    // Warm Titanium
        inactiveLane = 0xFFC8C3BA.toInt(),
        activeGreen = 0xFF00FF7F.toInt(),  // Spring Emerald (G=255)
        cautionAmber = 0xFFFF5E1A.toInt(), // BMW Valencia Orange B44 (HUD-tuned)
        dangerRed = 0xFFEE2E3D.toInt(),    // Hermès Rouge Casaque
        divider = 0xFF2E3033.toInt(),
        popupBg = 0xE6101113.toInt(),
        popupBorder = 0xFF45484D.toInt()
    )

    // Mode D — CarPlay × Tiffany Aqua & Cartier Rose Gold / Crimson
    val DAY_CARPLAY_CARTIER = HudPaletteTokens(
        background = 0xFF000000.toInt(),
        primary = 0xFFFFFFFF.toInt(),
        accent = 0xFF7AEFE2.toInt(),       // Tiffany Aqua Soft (G=239)
        secondary = 0xFFEEEBE6.toInt(),    // Alabaster Silk
        inactiveLane = 0xFFCCC8C1.toInt(),
        activeGreen = 0xFF22FF9E.toInt(),  // Mint Jade (G=255)
        cautionAmber = 0xFFF5BC70.toInt(), // Cartier Rose-Champagne Gold
        dangerRed = 0xFFE82E4A.toInt(),    // Cartier Crimson Red
        divider = 0xFF323338.toInt(),
        popupBg = 0xE6131417.toInt(),
        popupBorder = 0xFF4B4D54.toInt()
    )

    fun dayTokensForStyle(designStyle: HudDesignStyle): HudPaletteTokens = when (designStyle) {
        HudDesignStyle.CLASSIC -> DAY
        HudDesignStyle.BMW_EDGE -> DAY_BMW_TIFFANY
        HudDesignStyle.GENESIS_SCULPT -> DAY_GENESIS_HERMES
        HudDesignStyle.MBUX_AR -> DAY_MBUX_BOTTEGA
        HudDesignStyle.CARPLAY_SOFT -> DAY_CARPLAY_CARTIER
    }

    // BMW Valencia Orange (B44, ~610nm) Night base palette (protects scotopic night vision & cuts blue glare)
    val NIGHT_BMW_ORANGE_BASE = HudPaletteTokens(
        background = 0xFF000000.toInt(),
        primary = 0xFFFF5E1A.toInt(),      // BMW Valencia Orange B44 (at 70% = #B24112)
        accent = 0xFFFF8A4C.toInt(),       // Luminous Valencia highlight for TBT distance / SCC / battery bar
        secondary = 0xFFD95820.toInt(),    // Muted Valencia for units, ETA, next turn, range
        inactiveLane = 0xFF6E2E14.toInt(), // Dark Valencia, zero cold blue glare
        activeGreen = 0xFF00E676.toInt(),  // Emerald green for LFA / HOLD / rec lane underline
        cautionAmber = 0xFFFFCC66.toInt(), // Warm champagne gold for TTC imminent TBT & camera (distinct from Valencia)
        dangerRed = 0xFFFF1E2D.toInt(),    // Vivid crimson red (distinct from Valencia orange)
        divider = 0xFF5C2610.toInt(),
        popupBg = 0xE6100805.toInt(),
        popupBorder = 0xFF7A3518.toInt()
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
        interpolateInto(nightBlend, DEFAULT_NIGHT_RATIO, out, HudDesignStyle.CLASSIC)
    }

    fun interpolateInto(
        nightBlend: Float,
        nightValueRatio: Float,
        out: ResolvedHudColors,
        designStyle: HudDesignStyle = HudDesignStyle.CLASSIC
    ) {
        val t = nightBlend.coerceIn(0f, 1f)
        val day = dayTokensForStyle(designStyle)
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
        out.primary = lerpColor(day.primary, night.primary, t)
        out.accent = lerpColor(day.accent, night.accent, t)
        out.secondary = lerpColor(day.secondary, night.secondary, t)
        out.inactiveLane = lerpColor(day.inactiveLane, night.inactiveLane, t)
        out.activeGreen = lerpColor(day.activeGreen, night.activeGreen, t)
        out.cautionAmber = lerpColor(day.cautionAmber, night.cautionAmber, t)
        out.dangerRed = lerpColor(day.dangerRed, night.dangerRed, t)
        out.divider = lerpColor(day.divider, night.divider, t)
        out.popupBg = lerpColor(day.popupBg, night.popupBg, t)
        out.popupBorder = lerpColor(day.popupBorder, night.popupBorder, t)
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
