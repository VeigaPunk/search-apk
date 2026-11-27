package com.searchapk.app.ui.library

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.searchapk.app.core.SearchThread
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
 * Library: saved threads grouped by recency, a title/question filter, and delete with undo.
 * A delete hides the thread immediately but only touches the repository when Undo expires.
 */
class LibraryViewModel(
    private val threads: ThreadRepository,
    private val engine: ThreadEngine,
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
    /** Per-thread row content keyed by `updatedAt`; only touched from the sequential flow below. */
    private val rowCache = HashMap<String, Pair<Long, RowContent>>()

    val state: StateFlow<LibraryUiState> =
        combine(threads.threads, queryFlow, hidden, tick) { all, q, gone, _ ->
            val visible = if (gone.isEmpty()) all else all.filterNot { it.id in gone }
            rowCache.keys.retainAll(visible.mapTo(HashSet()) { it.id })
            buildLibrary(visible, q, clock(), zone, ::cachedContent)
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

    /** Stops an active answer and hides its thread; the repository delete waits for the undo window. */
    fun delete(id: String): Boolean {
        val thread = threads.threads.value.firstOrNull { it.id == id } ?: return false
        if (thread.turns.lastOrNull()?.status == TurnStatus.STREAMING) engine.stop(id)
        hidden.update { it + id }
        return true
    }

    /** Undo only has to un-hide: the original was never removed from the repository. */
    fun undoDelete(id: String) {
        deleteJobs.remove(id)?.cancel()
        hidden.update { it - id }
    }

    /** The undo window for [id] closed; run the real delete independently of [viewModelScope]. */
    fun forgetDeleted(id: String) {
        if (id !in hidden.value || deleteJobs.containsKey(id)) return
        deleteJobs[id] = deleteScope.launch {
            withContext(NonCancellable) { threads.delete(id) }
        }
    }

    override fun onCleared() {
        hidden.value.toList().forEach(::forgetDeleted)
        super.onCleared()
    }

    private companion object {
        const val QUERY_KEY = "query"
    }
}
