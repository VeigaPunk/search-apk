package com.searchapk.app.ui.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.Focus
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.SettingsRepository
import com.searchapk.app.core.ThreadEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class HomeUiState(
    val mode: SearchMode,
    val focus: Focus = Focus.WEB,
    /** A question is being handed to the engine; further submits are ignored until it returns. */
    val submitting: Boolean = false,
    val error: String? = null,
)

/**
 * Home: one ask field that starts a new thread. The field's text and the picked mode and focus
 * live in [savedState] so they survive process death.
 */
class HomeViewModel(
    private val engine: ThreadEngine,
    private val settings: SettingsRepository,
    private val savedState: SavedStateHandle,
) : ViewModel() {

    /** The ask field's text. Compose state so the text field never lags behind the keyboard. */
    var query by mutableStateOf(savedState.get<String>(QUERY_KEY).orEmpty())
        private set

    private fun updateQuery(value: String) {
        query = value
        savedState[QUERY_KEY] = value
    }

    private data class Local(
        /** Mode picked on this screen; null follows `settings.defaultMode`. */
        val mode: SearchMode? = null,
        val focus: Focus = Focus.WEB,
        val submitting: Boolean = false,
        val error: String? = null,
    )

    // Restored by name; a name this build does not know falls back to the default.
    private val local = MutableStateFlow(
        Local(
            mode = savedState.get<String>(MODE_KEY)?.let { name -> SearchMode.entries.firstOrNull { it.name == name } },
            focus = savedState.get<String>(FOCUS_KEY)?.let { name -> Focus.entries.firstOrNull { it.name == name } } ?: Focus.WEB,
        ),
    )

    val state: StateFlow<HomeUiState> = combine(local, settings.settings) { l, s ->
        HomeUiState(mode = l.mode ?: s.defaultMode, focus = l.focus, submitting = l.submitting, error = l.error)
    }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        HomeUiState(mode = local.value.mode ?: settings.settings.value.defaultMode, focus = local.value.focus),
    )

    private val opened = Channel<String>(Channel.BUFFERED)

    /** Ids of threads started from here; the screen navigates to each. */
    val openThread: Flow<String> = opened.receiveAsFlow()

    fun onQueryChange(value: String) {
        updateQuery(value)
        if (local.value.error != null) local.update { it.copy(error = null) }
    }

    /** Puts text from another app in the field, below a draft that is already there. */
    fun addShared(question: String) {
        val draft = query.trimEnd()
        onQueryChange(if (draft.isEmpty() || draft == question) question else "$draft\n\n$question")
    }

    fun onModeChange(mode: SearchMode) {
        local.update { it.copy(mode = mode) }
        savedState[MODE_KEY] = mode.name
    }

    fun onFocusChange(focus: Focus) {
        local.update { it.copy(focus = focus) }
        savedState[FOCUS_KEY] = focus.name
    }

    /** Sends the field's text. The field clears right away and gets the text back if the ask fails. */
    fun submit() = ask(query)

    /** Sends a suggested question as is. */
    fun submitSuggestion(text: String) = ask(text)

    fun dismissError() = local.update { it.copy(error = null) }

    private fun ask(text: String) {
        val question = text.trim()
        val current = local.value
        if (question.isEmpty() || current.submitting) return
        val mode = current.mode ?: settings.settings.value.defaultMode
        local.update { it.copy(submitting = true, error = null) }
        updateQuery("")
        viewModelScope.launch {
            try {
                val id = engine.ask(threadId = null, query = question, mode = mode, focus = current.focus)
                opened.send(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SearchException) {
                fail(question, e.message)
            } catch (e: Exception) {
                fail(question, null)
            } finally {
                local.update { it.copy(submitting = false) }
            }
        }
    }

    private fun fail(question: String, message: String?) {
        if (query.isBlank()) updateQuery(question)
        local.update { it.copy(error = message?.takeIf { m -> m.isNotBlank() } ?: GENERIC_ERROR) }
    }

    private companion object {
        const val GENERIC_ERROR = "Couldn't start that search. Please try again."
        const val QUERY_KEY = "query"
        const val MODE_KEY = "mode"
        const val FOCUS_KEY = "focus"
    }
}
