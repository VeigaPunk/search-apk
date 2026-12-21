package com.searchapk.app.ui.library

import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxDefaults
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.searchapk.app.AppContainer
import com.searchapk.app.core.AuthState
import com.searchapk.app.core.Provider
import com.searchapk.app.core.Session
import com.searchapk.app.core.ThemeMode
import com.searchapk.app.ui.home.AccountButton
import com.searchapk.app.ui.theme.AppTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun LibraryScreen(container: AppContainer, onOpenThread: (String) -> Unit, onOpenSettings: () -> Unit) {
    val viewModel = viewModel {
        LibraryViewModel(container.threads, container.engine, container.settings, savedState = createSavedStateHandle())
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val auth by container.auth.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val activity = LocalActivity.current

    // Keeps "5m ago" and the day groups current while the tab is shown.
    LaunchedEffect(viewModel) {
        while (true) {
            viewModel.refreshTime()
            delay(60_000)
        }
    }

    // The view model owns the undo window; this only shows its message. Shown again after a
    // rotation, and dismissed as soon as the window closes or a newer delete replaces it.
    val pendingDelete = viewModel.pendingDelete
    LaunchedEffect(pendingDelete) {
        val id = pendingDelete ?: return@LaunchedEffect
        val result = snackbar.showSnackbar(
            message = "Thread deleted",
            actionLabel = "Undo",
            duration = SnackbarDuration.Long,
        )
        if (result == SnackbarResult.ActionPerformed) viewModel.undoDelete(id) else viewModel.commitPendingDelete()
    }
    // Leaving the Library (another tab, a thread) ends the undo window; a rotation does not.
    DisposableEffect(viewModel) {
        onDispose { if (activity?.isChangingConfigurations != true) viewModel.commitPendingDelete() }
    }

    val onDelete: (String) -> Boolean = viewModel::delete

    LibraryContent(
        state = state,
        query = viewModel.query,
        auth = auth,
        snackbar = snackbar,
        onQueryChange = viewModel::onQueryChange,
        onOpen = onOpenThread,
        onDelete = onDelete,
        onAccount = onOpenSettings,
    )
}

@Composable
private fun LibraryContent(
    state: LibraryUiState,
    query: String,
    auth: AuthState,
    snackbar: SnackbarHostState,
    onQueryChange: (String) -> Unit,
    onOpen: (String) -> Unit,
    onDelete: (String) -> Boolean,
    onAccount: () -> Unit,
) {
    Box(Modifier.fillMaxSize().imePadding()) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 20.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Library",
                    style = MaterialTheme.typography.headlineMedium,
                    color = AppTheme.colors.textPrimary,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                AccountButton(auth, onClick = onAccount)
            }
            if (!state.empty) {
                SearchField(query, onQueryChange, Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp))
            }
            when {
                !state.loaded -> Unit
                state.empty -> EmptyNotice(
                    icon = { Icon(Icons.Outlined.CollectionsBookmark, contentDescription = null, tint = it, modifier = Modifier.size(26.dp)) },
                    title = "Your library is empty",
                    body = "Ask your first question on Home. Threads with saved answers stay here so you can pick them up later.",
                )
                state.noMatches -> EmptyNotice(
                    icon = { Icon(Icons.Outlined.SearchOff, contentDescription = null, tint = it, modifier = Modifier.size(26.dp)) },
                    title = "No matches for “${query.trim()}”",
                    body = "Try another word from a thread's title, questions or answers.",
                )
                else -> ThreadList(state.sections, onOpen, onDelete)
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(horizontal = 12.dp, vertical = 8.dp))
    }
}

@Composable
private fun SearchField(query: String, onQueryChange: (String) -> Unit, modifier: Modifier = Modifier) {
    val colors = AppTheme.colors
    val focusManager = LocalFocusManager.current
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(CircleShape)
            .background(colors.surfaceSunken)
            .padding(start = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Search, contentDescription = null, tint = colors.textSubtle, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.weight(1f).semantics { contentDescription = "Search your threads" },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.textPrimary),
            cursorBrush = SolidColor(colors.accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
            decorationBox = { inner ->
                // The field is as tall as the bar, so a tap anywhere beside the icon starts typing.
                Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) {
                        Text("Search your threads", style = MaterialTheme.typography.bodyLarge, color = colors.textSubtle, maxLines = 1)
                    }
                    inner()
                }
            },
        )
        if (query.isNotEmpty()) {
            IconButton(onClick = { onQueryChange("") }, modifier = Modifier.padding(start = 4.dp, end = 4.dp)) {
                Icon(Icons.Outlined.Close, contentDescription = "Clear search", tint = colors.textMuted, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun ThreadList(sections: List<LibrarySection>, onOpen: (String) -> Unit, onDelete: (String) -> Boolean) {
    val listState = rememberLazyListState()
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
        sections.forEach { section ->
            item(key = "group-${section.group.name}", contentType = "header") {
                Text(
                    section.group.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = AppTheme.colors.textSubtle,
                    modifier = Modifier.animateItem().padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 4.dp).semantics { heading() },
                )
            }
            items(section.rows, key = { it.id }, contentType = { "thread" }) { row ->
                Column(Modifier.animateItem()) {
                    SwipeableThreadRow(row, onOpen, onDelete)
                    if (row.id != section.rows.last().id) {
                        HorizontalDivider(Modifier.padding(start = 20.dp, end = 20.dp), thickness = Dp.Hairline, color = AppTheme.colors.border)
                    }
                }
            }
        }
    }
}

@Composable
private fun SwipeableThreadRow(row: LibraryRow, onOpen: (String) -> Unit, onDelete: (String) -> Boolean) {
    val colors = AppTheme.colors
    // Deliberately not rememberSaveable: the list keeps a removed row's saved state by key, so a
    // row brought back by Undo would come back already dismissed and be deleted again at once.
    val threshold = SwipeToDismissBoxDefaults.positionalThreshold
    val swipe = remember { SwipeToDismissBoxState(SwipeToDismissBoxValue.Settled, threshold) }
    val scope = rememberCoroutineScope()
    SwipeToDismissBox(
        state = swipe,
        enableDismissFromStartToEnd = false,
        onDismiss = { value ->
            if (value == SwipeToDismissBoxValue.EndToStart && !onDelete(row.id)) scope.launch { swipe.reset() }
        },
        backgroundContent = {
            Box(
                Modifier.fillMaxSize().background(colors.dangerSoft).padding(end = 24.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Icon(Icons.Outlined.Delete, contentDescription = null, tint = colors.danger)
            }
        },
    ) {
        ThreadRow(row, onOpen = { onOpen(row.id) }, onDelete = { onDelete(row.id) })
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ThreadRow(row: LibraryRow, onOpen: () -> Unit, onDelete: () -> Unit) {
    val colors = AppTheme.colors
    val haptics = LocalHapticFeedback.current
    var menuOpen by rememberSaveable(row.id) { mutableStateOf(false) }
    Box(
        Modifier
            .fillMaxWidth()
            .background(colors.background)
            .combinedClickable(
                onClickLabel = "Open thread",
                role = Role.Button,
                onLongClickLabel = "More options",
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    menuOpen = true
                },
                onClick = onOpen,
            )
            .semantics {
                customActions = listOf(CustomAccessibilityAction("Delete") { onDelete(); true })
            },
    ) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
            Text(
                row.title,
                style = MaterialTheme.typography.titleMedium,
                color = colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (row.preview.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    row.preview,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(8.dp))
            RowMeta(row)
        }
        DropdownMenu(
            expanded = menuOpen,
            onDismissRequest = { menuOpen = false },
            offset = DpOffset(20.dp, 0.dp),
        ) {
            DropdownMenuItem(
                text = { Text("Delete", color = colors.danger) },
                leadingIcon = { Icon(Icons.Outlined.Delete, contentDescription = null, tint = colors.danger) },
                onClick = {
                    menuOpen = false
                    onDelete()
                },
            )
        }
    }
}

/** Time, sources and, for a thread none of whose answers is kept, "Not saved"; wraps when the row is narrow. */
@Composable
private fun RowMeta(row: LibraryRow) {
    val colors = AppTheme.colors
    val style = MaterialTheme.typography.labelMedium
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (row.streaming) {
                StreamingDot()
                Spacer(Modifier.width(6.dp))
                Text("Answering", style = style, color = colors.accent)
                Text("  ·  ", style = style, color = colors.textSubtle)
            }
            Text(row.timeLabel, style = style, color = colors.textSubtle)
        }
        if (row.sourceCount > 0) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Link, contentDescription = null, tint = colors.textSubtle, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    if (row.sourceCount == 1) "1 source" else "${row.sourceCount} sources",
                    style = style,
                    color = colors.textSubtle,
                )
            }
        }
        if (!row.saved) Text("Not saved", style = style, color = colors.textMuted)
    }
}

@Composable
private fun StreamingDot() {
    val pulse by rememberInfiniteTransition(label = "streaming").animateFloat(
        initialValue = 1f,
        targetValue = 0.3f,
        animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
        label = "streaming-alpha",
    )
    Box(Modifier.size(7.dp).alpha(pulse).clip(CircleShape).background(AppTheme.colors.accent))
}

@Composable
private fun EmptyNotice(icon: @Composable (Color) -> Unit, title: String, body: String) {
    val colors = AppTheme.colors
    Column(
        // Scrolls when the keyboard or a large font leaves less room than the text needs.
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 40.dp).padding(bottom = 56.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.size(56.dp).clip(CircleShape).background(colors.surfaceSunken),
            contentAlignment = Alignment.Center,
        ) { icon(colors.textMuted) }
        Spacer(Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, color = colors.textPrimary, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = colors.textMuted, textAlign = TextAlign.Center)
    }
}

private val PreviewSections = listOf(
    LibrarySection(
        RecencyGroup.TODAY,
        listOf(
            LibraryRow("t1", "How do solid-state batteries compare to lithium-ion?", "Searching 12 sources", "Just now", 0, streaming = true),
            LibraryRow(
                "t2",
                "Best day hikes near Lisbon in spring",
                "Sintra's Monserrate loop and the Arrábida ridge trail are the standouts: both are reachable by train or bus.",
                "2h ago",
                8,
                streaming = false,
            ),
        ),
    ),
    LibrarySection(
        RecencyGroup.YESTERDAY,
        listOf(
            LibraryRow(
                "t3",
                "Kotlin coroutines vs. threads",
                "Coroutines are cheap, suspendable computations scheduled on a small thread pool.",
                "Yesterday",
                5,
                streaming = false,
                saved = false,
            ),
        ),
    ),
    LibrarySection(
        RecencyGroup.OLDER,
        listOf(LibraryRow("t4", "What caused the 2008 financial crisis?", "A housing bubble fed by subprime lending, securitisation and high leverage.", "Oct 3", 11, false)),
    ),
)

@Composable
private fun LibraryPreview(theme: ThemeMode, state: LibraryUiState, query: String = "") {
    AppTheme(theme) {
        Surface(color = MaterialTheme.colorScheme.background) {
            LibraryContent(
                state = state,
                query = query,
                auth = AuthState.SignedIn(Session.Account(Provider.EXA, "Ada Lovelace", "ada@example.com", null)),
                snackbar = remember { SnackbarHostState() },
                onQueryChange = {},
                onOpen = {},
                onDelete = { true },
                onAccount = {},
            )
        }
    }
}

@Preview(name = "Library · light", widthDp = 390, heightDp = 760)
@Composable
private fun LibraryLightPreview() = LibraryPreview(ThemeMode.LIGHT, LibraryUiState(PreviewSections, empty = false))

@Preview(name = "Library · dark", widthDp = 390, heightDp = 760)
@Composable
private fun LibraryDarkPreview() = LibraryPreview(ThemeMode.DARK, LibraryUiState(PreviewSections, empty = false))

@Preview(name = "Library · empty", widthDp = 390, heightDp = 640)
@Composable
private fun LibraryEmptyPreview() = LibraryPreview(ThemeMode.LIGHT, LibraryUiState())

@Preview(name = "Library · no matches", widthDp = 390, heightDp = 640)
@Composable
private fun LibraryNoMatchesPreview() = LibraryPreview(ThemeMode.DARK, LibraryUiState(emptyList(), empty = false), query = "quantum")
