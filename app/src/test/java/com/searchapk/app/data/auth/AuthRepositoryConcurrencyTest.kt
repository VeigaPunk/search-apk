package com.searchapk.app.data.auth

import com.searchapk.app.core.AuthState
import com.searchapk.app.core.Credential
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.Session
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Races on real dispatchers: the caller, the app scope and the store each run on threads of their
 * own, as in the app. Every interleaving is gated with latches and deferreds, never with sleeps.
 */
class AuthRepositoryConcurrencyTest {

    private val exa = FakeExa()
    private val parallel = FakeParallel()
    private val brave = FakeBrave()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val now = System.currentTimeMillis()

    /** Completed once a revocation request has been answered. */
    private val revoked = CompletableDeferred<Unit>()
    private val http: OkHttpClient = testHttp.newBuilder().addInterceptor { chain ->
        chain.proceed(chain.request()).also { if (chain.request().url.encodedPath == "/oauth/revoke") revoked.complete(Unit) }
    }.build()

    @After
    fun tearDown() {
        scope.cancel()
        exa.close()
        parallel.close()
        brave.close()
    }

    private fun repo(store: AuthStore, http: OkHttpClient = this.http) = AuthRepositoryImpl(
        store = store,
        oauth = OAuthClient(http, testJson, trustAnyEndpoint),
        keys = ApiKeyValidator(http, testJson, testApiBaseUrls(exa, parallel, brave)),
        json = testJson,
        browserFor = { error("tests drive authorize() directly") },
        scope = scope,
        oauthConfigs = testOAuthConfigs(exa, parallel),
    )

    private val exaKey = "exa-key-0123456789abcdef"
    private val parallelKey = "parallel-key-0123456789"
    private val braveKey = "BSA-brave-key-0123456789"
    private val braveSession = Session.ApiKey(Provider.BRAVE, keyPreview(braveKey))

    private fun keySession(provider: Provider, key: String) = StoredSession(apiKey = StoredApiKey(provider, key))

    private fun signedInWithKeys(vararg providers: Provider) = AuthRecord(
        sessions = providers.associateWith {
            keySession(it, mapOf(Provider.EXA to exaKey, Provider.PARALLEL to parallelKey, Provider.BRAVE to braveKey).getValue(it))
        },
        active = providers.first(),
    )

    /** Holds the first request to [path] on [http] until the test lets it through. */
    private inner class Hold(private val path: String) {
        private val entered = CompletableDeferred<Unit>()
        private val release = CountDownLatch(1)
        val http: OkHttpClient = this@AuthRepositoryConcurrencyTest.http.newBuilder().addInterceptor { chain ->
            if (chain.request().url.encodedPath == path && entered.complete(Unit)) check(release.await(5, TimeUnit.SECONDS))
            chain.proceed(chain.request())
        }.build()

        /** Runs [block] while the request is held, then lets it through. */
        suspend fun whileHeld(block: suspend () -> Unit) {
            try {
                withTimeout(5_000) { entered.await() }
                block()
            } finally {
                release.countDown()
            }
        }
    }

    private fun Result<*>.kind() = (exceptionOrNull() as? SearchException)?.kind

    private fun exaTokens(access: String = "access-0", refresh: String = "refresh-0") = StoredTokens(
        provider = Provider.EXA,
        accessToken = access,
        refreshToken = refresh,
        expiresAt = now + 3_600_000,
        clientId = "mcp_test",
        tokenEndpoint = "${exa.issuer}/oauth/token",
        revocationEndpoint = "${exa.issuer}/oauth/revoke",
    )

    private suspend fun failure(block: suspend () -> Unit): SearchException {
        try {
            block()
        } catch (e: SearchException) {
            return e
        }
        fail("expected SearchException")
        error("unreachable")
    }

    /** A store that holds the first save, once written, until the test lets it return. */
    private class GatedStore(initial: AuthRecord) : AuthStore {
        val disk = InMemoryAuthStore(initial)
        val saved = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)

        override fun load() = disk.load()

        override fun save(record: AuthRecord) {
            disk.save(record)
            saved.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS))
        }
    }

    @Test
    fun aSignOutWhoseCallerIsCancelledWhileSavingStillTakesEffect() = runBlocking {
        val store = GatedStore(
            AuthRecord(
                sessions = mapOf(Provider.EXA to StoredSession(tokens = exaTokens()), Provider.BRAVE to keySession(Provider.BRAVE, braveKey)),
                active = Provider.EXA,
            ),
        )
        val auth = repo(store)
        auth.state.first { it !is AuthState.Loading }

        val thrown = CompletableDeferred<Throwable?>()
        val signOut = launch {
            thrown.complete(runCatching { auth.signOut(Provider.EXA) }.exceptionOrNull())
        }
        // The caller goes away after the store has written the record, before the save returns.
        try {
            store.saved.await()
            signOut.cancel()
        } finally {
            store.release.countDown()
        }
        signOut.join()

        assertEquals(setOf(Provider.BRAVE), store.disk.record.sessions.keys)
        assertEquals("memory must match the stored record", AuthState.SignedIn(braveSession), auth.state.value)
        assertFalse("a cancelled caller is not told the save failed", thrown.await() is SearchException)
        assertEquals(Credential.ApiKey(Provider.BRAVE, braveKey), auth.credential())
        assertEquals(SearchException.Kind.UNAUTHORIZED, failure { auth.credential(Provider.EXA) }.kind)
        // A later write starts from the record that was saved: the removed session stays removed.
        auth.switchTo(Provider.BRAVE)
        assertEquals(setOf(Provider.BRAVE), store.disk.record.sessions.keys)
        // The removed session's refresh token is still offered for revocation.
        withTimeout(5_000) { revoked.await() }
        assertEquals("refresh-0", exa.requestsTo("/oauth/revoke").single().form()["token"])
    }

    @Test
    fun aSignOutBeforeTheDeviceCodeArrivesEndsThatSignIn() = runBlocking {
        val hold = Hold("/getKeys/device/code")
        parallel.deviceToken = { approvedAnswer() }
        val store = InMemoryAuthStore(signedInWithKeys(Provider.PARALLEL))
        val auth = repo(store, hold.http)
        auth.state.first { it !is AuthState.Loading }
        val browser = FakeBrowser()

        val signIn = async { runCatching { auth.authorize(Provider.PARALLEL, browser) } }
        hold.whileHeld { auth.signOut(Provider.PARALLEL) }
        val outcome = signIn.await()

        assertEquals("the earlier sign-in must not sign the provider back in", AuthState.SignedOut, auth.state.value)
        assertEquals(SearchException.Kind.CANCELLED, outcome.kind())
        assertNull(store.record.device)
        assertNull(auth.deviceSignIn.value)
        assertFalse(browser.opened.isCompleted)
        assertTrue(parallel.requestsTo("/getKeys/token").isEmpty())

        // A sign-in begun after the sign-out is not affected by it.
        val again = auth.authorize(Provider.PARALLEL, FakeBrowser().apply { comeBack() })
        assertEquals(AuthState.SignedIn(again), auth.state.value)
    }

    @Test
    fun aSignOutWhileARedirectSignInIsPreparedEndsThatSignIn() = runBlocking {
        val hold = Hold("/.well-known/oauth-authorization-server")
        val store = InMemoryAuthStore(signedInWithKeys(Provider.EXA, Provider.BRAVE))
        val auth = repo(store, hold.http)
        auth.state.first { it !is AuthState.Loading }
        // Were its page opened, the user would approve at once.
        val browser = FakeBrowser { url ->
            auth.handleRedirect("com.searchapk.app:/oauth2redirect?code=code-1&state=${url.toHttpUrl().queryParameter("state")}")
        }

        val signIn = async { runCatching { auth.authorize(Provider.EXA, browser) } }
        hold.whileHeld { auth.signOut(Provider.EXA) }
        val outcome = signIn.await()

        assertEquals("the earlier sign-in must not sign the provider back in", AuthState.SignedIn(braveSession), auth.state.value)
        assertEquals(SearchException.Kind.CANCELLED, outcome.kind())
        assertFalse(browser.opened.isCompleted)
        assertNull(store.record.pending)
        assertTrue(exa.requestsTo("/oauth/token").isEmpty())
    }

    @Test
    fun aSignOutWhileAKeyIsBeingCheckedKeepsThatKeyOut() = runBlocking {
        val hold = Hold("/websets/v0/teams/me")
        val store = InMemoryAuthStore(signedInWithKeys(Provider.EXA, Provider.BRAVE))
        val auth = repo(store, hold.http)
        auth.state.first { it !is AuthState.Loading }

        val signIn = async { runCatching { auth.signInWithApiKey(Provider.EXA, "exa-key-newer-0123456789") } }
        hold.whileHeld { auth.signOut(Provider.EXA) }
        val outcome = signIn.await()

        assertEquals("the key checked before the sign-out must not be stored", setOf(Provider.BRAVE), store.record.sessions.keys)
        assertEquals(AuthState.SignedIn(braveSession), auth.state.value)
        assertEquals(SearchException.Kind.CANCELLED, outcome.kind())

        // A key entered after the sign-out is stored.
        auth.signInWithApiKey(Provider.EXA, exaKey)
        assertEquals(Credential.ApiKey(Provider.EXA, exaKey), auth.credential())
    }

    @Test
    fun signingOutOfAnotherProviderLeavesASignInAlone() = runBlocking {
        val hold = Hold("/getKeys/device/code")
        parallel.deviceToken = { approvedAnswer() }
        val store = InMemoryAuthStore(signedInWithKeys(Provider.BRAVE))
        val auth = repo(store, hold.http)
        auth.state.first { it !is AuthState.Loading }

        val signIn = async { auth.authorize(Provider.PARALLEL, FakeBrowser().apply { comeBack() }) }
        hold.whileHeld { auth.signOut(Provider.BRAVE) }
        val session = signIn.await()

        assertEquals(AuthState.SignedIn(session), auth.state.value)
        assertEquals(setOf(Provider.PARALLEL), store.record.sessions.keys)
    }

    @Test
    fun aNewAccountsRefreshDoesNotJoinTheReplacedAccountsRefresh() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        exa.token = { request ->
            val form = request.form()
            when {
                form["grant_type"] == "authorization_code" -> jsonResponse(200, tokenJson("new", "new-refresh"))
                form["refresh_token"] == "old-refresh" -> {
                    started.complete(Unit)
                    check(release.await(5, TimeUnit.SECONDS))
                    jsonResponse(200, tokenJson("old-renewed", "old-rotated"))
                }
                else -> jsonResponse(200, tokenJson("renewed", "rotated"))
            }
        }
        val expired = exaTokens(access = "old", refresh = "old-refresh").copy(expiresAt = 0)
        val store = InMemoryAuthStore(AuthRecord(sessions = mapOf(Provider.EXA to StoredSession(tokens = expired)), active = Provider.EXA))
        val auth = repo(store)

        // Account A's refresh hangs at the server.
        val old = async { runCatching { auth.credential(Provider.EXA) } }
        val retry = try {
            withTimeout(5_000) { started.await() }
            // Meanwhile the user signs in to another Exa account, B.
            val browser = FakeBrowser()
            val signIn = async { auth.authorize(Provider.EXA, browser) }
            val state = browser.opened.await().toHttpUrl().queryParameter("state")
            auth.handleRedirect("com.searchapk.app:/oauth2redirect?code=code-1&state=$state")
            signIn.await()
            assertEquals(Credential.Bearer(Provider.EXA, "new"), auth.credential())
            // A request with B's token is refused while A's refresh is still out.
            async(start = CoroutineStart.UNDISPATCHED) { runCatching { auth.credential(Credential.Bearer(Provider.EXA, "new")) } }
        } finally {
            release.countDown()
        }

        assertEquals("the new account's 401 must refresh the new account", Credential.Bearer(Provider.EXA, "renewed"), retry.await().getOrNull())
        // A's late answer is dropped.
        assertEquals(SearchException.Kind.UNAUTHORIZED, old.await().kind())
        assertEquals("renewed", store.record.sessions.getValue(Provider.EXA).tokens?.accessToken)
    }

    /** A store whose first load waits until the test lets it through: the start-up restore is held. */
    private class HeldRestore(initial: AuthRecord) : AuthStore {
        val disk = InMemoryAuthStore(initial)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)

        override fun load(): AuthRecord {
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            return disk.load()
        }

        override fun save(record: AuthRecord) = disk.save(record)
    }

    /** Runs what is dispatched to it only when the test asks: a coroutine held between two steps. */
    private class HeldDispatcher : CoroutineDispatcher() {
        private val work = LinkedBlockingQueue<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            work.add(block)
        }

        fun runUntilDone(job: Job) {
            while (!job.isCompleted) checkNotNull(work.poll(5, TimeUnit.SECONDS)) { "nothing left to run" }.run()
        }
    }

    @Test
    fun aKeyEnteredAfterASignOutWasRequestedSurvivesItEvenWhenStoredFirst() = runBlocking {
        val newerKey = "BSA-brave-key-newer-0123456789"
        brave.validKeys = setOf(braveKey, newerKey)
        val store = HeldRestore(signedInWithKeys(Provider.BRAVE))
        val auth = repo(store)
        check(store.entered.await(5, TimeUnit.SECONDS))
        val held = HeldDispatcher()

        // The sign-out is requested, then waits for the stored record; the key is entered after it.
        val signOut = async(held, start = CoroutineStart.UNDISPATCHED) { auth.signOut(Provider.BRAVE) }
        val signIn = async(start = CoroutineStart.UNDISPATCHED) { auth.signInWithApiKey(Provider.BRAVE, newerKey) }
        store.release.countDown()
        val session = signIn.await()
        held.runUntilDone(signOut)
        signOut.await()

        assertEquals("the key entered after the sign-out must stay", StoredApiKey(Provider.BRAVE, newerKey), store.disk.record.sessions[Provider.BRAVE]?.apiKey)
        assertEquals(AuthState.SignedIn(session), auth.state.value)
        assertEquals(Credential.ApiKey(Provider.BRAVE, newerKey), auth.credential())
    }

    @Test
    fun anAccountSignInBegunAfterASignOutWasRequestedSurvivesIt() = runBlocking {
        val store = HeldRestore(AuthRecord(sessions = mapOf(Provider.EXA to StoredSession(tokens = exaTokens())), active = Provider.EXA))
        val auth = repo(store)
        check(store.entered.await(5, TimeUnit.SECONDS))
        val held = HeldDispatcher()
        val browser = FakeBrowser()

        val signOut = async(held, start = CoroutineStart.UNDISPATCHED) { auth.signOut(Provider.EXA) }
        val signIn = async(start = CoroutineStart.UNDISPATCHED) { runCatching { auth.authorize(Provider.EXA, browser) } }
        try {
            store.release.countDown()
            val state = browser.opened.await().toHttpUrl().queryParameter("state")
            // The later sign-in waits for its page when the earlier sign-out is stored.
            held.runUntilDone(signOut)
            signOut.await()

            assertNull("the session from before the sign-out goes", store.disk.record.sessions[Provider.EXA])
            assertNotNull("the later sign-in's request must stay", store.disk.record.pending)
            assertFalse("the later sign-in keeps waiting", signIn.isCompleted)

            auth.handleRedirect("com.searchapk.app:/oauth2redirect?code=code-1&state=$state")
            val session = withTimeout(5_000) { signIn.await() }.getOrThrow()
            assertEquals(AuthState.SignedIn(session), auth.state.value)
            assertEquals("access-1", store.disk.record.sessions[Provider.EXA]?.tokens?.accessToken)
            // The session the sign-out removed is still offered for revocation.
            withTimeout(5_000) { revoked.await() }
            assertEquals("refresh-0", exa.requestsTo("/oauth/revoke").single().form()["token"])
        } finally {
            signIn.cancel()
        }
    }

    @Test
    fun aRefusalArrivingAfterItsProviderWasSignedOutShowsNothing() = runBlocking {
        // Left by a process killed while Exa's page was open: no sign-in call waits for this request.
        val pending = PendingAuthorization(
            provider = Provider.EXA,
            redirectUri = "com.searchapk.app:/oauth2redirect",
            state = "state-1",
            codeVerifier = "verifier-1",
            clientId = "mcp_test",
            tokenEndpoint = "${exa.issuer}/oauth/token",
            revocationEndpoint = null,
            createdAt = now,
        )
        val store = InMemoryAuthStore(AuthRecord(pending = pending))
        val exchanging = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        exa.token = {
            exchanging.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS))
            oauthError("invalid_grant", "fixture refusal")
        }
        val auth = repo(store)
        auth.state.first { it !is AuthState.Loading }

        val finishing = try {
            auth.handleRedirect("com.searchapk.app:/oauth2redirect?code=code-1&state=state-1")
            withTimeout(5_000) { exchanging.await() }
            assertEquals(RedirectState.InProgress(Provider.EXA), auth.redirectState.value)
            val running = scope.coroutineContext.job.children.toList()

            auth.signOut(Provider.EXA)
            assertEquals(RedirectState.Idle, auth.redirectState.value)
            running
        } finally {
            release.countDown()
        }
        finishing.joinAll()

        assertEquals("the signed-out sign-in must not show its late failure", RedirectState.Idle, auth.redirectState.value)
        assertEquals(1, exa.requestsTo("/oauth/token").size)
    }

    @Test
    fun aKeyForAnotherProviderLeavesAnAccountSignInThatAlreadySucceeded() = runBlocking {
        parallel.deviceToken = { approvedAnswer() }
        val store = InMemoryAuthStore()
        val auth = repo(store)
        val returning = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        // Approved at once: the sign-in is stored, then holds while it brings the app back to the front.
        val visible = FakeBrowser().apply { comeBack() }
        val browser = object : BrowserSession by visible {
            override suspend fun returnToApp() {
                returning.complete(Unit)
                release.await()
            }
        }

        val signIn = async { runCatching { auth.authorize(Provider.PARALLEL, browser) } }
        try {
            withTimeout(5_000) { returning.await() }
            assertTrue(Provider.PARALLEL in store.record.sessions)
            assertNull("nothing left for a key to replace", store.record.device)

            auth.signInWithApiKey(Provider.BRAVE, braveKey)
        } finally {
            release.complete(Unit)
        }
        val outcome = withTimeout(5_000) { signIn.await() }

        assertEquals(setOf(Provider.PARALLEL, Provider.BRAVE), store.record.sessions.keys)
        assertEquals("the stored sign-in must report success", null, outcome.exceptionOrNull())
        assertEquals(Provider.PARALLEL, outcome.getOrThrow().provider)
    }

    @Test
    fun aNewAccountSignInLeavesAnAccountSignInThatAlreadySucceeded() = runBlocking {
        parallel.deviceToken = { approvedAnswer() }
        val store = InMemoryAuthStore()
        val auth = repo(store)
        val returning = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        // Approved at once: the sign-in is stored, then holds while it brings the app back to the front.
        val visible = FakeBrowser().apply { comeBack() }
        val browser = object : BrowserSession by visible {
            override suspend fun returnToApp() {
                returning.complete(Unit)
                release.await()
            }
        }

        val signIn = async { runCatching { auth.authorize(Provider.PARALLEL, browser) } }
        val next = FakeBrowser()
        var nextSignIn: Deferred<Result<Session.Account>>? = null
        try {
            try {
                withTimeout(5_000) { returning.await() }
                assertTrue(Provider.PARALLEL in store.record.sessions)
                assertNull("nothing left for a new sign-in to replace", store.record.device)

                // The user starts an Exa sign-in in that moment; its request is stored.
                nextSignIn = async { runCatching { auth.authorize(Provider.EXA, next) } }
                withTimeout(5_000) { next.opened.await() }
                assertNotNull(store.record.pending)
            } finally {
                release.complete(Unit)
            }
            val outcome = withTimeout(5_000) { signIn.await() }

            assertEquals("the stored sign-in must report success", null, outcome.exceptionOrNull())
            assertEquals(Provider.PARALLEL, outcome.getOrThrow().provider)
            assertFalse("the new sign-in keeps waiting for its page", checkNotNull(nextSignIn).isCompleted)
        } finally {
            nextSignIn?.cancel()
        }
    }

    /** What a process killed while Exa's page was open leaves: a request no sign-in call waits for. */
    private fun restoredExaRequest() = PendingAuthorization(
        provider = Provider.EXA,
        redirectUri = "com.searchapk.app:/oauth2redirect",
        state = "state-1",
        codeVerifier = "verifier-1",
        clientId = "mcp_test",
        tokenEndpoint = "${exa.issuer}/oauth/token",
        revocationEndpoint = null,
        createdAt = now,
    )

    /** Exa refuses the code `code-1` once the test lets it answer; any other code is exchanged. */
    private fun holdRefusalOfTheRestoredCode(exchanging: CompletableDeferred<Unit>, release: CountDownLatch) {
        exa.token = { request ->
            if (request.form()["code"] == "code-1") {
                exchanging.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS))
                oauthError("invalid_grant", "old refusal")
            } else {
                jsonResponse(200, tokenJson("access-1", "refresh-1"))
            }
        }
    }

    @Test
    fun aRestartedExchangeShowsNothingForARequestAKeyReplaced() = runBlocking {
        val store = InMemoryAuthStore(AuthRecord(pending = restoredExaRequest()))
        val exchanging = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        holdRefusalOfTheRestoredCode(exchanging, release)
        val auth = repo(store)
        auth.state.first { it !is AuthState.Loading }

        val finishing = try {
            auth.handleRedirect("com.searchapk.app:/oauth2redirect?code=code-1&state=state-1")
            withTimeout(5_000) { exchanging.await() }
            assertEquals(RedirectState.InProgress(Provider.EXA), auth.redirectState.value)
            val running = scope.coroutineContext.job.children.toList()

            auth.signInWithApiKey(Provider.EXA, exaKey)
            assertNull("the key replaced the restored request", store.record.pending)
            running
        } finally {
            release.countDown()
        }
        finishing.joinAll()

        assertEquals("the replaced request must not show its late failure", RedirectState.Idle, auth.redirectState.value)
        assertEquals(Credential.ApiKey(Provider.EXA, exaKey), auth.credential())
    }

    @Test
    fun aRestartedExchangeShowsNothingForARequestAnotherSignInReplaced() = runBlocking {
        val store = InMemoryAuthStore(AuthRecord(pending = restoredExaRequest()))
        val exchanging = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        holdRefusalOfTheRestoredCode(exchanging, release)
        val auth = repo(store)
        auth.state.first { it !is AuthState.Loading }
        val browser = FakeBrowser()

        var signIn: Deferred<Result<Session.Account>>? = null
        try {
            val (finishing, state) = try {
                auth.handleRedirect("com.searchapk.app:/oauth2redirect?code=code-1&state=state-1")
                withTimeout(5_000) { exchanging.await() }
                val running = scope.coroutineContext.job.children.toList()

                // The user starts over: the new sign-in's request replaces the restored one.
                signIn = async { runCatching { auth.authorize(Provider.EXA, browser) } }
                val state = browser.opened.await().toHttpUrl().queryParameter("state")
                assertEquals(state, store.record.pending?.state)
                running to state
            } finally {
                release.countDown()
            }
            finishing.joinAll()

            assertEquals("the replaced request must not show its late failure", RedirectState.Idle, auth.redirectState.value)

            // The new sign-in is unaffected.
            auth.handleRedirect("com.searchapk.app:/oauth2redirect?code=code-2&state=$state")
            val session = withTimeout(5_000) { checkNotNull(signIn).await() }.getOrThrow()
            assertEquals(AuthState.SignedIn(session), auth.state.value)
        } finally {
            signIn?.cancel()
        }
    }
}
