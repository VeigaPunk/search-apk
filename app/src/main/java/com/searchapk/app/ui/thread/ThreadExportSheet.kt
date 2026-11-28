package com.searchapk.app.ui.thread

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.searchapk.app.ui.theme.AppTheme

internal enum class ThreadExportFormat(val mimeType: String, val extension: String, val label: String) {
    MARKDOWN("text/markdown", "md", "Markdown (.md)"),
    PDF("application/pdf", "pdf", "PDF (.pdf)"),
    PLAIN_TEXT("text/plain", "txt", "Plain text (.txt)"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ThreadExportSheet(
    /** Which answers the export leaves out, e.g. "1 answer from Brave Search is not included."; null when none. */
    leftOut: String?,
    onSelect: (ThreadExportFormat) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AppTheme.colors
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surfaceRaised,
        contentColor = colors.textPrimary,
        scrimColor = colors.background.copy(alpha = if (colors.isDark) 0.7f else 0.5f),
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 12.dp)) {
            Text(
                "Export thread",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = if (leftOut == null) 8.dp else 4.dp),
            )
            if (leftOut != null) {
                Text(
                    leftOut,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                    modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 12.dp),
                )
            }
            ThreadExportFormat.entries.forEachIndexed { index, format ->
                if (index > 0) HorizontalDivider(color = colors.border, thickness = Dp.Hairline)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) { onSelect(format) }
                        .padding(horizontal = 24.dp, vertical = 16.dp),
                ) {
                    Text(format.label, style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary)
                }
            }
        }
    }
}
