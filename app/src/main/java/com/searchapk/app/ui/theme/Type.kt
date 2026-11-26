package com.searchapk.app.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.sp
import com.searchapk.app.R

/** JetBrains Mono NL Nerd Font Mono (SIL OFL 1.1), subset to the app's text ranges. */
val JetBrainsMono: FontFamily = FontFamily(
    Font(R.font.jetbrains_mono_regular, FontWeight.Normal),
    Font(R.font.jetbrains_mono_medium, FontWeight.Medium),
    Font(R.font.jetbrains_mono_semibold, FontWeight.SemiBold),
    Font(R.font.jetbrains_mono_bold, FontWeight.Bold),
)

private val Base = TextStyle(
    fontFamily = JetBrainsMono,
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.None,
    ),
)

/** The monospace widths need smaller sizes than the former proportional face. */
internal val AppTypography = Typography(
    displayLarge = Base.copy(fontSize = 40.sp, lineHeight = 48.sp, fontWeight = FontWeight.Medium),
    displayMedium = Base.copy(fontSize = 34.sp, lineHeight = 42.sp, fontWeight = FontWeight.Medium),
    displaySmall = Base.copy(fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.Medium),
    headlineLarge = Base.copy(fontSize = 26.sp, lineHeight = 34.sp, fontWeight = FontWeight.Medium),
    headlineMedium = Base.copy(fontSize = 22.sp, lineHeight = 30.sp, fontWeight = FontWeight.Medium),
    headlineSmall = Base.copy(fontSize = 20.sp, lineHeight = 27.sp, fontWeight = FontWeight.Medium),
    titleLarge = Base.copy(fontSize = 19.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = Base.copy(fontSize = 16.sp, lineHeight = 23.sp, fontWeight = FontWeight.Medium),
    titleSmall = Base.copy(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    bodyLarge = Base.copy(fontSize = 15.sp, lineHeight = 24.sp, fontWeight = FontWeight.Normal),
    bodyMedium = Base.copy(fontSize = 13.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal),
    bodySmall = Base.copy(fontSize = 12.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal),
    labelLarge = Base.copy(fontSize = 13.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    labelMedium = Base.copy(fontSize = 11.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    labelSmall = Base.copy(fontSize = 10.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium),
)
