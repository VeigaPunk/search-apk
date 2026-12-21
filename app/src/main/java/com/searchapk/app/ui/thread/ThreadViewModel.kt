package com.searchapk.app.ui.thread

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.Focus
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.SearchThread
import com.searchapk.app.core.ThreadEngine
import com.searchapk.app.core.TurnStatus
import com.searchapk.app.core.ThreadRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the thread screen shows: nothing yet, the thread, or a not-found state (e.g. deleted). */
internal sealed interface ThreadLoad {
    data object Loading : ThreadLoad
    data object Missing : ThreadLoad
    data class Loaded(val thread: SearchThread) : ThreadLoad
}

/**
 * Screen state for one thread. Asking, retrying and deleting run in the application scope so
 * they finish even if the user leaves the screen mid-tap; the answers themselves stream in the
 * engine. The ask field's draft lives here, in [savedState], so it survives process death too.
 */
internal class ThreadViewModel(
    private val threadId: String,
    private val threads: ThreadRepository,
    private val engine: ThreadEngine,
    private val appScope: CoroutineScope,
    private val savedState: SavedStateHandle,
) : ViewModel() {

    /** The follow-up field's text. Compose state so the text field never lags behind the keyboard. */
    var draft by mutableStateOf(savedState.get<String>(DRAFT_KEY).orEmpty())
        private set

    val thread: StateFlow<ThreadLoad> = threads.thread(threadId)
        .map { if (it == null) ThreadLoad.Missing else ThreadLoad.Loaded(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ThreadLoad.Loading)

    private val messageChannel = Channel<String>(Channel.BUFFERED)

    /** One-off messages for the snackbar (failures that have no place in the thread itself). */
    val messages: Flow<String> = messageChannel.receiveAsFlow()

    private fun turnIsStreaming(): Boolean =
        threads.threads.value.firstOrNull { it.id == threadId }?.turns?.any { it.status == TurnStatus.STREAMING } == true

    fun onDraftChange(value: String) {
        draft = value
        savedState[DRAFT_KEY] = value
    }

    /** Sends the field's text. The field clears right away and gets the text back if the ask fails. */
    fun submitDraft(mode: SearchMode, focus: Focus) {
        val question = draft
        if (question.isBlank() || turnIsStreaming()) return
        onDraftChange("")
        ask(question, mode, focus)
    }

    /** Asks [query] in this thread; if it cannot start, it comes back to an empty field. */
    fun ask(query: String, mode: SearchMode, focus: Focus): Boolean {
        if (query.isBlank() || turnIsStreaming()) return false
        launchReporting(onFailure = { if (draft.isBlank()) onDraftChange(query.trim()) }) {
            engine.ask(threadId, query, mode, focus)
        }
        return true
    }

    /** Answers the turn again in place, with [provider] or, when that is null, the active one. */
    fun retry(turnId: String, provider: Provider? = null) {
        if (turnIsStreaming()) return
        launchReporting { engine.retry(threadId, turnId, provider) }
    }

    fun stop() = engine.stop(threadId)

    fun delete() = launchReporting {
        engine.stop(threadId)
        threads.delete(threadId)
    }

    fun showMessage(message: String) {
        messageChannel.trySend(message)
    }

    /** [onFailure] runs on the main thread: it may write Compose state and the SavedStateHandle. */
    private fun launchReporting(onFailure: () -> Unit = {}, block: suspend () -> Unit) {
        appScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: SearchException) {
                withContext(Dispatchers.Main.immediate) { onFailure() }
                messageChannel.trySend(e.message ?: GENERIC_ERROR)
            } catch (_: Exception) {
                withContext(Dispatchers.Main.immediate) { onFailure() }
                messageChannel.trySend(GENERIC_ERROR)
            }
        }
    }

    private companion object {
        const val GENERIC_ERROR = "Something went wrong."
        const val DRAFT_KEY = "draft"
    }
}
