package com.searchapk.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.searchapk.app.core.Provider
import com.searchapk.app.core.ThemeMode
import com.searchapk.app.ui.theme.AppTheme

/**
 * A provider's monogram: the first letter of its label on a rounded square. Generic on purpose
 * (no provider logo artwork), so a new [Provider] needs nothing here. The square keeps it apart
 * from the round person avatars. Decorative: callers name the provider in text (or, like the
 * account button, in their own description), so the letter is kept out of accessibility.
 */
@Composable
fun ProviderMark(
    provider: Provider,
    size: Dp,
    modifier: Modifier = Modifier,
    container: Color = AppTheme.colors.accentSoft,
    content: Color = AppTheme.colors.accent,
) {
    val fontSize = with(LocalDensity.current) { (size * 0.5f).toSp() }
    Box(
        modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.3f))
            .background(container)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Text(
            provider.label.first().uppercase(),
            color = content,
            style = MaterialTheme.typography.titleMedium.copy(
                fontSize = fontSize,
                lineHeight = fontSize,
                fontWeight = FontWeight.SemiBold,
            ),
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}

@Preview(name = "Provider marks")
@Composable
private fun ProviderMarkPreview() {
    AppTheme(ThemeMode.DARK) {
        Surface {
            Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Provider.entries.forEach { ProviderMark(it, 48.dp) }
                Provider.entries.forEach { ProviderMark(it, 32.dp, container = AppTheme.colors.accent, content = AppTheme.colors.onAccent) }
                Provider.entries.forEach { ProviderMark(it, 20.dp) }
            }
        }
    }
}
