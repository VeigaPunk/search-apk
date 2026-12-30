package com.searchapk.app.data.auth

import android.app.Activity
import android.content.Context
import com.searchapk.app.core.AuthRepository
import com.searchapk.app.core.AuthState
import com.searchapk.app.core.Credential
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.Session
import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicIntegerArray
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.completeWith
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.OkHttpClient

/**
 * Sign-in with several providers at once, one session each: OAuth (dynamic client registration,
 * the provider's page in a Custom Tab) for providers with an [OAuthConfig], by authorization code +
 * PKCE or by device authorization as its [OAuthFlow] says, or a bring-your-own API key for any
 * provider. Signing in replaces only that provider's session and makes it the active one.
 * Credentials live encrypted in [AuthStore]; [state] mirrors what is stored.
 */
class AuthRepositoryImpl internal constructor(
    private val store: AuthStore,
    private val oauth: OAuthClient,
    private val keys: ApiKeyValidator,
    private val json: Json,
    private val browserFor: (Activity) -> BrowserSession,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    private val oauthConfigs: Map<Provider, OAuthConfig> = OAuthConfig.DEFAULTS,
) : AuthRepository {

    constructor(
        context: Context,
        http: OkHttpClient,
        json: Json,
        appScope: CoroutineScope,
        isTrustedEndpoint: (HttpUrl) -> Boolean,
    ) : this(
        store = KeystoreAuthStore(context.applicationContext, json),
        oauth = OAuthClient(http, json, isTrustedEndpoint),
        keys = ApiKeyValidator(http, json),
        json = json,
        browserFor = ::CustomTabsBrowserSession,
        scope = appScope,
    )

    private val _state = MutableStateFlow<AuthState>(AuthState.Loading)
    override val state: StateFlow<AuthState> = _state.asStateFlow()

    private val _redirect = MutableStateFlow<RedirectState>(RedirectState.Idle)

    /**
     * A sign-in being completed with no sign-in call waiting for it (the process was killed while
     * the browser was open): a redirect, or a device sign-in checked once after the restart. The
     * sign-in screen shows its progress and failure.
     */
    internal val redirectState: StateFlow<RedirectState> = _redirect.asStateFlow()

    private val redirectLock = Any()

    /**
     * Guarded by [redirectLock]: the stored request (a [PendingAuthorization] or
     * [PendingDeviceAuthorization]) of the sign-in whose progress [redirectState] shows, the only one
     * that may publish what follows it; null when it shows no progress. Each request is unique by its
     * `state` or device code, so a newer request never takes an older one's place here.
     */
    private var redirectOwner: Any? = null

    private val _device = MutableStateFlow<DeviceSignIn?>(null)

    /**
     * The device sign-in a sign-in call is waiting on while the user approves it on the provider's
     * page; null otherwise. The sign-in screen shows its code and lets the user reopen the page.
     */
    internal val deviceSignIn: StateFlow<DeviceSignIn?> = _device.asStateFlow()

    private val writeLock = Mutex()
    private val refreshLock = Mutex()
    /** Guarded by [writeLock]. A duplicate callback cannot start a second exchange. */
    private var exchangingState: String? = null

    /** In-memory copy of the stored record; replaced only under [writeLock] after a successful save. */
    @Volatile private var record = AuthRecord()

    /**
     * The refreshes in flight, each under the tokens it renews; started and joined under
     * [refreshLock], and a finished one removes only its own entry. One at a time per session, any
     * number of providers at once, and a session that replaced another one of its provider never
     * joins the replaced one's. Runs in [scope] so a cancelled caller cannot lose a rotated refresh token.
     */
    private val refreshes = ConcurrentHashMap<StoredTokens, Deferred<Credential>>()

    private val attempt = AtomicReference<Attempt?>(null)

    /** How often each provider (by ordinal) was signed out: a sign-in that began before the latest one stores nothing. */
    private val signOuts = AtomicIntegerArray(Provider.entries.size)

    /**
     * Guarded by [writeLock]: for each provider (by ordinal), the [SignInTicket.generation] of the
     * sign-in that stored its session. A session restored at start counts as begun before every sign-out.
     */
    private val sessionGenerations = IntArray(Provider.entries.size)

    private val restored: Job = scope.launch(io) {
        // A record that cannot be read at all means starting signed out, never a crash at launch.
        record = runCatching { store.load() }.getOrElse { AuthRecord() }
        _state.value = record.toState()
    }

    /** Collects an approval for a device sign-in a killed process left waiting; a new attempt stops it. */
    private val leftOverCheck: Job = scope.launch {
        restored.join()
        record.device?.let { checkLeftOver(it) }
    }

    override suspend fun signInWithApiKey(provider: Provider, key: String): Session.ApiKey {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) throw SearchException(SearchException.Kind.UNAUTHORIZED, "Enter your ${provider.label} API key.")
        val ticket = SignInTicket(provider)
        restored.join()
        keys.validate(provider, trimmed)
        var replaced: StoredTokens? = null
        var superseded: Attempt? = null
        update(signedIn = ticket) {
            // Signed out of this provider while its key was being checked: the sign-out stands.
            if (!ticket.isValid) throw cancelled()
            replaced = it.sessions[provider]?.tokens
            // One sign-in at a time: the key replaces any account sign-in's stored request. Only the
            // attempt whose request this removes is superseded; one already stored as signed in is not.
            superseded = attempt.get()?.takeIf { live -> live.isStoredIn(it) }
            it.signedIn(StoredSession(apiKey = StoredApiKey(provider, trimmed))).copy(pending = null, device = null)
        }
        // Stored: the account sign-in whose request it replaced ends as cancelled and cleans up after itself.
        superseded?.result?.completeExceptionally(cancelled())
        revoke(replaced)
        return Session.ApiKey(provider, keyPreview(trimmed))
    }

    override suspend fun signInWithAccount(provider: Provider, activity: Activity): Session.Account {
        val config = oauthConfig(provider)
        val browser = browserFor(activity)
        try {
            return authorize(config, browser)
        } finally {
            browser.close()
        }
    }

    /** The OAuth flow behind [signInWithAccount], with the browser abstracted for tests. */
    internal suspend fun authorize(provider: Provider, browser: BrowserSession): Session.Account =
        authorize(oauthConfig(provider), browser)

    private suspend fun authorize(config: OAuthConfig, browser: BrowserSession): Session.Account {
        // Taken before the first request, so a sign-out at any later stage ends this sign-in.
        val ticket = SignInTicket(config.provider)
        return when (val flow = config.flow) {
            is OAuthFlow.AuthorizationCode -> authorizeWithRedirect(config, flow, browser, ticket)
            is OAuthFlow.DeviceCode -> authorizeWithDeviceCode(config, browser, ticket)
        }
    }

    private suspend fun authorizeWithRedirect(
        config: OAuthConfig,
        flow: OAuthFlow.AuthorizationCode,
        browser: BrowserSession,
        ticket: SignInTicket,
    ): Session.Account {
        restored.join()
        val metadata = oauth.metadata(config)
        val pkce = Pkce.generate()
        val stateToken = Pkce.randomToken(16)
        var clientId = clientFor(config, metadata, renew = false)
        var url = oauth.authorizeUrl(config, flow, metadata, clientId, pkce.challenge, stateToken)
        if (!oauth.acceptsAuthorization(config, url)) {
            // The provider no longer knows the cached client: register once more. If the request is
            // still refused, the provider's own page tells the user why.
            clientId = clientFor(config, metadata, renew = true)
            url = oauth.authorizeUrl(config, flow, metadata, clientId, pkce.challenge, stateToken)
        }

        val current = Attempt(redirectState = stateToken, ticket)
        try {
            update {
                startAttempt(current, it)
                it.copy(
                    pending = PendingAuthorization(
                        provider = config.provider,
                        redirectUri = flow.redirectUri,
                        state = stateToken,
                        codeVerifier = pkce.verifier,
                        clientId = clientId,
                        tokenEndpoint = metadata.tokenEndpoint,
                        revocationEndpoint = metadata.revocationEndpoint,
                        createdAt = clock(),
                    ),
                    device = null,
                )
            }
            browser.open(url.toString())
            return coroutineScope {
                // Back in the app without a redirect (tab closed, back pressed): the user cancelled.
                val watcher = launch {
                    browser.awaitReturn()
                    withTimeoutOrNull(RETURN_GRACE_MS) { current.redirected.await() }
                        ?: current.result.completeExceptionally(cancelled())
                }
                try {
                    current.result.await()
                } finally {
                    watcher.cancel()
                }
            }
        } finally {
            try {
                withContext(NonCancellable) { dropPending(stateToken) }
            } finally {
                attempt.compareAndSet(current, null)
            }
        }
    }

    /**
     * Device authorization (RFC 8628): shows the provider's approval page and polls its token
     * endpoint until the user approves or refuses, the code expires, a newer attempt replaces this
     * one, or the caller is cancelled. Coming back to the app does not end the wait.
     */
    private suspend fun authorizeWithDeviceCode(
        config: OAuthConfig,
        browser: BrowserSession,
        ticket: SignInTicket,
    ): Session.Account {
        restored.join()
        val metadata = oauth.metadata(config)
        val endpoint = checkNotNull(metadata.deviceAuthorizationEndpoint) { "metadata() sets the endpoint of the provider's flow" }
        var clientId = clientFor(config, metadata, renew = false)
        val grant = try {
            oauth.requestDeviceCode(config, endpoint, clientId)
        } catch (e: OAuthProtocolException) {
            if (e.error != "invalid_client") throw couldNotStart(config.provider, e)
            // The provider no longer knows the cached client: register once more.
            clientId = clientFor(config, metadata, renew = true)
            try {
                oauth.requestDeviceCode(config, endpoint, clientId)
            } catch (again: OAuthProtocolException) {
                throw couldNotStart(config.provider, again)
            }
        }
        val pending = PendingDeviceAuthorization(
            provider = config.provider,
            deviceCode = grant.deviceCode,
            userCode = grant.userCode,
            pageUrl = grant.verificationUriComplete ?: grant.verificationUri,
            clientId = clientId,
            tokenEndpoint = metadata.tokenEndpoint,
            revocationEndpoint = metadata.revocationEndpoint,
            intervalMs = grant.interval * 1_000,
            expiresAt = millisFromNow(grant.expiresIn),
        )
        val waiting = DeviceSignIn(pending.provider, pending.userCode, pending.pageUrl, pending.expiresAt)

        val current = Attempt(redirectState = null, ticket, deviceCode = pending.deviceCode)
        try {
            update {
                startAttempt(current, it)
                it.copy(pending = null, device = pending)
            }
            _device.value = waiting
            browser.open(pending.pageUrl)
            return coroutineScope {
                val poller = launch {
                    val outcome = try {
                        Result.success(pollUntilAnswered(config, pending, browser, ticket))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: SearchException) {
                        Result.failure(e)
                    } catch (e: Exception) {
                        Result.failure(SearchException(SearchException.Kind.UNKNOWN, "Sign-in failed. Try again.", e))
                    }
                    current.result.completeWith(outcome)
                }
                try {
                    current.result.await()
                } finally {
                    poller.cancel()
                }
            }
        } finally {
            attempt.compareAndSet(current, null)
            _device.compareAndSet(waiting, null)
            // Ended one way or another: a code nobody waits for is not checked after a restart.
            withContext(NonCancellable) { dropDevice(pending) }
        }
    }

    /**
     * Polls at the server's interval, and at once each time the user comes back from the browser:
     * Android may freeze the app or block its network while the browser is in front, so an
     * approval given there is often only seen on return.
     */
    private suspend fun pollUntilAnswered(
        config: OAuthConfig,
        pending: PendingDeviceAuthorization,
        browser: BrowserSession,
        ticket: SignInTicket,
    ): Session.Account {
        val returns = Channel<Unit>(Channel.CONFLATED)
        val tokens = coroutineScope {
            val watcher = launch {
                while (true) {
                    browser.awaitReturn()
                    returns.send(Unit)
                }
            }
            try {
                awaitApproval(config, pending, returns)
            } finally {
                watcher.cancel()
            }
        }
        return finishDevice(pending, tokens, ticket).also { browser.returnToApp() }
    }

    private suspend fun awaitApproval(
        config: OAuthConfig,
        pending: PendingDeviceAuthorization,
        returns: ReceiveChannel<Unit>,
    ): TokenResponse {
        var interval = pending.intervalMs
        var askNow = false
        while (true) {
            val left = pending.expiresAt - clock()
            if (left <= 0) throw tookTooLong(pending.provider)
            if (!askNow) withTimeoutOrNull(minOf(interval, left)) { returns.receive() }
            val answer = pollUnlessReturned(config, pending, returns)
            askNow = answer == null
            when (answer) {
                is DevicePoll.Approved -> return answer.tokens
                DevicePoll.SlowDown -> interval += SLOW_DOWN_MS
                DevicePoll.Pending, null -> Unit
            }
        }
    }

    /**
     * [pollDevice], abandoned (null) when the user comes back while it is in flight: a request sent
     * while Android blocked the app's network can hang long after the network is back.
     */
    private suspend fun pollUnlessReturned(
        config: OAuthConfig,
        pending: PendingDeviceAuthorization,
        returns: ReceiveChannel<Unit>,
    ): DevicePoll? = coroutineScope {
        val poll = async { pollDevice(config, pending) }
        val back = launch {
            returns.receive()
            poll.cancel()
        }
        try {
            poll.await()
        } catch (e: CancellationException) {
            ensureActive()
            null
        } finally {
            back.cancel()
        }
    }

    /** One token request for [pending]. Throws [SearchException] for an answer that ends the sign-in. */
    private suspend fun pollDevice(config: OAuthConfig, pending: PendingDeviceAuthorization): DevicePoll {
        val provider = pending.provider
        return try {
            DevicePoll.Approved(oauth.pollDeviceToken(config, pending.tokenEndpoint, pending.clientId, pending.deviceCode))
        } catch (e: OAuthProtocolException) {
            when (e.error) {
                "authorization_pending" -> DevicePoll.Pending
                "slow_down" -> DevicePoll.SlowDown
                "access_denied" -> throw accessDenied(provider)
                "expired_token" -> throw tookTooLong(provider)
                else -> {
                    if (e.error == "invalid_client") forgetClient(provider, pending.clientId)
                    throw couldNotFinish(provider, e)
                }
            }
        } catch (e: SearchException) {
            // No connection, a struggling server or too many requests: the code is still good.
            if (e.kind == SearchException.Kind.RATE_LIMITED) DevicePoll.SlowDown else DevicePoll.Pending
        }
    }

    /** Stores the session [tokens] open next to the others, unless [pending] was dropped or replaced meanwhile. */
    private suspend fun finishDevice(pending: PendingDeviceAuthorization, tokens: TokenResponse, ticket: SignInTicket): Session.Account {
        val stored = accountTokens(pending.provider, tokens, pending.clientId, pending.tokenEndpoint, pending.revocationEndpoint)
        val (saved, replaced) = writeLock.withLock {
            if (record.device != pending) throw cancelled()
            val replaced = record.sessions[pending.provider]?.tokens
            val session = StoredSession(tokens = stored, profile = TokenClaims.profile(json, tokens))
            saveLocked(record.signedIn(session).copy(pending = null, device = null), signedIn = ticket) to replaced
        }
        revoke(replaced)
        return accountOf(saved, pending.provider)
    }

    /**
     * A device sign-in left by a process killed while the browser was in front: a few token
     * requests over a couple of seconds, while the screen shows the sign-in finishing. Only an
     * approval counts; anything else drops it without a word.
     */
    private suspend fun checkLeftOver(pending: PendingDeviceAuthorization) {
        try {
            val config = oauthConfigs[pending.provider] ?: return
            if (pending.expiresAt <= clock()) return
            startRedirect(pending, pending.provider, onlyIfIdle = true)
            repeat(LEFT_OVER_POLLS) { index ->
                if (index > 0) delay(pending.intervalMs)
                val answer = pollDevice(config, pending)
                if (answer is DevicePoll.Approved) {
                    finishDevice(pending, answer.tokens, restoredTicket(pending.provider))
                    return
                }
            }
        } catch (_: SearchException) {
            // Refused, expired, replaced or unsaved: nothing to show.
        } finally {
            withContext(NonCancellable) { dropDevice(pending) }
            publishRedirect(pending, RedirectState.Idle)
        }
    }

    /** Forgets [pending] if it is still the stored device authorization. Storage trouble leaves it for the next start. */
    private suspend fun dropDevice(pending: PendingDeviceAuthorization) {
        try {
            update { if (it.device == pending) it.copy(device = null) else it }
        } catch (_: SearchException) {
            // The next start checks it once more and drops it then.
        }
    }

    /**
     * Makes a new attempt the only one: an older attempt still waiting on its request stored in
     * [record] ends as cancelled, a left-over check stops. One whose request is gone has already
     * been stored as signed in (or is ending by itself) and keeps its outcome. Called under
     * [writeLock]; throws CANCELLED when its provider was signed out since it began.
     */
    private fun startAttempt(current: Attempt, record: AuthRecord) {
        if (!current.ticket.isValid) throw cancelled()
        leftOverCheck.cancel()
        attempt.getAndSet(current)?.takeIf { it.isStoredIn(record) }?.result?.completeExceptionally(cancelled())
    }

    /**
     * Receives a redirect (`com.searchapk.app:/oauth2redirect?…`) from [OAuthRedirectActivity]. The
     * pending request it answers, matched by `state`, decides the provider and token endpoint. Marks
     * the waiting attempt as answered at once (so returning to the app is not read as a cancel),
     * then finishes the token exchange in the app scope, which also works when no caller is waiting
     * any more. Returns whether the `state` matched a pending request; only then should the caller
     * bring the app to the front, so a foreign redirect cannot close a live Custom Tab.
     */
    internal fun handleRedirect(uri: String?): Boolean {
        val params = RedirectParams.parse(uri) ?: return false
        // After process death the pending request may still be loading from local storage (no network).
        runBlocking { restored.join() }
        val pendingState = record.pending?.state
        if (pendingState == null || pendingState != params.state) return false
        scope.launch {
            restored.join()
            // The stored request this exchange answers, once it shows its progress.
            var shown: PendingAuthorization? = null
            var waiting: Attempt? = null
            var provider: Provider? = null
            val outcome = try {
                val (pending, ticket) = writeLock.withLock {
                    val request = record.pending?.takeIf { it.state == params.state } ?: return@launch
                    if (exchangingState == request.state) return@launch
                    exchangingState = request.state
                    provider = request.provider
                    val owner = attempt.get()?.takeIf { it.redirectState == request.state }
                    waiting = owner?.takeIf { !it.result.isCompleted }
                    if (waiting == null) {
                        shown = request
                        startRedirect(request, request.provider)
                    }
                    waiting?.redirected?.complete(Unit)
                    request to (owner?.ticket ?: restoredTicket(request.provider))
                }
                try {
                    Result.success(completeAuthorization(pending, params, ticket))
                } finally {
                    withContext(NonCancellable) { dropPending(pending.state) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SearchException) {
                Result.failure(e)
            } catch (e: Exception) {
                Result.failure(SearchException(SearchException.Kind.UNKNOWN, "Sign-in failed. Try again.", e))
            }
            if (waiting != null) {
                waiting?.result?.completeWith(outcome)
                return@launch
            }
            // A failed attempt shows even while the provider's earlier session is kept; a cancelled one does not.
            shown?.let { request ->
                publishRedirect(
                    request,
                    outcome.exceptionOrNull()
                        ?.takeUnless { it is SearchException && it.kind == SearchException.Kind.CANCELLED }
                        ?.let { RedirectState.Failed(it.message ?: "Sign-in failed. Try again.", provider) }
                        ?: RedirectState.Idle,
                )
            }
        }
        return true
    }

    /** Shows the progress of the sign-in finishing [request], which takes over what is shown; with [onlyIfIdle] only when nothing is. */
    private fun startRedirect(request: Any, provider: Provider, onlyIfIdle: Boolean = false) = synchronized(redirectLock) {
        if (!onlyIfIdle || _redirect.value == RedirectState.Idle) {
            redirectOwner = request
            publishRedirect(request, RedirectState.InProgress(provider))
        }
    }

    /**
     * Shows [next], the progress or outcome of the sign-in finishing [request], only while that
     * request still owns what is shown: after a sign-out cleared it, a newer sign-in took it over or
     * [update] removed the request, a late outcome shows nothing.
     */
    private fun publishRedirect(request: Any, next: RedirectState) = synchronized(redirectLock) {
        if (redirectOwner == request) {
            _redirect.value = next
            if (next !is RedirectState.InProgress) redirectOwner = null
        }
    }

    /** Clears what is shown, whoever shows it, when [clears] says so. */
    private fun clearRedirect(clears: (RedirectState) -> Boolean) = synchronized(redirectLock) {
        if (clears(_redirect.value)) {
            _redirect.value = RedirectState.Idle
            redirectOwner = null
        }
    }

    /** Clears a shown [RedirectState.Failed]. */
    internal fun dismissRedirectFailure() {
        clearRedirect { it is RedirectState.Failed }
    }

    override suspend fun switchTo(provider: Provider) {
        restored.join()
        update { if (provider in it.sessions) it.copy(active = provider) else throw notSignedIn(provider) }
    }

    override suspend fun signOut(provider: Provider) {
        // Ends every sign-in to this provider begun before this call, whatever stage it is at, and
        // removes what those stored. One begun later is unaffected, even when it finishes first.
        val generation = signOuts.incrementAndGet(provider.ordinal)
        restored.join()
        var tokens: StoredTokens? = null
        update { current ->
            val live = attempt.get()?.takeIf { it.ticket.provider == provider }
            // The sign-in waiting for this provider's page ends as cancelled and cleans up after itself.
            live?.takeIf { it.ticket.generation < generation }?.result?.completeExceptionally(cancelled())
            val later = live?.takeIf { it.ticket.generation >= generation }
            val keepSession = sessionGenerations[provider.ordinal] >= generation
            tokens = current.sessions[provider]?.tokens?.takeUnless { keepSession }
            // An earlier sign-in to this provider still under way would sign it back in.
            (if (keepSession) current else current.signedOut(provider)).copy(
                pending = current.pending?.takeUnless { it.provider == provider && it.state != later?.redirectState },
                device = current.device?.takeUnless { it.provider == provider && (later == null || later.redirectState != null) },
            )
        }
        // Only this provider's sign-in progress or failure goes; another provider's stays on screen.
        clearRedirect { shown ->
            val owner = when (shown) {
                is RedirectState.InProgress -> shown.provider
                is RedirectState.Failed -> shown.provider
                RedirectState.Idle -> null
            }
            owner == provider
        }
        revoke(tokens)
    }

    /**
     * Revokes [tokens] best-effort. Exa has a revoke endpoint; Parallel and Brave have none: their
     * local credentials have already been forgotten on every auth path.
     */
    private fun revoke(tokens: StoredTokens?) {
        val endpoint = tokens?.revocationEndpoint ?: return
        scope.launch {
            val (token, hint) = tokens.refreshToken?.let { it to "refresh_token" } ?: (tokens.accessToken to "access_token")
            runCatching { withContext(NonCancellable) { oauth.revoke(endpoint, tokens.clientId, token, hint) } }
        }
    }

    override suspend fun credential(forceRefresh: Boolean): Credential {
        restored.join()
        return current(record.activeProvider() ?: throw signedOut(), rejected = null, forceRefresh)
    }

    override suspend fun credential(provider: Provider, forceRefresh: Boolean): Credential =
        current(provider, rejected = null, forceRefresh)

    override suspend fun credential(rejected: Credential): Credential = current(rejected.provider, rejected, forceRefresh = false)

    private suspend fun current(provider: Provider, rejected: Credential?, forceRefresh: Boolean): Credential {
        restored.join()
        val seen = record.sessions[provider] ?: throw notSignedIn(provider)
        seen.apiKey?.let { return it.credential() }
        val tokens = seen.tokens ?: throw signedOut()
        if (!forceRefresh && rejected != tokens.bearer() && tokens.isFresh()) return tokens.bearer()

        val job = refreshLock.withLock {
            val now = record.sessions[provider] ?: throw notSignedIn(provider)
            now.apiKey?.let { return it.credential() }
            val latest = now.tokens ?: throw signedOut()
            // Another caller refreshed while this one waited: its token is the fresh one.
            if (latest.accessToken != tokens.accessToken && latest.isFresh()) return latest.bearer()
            // Only the token that was refused needs replacing; a 401 for an older one is already handled.
            if (!forceRefresh && rejected != latest.bearer() && latest.isFresh()) return latest.bearer()
            refreshes[latest]?.takeIf { it.isActive } ?: scope.async(io) { refresh(latest) }.also { flight ->
                refreshes[latest] = flight
                flight.invokeOnCompletion { refreshes.remove(latest, flight) }
            }
        }
        return job.await()
    }

    private suspend fun refresh(latest: StoredTokens): Credential {
        val provider = latest.provider
        // No refresh token (Parallel never issues one): a refused token cannot be renewed.
        val refreshToken = latest.refreshToken ?: run {
            endSession(latest, clearClient = false)
            throw sessionExpired(provider)
        }
        val response = try {
            oauth.refresh(oauthConfig(provider), latest.tokenEndpoint, latest.clientId, refreshToken)
        } catch (e: OAuthProtocolException) {
            if (e.error in SESSION_ENDING_ERRORS || e.status == 401) {
                endSession(latest, clearClient = e.error == "invalid_client")
                throw sessionExpired(provider)
            }
            throw SearchException(
                SearchException.Kind.SERVER,
                "${provider.label} couldn't renew your session (${e.error}). Try again in a moment.",
            )
        }
        val renewed = latest.copy(
            accessToken = response.accessToken,
            refreshToken = response.refreshToken ?: refreshToken,
            expiresAt = expiresAt(response),
            lifetimeMs = lifetimeMs(response),
        )
        val claims = TokenClaims.profile(json, response)
        var applied = false
        update { current ->
            val session = current.sessions[provider]
            // Signed out (or signed in afresh) while the refresh was in flight: drop the result.
            if (session?.tokens != latest) {
                current
            } else {
                applied = true
                val merged = session.copy(tokens = renewed, profile = (session.profile ?: Profile()).mergedWith(claims))
                current.copy(sessions = current.sessions + (provider to merged))
            }
        }
        if (!applied) throw signedOut()
        return renewed.bearer()
    }

    private suspend fun completeAuthorization(pending: PendingAuthorization, params: RedirectParams, ticket: SignInTicket): Session.Account {
        val provider = pending.provider
        params.error?.let { error ->
            if (error == "access_denied") throw accessDenied(provider)
            val detail = params.errorDescription ?: error
            throw SearchException(SearchException.Kind.UNKNOWN, "${provider.label} couldn't sign you in ($detail). Try again.")
        }
        if (clock() - pending.createdAt > PENDING_TTL_MS) {
            throw SearchException(SearchException.Kind.UNKNOWN, "This sign-in has expired. Start again.")
        }
        val code = params.code
            ?: throw SearchException(SearchException.Kind.UNKNOWN, "${provider.label} didn't return a sign-in code. Try again.")
        val response = try {
            oauth.exchangeCode(
                oauthConfig(provider),
                pending.tokenEndpoint,
                pending.clientId,
                code,
                pending.codeVerifier,
                pending.redirectUri,
            )
        } catch (e: OAuthProtocolException) {
            if (e.error == "invalid_client") forgetClient(provider, pending.clientId)
            throw couldNotFinish(provider, e)
        }
        val tokens = accountTokens(provider, response, pending.clientId, pending.tokenEndpoint, pending.revocationEndpoint)
        val (saved, replaced) = writeLock.withLock {
            if (record.pending != pending) throw cancelled()
            val replaced = record.sessions[provider]?.tokens
            val session = StoredSession(tokens = tokens, profile = TokenClaims.profile(json, response))
            saveLocked(record.signedIn(session).copy(pending = null, device = null), signedIn = ticket) to replaced
        }
        revoke(replaced)
        return accountOf(saved, provider)
    }

    private suspend fun dropPending(state: String) = writeLock.withLock {
        if (record.pending?.state == state) saveLocked(record.copy(pending = null))
        if (exchangingState == state) exchangingState = null
    }

    private fun accountTokens(
        provider: Provider,
        response: TokenResponse,
        clientId: String,
        tokenEndpoint: String,
        revocationEndpoint: String?,
    ) = StoredTokens(
        provider = provider,
        accessToken = response.accessToken,
        refreshToken = response.refreshToken,
        expiresAt = expiresAt(response),
        lifetimeMs = lifetimeMs(response),
        clientId = clientId,
        tokenEndpoint = tokenEndpoint,
        revocationEndpoint = revocationEndpoint,
    )

    /** [provider]'s account session in [saved]. */
    private fun accountOf(saved: AuthRecord, provider: Provider): Session.Account =
        saved.sessions.getValue(provider).toSession() as Session.Account

    private suspend fun clientFor(config: OAuthConfig, metadata: ServerMetadata, renew: Boolean): String {
        val cached = record.clients[config.provider]
        if (!renew && cached != null && cached.registrationEndpoint == metadata.registrationEndpoint) return cached.clientId
        val clientId = try {
            oauth.register(config, metadata.registrationEndpoint)
        } catch (e: OAuthProtocolException) {
            val detail = e.description ?: e.error
            throw SearchException(
                SearchException.Kind.UNKNOWN,
                "${config.provider.label} sign-in isn't possible for this app right now ($detail).",
            )
        }
        update { it.copy(clients = it.clients + (config.provider to RegisteredClient(clientId, metadata.registrationEndpoint))) }
        return clientId
    }

    /** Drops [provider]'s cached client if it is still [clientId]. */
    private suspend fun forgetClient(provider: Provider, clientId: String) {
        update { current ->
            if (current.clients[provider]?.clientId == clientId) current.copy(clients = current.clients - provider) else current
        }
    }

    /** Signs out of [failed]'s provider if that session still holds the tokens that failed to refresh. */
    private suspend fun endSession(failed: StoredTokens, clearClient: Boolean) {
        val provider = failed.provider
        update { current ->
            if (current.sessions[provider]?.tokens != failed) {
                current
            } else {
                val client = current.clients[provider]
                val clients = if (clearClient && client?.clientId == failed.clientId) current.clients - provider else current.clients
                current.signedOut(provider).copy(clients = clients)
            }
        }
    }

    /**
     * Persists `transform(record)` and then publishes it in memory and in [state]. Once the save has
     * started, a cancelled caller no longer stops either: memory and [state] always match the store.
     *
     * A stored sign-in request this removes (replaced by a key or by another sign-in's request, or
     * signed out) stops owning what [redirectState] shows, so the sign-in still finishing it after a
     * restart shows no late outcome. A sign-in finishing its own request saves through [saveLocked]
     * instead and shows its outcome itself.
     */
    private suspend fun update(signedIn: SignInTicket? = null, transform: (AuthRecord) -> AuthRecord): AuthRecord =
        writeLock.withLock {
            val before = record
            saveLocked(transform(before), signedIn).also { after ->
                for (request in listOfNotNull(before.pending, before.device)) {
                    if (request != after.pending && request != after.device) publishRedirect(request, RedirectState.Idle)
                }
            }
        }

    /**
     * Called only under [writeLock], so [state] follows the saves in their order. [signedIn] is the
     * sign-in whose session [next] stores, if any: a sign-out requested before it began leaves that session.
     */
    private suspend fun saveLocked(next: AuthRecord, signedIn: SignInTicket? = null): AuthRecord {
        if (next == record) return next.also { signedIn?.let(::ownSession) }
        // Saving and publishing are one step: a caller cancelled while the store writes must not
        // leave memory on the record the store no longer holds, nor hear of a storage failure.
        withContext(NonCancellable) {
            try {
                withContext(io) { store.save(next) }
            } catch (e: Exception) {
                throw SearchException(SearchException.Kind.UNKNOWN, "Couldn't save your sign-in on this device.", e)
            }
            record = next
            _state.value = next.toState()
            signedIn?.let(::ownSession)
        }
        return next
    }

    /** Under [writeLock]: [ticket]'s provider's stored session is now the one [ticket]'s sign-in stored. */
    private fun ownSession(ticket: SignInTicket) {
        sessionGenerations[ticket.provider.ordinal] = ticket.generation
    }

    private fun oauthConfig(provider: Provider): OAuthConfig = oauthConfigs[provider]
        ?: throw SearchException(
            SearchException.Kind.UNKNOWN,
            "${provider.label} has no account sign-in. Sign in with an API key instead.",
        )

    /** A short-lived token keeps half its lifetime, so it is not refreshed (and rotated) on every call. */
    private fun StoredTokens.isFresh(): Boolean =
        expiresAt - clock() > minOf(REFRESH_MARGIN_MS, (lifetimeMs ?: Long.MAX_VALUE) / 2)

    private fun StoredTokens.bearer() = Credential.Bearer(provider, accessToken)

    private fun expiresAt(response: TokenResponse): Long =
        response.expiresIn?.takeIf { it > 0 }?.let(::millisFromNow) ?: Long.MAX_VALUE

    private fun lifetimeMs(response: TokenResponse): Long? =
        response.expiresIn?.takeIf { it > 0 }?.let { if (it >= Long.MAX_VALUE / 1_000) Long.MAX_VALUE else it * 1_000 }

    /** [seconds] from now as epoch millis, saturating at [Long.MAX_VALUE] instead of overflowing. */
    private fun millisFromNow(seconds: Long): Long {
        val now = clock()
        return if (seconds >= (Long.MAX_VALUE - now) / 1_000) Long.MAX_VALUE else now + seconds * 1_000
    }

    /** The active provider's session and every signed-in provider's, in [Provider] order. */
    private fun AuthRecord.toState(): AuthState {
        val all = Provider.entries.mapNotNull { sessions[it]?.toSession() }
        val active = all.firstOrNull { it.provider == activeProvider() } ?: all.firstOrNull() ?: return AuthState.SignedOut
        return AuthState.SignedIn(active, all)
    }

    private fun StoredSession.toSession(): Session? = when {
        apiKey != null -> Session.ApiKey(apiKey.provider, keyPreview(apiKey.key))
        tokens != null -> (profile ?: Profile()).let {
            Session.Account(tokens.provider, it.displayName, it.email, it.avatarUrl)
        }
        else -> null
    }

    private fun StoredApiKey.credential() = Credential.ApiKey(provider, key)

    private fun Profile.mergedWith(newer: Profile) = Profile(
        displayName = newer.displayName ?: displayName,
        email = newer.email ?: email,
        avatarUrl = newer.avatarUrl ?: avatarUrl,
    )

    private fun cancelled() = SearchException(SearchException.Kind.CANCELLED, "Sign-in was cancelled.")

    private fun signedOut() = SearchException(SearchException.Kind.UNAUTHORIZED, "You're signed out. Sign in to continue.")

    private fun notSignedIn(provider: Provider) =
        SearchException(SearchException.Kind.UNAUTHORIZED, "You're not signed in to ${provider.label}.")

    private fun sessionExpired(provider: Provider) =
        SearchException(SearchException.Kind.UNAUTHORIZED, "Your ${provider.label} session has expired. Sign in again.")

    private fun accessDenied(provider: Provider) =
        SearchException(SearchException.Kind.UNAUTHORIZED, "Access to your ${provider.label} account wasn't granted.")

    private fun tookTooLong(provider: Provider) =
        SearchException(SearchException.Kind.UNKNOWN, "Signing in to ${provider.label} took too long. Start again.")

    private fun couldNotStart(provider: Provider, e: OAuthProtocolException) = SearchException(
        SearchException.Kind.UNKNOWN,
        "${provider.label} couldn't start signing you in (${e.description ?: e.error}). Try again.",
    )

    private fun couldNotFinish(provider: Provider, e: OAuthProtocolException) = SearchException(
        SearchException.Kind.UNKNOWN,
        "${provider.label} couldn't finish signing you in (${e.description ?: e.error}). Try again.",
    )

    /**
     * Taken when a sign-in to [provider] begins; a later sign-out of [provider] makes it invalid.
     * [generation] is how often [provider] had been signed out by then.
     */
    private inner class SignInTicket(val provider: Provider, val generation: Int = signOuts.get(provider.ordinal)) {
        /** False once [provider] has been signed out since this sign-in began. */
        val isValid: Boolean get() = signOuts.get(provider.ordinal) == generation
    }

    /** The ticket of a sign-in an earlier process stored: begun before every sign-out of this one. */
    private fun restoredTicket(provider: Provider) = SignInTicket(provider, generation = 0)

    /**
     * One sign-in attempt; [redirectState] identifies its browser callback, or is null for polling
     * the device authorization [deviceCode]. [ticket] tells whether a sign-out of its provider has ended it.
     */
    private class Attempt(val redirectState: String?, val ticket: SignInTicket, val deviceCode: String? = null) {
        /** Completed only when this attempt's redirect is claimed. */
        val redirected = CompletableDeferred<Unit>()
        val result = CompletableDeferred<Session.Account>()

        /** Whether [record] still holds this attempt's request: it has neither finished nor been dropped. */
        fun isStoredIn(record: AuthRecord): Boolean =
            (redirectState != null && record.pending?.state == redirectState) ||
                (deviceCode != null && record.device?.deviceCode == deviceCode)
    }

    /** What one device token request said. */
    private sealed interface DevicePoll {
        class Approved(val tokens: TokenResponse) : DevicePoll
        data object Pending : DevicePoll
        data object SlowDown : DevicePoll
    }

    internal companion object {
        /** Refresh when the access token has less than this left (or less than half its lifetime, if shorter). */
        const val REFRESH_MARGIN_MS = 60_000L

        /** How long after the app resumes a redirect may still arrive before the attempt counts as cancelled. */
        const val RETURN_GRACE_MS = 1_000L

        /** An authorization request older than this is not exchanged. */
        const val PENDING_TTL_MS = 15 * 60_000L

        /** RFC 8628 §3.5: every `slow_down` lengthens the polling interval by five seconds. */
        const val SLOW_DOWN_MS = 5_000L

        /** Token requests for a device sign-in left by a killed process, one interval apart. */
        const val LEFT_OVER_POLLS = 3

        val SESSION_ENDING_ERRORS = setOf("invalid_grant", "invalid_client", "unauthorized_client", "invalid_scope")
    }
}

/**
 * Progress of a sign-in that no sign-in call is waiting for. [InProgress.provider] and
 * [Failed.provider] name the provider of the stored request it answers, once it is known, so the
 * sign-in screen can show that provider instead of its default.
 */
internal sealed interface RedirectState {
    data object Idle : RedirectState
    data class InProgress(val provider: Provider? = null) : RedirectState
    data class Failed(val message: String, val provider: Provider?) : RedirectState
}

/**
 * A device sign-in waiting for the user: [provider]'s page at [pageUrl] may ask for [userCode],
 * which stops working at [expiresAt] (epoch millis).
 */
internal data class DeviceSignIn(
    val provider: Provider,
    val userCode: String,
    val pageUrl: String,
    val expiresAt: Long,
)

/** Query parameters of an OAuth redirect to this app. */
internal data class RedirectParams(
    val code: String?,
    val state: String?,
    val error: String?,
    val errorDescription: String?,
) {
    companion object {
        /** Parses a redirect URI; null for anything that is not this app's `com.searchapk.app:/oauth2redirect`. */
        fun parse(uri: String?): RedirectParams? {
            val parsed = try {
                URI(uri ?: return null)
            } catch (_: Exception) {
                return null
            }
            if (!parsed.scheme.equals(REDIRECT_SCHEME, ignoreCase = true)) return null
            if (parsed.rawAuthority != null || parsed.rawPath != "/$REDIRECT_NAME") return null
            val query = try {
                parsed.rawQuery.orEmpty().split('&').filter { it.isNotEmpty() }.associate { part ->
                    URLDecoder.decode(part.substringBefore('='), "UTF-8") to
                        URLDecoder.decode(part.substringAfter('=', ""), "UTF-8")
                }
            } catch (_: IllegalArgumentException) {
                return null
            }
            fun value(name: String) = query[name]?.takeIf { it.isNotEmpty() }
            return RedirectParams(value("code"), value("state"), value("error"), value("error_description"))
        }

        private const val REDIRECT_SCHEME = "com.searchapk.app"
        private const val REDIRECT_NAME = "oauth2redirect"
    }
}
