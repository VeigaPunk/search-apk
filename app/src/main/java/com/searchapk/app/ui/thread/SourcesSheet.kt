package com.searchapk.app.ui.thread

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.searchapk.app.core.Source
import com.searchapk.app.ui.components.Favicon
import com.searchapk.app.ui.theme.AppTheme

/** Every source of a turn, numbered as the answer cites them. Tapping a row opens the page. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SourcesSheet(sources: List<Source>, onOpenSource: (Source) -> Unit, onDismiss: () -> Unit) {
    val colors = AppTheme.colors
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(),
        containerColor = colors.surfaceRaised,
        contentColor = colors.textPrimary,
        scrimColor = colors.background.copy(alpha = if (colors.isDark) 0.7f else 0.5f),
        // The list scrolls under the navigation bar and pads its end instead.
        contentWindowInsets = { WindowInsets.statusBars },
    ) {
        SourcesList(sources, onOpenSource)
    }
}

@Composable
internal fun SourcesList(sources: List<Source>, onOpenSource: (Source) -> Unit, modifier: Modifier = Modifier) {
    val colors = AppTheme.colors
    val navigationBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Sources",
                style = MaterialTheme.typography.titleLarge,
                color = colors.textPrimary,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            Text("${sources.size}", style = MaterialTheme.typography.labelLarge, color = colors.textSubtle)
        }
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = navigationBar + 12.dp)) {
            itemsIndexed(sources, key = { index, source -> source.url + "#" + index }) { index, source ->
                if (index > 0) HorizontalDivider(Modifier.padding(start = 64.dp, end = 24.dp), thickness = Dp.Hairline, color = colors.border)
                SourceRow(index + 1, source, onClick = { onOpenSource(source) })
            }
        }
    }
}

private val Whitespace = Regex("""\s+""")

@Composable
private fun SourceRow(number: Int, source: Source, onClick: () -> Unit) {
    val colors = AppTheme.colors
    val type = MaterialTheme.typography
    val domain = remember(source.url) { source.domain }
    val date = remember(source.publishedDate) { formatPublishedDate(source.publishedDate) }
    val snippet = remember(source.snippet) { source.snippet?.trim()?.replace(Whitespace, " ") }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = 24.dp, end = 24.dp, top = 14.dp, bottom = 16.dp),
    ) {
        Box(
            Modifier.padding(top = 1.dp).size(24.dp).clip(CircleShape).background(colors.surfaceSunken),
            contentAlignment = Alignment.Center,
        ) {
            Text("$number", style = type.labelSmall, color = colors.textMuted)
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Favicon(source.favicon, domain, size = 16.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    listOfNotNull(domain, date).joinToString(" · "),
                    style = type.labelMedium,
                    color = colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                source.title.ifBlank { source.url },
                style = type.titleSmall,
                color = colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!snippet.isNullOrEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text(snippet, style = type.bodyMedium, color = colors.textMuted, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
