package com.entropic.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable

/**
 * Canonical ENTROPIC // DATUM design language tokens.
 *
 * Pure Kotlin + Android SDK only. Shared verbatim across EntropicUI,
 * EntropicLinux, and EntropicCast:
 * - Flat matte grounds, zero blur, zero glow, zero decorative gradients.
 * - 1dp hairline rules divide open fields; machined 0-4dp corners only.
 * - Single signal accent (#E05A2B vermilion) reserved for live/active state.
 * - Pinned dark HUD tokens keep Linux desktop overlays glare-free under Drafting Paper.
 */
object DatumTokens {

    // Graphite Matte (default dark)
    const val HEX_GROUND = "#111214"
    const val HEX_WELL = "#0A0B0C"
    const val HEX_PLATE = "#191B1E"
    const val HEX_PLATE_HOVER = "#22252A"
    const val HEX_RULE = "#2A2D32"
    const val HEX_RULE_ACTIVE = "#474C54"
    const val HEX_INK = "#ECEAE4"
    const val HEX_INK_SECONDARY = "#9E9C94"
    const val HEX_INK_MUTED = "#63615A"
    const val HEX_SIGNAL = "#E05A2B"
    const val HEX_SIGNAL_WASH = "#24E05A2B"
    const val HEX_PROVEN = "#7DA678"
    const val HEX_CAUTION = "#D4A14A"
    const val HEX_STOP = "#C94A4A"
    const val HEX_SCRIM = "#8A000000"

    // Drafting Paper (optional light preset)
    const val HEX_PAPER_GROUND = "#ECE9E2"
    const val HEX_PAPER_WELL = "#E1DDD4"
    const val HEX_PAPER_PLATE = "#F6F4EF"
    const val HEX_PAPER_PLATE_HOVER = "#E5E1D7"
    const val HEX_PAPER_RULE = "#C8C3B8"
    const val HEX_PAPER_RULE_ACTIVE = "#8F8A7E"
    const val HEX_PAPER_INK = "#17181A"
    const val HEX_PAPER_INK_SECONDARY = "#52504A"
    const val HEX_PAPER_INK_MUTED = "#8A867C"
    const val HEX_PAPER_SIGNAL = "#C8431A"
    const val HEX_PAPER_SIGNAL_WASH = "#1FC8431A"
    const val HEX_PAPER_PROVEN = "#4B7546"
    const val HEX_PAPER_CAUTION = "#9E6E1A"
    const val HEX_PAPER_STOP = "#A62E2E"
    const val HEX_PAPER_SCRIM = "#6617181A"

    // Pinned matte dark HUD tokens (never invert pale over live Wayland/Linux canvases)
    const val HEX_HUD_GROUND = "#111214"
    const val HEX_HUD_RULE = "#2A2D32"
    const val HEX_HUD_INK = "#ECEAE4"

    val GROUND: Int = Color.parseColor(HEX_GROUND)
    val WELL: Int = Color.parseColor(HEX_WELL)
    val PLATE: Int = Color.parseColor(HEX_PLATE)
    val PLATE_HOVER: Int = Color.parseColor(HEX_PLATE_HOVER)
    val RULE: Int = Color.parseColor(HEX_RULE)
    val RULE_ACTIVE: Int = Color.parseColor(HEX_RULE_ACTIVE)
    val INK: Int = Color.parseColor(HEX_INK)
    val INK_SECONDARY: Int = Color.parseColor(HEX_INK_SECONDARY)
    val INK_MUTED: Int = Color.parseColor(HEX_INK_MUTED)
    val SIGNAL: Int = Color.parseColor(HEX_SIGNAL)
    val SIGNAL_WASH: Int = Color.parseColor(HEX_SIGNAL_WASH)
    val PROVEN: Int = Color.parseColor(HEX_PROVEN)
    val CAUTION: Int = Color.parseColor(HEX_CAUTION)
    val STOP: Int = Color.parseColor(HEX_STOP)
    val SCRIM: Int = Color.parseColor(HEX_SCRIM)

    val PAPER_GROUND: Int = Color.parseColor(HEX_PAPER_GROUND)
    val PAPER_WELL: Int = Color.parseColor(HEX_PAPER_WELL)
    val PAPER_PLATE: Int = Color.parseColor(HEX_PAPER_PLATE)
    val PAPER_PLATE_HOVER: Int = Color.parseColor(HEX_PAPER_PLATE_HOVER)
    val PAPER_RULE: Int = Color.parseColor(HEX_PAPER_RULE)
    val PAPER_RULE_ACTIVE: Int = Color.parseColor(HEX_PAPER_RULE_ACTIVE)
    val PAPER_INK: Int = Color.parseColor(HEX_PAPER_INK)
    val PAPER_INK_SECONDARY: Int = Color.parseColor(HEX_PAPER_INK_SECONDARY)
    val PAPER_INK_MUTED: Int = Color.parseColor(HEX_PAPER_INK_MUTED)
    val PAPER_SIGNAL: Int = Color.parseColor(HEX_PAPER_SIGNAL)
    val PAPER_SIGNAL_WASH: Int = Color.parseColor(HEX_PAPER_SIGNAL_WASH)
    val PAPER_PROVEN: Int = Color.parseColor(HEX_PAPER_PROVEN)
    val PAPER_CAUTION: Int = Color.parseColor(HEX_PAPER_CAUTION)
    val PAPER_STOP: Int = Color.parseColor(HEX_PAPER_STOP)
    val PAPER_SCRIM: Int = Color.parseColor(HEX_PAPER_SCRIM)

    // Spatial constants (dp)
    const val RAIL_HEIGHT_PHONE_DP = 40
    const val RAIL_HEIGHT_TV_DP = 54
    const val DOCK_HEIGHT_PHONE_DP = 44
    const val DOCK_HEIGHT_TV_DP = 58
    const val OUTER_MARGIN_X_PHONE_DP = 32
    const val OUTER_MARGIN_X_TV_DP = 44
    const val OUTER_MARGIN_Y_PHONE_DP = 24
    const val OUTER_MARGIN_Y_TV_DP = 32
    const val MAX_MEASURE_CAP_DP = 440
    const val COMPACT_WIDTH_BREAKPOINT_DP = 600
    const val RADIUS_SEAM_DP = 0f
    const val RADIUS_WELL_DP = 2f
    const val RADIUS_BUTTON_DP = 4f
    const val RULE_STROKE_DP = 1f
    const val TICK_STROKE_DP = 2f
    const val TV_SCALE_MULTIPLIER = 1.35f

    fun tvScale(base: Float, isTv: Boolean): Float =
        if (isTv) base * TV_SCALE_MULTIPLIER else base

    fun flatRect(
        context: Context,
        fillColor: Int,
        strokeColor: Int = Color.TRANSPARENT,
        strokeDp: Float = 0f,
        radiusDp: Float = RADIUS_SEAM_DP
    ): GradientDrawable = DatumDrawables.flatPlate(context, fillColor, strokeColor, strokeDp, radiusDp)

    /**
     * Computes a flat tint wash matching the active signal accent (zero glow),
     * preventing vermilion wash desync when users select brass/cobalt/custom accents.
     */
    fun signalWashFor(accentColor: Int, isLight: Boolean): Int {
        val alpha = if (isLight) 0x1F else 0x24
        return Color.argb(alpha, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
    }

    fun isLightTheme(theme: ThemeState): Boolean = isLightColor(safeColor(theme.canvasBg, GROUND))

    fun groundColor(theme: ThemeState): Int = safeColor(theme.canvasBg, GROUND)

    fun wellColor(theme: ThemeState): Int =
        safeColor(theme.capsuleBg, if (isLightTheme(theme)) PAPER_WELL else WELL)

    fun plateColor(theme: ThemeState): Int =
        safeColor(theme.surfaceBg, if (isLightTheme(theme)) PAPER_PLATE else PLATE)

    fun ruleColor(theme: ThemeState): Int =
        safeColor(theme.border, if (isLightTheme(theme)) PAPER_RULE else RULE)

    fun ruleActiveColor(theme: ThemeState): Int =
        if (isLightTheme(theme)) PAPER_RULE_ACTIVE else RULE_ACTIVE

    fun inkColor(theme: ThemeState): Int =
        safeColor(theme.textPrimary, if (isLightTheme(theme)) PAPER_INK else INK)

    fun inkSecondaryColor(theme: ThemeState): Int =
        safeColor(theme.textMuted, if (isLightTheme(theme)) PAPER_INK_SECONDARY else INK_SECONDARY)

    fun inkMutedColor(theme: ThemeState): Int =
        if (isLightTheme(theme)) PAPER_INK_MUTED else INK_MUTED

    fun signalColor(theme: ThemeState): Int =
        safeColor(theme.accent, if (isLightTheme(theme)) PAPER_SIGNAL else SIGNAL)

    fun signalWashColor(theme: ThemeState): Int =
        signalWashFor(signalColor(theme), isLightTheme(theme))

    /**
     * Resolves a semantic status color that respects light ("Drafting Paper") vs dark polarity.
     */
    fun provenColor(theme: ThemeState): Int =
        if (isLightTheme(theme)) PAPER_PROVEN else PROVEN

    fun cautionColor(theme: ThemeState): Int =
        safeColor(theme.accentSecondary, if (isLightTheme(theme)) PAPER_CAUTION else CAUTION)

    fun stopColor(theme: ThemeState): Int =
        if (isLightTheme(theme)) PAPER_STOP else STOP

    fun hoverPlateColor(theme: ThemeState): Int =
        if (isLightTheme(theme)) PAPER_PLATE_HOVER else PLATE_HOVER

    fun scrimColor(theme: ThemeState): Int {
        val base = if (isLightTheme(theme)) PAPER_INK else Color.BLACK
        return withAlpha(base, theme.scrimStrength)
    }
}
