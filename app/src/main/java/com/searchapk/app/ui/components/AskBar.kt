package com.searchapk.app.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Newspaper
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.searchapk.app.core.Focus
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.ThemeMode
import com.searchapk.app.ui.theme.AppTheme
import kotlinx.coroutines.launch

/** Icon for a search mode, shared by the ask bar and any screen that shows the mode. */
val SearchMode.icon: ImageVector
    get() = when (this) {
        SearchMode.FAST -> Icons.Outlined.Bolt
        SearchMode.SEARCH -> Icons.Outlined.Search
        SearchMode.PRO -> Icons.Outlined.AutoAwesome
        SearchMode.RESEARCH -> Icons.Outlined.TravelExplore
    }

/** Icon for a search focus. */
val Focus.icon: ImageVector
    get() = when (this) {
        Focus.WEB -> Icons.Outlined.Language
        Focus.ACADEMIC -> Icons.Outlined.School
        Focus.NEWS -> Icons.Outlined.Newspaper
        Focus.SOCIAL -> Icons.AutoMirrored.Outlined.Chat
        Focus.CODE -> Icons.Outlined.Code
    }

private const val MAX_VISIBLE_LINES = 6

/** Perplexity-style rounded ask field with mode + focus pickers and a send / stop button. */
@Composable
fun AskBar(
    value: String,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "Ask anything…",
    mode: SearchMode,
    onModeChange: (SearchMode) -> Unit,
    focus: Focus,
    onFocusChange: (Focus) -> Unit,
    busy: Boolean = false,
    onStop: () -> Unit = {},
    autoFocus: Boolean = false,
) {
    val colors = AppTheme.colors
    val typography = MaterialTheme.typography
    val canSubmit = value.isNotBlank() && !busy
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val interaction = remember { MutableInteractionSource() }
    val fieldFocused by interaction.collectIsFocusedAsState()
    var picker by rememberSaveable { mutableStateOf(Picker.NONE) }
    // Text set from outside (a restored draft, a failed ask coming back) gets the cursor at its end.
    var field by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    if (field.text != value) field = TextFieldValue(value, TextRange(value.length))

    if (autoFocus) {
        LaunchedEffect(Unit) {
            focusRequester.requestFocus()
            keyboard?.show()
        }
    }

    val submit = {
        if (canSubmit) {
            keyboard?.hide()
            onSubmit()
        }
    }

    val focusInput = {
        focusRequester.requestFocus()
        keyboard?.show()
    }
    val shape = MaterialTheme.shapes.large
    Box(modifier.fillMaxWidth()) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(colors.surfaceRaised)
                .border(1.dp, if (fieldFocused) colors.borderStrong else colors.border, shape)
                // Empty card space belongs to the text field; child chips and send still win.
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClickLabel = "Type a question") { focusInput() }
                .padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 8.dp),
        ) {
            BasicTextField(
            value = field,
            onValueChange = {
                field = it
                if (it.text != value) onValueChange(it.text)
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = 8.dp)
                .heightIn(min = 24.dp)
                .focusRequester(focusRequester),
            textStyle = typography.bodyLarge.copy(color = colors.textPrimary),
            cursorBrush = SolidColor(colors.accent),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Sentences,
                imeAction = ImeAction.Send,
            ),
            keyboardActions = KeyboardActions(onSend = { submit() }),
            singleLine = false,
            maxLines = MAX_VISIBLE_LINES,
            interactionSource = interaction,
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) {
                        Text(
                            placeholder,
                            style = typography.bodyLarge,
                            color = colors.textSubtle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    inner()
                }
            },
        )

        Spacer(Modifier.height(10.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClickLabel = "Type a question") { focusInput() },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                PickerChip(
                    icon = mode.icon,
                    label = mode.label,
                    contentDescription = "Search mode: ${mode.label}",
                    onClick = { picker = Picker.MODE },
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(6.dp))
                PickerChip(
                    icon = focus.icon,
                    label = if (focus == Focus.WEB) null else focus.label,
                    contentDescription = "Focus: ${focus.label}",
                    onClick = { picker = Picker.FOCUS },
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
            SendStopButton(busy = busy, enabled = canSubmit, onSend = submit, onStop = onStop)
        }
    }
    }

    when (picker) {
        Picker.MODE -> OptionSheet(
            title = "Search mode",
            options = SearchMode.entries,
            selected = mode,
            icon = { it.icon },
            label = { it.label },
            description = { it.description },
            onSelect = onModeChange,
            onDismiss = { picker = Picker.NONE },
        )
        Picker.FOCUS -> OptionSheet(
            title = "Focus",
            options = Focus.entries,
            selected = focus,
            icon = { it.icon },
            label = { it.label },
            description = { null },
            onSelect = onFocusChange,
            onDismiss = { picker = Picker.NONE },
        )
        Picker.NONE -> Unit
    }
}

private enum class Picker { NONE, MODE, FOCUS }

@Composable
private fun PickerChip(
    icon: ImageVector,
    label: String?,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AppTheme.colors
    Row(
        modifier
            .minimumInteractiveComponentSize()
            // A minimum, not a fixed height: at large font scales the label's line is taller than 34dp.
            .heightIn(min = 34.dp)
            .clip(CircleShape)
            .border(1.dp, colors.border, CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { this.contentDescription = contentDescription }
            .padding(start = 10.dp, end = if (label == null) 10.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = colors.textMuted, modifier = Modifier.size(18.dp))
        if (label != null) {
            Spacer(Modifier.width(6.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                color = colors.textMuted,
                maxLines = 1,
                // On a narrow screen at a large font scale the label shrinks first; if even the
                // smallest size does not fit, it ends in an ellipsis rather than a silent cut.
                autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = MaterialTheme.typography.labelLarge.fontSize),
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Icon(
                Icons.Outlined.ExpandMore,
                contentDescription = null,
                tint = colors.textSubtle,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun SendStopButton(busy: Boolean, enabled: Boolean, onSend: () -> Unit, onStop: () -> Unit) {
    val colors = AppTheme.colors
    Box(
        Modifier
            .size(48.dp)
            .clickable(
                enabled = busy || enabled,
                role = Role.Button,
                onClickLabel = if (busy) "Stop" else "Send",
                onClick = if (busy) onStop else onSend,
            )
            .semantics { contentDescription = if (busy) "Stop" else "Send" },
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = busy,
            transitionSpec = { (fadeIn() + scaleIn(initialScale = 0.8f)) togetherWith (fadeOut() + scaleOut(targetScale = 0.8f)) },
            label = "send-stop",
        ) { isBusy ->
            val fill by animateColorAsState(
                if (isBusy) colors.textPrimary else if (enabled) colors.accent else colors.surfaceSunken,
                label = "send-fill",
            )
            Box(
                Modifier.size(36.dp).clip(CircleShape).background(fill),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (isBusy) Icons.Rounded.Stop else Icons.Outlined.ArrowUpward,
                    contentDescription = null,
                    tint = if (isBusy || enabled) colors.onAccent else colors.textSubtle,
                    modifier = Modifier.size(if (isBusy) 18.dp else 20.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> OptionSheet(
    title: String,
    options: List<T>,
    selected: T,
    icon: (T) -> ImageVector,
    label: (T) -> String,
    description: (T) -> String?,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AppTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.surfaceRaised,
        contentColor = colors.textPrimary,
        scrimColor = colors.background.copy(alpha = if (colors.isDark) 0.7f else 0.5f),
    ) {
        // Scrolls so every option stays reachable in landscape and at large font sizes.
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 12.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp),
            )
            options.forEachIndexed { index, option ->
                if (index > 0) HorizontalDivider(Modifier.padding(start = 64.dp), thickness = Dp.Hairline, color = colors.border)
                OptionRow(
                    icon = icon(option),
                    label = label(option),
                    description = description(option),
                    selected = option == selected,
                    onClick = {
                        onSelect(option)
                        scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
                    },
                )
            }
        }
    }
}

@Composable
private fun OptionRow(icon: ImageVector, label: String, description: String?, selected: Boolean, onClick: () -> Unit) {
    val colors = AppTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(icon, contentDescription = null, tint = if (selected) colors.accent else colors.textMuted, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
            if (description != null) {
                Text(description, style = MaterialTheme.typography.bodyMedium, color = colors.textMuted)
            }
        }
        if (selected) {
            Icon(Icons.Outlined.Check, contentDescription = null, tint = colors.accent, modifier = Modifier.size(20.dp))
        }
    }
}

@Preview(name = "AskBar · light", widthDp = 380)
@Composable
private fun AskBarPreviewLight() {
    AppTheme(ThemeMode.LIGHT) {
        Surface {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AskBar("", {}, {}, mode = SearchMode.SEARCH, onModeChange = {}, focus = Focus.WEB, onFocusChange = {})
                AskBar(
                    "What changed in the latest Android release?",
                    {}, {},
                    mode = SearchMode.PRO, onModeChange = {}, focus = Focus.NEWS, onFocusChange = {},
                )
            }
        }
    }
}

@Preview(name = "AskBar · dark, busy", widthDp = 380)
@Composable
private fun AskBarPreviewDark() {
    AppTheme(ThemeMode.DARK) {
        Surface {
            Box(Modifier.padding(16.dp)) {
                AskBar(
                    "Ask a follow-up",
                    {}, {},
                    mode = SearchMode.RESEARCH, onModeChange = {}, focus = Focus.ACADEMIC, onFocusChange = {},
                    busy = true,
                )
            }
        }
    }
}
