package com.searchapk.app.core

import android.app.Activity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

interface AuthRepository {
    /** Starts as Loading, then SignedOut or SignedIn once the stored session is restored. */
    val state: StateFlow<AuthState>

    /**
     * OAuth sign-in with [provider], with its page in a Custom Tab: authorization code + PKCE
     * (suspends until the redirect is handled or the user backs out, SearchException CANCELLED),
     * or the device authorization grant (suspends until the user approves or the code expires;
     * cancel the caller to stop waiting). Throws SearchException(UNKNOWN) for a provider
     * without [Provider.supportsAccountSignIn].
     */
    suspend fun signInWithAccount(provider: Provider, activity: Activity): Session.Account

    /** Validates the key against [provider]'s API, then stores it. Throws SearchException(UNAUTHORIZED) for a bad key. */
    suspend fun signInWithApiKey(provider: Provider, key: String): Session.ApiKey

    /** Clears stored credentials (revoking the OAuth refresh token best-effort where the provider supports it). */
    suspend fun signOut()

    /**
     * Credential for a network call. Refreshes an expired OAuth access token;
     * forceRefresh = true refreshes even a fresh one. Throws SearchException(UNAUTHORIZED) when
     * signed out or when the refresh fails (and moves state to SignedOut).
     */
    suspend fun credential(forceRefresh: Boolean = false): Credential

    /**
     * Credential to retry with after the server refused [rejected] (a 401). Refreshes only while
     * [rejected] is still the stored credential: when another caller has already replaced it, the
     * current one is returned, so a late 401 for an old token does not refresh (and rotate) again.
     */
    suspend fun credential(rejected: Credential): Credential = credential(forceRefresh = true)
}

interface SettingsRepository {
    val settings: StateFlow<AppSettings>
    suspend fun update(transform: (AppSettings) -> AppSettings)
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
    /** Re-runs a FAILED or STOPPED turn in place. */
    suspend fun retry(threadId: String, turnId: String)
}
