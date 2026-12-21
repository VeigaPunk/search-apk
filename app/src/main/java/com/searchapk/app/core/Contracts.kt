package com.searchapk.app.core

import android.app.Activity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

interface AuthRepository {
    /** Starts as Loading, then SignedOut or SignedIn once the stored sessions are restored. */
    val state: StateFlow<AuthState>

    /**
     * OAuth sign-in with [provider], with its page in a Custom Tab: authorization code + PKCE
     * (suspends until the redirect is handled or the user backs out, SearchException CANCELLED),
     * or the device authorization grant (suspends until the user approves or the code expires;
     * cancel the caller to stop waiting). Throws SearchException(UNKNOWN) for a provider
     * without [Provider.supportsAccountSignIn]. On success the session replaces any earlier
     * session of [provider], the other providers stay signed in, and [provider] becomes active.
     */
    suspend fun signInWithAccount(provider: Provider, activity: Activity): Session.Account

    /**
     * Validates the key against [provider]'s API, then stores it. Throws
     * SearchException(UNAUTHORIZED) for a bad key. On success the session replaces any earlier
     * session of [provider], the other providers stay signed in, and [provider] becomes active.
     */
    suspend fun signInWithApiKey(provider: Provider, key: String): Session.ApiKey

    /**
     * Makes [provider] the active one: new questions and Discover go to it. Requests already
     * running keep the provider they started with. Throws SearchException(UNAUTHORIZED) when
     * [provider] is not signed in.
     */
    suspend fun switchTo(provider: Provider)

    /**
     * Signs out of [provider] only (revoking its OAuth refresh token best-effort where the
     * provider supports it). When it was the active one, the first provider still signed in, in
     * [Provider] order, becomes active; when none is left the state is SignedOut.
     */
    suspend fun signOut(provider: Provider)

    /**
     * The active provider's credential, for choosing where a new request goes. Refreshes an
     * expired OAuth access token; forceRefresh = true refreshes even a fresh one. Throws
     * SearchException(UNAUTHORIZED) when signed out, or when the provider refuses the refresh for
     * good, which signs that provider out. A transient refresh failure (no connection, too many
     * requests, a server error) throws its own kind (NETWORK, RATE_LIMITED, SERVER) and keeps the
     * session.
     */
    suspend fun credential(forceRefresh: Boolean = false): Credential

    /**
     * [provider]'s credential whether or not it is the active one, so a request keeps its
     * provider when the user switches while it runs. Throws SearchException(UNAUTHORIZED) when
     * [provider] is not signed in, or when the provider refuses the refresh for good, which signs
     * out that provider only. A transient refresh failure throws its own kind (NETWORK,
     * RATE_LIMITED, SERVER) and keeps the session.
     */
    suspend fun credential(provider: Provider, forceRefresh: Boolean = false): Credential

    /**
     * Credential to retry with after the server refused [rejected] (a 401): the one of
     * [rejected]'s provider. Refreshes only while [rejected] is still that provider's stored
     * credential: when another caller has already replaced it, the current one is returned, so a
     * late 401 for an old token does not refresh (and rotate) again.
     */
    suspend fun credential(rejected: Credential): Credential = credential(rejected.provider, forceRefresh = true)
}

interface SettingsRepository {
    val settings: StateFlow<AppSettings>

    /**
     * False while [settings] still holds the defaults because nothing has been read from storage
     * yet; true from the first value actually read.
     */
    val loaded: StateFlow<Boolean> get() = ALWAYS_LOADED

    /**
     * The settings as committed to storage, read now: every [update] that has returned is in them,
     * even while [settings] still shows an earlier value. Throws IOException when storage cannot be
     * read; never falls back to the defaults.
     */
    suspend fun committed(): AppSettings = settings.value

    /**
     * Runs [block] with the [committed] settings while no [update] can commit: an update called
     * meanwhile returns only after [block] has, and one that has returned is in the settings [block]
     * gets. Throws IOException when storage cannot be read. [block] must be short (no network or UI
     * work) and must not call [update]. A test double without updates of its own may skip the wait.
     */
    suspend fun <T> withStableSettings(block: suspend (AppSettings) -> T): T = block(committed())

    /**
     * Grows after each [update] has been committed, even one that leaves the settings as they were,
     * so a change and its undo are two changes here while [settings] may show neither. A repository
     * whose [settings] is its store (a test double) may keep it at 0.
     */
    val revision: StateFlow<Long> get() = UNCOUNTED

    suspend fun update(transform: (AppSettings) -> AppSettings)

    private companion object {
        val UNCOUNTED: StateFlow<Long> = MutableStateFlow(0L)
    }
}

interface SearchBackend {
    /**
     * Cold flow. Emits Status / Sources / TextDelta / Related in any order and
     * completes normally when the answer is finished. Cancelling the collector
     * cancels the network work. Fails only with SearchException.
     */
    fun ask(request: AskRequest): Flow<AnswerEvent>

    /** Recent news stories for the Discover feed, newest first. Throws SearchException. */
    suspend fun discover(topic: DiscoverTopic): List<DiscoverItem>
}

interface ThreadRepository {
    /** All threads, most recently updated first. */
    val threads: StateFlow<List<SearchThread>>

    /**
     * False until the stored threads have been read; before that an empty [threads] does not mean
     * "no threads". A store with nothing to read is loaded from the start.
     */
    val loaded: StateFlow<Boolean> get() = ALWAYS_LOADED

    fun thread(id: String): Flow<SearchThread?>
    suspend fun upsert(thread: SearchThread)
    suspend fun delete(id: String)
    suspend fun clear()
}

private val ALWAYS_LOADED: StateFlow<Boolean> = MutableStateFlow(true)

/** Runs questions in application scope so answers keep streaming when the screen changes. */
interface ThreadEngine {
    /** threadId == null starts a new thread. Returns the thread id as soon as the turn is persisted. */
    suspend fun ask(threadId: String?, query: String, mode: SearchMode, focus: Focus): String
    /** Stops the running turn of this thread, if any (status becomes STOPPED). */
    fun stop(threadId: String)
    /** Re-runs an ended turn in place, with [provider] or, when that is null, the one active now. */
    suspend fun retry(threadId: String, turnId: String, provider: Provider? = null)
}
