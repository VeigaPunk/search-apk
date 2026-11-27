package com.searchapk.app.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * Extra design tokens beyond the Material 3 colour scheme. Screens read them with
 * `AppTheme.colors` instead of hard-coding colours.
 *
 * Surfaces, from lowest to highest: `MaterialTheme.colorScheme.background` (page) →
 * [surfaceSunken] (wells, inline code, pressed rows) → [surfaceRaised] (cards, ask bar, sheets).
 */
@Immutable
data class AppColors(
    val isDark: Boolean,
    /** Page background (same as `colorScheme.background`). */
    val background: Color,
    /** Cards, the ask bar, chips, bottom sheets. */
    val surfaceRaised: Color,
    /** Recessed areas: code blocks, pressed rows, skeleton base. */
    val surfaceSunken: Color,
    /** Hairline borders and dividers (1.dp or `Dp.Hairline`). */
    val border: Color,
    /** Borders that must read clearly: focused fields, outlined buttons. */
    val borderStrong: Color,
    /** Primary text (same as `colorScheme.onBackground`). */
    val textPrimary: Color,
    /** Secondary text: metadata, domains, captions. */
    val textMuted: Color,
    /** Tertiary text: placeholders, disabled labels, timestamps. */
    val textSubtle: Color,
    /** The single accent (blue): links, citations, the send button, selection. */
    val accent: Color,
    /** Content drawn on top of [accent]. */
    val onAccent: Color,
    /** Low-emphasis accent fill: selected chips, citation pills. */
    val accentSoft: Color,
    /** Errors and destructive actions. */
    val danger: Color,
    /** Low-emphasis fill behind error content. */
    val dangerSoft: Color,
    /** Base and highlight of the skeleton shimmer. */
    val shimmerBase: Color,
    val shimmerHighlight: Color,
)

/** The accent blue. The light theme uses it as-is; the dark theme lifts it for contrast on near-black. */
internal val AccentBlue = Color(0xFF1F40ED)
internal val AccentBlueLifted = Color(0xFF91A4FF)

internal val LightAppColors = AppColors(
    isDark = false,
    background = Color(0xFFFBFBF8),
    surfaceRaised = Color(0xFFFFFFFF),
    surfaceSunken = Color(0xFFF2F2EE),
    border = Color(0xFFE6E5DF),
    borderStrong = Color(0xFFCFCEC6),
    textPrimary = Color(0xFF15171A),
    textMuted = Color(0xFF5F6368),
    textSubtle = Color(0xFF6A6E72),
    accent = AccentBlue,
    onAccent = Color(0xFFFFFFFF),
    accentSoft = Color(0xFFE8ECFE),
    danger = Color(0xFFCC2A1F),
    dangerSoft = Color(0xFFFCEDEB),
    shimmerBase = Color(0xFFEDECE7),
    shimmerHighlight = Color(0xFFF8F8F5),
)

internal val DarkAppColors = AppColors(
    isDark = true,
    background = Color(0xFF111212),
    surfaceRaised = Color(0xFF1C1D1D),
    surfaceSunken = Color(0xFF181919),
    border = Color(0xFF2A2C2C),
    borderStrong = Color(0xFF3B3E3E),
    textPrimary = Color(0xFFECECE9),
    textMuted = Color(0xFF9DA0A0),
    textSubtle = Color(0xFF838787),
    accent = AccentBlueLifted,
    onAccent = Color(0xFF111212),
    accentSoft = Color(0xFF1C2347),
    danger = Color(0xFFFF7A70),
    dangerSoft = Color(0xFF2E1A18),
    shimmerBase = Color(0xFF1A1B1B),
    shimmerHighlight = Color(0xFF262828),
)
