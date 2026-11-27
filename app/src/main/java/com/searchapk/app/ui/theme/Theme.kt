package com.searchapk.app.ui.theme

import android.os.Build
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.searchapk.app.core.ThemeMode

private val LocalAppColors = staticCompositionLocalOf { LightAppColors }
private val LightScheme = LightAppColors.toColorScheme()
private val DarkScheme = DarkAppColors.toColorScheme()

/**
 * App theme: Material 3 colour scheme, JetBrains Mono typography, generous shapes, plus [AppTheme.colors].
 * Also sets the system-bar icon colour to match the in-app theme (which may differ from the system's).
 */
@Composable
fun AppTheme(themeMode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val colors = if (dark) DarkAppColors else LightAppColors

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = view.context.findActivity()?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
                if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                    // Android 8-9 has no automatic contrast scrim on a transparent bar.
                    // Use the in-app theme: system night mode is unavailable on Android 8.
                    window.navigationBarColor = colors.background.copy(alpha = 0.8f).toArgb()
                }
            }
        }
    }

    CompositionLocalProvider(LocalAppColors provides colors) {
        MaterialTheme(
            colorScheme = if (dark) DarkScheme else LightScheme,
            typography = AppTypography,
            shapes = AppShapes,
            content = content,
        )
    }
}

object AppTheme {
    /** Extra tokens for the current theme; see [AppColors]. */
    val colors: AppColors
        @Composable @ReadOnlyComposable
        get() = LocalAppColors.current
}

/**
 * Material components read these roles. Surfaces stay flat (no tonal tint): containers map to
 * the page / raised / sunken greys so menus, sheets and dialogs match the rest of the app.
 */
private fun AppColors.toColorScheme(): ColorScheme {
    val base = if (isDark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = accent,
        onPrimary = onAccent,
        primaryContainer = accentSoft,
        onPrimaryContainer = accent,
        inversePrimary = if (isDark) AccentBlue else AccentBlueLifted,
        secondary = textPrimary,
        onSecondary = background,
        secondaryContainer = surfaceSunken,
        onSecondaryContainer = textPrimary,
        tertiary = accent,
        onTertiary = onAccent,
        tertiaryContainer = accentSoft,
        onTertiaryContainer = accent,
        background = background,
        onBackground = textPrimary,
        surface = background,
        onSurface = textPrimary,
        surfaceVariant = surfaceSunken,
        onSurfaceVariant = textMuted,
        surfaceTint = Color.Transparent,
        inverseSurface = textPrimary,
        inverseOnSurface = background,
        error = danger,
        onError = onAccent,
        errorContainer = dangerSoft,
        onErrorContainer = danger,
        outline = borderStrong,
        outlineVariant = border,
        scrim = Color.Black,
        surfaceBright = surfaceRaised,
        surfaceDim = surfaceSunken,
        surfaceContainerLowest = background,
        surfaceContainerLow = surfaceRaised,
        surfaceContainer = surfaceRaised,
        surfaceContainerHigh = surfaceRaised,
        surfaceContainerHighest = surfaceSunken,
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
