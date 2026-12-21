package com.searchapk.app.ui.library

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.searchapk.app.core.SearchThread
import com.searchapk.app.core.SettingsRepository
import com.searchapk.app.core.ThreadEngine
import com.searchapk.app.core.ThreadRepository
import com.searchapk.app.core.TurnStatus
import java.time.ZoneId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Library: saved threads grouped by recency, a title, question and answer filter, and delete with undo.
 * A delete hides the thread immediately but only touches the repository when Undo expires. The
 * undo window lives here, not in the screen, so a rotation neither ends it nor drops its Undo.
 */
class LibraryViewModel(
    private val threads: ThreadRepository,
    private val engine: ThreadEngine,
    /** Which providers' answers are kept: a thread with no kept turn is marked "Not saved". */
    settings: SettingsRepository,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: ZoneId = ZoneId.systemDefault(),
    /** Where rows are built; previews run regexes over every answer, so not on the main thread. */
    computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    /** Unlike viewModelScope, this must survive the screen until committed deletes are written. */
    private val deleteScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    /** Keeps the search text across process death. */
    private val savedState: SavedStateHandle,
) : ViewModel() {

    /** The search field's text. Compose state so the text field never lags behind the keyboard. */
    var query by mutableStateOf(savedState.get<String>(QUERY_KEY).orEmpty())
        private set

    private val queryFlow = MutableStateFlow(query)
    private val tick = MutableStateFlow(0)

    /** Deleted ids hidden right away; the repository copy stays until the undo window closes. */
    private val hidden = MutableStateFlow<Set<String>>(emptySet())
    private val deleteJobs = mutableMapOf<String, Job>()

    /** The deleted thread whose Undo is still offered; the screen shows its message while set. */
    var pendingDelete by mutableStateOf<String?>(null)
        private set
    private var undoTimer: Job? = null

    /** Per-thread row content keyed by `updatedAt`; only touched from the sequential flow below. */
    private val rowCache = HashMap<String, Pair<Long, RowContent>>()

    /** The minute tick and the settings share one input: [combine] takes at most five typed flows. */
    private val timeAndSettings = combine(tick, settings.settings) { _, current -> current }

    val state: StateFlow<LibraryUiState> =
        combine(threads.threads, threads.loaded, queryFlow, hidden, timeAndSettings) { all, ready, q, gone, current ->
            // An empty list before the store has been read is not an empty library.
            if (!ready) return@combine LibraryUiState(empty = all.isEmpty(), loaded = false)
            val visible = if (gone.isEmpty()) all else all.filterNot { it.id in gone }
            rowCache.keys.retainAll(visible.mapTo(HashSet()) { it.id })
            buildLibrary(visible, q, clock(), zone, current, ::cachedContent)
        }
            .flowOn(computeDispatcher)
            .stateIn(
                viewModelScope,
                SharingStarted.Eagerly,
                LibraryUiState(empty = threads.threads.value.isEmpty(), loaded = false),
            )

    private fun cachedContent(thread: SearchThread): RowContent {
        rowCache[thread.id]?.let { (updatedAt, content) -> if (updatedAt == thread.updatedAt) return content }
        return rowContent(thread).also { rowCache[thread.id] = thread.updatedAt to it }
    }

    fun onQueryChange(value: String) {
        query = value
        queryFlow.value = value
        savedState[QUERY_KEY] = value
    }

    /** Recomputes relative times and day groups; the screen calls this on entry and every minute. */
    fun refreshTime() = tick.update { it + 1 }

    /**
     * Stops an active answer and hides its thread; the repository delete waits for the undo
     * window. Only the latest delete can be undone, so a pending one is committed first.
     */
    fun delete(id: String): Boolean {
        val thread = threads.threads.value.firstOrNull { it.id == id } ?: return false
        if (thread.turns.lastOrNull()?.status == TurnStatus.STREAMING) engine.stop(id)
        commitPendingDelete()
        hidden.update { it + id }
        pendingDelete = id
        undoTimer = viewModelScope.launch {
            delay(UNDO_WINDOW_MS)
            commitPendingDelete()
        }
        return true
    }

    /** Undo only has to un-hide: the original was never removed from the repository. */
    fun undoDelete(id: String) {
        if (pendingDelete != id) return
        undoTimer?.cancel()
        undoTimer = null
        pendingDelete = null
        hidden.update { it - id }
    }

    /** Ends the undo window now: it timed out, its message was dismissed, or the user left the Library. */
    fun commitPendingDelete() {
        val id = pendingDelete ?: return
        pendingDelete = null
        undoTimer?.cancel()
        undoTimer = null
        commit(id)
    }

    /** Runs the real delete independently of [viewModelScope]. */
    private fun commit(id: String) {
        if (id !in hidden.value || deleteJobs.containsKey(id)) return
        deleteJobs[id] = deleteScope.launch {
            withContext(NonCancellable) { threads.delete(id) }
        }
    }

    override fun onCleared() {
        hidden.value.toList().forEach(::commit)
        super.onCleared()
    }

    internal companion object {
        /** Matches the Undo message's [androidx.compose.material3.SnackbarDuration.Long]. */
        const val UNDO_WINDOW_MS = 10_000L
        private const val QUERY_KEY = "query"
    }
}
