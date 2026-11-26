package com.searchapk.app.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.searchapk.app.core.ThemeMode
import com.searchapk.app.ui.theme.AppTheme

private val SkeletonShape = RoundedCornerShape(8.dp)

/**
 * Shimmering placeholder block for loading states. Give it a size through [modifier]
 * (e.g. `Modifier.fillMaxWidth(0.8f).height(14.dp)`); override the 8dp rounding with `clip`.
 */
@Composable
fun Skeleton(modifier: Modifier = Modifier) {
    val colors = AppTheme.colors
    val progress = rememberInfiniteTransition(label = "skeleton")
        .animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1_300, easing = LinearEasing), RepeatMode.Restart),
            label = "skeleton-sweep",
        )
    Spacer(
        modifier
            .clip(SkeletonShape)
            .clearAndSetSemantics { }
            .drawBehind {
                // A soft highlight band sweeps left to right, starting and ending off-block.
                val band = size.width.coerceAtLeast(size.height * 4) * 0.6f
                val x = -band + (size.width + 2 * band) * progress.value
                drawRect(
                    Brush.linearGradient(
                        0f to colors.shimmerBase,
                        0.5f to colors.shimmerHighlight,
                        1f to colors.shimmerBase,
                        start = Offset(x - band / 2, 0f),
                        end = Offset(x + band / 2, size.height),
                    ),
                )
            },
    )
}

@Preview(name = "Skeleton", widthDp = 360)
@Composable
private fun SkeletonPreview() {
    AppTheme(ThemeMode.DARK) {
        Surface {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Skeleton(Modifier.fillMaxWidth(0.7f).height(26.dp))
                Skeleton(Modifier.fillMaxWidth().height(14.dp))
                Skeleton(Modifier.fillMaxWidth().height(14.dp))
                Skeleton(Modifier.fillMaxWidth(0.55f).height(14.dp))
                Skeleton(Modifier.size(64.dp))
            }
        }
    }
}
