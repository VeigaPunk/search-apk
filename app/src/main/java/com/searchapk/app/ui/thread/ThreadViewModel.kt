package com.searchapk.app.ui.thread

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.Focus
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.SearchThread
import com.searchapk.app.core.ThreadEngine
import com.searchapk.app.core.TurnStatus
import com.searchapk.app.core.ThreadRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** What the thread screen shows: nothing yet, the thread, or a not-found state (e.g. deleted). */
internal sealed interface ThreadLoad {
    data object Loading : ThreadLoad
    data object Missing : ThreadLoad
    data class Loaded(val thread: SearchThread) : ThreadLoad
}

/**
 * Screen state for one thread. Asking, retrying and deleting run in the application scope so
 * they finish even if the user leaves the screen mid-tap; the answers themselves stream in the
 * engine.
 */
internal class ThreadViewModel(
    private val threadId: String,
    private val threads: ThreadRepository,
    private val engine: ThreadEngine,
    private val appScope: CoroutineScope,
) : ViewModel() {

    val thread: StateFlow<ThreadLoad> = threads.thread(threadId)
        .map { if (it == null) ThreadLoad.Missing else ThreadLoad.Loaded(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ThreadLoad.Loading)

    private val messageChannel = Channel<String>(Channel.BUFFERED)

    /** One-off messages for the snackbar (failures that have no place in the thread itself). */
    val messages: Flow<String> = messageChannel.receiveAsFlow()

    private fun turnIsStreaming(): Boolean =
        threads.threads.value.firstOrNull { it.id == threadId }?.turns?.any { it.status == TurnStatus.STREAMING } == true

    fun ask(query: String, mode: SearchMode, focus: Focus): Boolean {
        if (query.isBlank() || turnIsStreaming()) return false
        launchReporting { engine.ask(threadId, query, mode, focus) }
        return true
    }

    fun retry(turnId: String) {
        if (turnIsStreaming()) return
        launchReporting { engine.retry(threadId, turnId) }
    }

    fun stop() = engine.stop(threadId)

    fun delete() = launchReporting {
        engine.stop(threadId)
        threads.delete(threadId)
    }

    fun showMessage(message: String) {
        messageChannel.trySend(message)
    }

    private fun launchReporting(block: suspend () -> Unit) {
        appScope.launch {
            try {
                block()
            } catch (e: SearchException) {
                messageChannel.trySend(e.message ?: "Something went wrong.")
            }
        }
    }
}
