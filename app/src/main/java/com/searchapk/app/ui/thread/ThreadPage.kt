package com.searchapk.app.ui.thread

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.searchapk.app.core.AppSettings
import com.searchapk.app.core.Focus
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.SearchThread
import com.searchapk.app.core.Turn
import com.searchapk.app.core.TurnStatus
import com.searchapk.app.core.savesHistory
import com.searchapk.app.ui.components.AskBar
import com.searchapk.app.ui.components.ErrorNotice
import com.searchapk.app.ui.theme.AppTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Everything the thread page can ask its owner to do. */
@Immutable
internal class ThreadCallbacks(
    val onBack: () -> Unit,
    val onAsk: (query: String, mode: SearchMode, focus: Focus) -> Boolean,
    val onDraftChange: (String) -> Unit,
    val onSubmitDraft: (mode: SearchMode, focus: Focus) -> Unit,
    val onStop: () -> Unit,
    /** Answers a turn again; a null provider means the active one. */
    val onRetry: (turnId: String, provider: Provider?) -> Unit,
    val onOpenLink: (url: String) -> Unit,
    val onCopy: (Turn) -> Unit,
    val onShare: (Turn) -> Unit,
    val onShareThread: () -> Unit,
    val onDelete: () -> Unit,
)

/** One LazyColumn item. A turn is split into several so long threads stay cheap to scroll. */
private enum class RowKind { DIVIDER, QUESTION, PROGRESS, SOURCES, SKELETON, ANSWER, IMAGES, ERROR, STOPPED, ACTIONS, RELATED }

/**
 * Compared by value, so while an answer streams the rows of the other turns are skipped. Immutable
 * because a [Turn] is: its lists are replaced, never changed.
 */
@Immutable
private data class PageRow(val kind: RowKind, val turn: Turn, val lastTurn: Boolean = false) {
    val key: String = rowKey(kind, turn.id)
}

private fun rowKey(kind: RowKind, turnId: String) = "${kind.name}:$turnId"

/** Trailing spacer that lets the latest question scroll to the top even when its answer is short. */
private const val FILLER_KEY = "filler"

/** How long the list keeps following the end after a turn finishes. */
private const val SETTLE_MS = 1_000L

private fun pageRows(thread: SearchThread): List<PageRow> = buildList {
    thread.turns.forEachIndexed { index, turn ->
        val streaming = turn.status == TurnStatus.STREAMING
        fun add(kind: RowKind) = add(PageRow(kind, turn, index == thread.turns.lastIndex))
        if (index > 0) add(RowKind.DIVIDER)
        add(RowKind.QUESTION)
        if (streaming && turn.answer.isEmpty()) add(RowKind.PROGRESS)
        if (turn.sources.isNotEmpty()) add(RowKind.SOURCES)
        if (turn.answer.isNotEmpty()) add(RowKind.ANSWER) else if (streaming) add(RowKind.SKELETON)
        if (turn.sources.count { !it.image.isNullOrBlank() } >= 2) add(RowKind.IMAGES)
        when (turn.status) {
            TurnStatus.FAILED -> add(RowKind.ERROR)
            TurnStatus.STOPPED -> add(RowKind.STOPPED)
            TurnStatus.STREAMING, TurnStatus.COMPLETE -> Unit
        }
        if (!streaming && turn.answer.isNotEmpty()) add(RowKind.ACTIONS)
        if (index == thread.turns.lastIndex && turn.status == TurnStatus.COMPLETE && turn.related.isNotEmpty()) {
            add(RowKind.RELATED)
        }
    }
}

/**
 * The answer page for one thread: top bar, the turns as a lazy list, and a
 * sticky ask bar that rides above the keyboard.
 *
 * Scrolling: a new turn scrolls its question to the top; while it streams the list follows the
 * newest text unless the user has dragged away, in which case a "jump to latest" button appears.
 */
@Composable
internal fun ThreadPage(
    thread: SearchThread,
    draft: String,
    callbacks: ThreadCallbacks,
    snackbarHostState: SnackbarHostState,
    /** The provider new questions go to; null when none is signed in. */
    activeProvider: Provider?,
    /** The providers an answer can be asked for again from. */
    signedIn: List<Provider>,
    /** Decides which turns are kept: the others are marked "not saved" and left out of exports. */
    settings: AppSettings,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
) {
    val colors = AppTheme.colors
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val rows = remember(thread) { pageRows(thread) }
    val lastTurn = thread.turns.lastOrNull()
    val busy = thread.turns.any { it.status == TurnStatus.STREAMING }
    val notice = followUpNotice(thread, activeProvider)
    // Sharing and exporting follow the same retention rule; each says why it has no kept content.
    val exported = remember(thread, settings) { exportedThread(thread, settings) }
    val exportNote = exportDisabledReason(thread, settings)
    val shareNote = shareDisabledReason(thread, settings)

    val lastMode = lastTurn?.mode ?: SearchMode.SEARCH
    val lastFocus = lastTurn?.focus ?: Focus.WEB
    var mode by rememberSaveable(lastMode) { mutableStateOf(lastMode) }
    var focus by rememberSaveable(lastFocus) { mutableStateOf(lastFocus) }
    var sourcesTurnId by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var showExport by rememberSaveable { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var pendingExportFormat by rememberSaveable { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    fun showExportMessage(message: String) {
        scope.launch { snackbarHostState.showSnackbar(message) }
    }
    suspend fun exportUri(uri: android.net.Uri, snapshot: SearchThread) {
        val format = pendingExportFormat?.let(ThreadExportFormat::valueOf) ?: return
        exporting = true
        try {
            withContext(Dispatchers.IO) {
                context.contentResolver.openOutputStream(uri)?.use { stream ->
                    when (format) {
                        ThreadExportFormat.PDF -> writeThreadPdf(context, snapshot, stream)
                        ThreadExportFormat.MARKDOWN -> stream.writer().use { it.write(threadMarkdown(snapshot)) }
                        ThreadExportFormat.PLAIN_TEXT -> stream.writer().use { it.write(threadPlainText(snapshot)) }
                    }
                } ?: error("Couldn't open the selected file.")
            }
            showExportMessage("Exported")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            showExportMessage("Couldn't export this thread. Please try again.")
        } finally {
            pendingExportFormat = null
            exporting = false
        }
    }
    val markdownLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri != null) scope.launch { exportUri(uri, exported) } else pendingExportFormat = null
    }
    val pdfLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) scope.launch { exportUri(uri, exported) } else pendingExportFormat = null
    }
    val textLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) scope.launch { exportUri(uri, exported) } else pendingExportFormat = null
    }

    // --- Scrolling -------------------------------------------------------------------------
    var fillerPx by remember { mutableIntStateOf(0) }
    var follow by rememberSaveable { mutableStateOf(true) }
    var shownLastTurnId by rememberSaveable { mutableStateOf<String?>(null) }
    /** True while a new question is being scrolled to the top; following the bottom waits for it. */
    var placingTurn by remember { mutableStateOf(false) }
    val lastQuestionKey = lastTurn?.let { rowKey(RowKind.QUESTION, it.id) }
    val lastQuestionIndex = rows.indexOfFirst { it.key == lastQuestionKey }
    val currentBusy by rememberUpdatedState(busy)
    /**
     * True for a moment after a turn ends: its actions, images, Related and Knowledge gaps are laid
     * out after the last streamed delta, and the end must stay in view while they arrive.
     */
    var settling by remember { mutableStateOf(false) }
    var wasBusy by remember { mutableStateOf(busy) }
    LaunchedEffect(busy) {
        val finished = wasBusy && !busy
        wasBusy = busy
        if (finished) {
            settling = true
            try {
                delay(SETTLE_MS)
            } finally {
                settling = false
            }
        }
    }

    LaunchedEffect(listState, lastQuestionKey, lastQuestionIndex) {
        snapshotFlow { fillerFor(listState.layoutInfo, lastQuestionKey, lastQuestionIndex) }
            .filterNotNull()
            .collect { fillerPx = it }
    }
    LaunchedEffect(lastTurn?.id) {
        val id = lastTurn?.id ?: return@LaunchedEffect
        val previous = shownLastTurnId
        if (previous == id) return@LaunchedEffect
        shownLastTurnId = id
        placingTurn = previous != null
        try {
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.isNotEmpty() }.first { it }
            if (lastQuestionIndex <= 0) return@LaunchedEffect
            // Make room below the question first, so the scroll can bring it all the way up.
            fillerPx = maxOf(fillerPx, listState.layoutInfo.availableHeight())
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.any { it.key == FILLER_KEY } || listState.canScrollForward }
                .first { it }
            if (previous == null) {
                listState.scrollToItem(lastQuestionIndex)
            } else {
                follow = true
                listState.animateScrollToItem(lastQuestionIndex)
            }
        } finally {
            placingTurn = false
        }
    }
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { if (it is DragInteraction.Start) follow = false }
    }
    LaunchedEffect(listState) {
        snapshotFlow { listState.canScrollForward }.collect { canScroll -> if (!canScroll) follow = true }
    }
    LaunchedEffect(listState) {
        // Only while a turn is running or settling: opening or returning to a finished thread must not jump.
        snapshotFlow {
            follow && (currentBusy || settling) && !placingTurn && listState.canScrollForward && !listState.isScrollInProgress
        }.collect { shouldFollow ->
            if (shouldFollow) listState.scrollToItem(listState.layoutInfo.totalItemsCount - 1)
        }
    }
    val showJump by remember {
        derivedStateOf { listState.canScrollForward && !(follow && (currentBusy || settling)) }
    }
    val showTitle by remember {
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 }
    }

    // --- Layout ----------------------------------------------------------------------------
    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        containerColor = colors.background,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            ThreadTopBar(
                title = thread.title,
                showTitle = showTitle,
                showDivider = listState.canScrollBackward,
                onBack = callbacks.onBack,
                onShareThread = callbacks.onShareThread.takeIf { exported.turns.any { it.answer.isNotBlank() } },
                shareNote = shareNote,
                onDelete = { confirmDelete = true },
                onExport = if (busy || exporting || exported.turns.isEmpty()) null else ({ showExport = true }),
                exportNote = exportNote,
            )
        },
        bottomBar = {
            ThreadAskBar(
                value = draft,
                onValueChange = callbacks.onDraftChange,
                onSubmit = { callbacks.onSubmitDraft(mode, focus) },
                mode = mode,
                onModeChange = { mode = it },
                focus = focus,
                onFocusChange = { focus = it },
                busy = busy,
                onStop = callbacks.onStop,
                notice = notice,
            )
        },
        snackbarHost = {
            SnackbarHost(snackbarHostState) { data ->
                Snackbar(
                    data,
                    shape = MaterialTheme.shapes.medium,
                    containerColor = colors.textPrimary,
                    contentColor = colors.background,
                    actionColor = colors.accentSoft,
                )
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    top = padding.calculateTopPadding(),
                    bottom = padding.calculateBottomPadding() + 24.dp,
                ),
            ) {
                items(rows, key = { it.key }, contentType = { it.kind }) { row ->
                    PageRowContent(
                        row = row,
                        busy = busy,
                        settings = settings,
                        signedIn = signedIn,
                        callbacks = callbacks,
                        onShowSources = { sourcesTurnId = row.turn.id },
                        onAskRelated = { question -> callbacks.onAsk(question, mode, focus) },
                    )
                }
                item(key = FILLER_KEY) {
                    Spacer(Modifier.fillMaxWidth().height(with(density) { fillerPx.toDp() }))
                }
            }
            JumpToLatest(
                visible = showJump,
                onClick = {
                    scope.launch {
                        follow = true
                        listState.animateScrollToItem(listState.layoutInfo.totalItemsCount - 1)
                    }
                },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = padding.calculateBottomPadding() + 4.dp),
            )
        }
    }

    // A retry clears the turn's sources: close the sheet rather than reopen it when new ones arrive.
    val sheetSources = sourcesTurnId?.let { id -> thread.turns.firstOrNull { it.id == id }?.sources }.orEmpty()
    LaunchedEffect(sheetSources.isEmpty()) {
        if (sheetSources.isEmpty()) sourcesTurnId = null
    }
    if (sheetSources.isNotEmpty()) {
        SourcesSheet(sheetSources, onOpenSource = { callbacks.onOpenLink(it.url) }, onDismiss = { sourcesTurnId = null })
    }

    if (showExport) {
        ThreadExportSheet(
            leftOut = exportLeftOutNote(thread, settings),
            onSelect = { format ->
                pendingExportFormat = format.name
                showExport = false
                val name = exportFileName(thread, format.extension)
                when (format) {
                    ThreadExportFormat.MARKDOWN -> markdownLauncher.launch(name)
                    ThreadExportFormat.PDF -> pdfLauncher.launch(name)
                    ThreadExportFormat.PLAIN_TEXT -> textLauncher.launch(name)
                }
            },
            onDismiss = { showExport = false },
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete thread?") },
            text = { Text("This removes the thread and its answers from your library.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    callbacks.onDelete()
                }) { Text("Delete", color = colors.danger) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("Cancel", color = colors.textPrimary) }
            },
            containerColor = colors.surfaceRaised,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textMuted,
            shape = MaterialTheme.shapes.extraLarge,
        )
    }
}

/** Height between the top of the content area and the bottom edge it can scroll to. */
private fun LazyListLayoutInfo.availableHeight(): Int = viewportEndOffset - afterContentPadding

/**
 * Filler height that lets the question at [questionIndex] reach the top of the viewport:
 * the viewport height minus everything from that question to the end. Null when the layout
 * does not show enough to tell (the previous value is kept).
 */
private fun fillerFor(info: LazyListLayoutInfo, questionKey: String?, questionIndex: Int): Int? {
    val visible = info.visibleItemsInfo
    if (questionKey == null || questionIndex < 0 || visible.isEmpty()) return null
    val question = visible.firstOrNull { it.key == questionKey }
    val filler = visible.firstOrNull { it.key == FILLER_KEY }
    return when {
        // The question scrolled above the viewport: the turn alone overflows the screen.
        question == null -> if (visible.first().index > questionIndex) 0 else null
        filler != null -> maxOf(0, info.availableHeight() - (filler.offset - question.offset))
        question.offset <= 0 -> 0
        else -> null
    }
}

@Composable
private fun LazyItemScope.PageRowContent(
    row: PageRow,
    busy: Boolean,
    settings: AppSettings,
    signedIn: List<Provider>,
    callbacks: ThreadCallbacks,
    onShowSources: () -> Unit,
    onAskRelated: (String) -> Unit,
) {
    val turn = row.turn
    val modifier = Modifier.animateItem(fadeInSpec = tween(240), placementSpec = null, fadeOutSpec = null)
    val openSource = { source: com.searchapk.app.core.Source -> callbacks.onOpenLink(source.url) }
    when (row.kind) {
        RowKind.DIVIDER -> TurnDivider(modifier)
        RowKind.QUESTION -> QuestionTitle(turn.query, modifier)
        RowKind.PROGRESS -> ProgressLine(turn.statusMessage, modifier)
        RowKind.SOURCES -> SourcesSection(turn.sources, onOpenSource = openSource, onShowAll = onShowSources, modifier = modifier)
        RowKind.SKELETON -> AnswerSkeleton(modifier)
        RowKind.ANSWER -> AnswerSection(
            turn.answer,
            turn.sources,
            turn.status == TurnStatus.STREAMING,
            callbacks.onOpenLink,
            modifier,
        )
        RowKind.IMAGES -> ImageStrip(remember(turn.sources) { turn.sources.filter { !it.image.isNullOrBlank() } }, openSource, modifier)
        RowKind.ERROR -> Column(modifier.padding(horizontal = PageMargin).padding(top = 16.dp)) {
            ErrorNotice(
                message = turn.error ?: "Something went wrong while answering.",
                actionLabel = "Retry".takeUnless { busy },
                onAction = { callbacks.onRetry(turn.id, null) },
            )
            val others = signedIn - setOfNotNull(turn.provider)
            if (!busy && others.isNotEmpty()) {
                TryAnotherProvider(others, settings, onPick = { callbacks.onRetry(turn.id, it) }, Modifier.align(Alignment.End))
            }
        }
        RowKind.STOPPED -> StoppedNote(onRetry = { callbacks.onRetry(turn.id, null) }, canRetry = !busy, modifier = modifier)
        RowKind.ACTIONS -> TurnActions(
            mode = turn.mode,
            provider = turn.provider,
            saved = settings.savesHistory(turn.provider),
            canRewrite = !busy,
            showRewrite = row.lastTurn,
            // With one provider there is nothing to pick.
            rewriteWith = if (signedIn.size > 1) signedIn else emptyList(),
            settings = settings,
            onShare = { callbacks.onShare(turn) },
            onRewrite = { callbacks.onRetry(turn.id, it) },
            onCopy = { callbacks.onCopy(turn) },
            modifier = modifier,
        )
        RowKind.RELATED -> RelatedSection(turn.related, onAsk = onAskRelated, enabled = !busy, modifier = modifier)
    }
}

@Composable
private fun TurnDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier.padding(horizontal = PageMargin).padding(top = 28.dp, bottom = 20.dp),
        thickness = Dp.Hairline,
        color = AppTheme.colors.border,
    )
}

@Composable
private fun ThreadTopBar(
    title: String,
    showTitle: Boolean,
    showDivider: Boolean,
    onExport: (() -> Unit)?,
    /** Why Export is off when it is not the usual reason (an answer still running); shown under it. */
    exportNote: String?,
    onBack: () -> Unit,
    /** Null while the thread has no kept answer to share. */
    onShareThread: (() -> Unit)?,
    /** Why Share thread is off when it is not the usual reason (no answer yet); shown under it. */
    shareNote: String?,
    onDelete: () -> Unit,
) {
    val colors = AppTheme.colors
    val titleAlpha by animateFloatAsState(if (showTitle) 1f else 0f, tween(180), label = "top-title")
    val dividerAlpha by animateFloatAsState(if (showDivider) 1f else 0f, tween(180), label = "top-divider")
    var menuOpen by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().background(colors.background).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = colors.textPrimary)
            }
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 4.dp).alpha(titleAlpha),
            )
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Outlined.MoreHoriz, contentDescription = "More options", tint = colors.textPrimary)
                }
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                    containerColor = colors.surfaceRaised,
                    shape = MaterialTheme.shapes.medium,
                ) {
                    DropdownMenuItem(
                        text = {
                            Column(Modifier.padding(vertical = if (shareNote == null) 0.dp else 8.dp)) {
                                Text("Share thread", color = if (onShareThread == null) colors.textMuted else colors.textPrimary)
                                if (shareNote != null) {
                                    Text(shareNote, style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
                                }
                            }
                        },
                        enabled = onShareThread != null,
                        leadingIcon = { Icon(Icons.Outlined.IosShare, contentDescription = null, tint = colors.textMuted) },
                        onClick = {
                            menuOpen = false
                            onShareThread?.invoke()
                        },
                    )
                    DropdownMenuItem(
                        text = {
                            Column(Modifier.padding(vertical = if (exportNote == null) 0.dp else 8.dp)) {
                                Text("Export", color = if (onExport == null) colors.textMuted else colors.textPrimary)
                                if (exportNote != null) {
                                    Text(exportNote, style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
                                }
                            }
                        },
                        enabled = onExport != null,
                        leadingIcon = { Icon(Icons.Outlined.Download, contentDescription = null, tint = colors.textMuted) },
                        onClick = {
                            menuOpen = false
                            onExport?.invoke()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Delete thread", color = colors.danger) },
                        leadingIcon = { Icon(Icons.Outlined.DeleteOutline, contentDescription = null, tint = colors.danger) },
                        onClick = {
                            menuOpen = false
                            onDelete()
                        },
                    )
                }
            }
        }
        HorizontalDivider(Modifier.alpha(dividerAlpha), thickness = Dp.Hairline, color = colors.border)
    }
}

@Composable
private fun ThreadAskBar(
    value: String,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    mode: SearchMode,
    onModeChange: (SearchMode) -> Unit,
    focus: Focus,
    onFocusChange: (Focus) -> Unit,
    busy: Boolean,
    onStop: () -> Unit,
    /** A quiet line above the bar, such as which provider the next question goes to. */
    notice: String?,
) {
    val colors = AppTheme.colors
    val statusBar = WindowInsets.statusBars
    Layout(
        content = {
            // Content fades out under the bar instead of ending at a hard edge.
            Spacer(
                Modifier
                    .fillMaxWidth()
                    .height(16.dp)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, colors.background))),
            )
            Box(Modifier.fillMaxWidth().background(colors.background)) {
                if (notice != null) {
                    Text(
                        notice,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted,
                        // Read out when it appears, like ErrorNotice; it stays put across recompositions.
                        modifier = Modifier
                            .padding(horizontal = PageMargin)
                            .padding(bottom = 6.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(colors.background)
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
            ) {
                AskBar(
                    value = value,
                    onValueChange = onValueChange,
                    onSubmit = onSubmit,
                    placeholder = "Ask a follow-up",
                    mode = mode,
                    onModeChange = onModeChange,
                    focus = focus,
                    onFocusChange = onFocusChange,
                    busy = busy,
                    onStop = onStop,
                )
            }
        },
    ) { measurables, constraints ->
        // The ask bar is measured first and always whole. The notice comes only when it fits whole
        // and still leaves room for the top bar and a glimpse of the thread; otherwise it gives way.
        val loose = constraints.copy(minHeight = 0)
        val bar = measurables[2].measure(loose)
        val fade = measurables[0].measure(loose)
        val room = constraints.maxHeight - bar.height - fade.height - statusBar.getTop(this) - NoticeReserve.roundToPx()
        val line = measurables[1].measure(loose.copy(maxHeight = Constraints.Infinity)).takeIf { it.height <= room }
        val height = fade.height + (line?.height ?: 0) + bar.height
        layout(constraints.maxWidth, height) {
            fade.place(0, 0)
            line?.place(0, fade.height)
            bar.place(0, height - bar.height)
        }
    }
}

/** Room the follow-up notice leaves above itself: the top bar and a little of the thread. */
private val NoticeReserve: Dp = 56.dp + 72.dp

@Composable
private fun JumpToLatest(visible: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = AppTheme.colors
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(tween(160)) + scaleIn(initialScale = 0.8f),
        exit = fadeOut(tween(120)) + scaleOut(targetScale = 0.8f),
    ) {
        Box(
            Modifier
                .size(48.dp)
                .clickable(role = Role.Button, onClick = onClick)
                .semantics { contentDescription = "Jump to latest" },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(36.dp)
                    .shadow(6.dp, CircleShape, ambientColor = colors.textPrimary, spotColor = colors.textPrimary)
                    .clip(CircleShape)
                    .background(colors.surfaceRaised)
                    .border(1.dp, colors.border, CircleShape)
                    .padding(6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.ArrowDownward, contentDescription = null, tint = colors.textPrimary, modifier = Modifier.size(18.dp))
            }
        }
    }
}
