package com.searchapk.app.ui.discover

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.searchapk.app.core.AuthState
import com.searchapk.app.core.DiscoverItem
import com.searchapk.app.core.DiscoverTopic
import com.searchapk.app.core.SearchBackend
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.Focus
import com.searchapk.app.core.SettingsRepository
import com.searchapk.app.core.ThreadEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One topic's feed. [items] is null until the first successful load. */
data class TopicFeed(
    val items: List<DiscoverItem>? = null,
    val loading: Boolean = false,
    /** Last load failed; shown full-screen without [items], inline above them otherwise. */
    val error: String? = null,
) {
    /** A reload over stories that are already on screen. */
    val refreshing: Boolean get() = loading && items != null
}

data class DiscoverUiState(
    val topic: DiscoverTopic = DiscoverTopic.TOP,
    val feeds: Map<DiscoverTopic, TopicFeed> = emptyMap(),
    /** Url of the story whose thread is being started. */
    val openingUrl: String? = null,
    /** Opening a story failed (or no app can show the article). */
    val actionError: String? = null,
) {
    val feed: TopicFeed get() = feeds[topic] ?: TopicFeed(loading = true)
}

/**
 * Discover: stories per topic, cached for the life of the screen's ViewModel so switching
 * chips is instant; [refresh] is the only way to reload a topic that already has stories, apart
 * from a change of active provider in [auth], which drops every cached topic and reloads the
 * shown one. The selected topic lives in [savedState] so it survives process death.
 */
class DiscoverViewModel(
    private val backend: SearchBackend,
    private val engine: ThreadEngine,
    private val settings: SettingsRepository,
    auth: StateFlow<AuthState>,
    private val savedState: SavedStateHandle,
) : ViewModel() {

    // Restored by name; a name this build does not know falls back to Top.
    private val _state = MutableStateFlow(
        DiscoverUiState(
            topic = savedState.get<String>(TOPIC_KEY)?.let { name -> DiscoverTopic.entries.firstOrNull { it.name == name } }
                ?: DiscoverTopic.TOP,
        ),
    )
    val state: StateFlow<DiscoverUiState> = _state.asStateFlow()

    private val loads = mutableMapOf<DiscoverTopic, Job>()
    private val opened = Channel<String>(Channel.BUFFERED)

    /** Ids of threads started from a story; the screen navigates to each. */
    val openThread: Flow<String> = opened.receiveAsFlow()

    init {
        load(_state.value.topic, force = false)
        // The first provider is the one just loaded for; only a later switch reloads.
        viewModelScope.launch {
            auth.map { (it as? AuthState.SignedIn)?.session?.provider }
                .filterNotNull()
                .distinctUntilChanged()
                .drop(1)
                .collect { reloadForNewProvider() }
        }
    }

    /** Another provider's stories replace this one's: drop every cached topic and load the shown one. */
    private fun reloadForNewProvider() {
        loads.values.forEach { it.cancel() }
        loads.clear()
        _state.update { it.copy(feeds = emptyMap()) }
        load(_state.value.topic, force = false)
    }

    fun selectTopic(topic: DiscoverTopic) {
        _state.update { it.copy(topic = topic) }
        savedState[TOPIC_KEY] = topic.name
        load(topic, force = false)
    }

    /** Reloads the current topic even when it is cached (pull-to-refresh, Retry). */
    fun refresh() = load(_state.value.topic, force = true)

    private fun load(topic: DiscoverTopic, force: Boolean) {
        if (loads[topic]?.isActive == true) return
        val cached = _state.value.feeds[topic]
        if (!force && cached?.items != null) return
        updateFeed(topic) { it.copy(loading = true, error = null) }
        loads[topic] = viewModelScope.launch {
            try {
                val items = backend.discover(topic).distinctBy { it.url }
                updateFeed(topic) { TopicFeed(items = items) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SearchException) {
                updateFeed(topic) { it.copy(loading = false, error = e.message ?: GENERIC_LOAD_ERROR) }
            } catch (e: Exception) {
                updateFeed(topic) { it.copy(loading = false, error = GENERIC_LOAD_ERROR) }
            }
        }
    }

    private fun updateFeed(topic: DiscoverTopic, transform: (TopicFeed) -> TopicFeed) =
        _state.update { s -> s.copy(feeds = s.feeds + (topic to transform(s.feeds[topic] ?: TopicFeed()))) }

    /** Starts a news-focused thread about [item]; taps while one is starting are ignored. */
    fun openStory(item: DiscoverItem) {
        if (_state.value.openingUrl != null) return
        _state.update { it.copy(openingUrl = item.url, actionError = null) }
        viewModelScope.launch {
            try {
                val id = engine.ask(
                    threadId = null,
                    query = storyQuestion(item),
                    mode = settings.settings.value.defaultMode,
                    focus = Focus.NEWS,
                )
                opened.send(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SearchException) {
                _state.update { it.copy(actionError = e.message ?: GENERIC_ASK_ERROR) }
            } catch (e: Exception) {
                _state.update { it.copy(actionError = GENERIC_ASK_ERROR) }
            } finally {
                _state.update { it.copy(openingUrl = null) }
            }
        }
    }

    fun showActionError(message: String) = _state.update { it.copy(actionError = message) }

    fun dismissActionError() = _state.update { it.copy(actionError = null) }

    private companion object {
        const val GENERIC_LOAD_ERROR = "Couldn't load stories. Please try again."
        const val GENERIC_ASK_ERROR = "Couldn't start a thread about this story. Please try again."
        const val TOPIC_KEY = "topic"
    }
}

private val SiteSuffix = Regex("\\s+[|•·]\\s+[^|•·]{1,40}$")
private val Whitespace = Regex("\\s+")

/**
 * The question a story tap asks: "Tell me about: <title>", with a trailing " | Site name"
 * and final full stop dropped. Falls back to the domain for an untitled story.
 */
fun storyQuestion(item: DiscoverItem): String {
    val title = Whitespace.replace(item.title, " ").trim()
        .replace(SiteSuffix, "")
        .trimEnd('.', ' ')
        .ifBlank { item.domain }
    return "Tell me about: $title"
}
