package com.searchapk.app.ui.home

import android.app.Activity
import com.searchapk.app.core.AnswerEvent
import com.searchapk.app.core.AppSettings
import com.searchapk.app.core.AskRequest
import com.searchapk.app.core.AuthRepository
import com.searchapk.app.core.AuthState
import com.searchapk.app.core.Credential
import com.searchapk.app.core.DiscoverItem
import com.searchapk.app.core.DiscoverTopic
import com.searchapk.app.core.SearchBackend
import com.searchapk.app.core.Focus
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.SearchThread
import com.searchapk.app.core.Session
import com.searchapk.app.core.SettingsRepository
import com.searchapk.app.core.ThreadEngine
import com.searchapk.app.core.ThreadRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/** Runs `viewModelScope` (Dispatchers.Main) on a test dispatcher that `runTest` shares. */
@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(val dispatcher: TestDispatcher = UnconfinedTestDispatcher()) : TestWatcher() {
    override fun starting(description: Description) = Dispatchers.setMain(dispatcher)
    override fun finished(description: Description) = Dispatchers.resetMain()
}

class FakeSettings(initial: AppSettings = AppSettings()) : SettingsRepository {
    override val settings = MutableStateFlow(initial)
    override suspend fun update(transform: (AppSettings) -> AppSettings) = settings.update(transform)
}

data class AskCall(val threadId: String?, val query: String, val mode: SearchMode, val focus: Focus)

/** Records asks; [answer] decides each outcome (return an id, throw, or suspend). */
class FakeEngine(var answer: suspend (AskCall) -> String = { "thread-1" }) : ThreadEngine {
    val asks = mutableListOf<AskCall>()
    val stopped = mutableListOf<String>()
    val retries = mutableListOf<Pair<String, String>>()

    override suspend fun ask(threadId: String?, query: String, mode: SearchMode, focus: Focus): String {
        val call = AskCall(threadId, query, mode, focus)
        asks += call
        return answer(call)
    }

    override fun stop(threadId: String) {
        stopped += threadId
    }

    override suspend fun retry(threadId: String, turnId: String) {
        retries += threadId to turnId
    }
}

/** In-memory repository; most recently updated first, including the real tombstone rule. */
class FakeThreads(initial: List<SearchThread> = emptyList()) : ThreadRepository {
    private val store = MutableStateFlow(initial.sortedByDescending { it.updatedAt })
    private val deleted = mutableSetOf<String>()
    override val threads: StateFlow<List<SearchThread>> = store

    override fun thread(id: String): Flow<SearchThread?> = store.map { all -> all.firstOrNull { it.id == id } }

    override suspend fun upsert(thread: SearchThread) {
        if (thread.id in deleted) return
        store.update { all -> (all.filterNot { it.id == thread.id } + thread).sortedByDescending { it.updatedAt } }
    }

    override suspend fun delete(id: String) {
        deleted += id
        store.update { all -> all.filterNot { it.id == id } }
    }

    override suspend fun clear() {
        deleted += store.value.map { it.id }
        store.value = emptyList()
    }
}

/** Counts discover calls per topic; [stories] decides each outcome. */
class FakeBackend(var stories: suspend (DiscoverTopic) -> List<DiscoverItem> = { emptyList() }) : SearchBackend {
    val discoverCalls = mutableListOf<DiscoverTopic>()

    override fun ask(request: AskRequest): Flow<AnswerEvent> = emptyFlow()

    override suspend fun discover(topic: DiscoverTopic): List<DiscoverItem> {
        discoverCalls += topic
        return stories(topic)
    }
}

/**
 * Several providers signed in at once, as the contract describes: [switchTo] and [signOut] change
 * [state] the way the real repository does; [failure], when set, is thrown instead.
 */
class FakeAuth(initial: AuthState = AuthState.SignedOut) : AuthRepository {
    val mutableState = MutableStateFlow(initial)
    override val state: StateFlow<AuthState> = mutableState
    var failure: SearchException? = null
    val switches = mutableListOf<Provider>()
    val signOuts = mutableListOf<Provider>()

    override suspend fun signInWithAccount(provider: Provider, activity: Activity): Session.Account = throw UnsupportedOperationException()
    override suspend fun signInWithApiKey(provider: Provider, key: String): Session.ApiKey = throw UnsupportedOperationException()

    override suspend fun switchTo(provider: Provider) {
        failure?.let { throw it }
        switches += provider
        val signedIn = mutableState.value as AuthState.SignedIn
        mutableState.value = signedIn.copy(session = signedIn.sessions.first { it.provider == provider })
    }

    override suspend fun signOut(provider: Provider) {
        failure?.let { throw it }
        signOuts += provider
        val signedIn = mutableState.value as AuthState.SignedIn
        val left = signedIn.sessions.filterNot { it.provider == provider }
        mutableState.value = when {
            left.isEmpty() -> AuthState.SignedOut
            signedIn.session.provider == provider -> AuthState.SignedIn(left.first(), left)
            else -> AuthState.SignedIn(signedIn.session, left)
        }
    }

    override suspend fun signOut(): Unit = throw UnsupportedOperationException("Sign out of one provider")
    override suspend fun credential(forceRefresh: Boolean): Credential = throw UnsupportedOperationException()
    override suspend fun credential(provider: Provider, forceRefresh: Boolean): Credential = throw UnsupportedOperationException()
}
