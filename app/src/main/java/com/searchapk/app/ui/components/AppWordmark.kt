package com.searchapk.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.searchapk.app.core.ThemeMode
import com.searchapk.app.ui.theme.AppTheme

/** JetBrains Mono's x-height and ascender metrics as fractions of the em. */
private const val X_HEIGHT_EM = 0.55f
private const val ASCENDER_EM = 0.73f

/** The app's lock-up: [AppMark] beside "search" in lowercase JetBrains Mono. */
@Composable
fun AppWordmark(modifier: Modifier = Modifier, height: Dp = 40.dp) {
    val emHeight = height * 0.98f
    val fontSize = with(LocalDensity.current) { emHeight.toSp() }
    Row(
        modifier.semantics(mergeDescendants = true) { contentDescription = "Search" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppMark(size = height * 0.84f)
        Spacer(Modifier.width(height * 0.24f))
        Text(
            text = "search",
            modifier = Modifier
                // Measure at natural size (a fixed-height box clips the glyphs) and place by baseline.
                .layout { measurable, _ ->
                    val placeable = measurable.measure(Constraints())
                    val boxHeight = height.roundToPx()
                    val ink = emHeight.toPx() * (X_HEIGHT_EM + ASCENDER_EM) / 2f
                    val y = ((boxHeight - ink) / 2f + ink - placeable[FirstBaseline]).toInt()
                    layout(placeable.width, boxHeight) { placeable.place(0, y) }
                },
            color = MaterialTheme.colorScheme.onBackground,
            style = MaterialTheme.typography.displayLarge.copy(
                fontSize = fontSize,
                fontWeight = FontWeight.Medium,
                letterSpacing = (-0.04).em,
            ),
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Preview(name = "Wordmark")
@Composable
private fun AppWordmarkPreview() {
    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
        AppTheme(ThemeMode.LIGHT) {
            Surface { AppWordmark(Modifier.padding(16.dp)) }
        }
        AppTheme(ThemeMode.DARK) {
            Surface { AppWordmark(Modifier.padding(16.dp), height = 24.dp) }
        }
    }
}
