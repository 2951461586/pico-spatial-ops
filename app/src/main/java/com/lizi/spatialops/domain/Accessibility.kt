package com.lizi.spatialops.domain

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Accessibility settings and the maths behind them: text scaling, a
 * high-contrast palette, WCAG contrast ratios and non-colour glyphs.
 *
 * Pure Kotlin like the rest of the domain layer: colours are ARGB [Long]s
 * the UI wraps in Compose `Color`s, so the contrast claims in the README
 * are unit-tested numbers, not eyeballed hex codes. Settings live on the
 * shared [OpsStore], so one toggle on the agent board re-renders every
 * window in the room — an operator who needs bigger text needs it on the
 * quota wall too, not just where they found the button.
 */
object Accessibility {

    /**
     * Text-size steps the board cycles through. 0.85 is for operators who
     * want more rows per window; 1.3 is the largest step that still keeps
     * the four-window layout usable without reflowing cards.
     */
    val TEXT_SCALES: List<Double> = listOf(0.85, 1.0, 1.15, 1.3)

    /** WCAG 2.1 AA minimum contrast for normal text. */
    const val AA_NORMAL_TEXT: Double = 4.5

    /** WCAG 2.1 AA minimum contrast for large text (≥18sp, or 14sp bold). */
    const val AA_LARGE_TEXT: Double = 3.0

    /** Minimum touch/pointing target edge, dp (WCAG 2.5.8 / platform HIG). */
    const val MIN_TARGET_DP: Int = 48

    data class Settings(
        val textScale: Double = 1.0,
        val highContrast: Boolean = false,
    ) {
        init {
            require(textScale in TEXT_SCALES) {
                "textScale $textScale is not one of $TEXT_SCALES"
            }
        }

        /** Next text-size step, wrapping from largest back to smallest. */
        fun cycleTextScale(): Settings {
            val next = TEXT_SCALES[(TEXT_SCALES.indexOf(textScale) + 1) % TEXT_SCALES.size]
            return copy(textScale = next)
        }

        fun toggledContrast(): Settings = copy(highContrast = !highContrast)

        /** "100%" / "115%" label for the settings button. */
        val textScaleLabel: String get() = "${(textScale * 100).toInt()}%"

        /** Effective size of a [baseSp] text under this scale. */
        fun scaledSp(baseSp: Double): Double = baseSp * textScale
    }

    /**
     * One room palette. [ink] is the window background, [panel] the card
     * background and [selected] the highlighted-card background; every other
     * field is a text/foreground colour rendered on one of those three.
     */
    data class Palette(
        val ink: Long,
        val panel: Long,
        val selected: Long,
        val primaryText: Long,
        val muted: Long,
        val accent: Long,
        val good: Long,
        val warn: Long,
        val bad: Long,
        val critical: Long,
    ) {
        val backgrounds: List<Long> get() = listOf(ink, panel, selected)
        val foregrounds: List<Long>
            get() = listOf(primaryText, muted, accent, good, warn, bad, critical)

        /** Worst foreground-on-background ratio in the palette. */
        fun worstContrast(): Double =
            foregrounds.minOf { fg -> backgrounds.minOf { bg -> contrastRatio(fg, bg) } }
    }

    /**
     * The original room colours. Mostly AA-clean, with one known miss:
     * [Palette.critical] pink on [Palette.panel] is ~4.4:1, under the 4.5:1
     * normal-text bar — the unit tests pin that so the high-contrast
     * palette has a measured reason to exist.
     */
    val STANDARD_PALETTE = Palette(
        ink = 0xFF10141C,
        panel = 0xFF1B2230,
        selected = 0xFF24304A,
        primaryText = 0xFFFFFFFF,
        muted = 0xFF9AA7BD,
        accent = 0xFF4CC9F0,
        good = 0xFF51CF66,
        warn = 0xFFFFC94D,
        bad = 0xFFFF6B6B,
        critical = 0xFFFF2E63,
    )

    /**
     * Near-black backgrounds and brightened foregrounds. Every foreground
     * clears AA normal-text (≥4.5:1) on every background; the worst pair
     * (critical on selected) is ~5.3:1. Asserted in the unit tests.
     */
    val HIGH_CONTRAST_PALETTE = Palette(
        ink = 0xFF000000,
        panel = 0xFF0A0E14,
        selected = 0xFF1A2436,
        primaryText = 0xFFFFFFFF,
        muted = 0xFFC3CEDD,
        accent = 0xFF7AD7FF,
        good = 0xFF7BE495,
        warn = 0xFFFFD97A,
        bad = 0xFFFF8A8A,
        critical = 0xFFFF5C8A,
    )

    fun paletteFor(settings: Settings): Palette =
        if (settings.highContrast) HIGH_CONTRAST_PALETTE else STANDARD_PALETTE

    /** WCAG 2.1 relative luminance of an ARGB colour (alpha ignored). */
    fun relativeLuminance(argb: Long): Double {
        fun channel(shift: Int): Double {
            val srgb = ((argb shr shift) and 0xFF).toDouble() / 255.0
            return if (srgb <= 0.03928) srgb / 12.92
            else ((srgb + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }

    /** WCAG 2.1 contrast ratio, 1.0 (identical) to 21.0 (black on white). */
    fun contrastRatio(foreground: Long, background: Long): Double {
        val fg = relativeLuminance(foreground)
        val bg = relativeLuminance(background)
        return (max(fg, bg) + 0.05) / (min(fg, bg) + 0.05)
    }

    fun meetsAA(foreground: Long, background: Long, largeText: Boolean = false): Boolean =
        contrastRatio(foreground, background) >=
            if (largeText) AA_LARGE_TEXT else AA_NORMAL_TEXT

    /**
     * Shape marker per agent status, so status is never colour-only:
     * filled = up, half = busy, triangle = degraded, cross = offline.
     * Distinct under red/green colour-vision deficiency, unlike the
     * good/warn/bad hues they sit next to.
     */
    fun statusGlyph(status: AgentStatus): String = when (status) {
        AgentStatus.ONLINE -> "●"
        AgentStatus.BUSY -> "◐"
        AgentStatus.DEGRADED -> "▲"
        AgentStatus.OFFLINE -> "✕"
    }

    /** Shape marker per log severity, escalating with the level. */
    fun severityGlyph(severity: Severity): String = when (severity) {
        Severity.INFO -> "ℹ"
        Severity.WARN -> "▲"
        Severity.ERROR -> "✕"
        Severity.CRITICAL -> "⬢"
    }
}
