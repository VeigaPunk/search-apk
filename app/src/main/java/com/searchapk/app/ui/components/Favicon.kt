package com.searchapk.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.searchapk.app.core.ThemeMode
import com.searchapk.app.ui.theme.AppTheme

/**
 * Round favicon with a letter fallback built from the domain.
 *
 * The letter is always drawn underneath; the image covers it once loaded, so loading and
 * failed states both show the letter. A null [url] falls back to `https://<domain>/favicon.ico`.
 * Decorative: every caller shows the domain or title beside it, so the letter is kept out of
 * accessibility.
 */
@Composable
fun Favicon(url: String?, domain: String, modifier: Modifier = Modifier, size: Dp = 16.dp) {
    val colors = AppTheme.colors
    val host = domain.removePrefix("www.")
    val letter = host.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "•"
    val model = remember(url, host) {
        url?.takeIf { it.isNotBlank() } ?: host.takeIf { it.contains('.') && ' ' !in it }?.let { "https://$it/favicon.ico" }
    }
    val fontSize = with(LocalDensity.current) { (size * 0.56f).toSp() }

    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(colors.surfaceSunken)
            .border(Dp.Hairline, colors.border, CircleShape)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Text(
            letter,
            color = colors.textMuted,
            fontSize = fontSize,
            lineHeight = fontSize,
            fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.labelSmall,
        )
        if (model != null) {
            AsyncImage(
                model = model,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(size).clip(CircleShape),
            )
        }
    }
}

@Preview(name = "Favicon fallbacks")
@Composable
private fun FaviconPreview() {
    AppTheme(ThemeMode.LIGHT) {
        Surface {
            Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Favicon(url = null, domain = "wikipedia.org")
                Favicon(url = null, domain = "nature.com", size = 20.dp)
                Favicon(url = null, domain = "arxiv.org", size = 28.dp)
                Favicon(url = null, domain = "", size = 28.dp)
            }
        }
    }
}
