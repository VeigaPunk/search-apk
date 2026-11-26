package com.searchapk.app.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.searchapk.app.ui.theme.AppTheme

/** The app's mark in the theme accent; decorative (callers describe it). */
@Composable
fun AppMark(size: Dp, modifier: Modifier = Modifier) {
    val colors = AppTheme.colors
    val mark = remember(colors.accent, colors.onAccent) { appMark(colors.accent, colors.onAccent) }
    Image(rememberVectorPainter(mark), contentDescription = null, modifier = modifier.size(size))
}

/**
 * A lens (a ring and a short handle, round-capped strokes) on a [disc]. Original artwork; the
 * launcher, monochrome and splash drawables in `res/drawable` use the same geometry.
 */
private fun appMark(disc: Color, glyph: Color): ImageVector =
    ImageVector.Builder("AppMark", 24.dp, 24.dp, viewportWidth = 64f, viewportHeight = 64f).apply {
        path(fill = SolidColor(disc)) {
            moveTo(32f, 0f)
            arcTo(32f, 32f, 0f, isMoreThanHalf = true, isPositiveArc = true, 31.99f, 0f)
            close()
        }
        path(stroke = SolidColor(glyph), strokeLineWidth = 5.6f, strokeLineCap = StrokeCap.Round) {
            // Ring centred at (29.6, 29.6), r = 11; the handle continues its 45° diagonal.
            moveTo(29.6f, 18.6f)
            arcTo(11f, 11f, 0f, isMoreThanHalf = true, isPositiveArc = true, 29.59f, 18.6f)
            moveTo(37.4f, 37.4f)
            lineTo(45.4f, 45.4f)
        }
    }.build()
