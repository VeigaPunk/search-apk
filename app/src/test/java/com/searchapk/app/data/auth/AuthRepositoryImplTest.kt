package com.searchapk.app.data.auth

import android.app.Activity
import com.searchapk.app.core.AuthState
import com.searchapk.app.core.Credential
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.Session
import com.searchapk.app.data.exa.mcp.bearerTokens
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.SocketEffect
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AuthRepositoryImplTest {

    private val exa = FakeExa()
    private val parallel = FakeParallel()
    private val brave = FakeBrave()
    private val store = InMemoryAuthStore()
    private val scopes = mutableListOf<CoroutineScope>()
    private val now = 1_800_000_000_000L

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
        exa.close()
        parallel.close()
        brave.close()
    }

    private fun TestScope.repo(persisted: AuthStore = store): AuthRepositoryImpl {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val appScope = CoroutineScope(SupervisorJob() + dispatcher).also { scopes += it }
        return AuthRepositoryImpl(
            store = persisted,
            oauth = OAuthClient(testHttp, testJson, trustAnyEndpoint),
            keys = ApiKeyValidator(testHttp, testJson, testApiBaseUrls(exa, parallel, brave)),
            json = testJson,
            browserFor = { error("tests drive authorize() directly") },
            scope = appScope,
            io = dispatcher,
            clock = { now + testScheduler.currentTime },
            oauthConfigs = testOAuthConfigs(exa, parallel),
        )
    }

    private fun redirect(query: String) = "com.searchapk.app:/oauth2redirect?$query"

    private suspend fun failure(block: suspend () -> Unit): SearchException {
        try {
            block()
        } catch (e: SearchException) {
            return e
        }
        fail("expected SearchException")
        error("unreachable")
    }

    /** The active session's parts, as the tests of one provider at a time see the record. */
    private val AuthRecord.tokens get() = activeProvider()?.let { sessions[it]?.tokens }
    private val AuthRecord.apiKey get() = activeProvider()?.let { sessions[it]?.apiKey }

    private val exaClient get() = RegisteredClient("mcp_test", "${exa.issuer}/oauth/register")

    private fun signedIn(
        expiresAt: Long,
        tokenEndpoint: String = "${exa.issuer}/oauth/token",
        revocationEndpoint: String = "${exa.issuer}/oauth/revoke",
    ) = AuthRecord(
        sessions = mapOf(
            Provider.EXA to StoredSession(
                tokens = StoredTokens(
                    provider = Provider.EXA,
                    accessToken = "access-0",
                    refreshToken = "refresh-0",
                    expiresAt = expiresAt,
                    clientId = "mcp_test",
                    tokenEndpoint = tokenEndpoint,
                    revocationEndpoint = revocationEndpoint,
                ),
                profile = Profile("Ada Lovelace", "ada@example.com", null),
            ),
        ),
        active = Provider.EXA,
        clients = mapOf(Provider.EXA to exaClient),
    )

    private val parallelClient get() = RegisteredClient("search-for-android-7", "${parallel.issuer}/getKeys/register")

    private fun parallelSignedIn() = AuthRecord(
        sessions = mapOf(
            Provider.PARALLEL to StoredSession(
                tokens = StoredTokens(
                    provider = Provider.PARALLEL,
                    accessToken = "parallel-key-1",
                    refreshToken = null,
                    expiresAt = Long.MAX_VALUE,
                    clientId = "search-for-android-7",
                    tokenEndpoint = "${parallel.issuer}/getKeys/token",
                    revocationEndpoint = null,
                ),
                profile = Profile(),
            ),
        ),
        active = Provider.PARALLEL,
        clients = mapOf(Provider.EXA to exaClient, Provider.PARALLEL to parallelClient),
    )

    // --- Exa account sign-in -------------------------------------------------------------

    @Test
    fun exaSignInCompletesThroughRedirect() = runTest {
        val access = jwt("""{"sub":"u1","name":"Ada Lovelace","email":"ada@example.com"}""")
        exa.token = { jsonResponse(200, tokenJson(access, "refresh-1")) }
        val repo = repo()
        val browser = FakeBrowser()

        val signIn = async { repo.authorize(Provider.EXA, browser) }
        val url = browser.opened.await().toHttpUrl()
        repo.handleRedirect(redirect("code=code-1&state=${url.queryParameter("state")}"))
        val session = signIn.await()

        assertEquals(Session.Account(Provider.EXA, "Ada Lovelace", "ada@example.com", null), session)
        assertEquals(AuthState.SignedIn(session), repo.state.value)
        assertEquals(Credential.Bearer(Provider.EXA, access), repo.credential())
        val form = exa.requestsTo("/oauth/token").single().form()
        assertEquals("code-1", form["code"])
        assertEquals("com.searchapk.app:/oauth2redirect", form["redirect_uri"])
        assertEquals(url.queryParameter("code_challenge"), Pkce.challengeFor(form.getValue("code_verifier")))
        assertEquals(url.queryParameter("client_id"), form["client_id"])
        assertTrue(url.queryParameter("state")!!.length >= 22)
        assertNull(store.record.pending)
        assertEquals(Provider.EXA, store.record.tokens?.provider)
        assertEquals("refresh-1", store.record.tokens?.refreshToken)
        assertEquals(now + 3_600_000, store.record.tokens?.expiresAt)
        assertTrue(parallel.requests.isEmpty())
    }

    @Test
    fun clientIsRegisteredOnceAndAgainOnlyWhenExaForgetsIt() = runTest {
        val repo = repo()
        val first = FakeBrowser()
        val attempt1 = async { runCatching { repo.authorize(Provider.EXA, first) } }
        assertEquals("mcp_test_1", first.opened.await().toHttpUrl().queryParameter("client_id"))
        attempt1.cancel()

        val second = FakeBrowser()
        val attempt2 = async { runCatching { repo.authorize(Provider.EXA, second) } }
        assertEquals("mcp_test_1", second.opened.await().toHttpUrl().queryParameter("client_id"))
        assertEquals(1, exa.requestsTo("/oauth/register").size)
        attempt2.cancel()

        // Exa no longer knows the cached client: its authorize page refuses it.
        exa.rejectedClients = setOf("mcp_test_1")
        val third = FakeBrowser()
        val attempt3 = async { runCatching { repo.authorize(Provider.EXA, third) } }
        assertEquals("mcp_test_2", third.opened.await().toHttpUrl().queryParameter("client_id"))
        assertEquals(2, exa.requestsTo("/oauth/register").size)
        assertEquals("mcp_test_2", store.record.clients[Provider.EXA]?.clientId)
        attempt3.cancel()
    }

    @Test
    fun returningWithoutRedirectCancels() = runTest {
        val repo = repo()
        val browser = FakeBrowser().apply { comeBack() } // user closed the tab

        val e = failure { repo.authorize(Provider.EXA, browser) }

        assertEquals(SearchException.Kind.CANCELLED, e.kind)
        assertNull(store.record.pending)
        val state = browser.opened.await().toHttpUrl().queryParameter("state")
        repo.handleRedirect(redirect("code=abandoned&state=$state"))
        assertEquals(RedirectState.Idle, repo.redirectState.value)
        assertEquals(AuthState.SignedOut, repo.state.value)
        assertTrue(exa.requestsTo("/oauth/token").isEmpty())
        // Exa's pre-flight vouched for the client, so a cancel keeps it.
        assertEquals("mcp_test_1", store.record.clients[Provider.EXA]?.clientId)
    }

    @Test
    fun unrelatedRedirectLeavesTheRealCallbackUsable() = runTest {
        val repo = repo()
        val browser = FakeBrowser()
        val signIn = async { repo.authorize(Provider.EXA, browser) }
        val state = browser.opened.await().toHttpUrl().queryParameter("state")

        assertFalse(repo.handleRedirect("com.searchapk.app:/other?code=stolen&state=$state"))
        assertFalse(repo.handleRedirect(redirect("code=stolen&state=forged")))
        assertEquals(state, store.record.pending?.state)
        assertFalse(signIn.isCompleted)
        assertTrue(exa.requestsTo("/oauth/token").isEmpty())
        assertTrue(repo.handleRedirect(redirect("code=genuine&state=$state")))
        assertEquals(Provider.EXA, signIn.await().provider)
        assertEquals("genuine", exa.requestsTo("/oauth/token").single().form()["code"])
        assertFalse(repo.handleRedirect(redirect("code=genuine&state=$state")))
    }

    @Test
    fun errorRedirectFailsWithClearMessage() = runTest {
        val repo = repo()

        val denied = FakeBrowser()
        val first = async { runCatching { repo.authorize(Provider.EXA, denied) } }
        val state1 = denied.opened.await().toHttpUrl().queryParameter("state")
        repo.handleRedirect(redirect("error=access_denied&state=$state1"))
        val e1 = first.await().exceptionOrNull() as SearchException
        assertEquals("Access to your Exa account wasn't granted.", e1.message)

        val broken = FakeBrowser()
        val second = async { runCatching { repo.authorize(Provider.EXA, broken) } }
        val state2 = broken.opened.await().toHttpUrl().queryParameter("state")
        repo.handleRedirect(redirect("error=server_error&error_description=Login%20is%20down&state=$state2"))
        val e2 = second.await().exceptionOrNull() as SearchException
        assertTrue(e2.message, e2.message!!.contains("Login is down"))

        assertTrue(exa.requestsTo("/oauth/token").isEmpty())
        assertEquals(AuthState.SignedOut, repo.state.value)
    }

    private suspend fun TestScope.finishDelayedExchange(
        whileExchanging: suspend (AuthRepositoryImpl, Job) -> Unit,
    ): AuthRepositoryImpl {
        val received = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        exa.token = {
            received.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS))
            jsonResponse(200, tokenJson("late-token", "late-refresh"))
        }
        val repo = repo()
        val browser = FakeBrowser()
        val attempt = async { runCatching { repo.authorize(Provider.EXA, browser) } }
        val state = browser.opened.await().toHttpUrl().queryParameter("state")
        repo.handleRedirect(redirect("code=original&state=$state"))
        received.await()
        try {
            whileExchanging(repo, attempt)
        } finally {
            release.countDown()
        }
        scopes.last().coroutineContext.job.children.toList().joinAll()
        attempt.join()
        assertNull(store.record.tokens)
        return repo
    }

    @Test
    fun cancelledAttemptCannotPublishDelayedExchange() = runTest {
        val repo = finishDelayedExchange { _, attempt -> attempt.cancelAndJoin() }
        assertEquals(AuthState.SignedOut, repo.state.value)
    }

    @Test
    fun newerSignInSurvivesDelayedExchange() = runTest {
        val key = "parallel-key-0123456789"
        val repo = finishDelayedExchange { auth, _ -> auth.signInWithApiKey(Provider.PARALLEL, key) }
        assertEquals(AuthState.SignedIn(Session.ApiKey(Provider.PARALLEL, keyPreview(key))), repo.state.value)
        assertEquals(Credential.ApiKey(Provider.PARALLEL, key), repo.credential())
    }

    @Test
    fun signOutSurvivesDelayedExchange() = runTest {
        val repo = finishDelayedExchange { auth, _ -> auth.signOut(Provider.EXA) }
        assertEquals(AuthState.SignedOut, repo.state.value)
    }

    @Test
    fun signingOutEndsTheRedirectSignInWaitingForThePage() = runTest {
        store.record = exaAccountAndBraveKey(active = Provider.EXA)
        val repo = repo()
        val browser = FakeBrowser()
        val signIn = async { runCatching { repo.authorize(Provider.EXA, browser) } }
        try {
            val state = browser.opened.await().toHttpUrl().queryParameter("state")
            // Another provider's sign-out leaves the sign-in waiting.
            repo.signOut(Provider.BRAVE)
            testScheduler.runCurrent()
            assertFalse(signIn.isCompleted)
            assertEquals(state, store.record.pending?.state)

            repo.signOut(Provider.EXA)
            testScheduler.runCurrent()
            assertTrue("the waiting sign-in ends when its provider is signed out", signIn.isCompleted)
        } finally {
            signIn.cancel()
        }

        assertEquals(SearchException.Kind.CANCELLED, (signIn.await().exceptionOrNull() as SearchException).kind)
        assertNull(store.record.pending)
        assertEquals(AuthState.SignedOut, repo.state.value)

        // A sign-in begun after the sign-out completes as usual.
        val again = FakeBrowser()
        val signInAgain = async { repo.authorize(Provider.EXA, again) }
        repo.handleRedirect(redirect("code=code-2&state=${again.opened.await().toHttpUrl().queryParameter("state")}"))
        assertEquals(AuthState.SignedIn(signInAgain.await()), repo.state.value)
    }

    private suspend fun TestScope.restartDuringSignIn(): Pair<AuthRepositoryImpl, String?> {
        val beforeDeath = repo()
        val browser = FakeBrowser()
        val attempt = async { beforeDeath.authorize(Provider.EXA, browser) }
        val state = browser.opened.await().toHttpUrl().queryParameter("state")
        // A killed process never runs finally. Restart from the bytes persisted with the tab open.
        val snapshot = InMemoryAuthStore(store.record)
        attempt.cancelAndJoin()
        scopes.forEach { it.cancel() }
        return repo(snapshot) to state
    }

    @Test
    fun redirectAfterProcessDeathStillSignsIn() = runTest {
        val (restarted, state) = restartDuringSignIn()
        assertEquals(AuthState.SignedOut, restarted.state.value)
        assertFalse(restarted.handleRedirect(redirect("code=code-1&state=other")))
        assertTrue(restarted.handleRedirect(redirect("code=code-1&state=$state")))
        val signedIn = restarted.state.first { it is AuthState.SignedIn }

        assertTrue((signedIn as AuthState.SignedIn).session is Session.Account)
        assertEquals("code-1", exa.requestsTo("/oauth/token").single().form()["code"])
        restarted.redirectState.first { it == RedirectState.Idle }
        assertEquals(Credential.Bearer(Provider.EXA, "access-1"), restarted.credential())
    }

    @Test
    fun refusalAfterProcessDeathNamesTheProvider() = runTest {
        val (restarted, state) = restartDuringSignIn()
        restarted.handleRedirect(redirect("error=access_denied&state=$state"))
        val failed = restarted.redirectState.first { it is RedirectState.Failed }

        assertEquals(RedirectState.Failed("Access to your Exa account wasn't granted.", Provider.EXA), failed)
        assertEquals(AuthState.SignedOut, restarted.state.value)
    }

    @Test
    fun aFailedSignInAgainAfterProcessDeathShowsWhileTheEarlierSessionIsKept() = runTest {
        store.record = signedIn(expiresAt = now + 3_600_000)
        val (restarted, state) = restartDuringSignIn()

        restarted.handleRedirect(redirect("error=access_denied&state=$state"))

        assertEquals(
            "the failed attempt shows",
            RedirectState.Failed("Access to your Exa account wasn't granted.", Provider.EXA),
            restarted.redirectState.value,
        )
        assertEquals(AuthState.SignedIn(exaAccount), restarted.state.value)
    }

    @Test
    fun signingOutClearsOnlyThatProvidersSignInFailure() = runTest {
        store.record = AuthRecord(sessions = mapOf(Provider.BRAVE to keySession(Provider.BRAVE, braveKey)), active = Provider.BRAVE)
        val (restarted, state) = restartDuringSignIn()
        restarted.handleRedirect(redirect("error=access_denied&state=$state"))
        val failed = RedirectState.Failed("Access to your Exa account wasn't granted.", Provider.EXA)
        assertEquals(failed, restarted.redirectState.value)

        restarted.signOut(Provider.BRAVE)
        assertEquals("another provider's sign-out keeps the failure", failed, restarted.redirectState.value)

        restarted.signOut(Provider.EXA)
        assertEquals(RedirectState.Idle, restarted.redirectState.value)
    }

    // --- Parallel account sign-in (device authorization grant) ---------------------------

    /** Virtual time (ms since the test started) of every device token request. */
    private val pollTimes = CopyOnWriteArrayList<Long>()

    /** Parallel answers the device token requests with [answers] in turn; [pollTimes] records them. */
    private fun TestScope.devicePolls(vararg answers: () -> MockResponse) {
        val next = inTurn(*answers)
        parallel.deviceToken = { request ->
            pollTimes += testScheduler.currentTime
            next(request)
        }
    }

    private val parallelPage get() = "${parallel.issuer}/getKeys/device?user_code=${FakeParallel.USER_CODE}"

    /** What a process killed while Parallel's page was in front leaves in storage. */
    private fun parallelLeftOver(expiresAt: Long = now + 600_000): AuthRecord {
        parallel.devices["dc-7"] = "search-for-android-7"
        return AuthRecord(
            clients = mapOf(Provider.PARALLEL to parallelClient),
            device = PendingDeviceAuthorization(
                provider = Provider.PARALLEL,
                deviceCode = "dc-7",
                userCode = FakeParallel.USER_CODE,
                pageUrl = parallelPage,
                clientId = "search-for-android-7",
                tokenEndpoint = "${parallel.issuer}/getKeys/token",
                revocationEndpoint = null,
                intervalMs = 2_000,
                expiresAt = expiresAt,
            ),
        )
    }

    @Test
    fun parallelSignInCompletesThroughTheDeviceFlow() = runTest {
        devicePolls({ pendingAnswer() }, { pendingAnswer() }, { approvedAnswer() })
        val repo = repo()
        var waiting: DeviceSignIn? = null
        var stored: PendingDeviceAuthorization? = null
        val browser = FakeBrowser {
            waiting = repo.deviceSignIn.value
            stored = store.record.device
        }

        val session = repo.authorize(Provider.PARALLEL, browser)

        // While the page was open, the screen had the code and the request was stored.
        assertEquals(parallelPage, browser.opened.await())
        assertEquals(DeviceSignIn(Provider.PARALLEL, FakeParallel.USER_CODE, parallelPage, now + 600_000), waiting)
        assertEquals(
            PendingDeviceAuthorization(
                provider = Provider.PARALLEL,
                deviceCode = "dc-1",
                userCode = FakeParallel.USER_CODE,
                pageUrl = parallelPage,
                clientId = "search-for-android-1",
                tokenEndpoint = "${parallel.issuer}/getKeys/token",
                revocationEndpoint = null,
                intervalMs = 2_000,
                expiresAt = now + 600_000,
            ),
            stored,
        )
        // No discovery: registration, a form-encoded device code request, then polls at the 2 s interval.
        assertEquals(
            listOf(
                "/getKeys/register",
                "/getKeys/device/code",
                "/getKeys/token",
                "/getKeys/token",
                "/getKeys/token",
            ),
            parallel.requests.map { it.url.encodedPath },
        )
        val deviceRequest = parallel.requestsTo("/getKeys/device/code").single()
        assertTrue(deviceRequest.headers["Content-Type"]!!.startsWith("application/x-www-form-urlencoded"))
        assertEquals(mapOf("client_id" to "search-for-android-1", "scope" to "key:read"), deviceRequest.form())
        assertEquals(listOf(2_000L, 4_000L, 6_000L), pollTimes)
        parallel.requestsTo("/getKeys/token").forEach {
            assertEquals(
                mapOf("grant_type" to DEVICE_CODE_GRANT, "device_code" to "dc-1", "client_id" to "search-for-android-1"),
                it.form(),
            )
        }

        // The token is the API key: stored as a session that never expires and has nothing to refresh or revoke.
        assertEquals(Session.Account(Provider.PARALLEL, null, null, null), session)
        assertEquals(AuthState.SignedIn(session), repo.state.value)
        assertEquals(Credential.Bearer(Provider.PARALLEL, "parallel-key-1"), repo.credential())
        assertEquals(
            StoredTokens(
                provider = Provider.PARALLEL,
                accessToken = "parallel-key-1",
                refreshToken = null,
                expiresAt = Long.MAX_VALUE,
                clientId = "search-for-android-1",
                tokenEndpoint = "${parallel.issuer}/getKeys/token",
                revocationEndpoint = null,
            ),
            store.record.tokens,
        )
        assertNull(store.record.device)
        assertNull(repo.deviceSignIn.value)
        assertEquals(1, browser.broughtBack)
        assertTrue(exa.requests.isEmpty())
    }

    @Test
    fun deviceRefusalsEndTheSignInWithClearMessages() = runTest {
        val repo = repo()
        val cases = listOf(
            oauthError("access_denied", "The user denied the request") to
                (SearchException.Kind.UNAUTHORIZED to "Access to your Parallel account wasn't granted."),
            oauthError("expired_token", "The device code has expired") to
                (SearchException.Kind.UNKNOWN to "Signing in to Parallel took too long. Start again."),
            oauthError("invalid_grant", "Device code not found") to
                (SearchException.Kind.UNKNOWN to "Parallel couldn't finish signing you in (Device code not found). Try again."),
        )
        for ((answer, expected) in cases) {
            parallel.deviceToken = { answer }

            val e = failure { repo.authorize(Provider.PARALLEL, FakeBrowser()) }

            assertEquals(expected, e.kind to e.message)
            assertNull(store.record.device)
            assertNull(repo.deviceSignIn.value)
            assertEquals(AuthState.SignedOut, repo.state.value)
        }
        // None of these says the client is unknown: one registration served every attempt.
        assertEquals(1, parallel.requestsTo("/getKeys/register").size)
        assertEquals("search-for-android-1", store.record.clients[Provider.PARALLEL]?.clientId)
    }

    @Test
    fun slowDownLengthensTheIntervalAndServerTroubleIsRetried() = runTest {
        devicePolls(
            { oauthError("slow_down", "Polling too frequently") },
            { pendingAnswer() },
            { jsonResponse(503, "") },
            { jsonResponse(429, "") },
            { approvedAnswer() },
        )

        val session = repo().authorize(Provider.PARALLEL, FakeBrowser())

        // 2 s; 7 s after slow_down; a server error keeps the pace; too many requests slows down by 5 s more.
        assertEquals(listOf(2_000L, 9_000L, 16_000L, 23_000L, 35_000L), pollTimes)
        assertEquals(Provider.PARALLEL, session.provider)
    }

    @Test
    fun aDroppedConnectionWhilePollingIsRetried() = runTest {
        parallel.deviceToken = {
            pollTimes += testScheduler.currentTime
            if (testScheduler.currentTime < 4_000) {
                MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()
            } else {
                approvedAnswer()
            }
        }

        val session = repo().authorize(Provider.PARALLEL, FakeBrowser())

        assertEquals(Provider.PARALLEL, session.provider)
        assertEquals(setOf(2_000L, 4_000L), pollTimes.toSet())
    }

    @Test
    fun aCodeNobodyApprovesExpires() = runTest {
        parallel.deviceExpiresIn = 10
        devicePolls({ pendingAnswer() })
        val repo = repo()

        val e = failure { repo.authorize(Provider.PARALLEL, FakeBrowser()) }

        assertEquals(SearchException.Kind.UNKNOWN, e.kind)
        assertEquals("Signing in to Parallel took too long. Start again.", e.message)
        assertEquals(listOf(2_000L, 4_000L, 6_000L, 8_000L, 10_000L), pollTimes)
        assertNull(store.record.device)
        assertNull(repo.deviceSignIn.value)
    }

    @Test
    fun comingBackFromTheBrowserPollsAtOnceAndKeepsWaiting() = runTest {
        devicePolls({ pendingAnswer() }, { approvedAnswer() })
        val repo = repo()
        lateinit var browser: FakeBrowser
        browser = FakeBrowser { browser.comeBack() } // back in the app before approving

        val session = repo.authorize(Provider.PARALLEL, browser)

        // Polled on return (still pending), then at the interval until approved: no cancel.
        assertEquals(listOf(0L, 2_000L), pollTimes)
        assertEquals(Session.Account(Provider.PARALLEL, null, null, null), session)
    }

    @Test
    fun comingBackWhileAPollHangsAsksAgainAtOnce() = runTest {
        val hanging = CompletableDeferred<Unit>()
        parallel.deviceToken = {
            pollTimes += testScheduler.currentTime
            if (hanging.complete(Unit)) {
                // A request sent while Android blocked the app's network: no answer ever comes.
                MockResponse.Builder().onResponseStart(SocketEffect.Stall).build()
            } else {
                approvedAnswer()
            }
        }
        val repo = repo()
        val browser = FakeBrowser()
        val signIn = async { repo.authorize(Provider.PARALLEL, browser) }
        hanging.await()

        browser.comeBack()
        val session = signIn.await()

        assertEquals(Session.Account(Provider.PARALLEL, null, null, null), session)
        assertEquals(listOf(2_000L, 2_000L), pollTimes)
    }

    @Test
    fun cancellingTheCallerStopsPollingAndDropsTheRequest() = runTest {
        val firstPoll = CompletableDeferred<Unit>()
        parallel.deviceToken = {
            pollTimes += testScheduler.currentTime
            firstPoll.complete(Unit)
            pendingAnswer()
        }
        val repo = repo()
        val signIn = async { repo.authorize(Provider.PARALLEL, FakeBrowser()) }
        firstPoll.await()
        assertNotNull(store.record.device)
        assertNotNull(repo.deviceSignIn.value)

        signIn.cancelAndJoin()

        assertNull(store.record.device)
        assertNull(repo.deviceSignIn.value)
        val polls = pollTimes.size
        testScheduler.advanceTimeBy(60_000)
        assertEquals(polls, pollTimes.size)
        assertEquals(AuthState.SignedOut, repo.state.value)
    }

    @Test
    fun aNewAttemptReplacesTheWaitingOne() = runTest {
        // Long-lived codes: the first attempt keeps polling (in virtual time) while the second starts.
        parallel.deviceExpiresIn = 86_400
        parallel.deviceToken = { if (it.form()["device_code"] == "dc-2") approvedAnswer() else pendingAnswer() }
        val repo = repo()
        val first = FakeBrowser()
        val attempt1 = async { runCatching { repo.authorize(Provider.PARALLEL, first) } }
        first.opened.await()

        val session = repo.authorize(Provider.PARALLEL, FakeBrowser())

        assertEquals(SearchException.Kind.CANCELLED, (attempt1.await().exceptionOrNull() as SearchException).kind)
        assertEquals(Provider.PARALLEL, session.provider)
        assertNull(store.record.device)
        val replacedPolls = parallel.requestsTo("/getKeys/token").count { it.form()["device_code"] == "dc-1" }
        testScheduler.advanceTimeBy(60_000)
        assertEquals(replacedPolls, parallel.requestsTo("/getKeys/token").count { it.form()["device_code"] == "dc-1" })
    }

    @Test
    fun signingOutEndsTheDeviceSignInWaitingForApproval() = runTest {
        store.record = parallelSignedIn().let { it.copy(sessions = it.sessions + (Provider.BRAVE to keySession(Provider.BRAVE, braveKey))) }
        parallel.deviceExpiresIn = 86_400
        devicePolls({ pendingAnswer() })
        val repo = repo()
        val browser = FakeBrowser()
        val signIn = async { runCatching { repo.authorize(Provider.PARALLEL, browser) } }
        try {
            browser.opened.await()
            // Another provider's sign-out leaves the sign-in waiting.
            repo.signOut(Provider.BRAVE)
            testScheduler.runCurrent()
            assertFalse(signIn.isCompleted)
            assertNotNull(repo.deviceSignIn.value)

            repo.signOut(Provider.PARALLEL)
            testScheduler.runCurrent()
            assertTrue("the waiting sign-in ends when its provider is signed out", signIn.isCompleted)
        } finally {
            signIn.cancel()
        }

        assertEquals(SearchException.Kind.CANCELLED, (signIn.await().exceptionOrNull() as SearchException).kind)
        assertNull(repo.deviceSignIn.value)
        assertNull(store.record.device)
        assertEquals(AuthState.SignedOut, repo.state.value)
        val polls = pollTimes.size
        testScheduler.advanceTimeBy(60_000)
        assertEquals(polls, pollTimes.size)
    }

    @Test
    fun aKeySignInEndsTheRedirectSignInWaitingForThePage() = runTest {
        val repo = repo()
        val browser = FakeBrowser()
        val signIn = async { runCatching { repo.authorize(Provider.EXA, browser) } }
        try {
            browser.opened.await()
            // One sign-in at a time: the key replaces the stored request, so no redirect can finish it.
            repo.signInWithApiKey(Provider.BRAVE, braveKey)
            testScheduler.runCurrent()
            assertTrue("the waiting sign-in ends when a key replaces its request", signIn.isCompleted)
        } finally {
            signIn.cancel()
        }

        assertEquals(SearchException.Kind.CANCELLED, (signIn.await().exceptionOrNull() as SearchException).kind)
        assertNull(store.record.pending)
        assertEquals(AuthState.SignedIn(braveSession), repo.state.value)
    }

    @Test
    fun aKeySignInEndsTheDeviceSignInWaitingForApproval() = runTest {
        parallel.deviceExpiresIn = 86_400
        devicePolls({ pendingAnswer() })
        val repo = repo()
        val browser = FakeBrowser()
        val signIn = async { runCatching { repo.authorize(Provider.PARALLEL, browser) } }
        try {
            browser.opened.await()
            assertNotNull(repo.deviceSignIn.value)

            repo.signInWithApiKey(Provider.BRAVE, braveKey)
            testScheduler.runCurrent()
            assertTrue("the waiting sign-in ends when a key replaces its request", signIn.isCompleted)
        } finally {
            signIn.cancel()
        }

        assertEquals(SearchException.Kind.CANCELLED, (signIn.await().exceptionOrNull() as SearchException).kind)
        assertNull("the code is no longer shown", repo.deviceSignIn.value)
        assertNull(store.record.device)
        assertEquals(AuthState.SignedIn(braveSession), repo.state.value)
        val polls = pollTimes.size
        testScheduler.advanceTimeBy(60_000)
        assertEquals("polling stops", polls, pollTimes.size)
    }

    @Test
    fun aRedirectDoesNotAnswerADeviceSignIn() = runTest {
        devicePolls({ approvedAnswer() })
        val repo = repo()
        val browser = FakeBrowser { repo.handleRedirect(redirect("code=c&state=s")) }

        val session = repo.authorize(Provider.PARALLEL, browser)

        assertEquals(Provider.PARALLEL, session.provider)
        assertEquals(listOf(2_000L), pollTimes)
    }

    @Test
    fun anApprovalGivenWhileTheProcessWasDeadSignsIn() = runTest {
        store.record = parallelLeftOver()
        devicePolls({ approvedAnswer() })

        val restarted = repo()
        val signedIn = restarted.state.first { it is AuthState.SignedIn } as AuthState.SignedIn

        assertEquals(Session.Account(Provider.PARALLEL, null, null, null), signedIn.session)
        assertEquals(Credential.Bearer(Provider.PARALLEL, "parallel-key-1"), restarted.credential())
        assertEquals(listOf(0L), pollTimes)
        assertEquals("search-for-android-7", store.record.tokens?.clientId)
        assertNull(store.record.device)
        assertNull(restarted.deviceSignIn.value)
        restarted.redirectState.first { it == RedirectState.Idle }
    }

    @Test
    fun aLeftOverSignInStillWaitingIsDroppedSilently() = runTest {
        store.record = parallelLeftOver()
        devicePolls({ pendingAnswer() })

        val restarted = repo()
        // A few requests over a couple of seconds, shown as a sign-in finishing; never a waiting screen.
        assertEquals(RedirectState.InProgress(Provider.PARALLEL), restarted.redirectState.value)
        assertNull(restarted.deviceSignIn.value)
        restarted.redirectState.first { it == RedirectState.Idle }

        assertEquals(listOf(0L, 2_000L, 4_000L), pollTimes)
        assertNull(store.record.device)
        assertEquals(mapOf(Provider.PARALLEL to parallelClient), store.record.clients)
        assertEquals(AuthState.SignedOut, restarted.state.value)
        assertNull(restarted.deviceSignIn.value)
    }

    @Test
    fun anExpiredLeftOverSignInIsDroppedWithoutARequest() = runTest {
        store.record = parallelLeftOver(expiresAt = now - 1)

        val restarted = repo()
        restarted.state.first { it != AuthState.Loading }

        assertNull(store.record.device)
        assertEquals(RedirectState.Idle, restarted.redirectState.value)
        assertTrue(parallel.requests.isEmpty())
    }

    @Test
    fun forcedRefreshEndsAParallelSession() = runTest {
        store.record = parallelSignedIn()
        val repo = repo()
        assertEquals(AuthState.SignedIn(Session.Account(Provider.PARALLEL, null, null, null)), repo.state.value)
        // The key never expires, so it is reused without any request.
        assertEquals(Credential.Bearer(Provider.PARALLEL, "parallel-key-1"), repo.credential())

        val e = failure { repo.credential(forceRefresh = true) }

        assertEquals(SearchException.Kind.UNAUTHORIZED, e.kind)
        assertEquals("Your Parallel session has expired. Sign in again.", e.message)
        assertEquals(AuthState.SignedOut, repo.state.value)
        assertNull(store.record.tokens)
        assertEquals(mapOf(Provider.EXA to exaClient, Provider.PARALLEL to parallelClient), store.record.clients)
        assertTrue(parallel.requests.isEmpty())
        assertEquals(SearchException.Kind.UNAUTHORIZED, failure { repo.credential() }.kind)
    }

    @Test
    fun parallelSignOutHasNothingToRevoke() = runTest {
        store.record = parallelSignedIn()
        val repo = repo()

        repo.signOut(Provider.PARALLEL)

        assertTrue(parallel.requests.isEmpty())
        assertTrue(exa.requests.isEmpty())
        assertEquals(AuthState.SignedOut, repo.state.value)
        assertEquals(AuthRecord(clients = parallelSignedIn().clients), store.record)
    }

    @Test
    fun braveHasNoAccountSignIn() = runTest {
        val repo = repo()

        val viaActivity = failure { repo.signInWithAccount(Provider.BRAVE, Activity()) }
        val direct = FakeBrowser()
        val viaBrowser = failure { repo.authorize(Provider.BRAVE, direct) }

        for (e in listOf(viaActivity, viaBrowser)) {
            assertEquals(SearchException.Kind.UNKNOWN, e.kind)
            assertEquals("Brave Search has no account sign-in. Sign in with an API key instead.", e.message)
        }
        assertFalse(direct.opened.isCompleted)
        assertTrue(brave.requests.isEmpty())
        assertEquals(AuthState.SignedOut, repo.state.value)
    }

    // --- Client cache --------------------------------------------------------------------

    @Test
    fun clientsAreCachedPerProviderAndSurviveSignOut() = runTest {
        devicePolls({ approvedAnswer() })
        val repo = repo()

        val exaAttempt = FakeBrowser()
        async { runCatching { repo.authorize(Provider.EXA, exaAttempt) } }.also { exaAttempt.opened.await() }.cancel()
        repo.authorize(Provider.PARALLEL, FakeBrowser())
        repo.signOut(Provider.PARALLEL)

        assertEquals(
            mapOf(
                Provider.EXA to RegisteredClient("mcp_test_1", "${exa.issuer}/oauth/register"),
                Provider.PARALLEL to RegisteredClient("search-for-android-1", "${parallel.issuer}/getKeys/register"),
            ),
            store.record.clients,
        )

        // Each provider reuses its own client.
        repo.authorize(Provider.PARALLEL, FakeBrowser())
        assertEquals(
            listOf("search-for-android-1", "search-for-android-1"),
            parallel.requestsTo("/getKeys/device/code").map { it.form()["client_id"] },
        )
        assertEquals(1, parallel.requestsTo("/getKeys/register").size)
        assertEquals(1, exa.requestsTo("/oauth/register").size)
    }

    @Test
    fun aClientParallelNoLongerKnowsIsRegisteredAgain() = runTest {
        store.record = AuthRecord(clients = mapOf(Provider.EXA to exaClient, Provider.PARALLEL to parallelClient))
        parallel.rejectedClients = setOf("search-for-android-7")
        devicePolls({ approvedAnswer() })
        val repo = repo()

        repo.authorize(Provider.PARALLEL, FakeBrowser())

        assertEquals(
            listOf("search-for-android-7", "search-for-android-1"),
            parallel.requestsTo("/getKeys/device/code").map { it.form()["client_id"] },
        )
        assertEquals(RegisteredClient("search-for-android-1", "${parallel.issuer}/getKeys/register"), store.record.clients[Provider.PARALLEL])
        assertEquals(exaClient, store.record.clients[Provider.EXA])
        assertEquals("search-for-android-1", store.record.tokens?.clientId)
    }

    @Test
    fun invalidClientWhilePollingForgetsOnlyThatProvidersClient() = runTest {
        store.record = AuthRecord(clients = mapOf(Provider.EXA to exaClient, Provider.PARALLEL to parallelClient))
        parallel.deviceToken = { oauthError("invalid_client", "Unknown client", status = 401) }
        val repo = repo()

        val e = failure { repo.authorize(Provider.PARALLEL, FakeBrowser()) }

        assertEquals("Parallel couldn't finish signing you in (Unknown client). Try again.", e.message)
        assertEquals("search-for-android-7", parallel.requestsTo("/getKeys/token").single().form()["client_id"])
        assertEquals(mapOf(Provider.EXA to exaClient), store.record.clients)
        assertEquals(AuthState.SignedOut, repo.state.value)
    }

    // --- Tokens --------------------------------------------------------------------------

    @Test
    fun refreshRotatesAndStoresTokens() = runTest {
        store.record = signedIn(expiresAt = now + 30_000) // inside the 60 s margin
        exa.token = { jsonResponse(200, tokenJson("access-2", "refresh-2", expiresIn = 3600)) }
        val repo = repo()

        assertEquals(Credential.Bearer(Provider.EXA, "access-2"), repo.credential())
        assertEquals(Credential.Bearer(Provider.EXA, "access-2"), repo.credential())

        val request = exa.requestsTo("/oauth/token").single()
        assertEquals(
            mapOf(
                "grant_type" to "refresh_token",
                "refresh_token" to "refresh-0",
                "client_id" to "mcp_test",
                "resource" to "https://mcp.exa.ai/mcp",
            ),
            request.form(),
        )
        val tokens = store.record.tokens!!
        assertEquals("access-2", tokens.accessToken)
        assertEquals("refresh-2", tokens.refreshToken)
        assertEquals(now + 3_600_000, tokens.expiresAt)
        assertTrue(repo.state.value is AuthState.SignedIn)
    }

    @Test
    fun freshTokenIsReusedUntilForced() = runTest {
        store.record = signedIn(expiresAt = now + 3_600_000)
        val repo = repo()

        assertEquals(Credential.Bearer(Provider.EXA, "access-0"), repo.credential())
        assertTrue(exa.requestsTo("/oauth/token").isEmpty())

        assertEquals(Credential.Bearer(Provider.EXA, "access-1"), repo.credential(forceRefresh = true))
        assertEquals(1, exa.requestsTo("/oauth/token").size)
        // A refresh token the server did not rotate is kept.
        exa.token = { jsonResponse(200, tokenJson("access-3", refresh = null)) }
        assertEquals(Credential.Bearer(Provider.EXA, "access-3"), repo.credential(forceRefresh = true))
        assertEquals("refresh-1", store.record.tokens?.refreshToken)
    }

    private suspend fun TestScope.refreshesForLifetime(expiresIn: Long): AuthRepositoryImpl {
        store.record = signedIn(expiresAt = now - 1)
        exa.token = { jsonResponse(200, tokenJson("access-1", "refresh-1", expiresIn = expiresIn)) }
        val repo = repo()
        assertEquals(Credential.Bearer(Provider.EXA, "access-1"), repo.credential())
        // The token just issued is used, not refreshed (and its refresh token rotated) on the next call.
        assertEquals(Credential.Bearer(Provider.EXA, "access-1"), repo.credential())
        assertEquals(1, exa.requestsTo("/oauth/token").size)
        return repo
    }

    @Test
    fun aThirtySecondTokenIsUsedForHalfItsLifetime() = runTest {
        val repo = refreshesForLifetime(expiresIn = 30)
        testScheduler.advanceTimeBy(16_000)
        repo.credential()
        assertEquals(2, exa.requestsTo("/oauth/token").size)
    }

    @Test
    fun aSixtySecondTokenIsUsedForHalfItsLifetime() = runTest {
        val repo = refreshesForLifetime(expiresIn = 60)
        testScheduler.advanceTimeBy(29_000)
        repo.credential()
        assertEquals(1, exa.requestsTo("/oauth/token").size)
        testScheduler.advanceTimeBy(2_000)
        repo.credential()
        assertEquals(2, exa.requestsTo("/oauth/token").size)
    }

    @Test
    fun anAbsurdLifetimeSaturatesInsteadOfOverflowing() = runTest {
        refreshesForLifetime(expiresIn = Long.MAX_VALUE)
        assertEquals(Long.MAX_VALUE, store.record.tokens?.expiresAt)
    }

    @Test
    fun concurrentCredentialCallsRefreshOnce() = runTest {
        store.record = signedIn(expiresAt = now - 1)
        exa.tokenDelayMs = 300
        val repo = repo()

        val results = List(8) { async { repo.credential() } }.awaitAll()

        assertTrue(results.all { it == Credential.Bearer(Provider.EXA, "access-1") })
        assertEquals(1, exa.requestsTo("/oauth/token").size)
    }

    @Test
    fun concurrentForcedRefreshAfter401RefreshesOnce() = runTest {
        store.record = signedIn(expiresAt = now + 3_600_000)
        exa.tokenDelayMs = 300
        val repo = repo()

        val results = List(5) { async { repo.credential(forceRefresh = true) } }.awaitAll()

        assertTrue(results.all { it == Credential.Bearer(Provider.EXA, "access-1") })
        assertEquals(1, exa.requestsTo("/oauth/token").size)
    }

    @Test
    fun aLate401ForAnAlreadyReplacedTokenDoesNotRefreshAgain() = runTest {
        store.record = signedIn(expiresAt = now + 3_600_000)
        val repo = repo()

        // Requests A and B both went out with access-0 and both got 401. A's 401 lands first.
        assertEquals(Credential.Bearer(Provider.EXA, "access-1"), repo.credential(rejected = Credential.Bearer(Provider.EXA, "access-0")))
        // B's 401 (also for access-0) lands after A's refresh finished; access-1 is current and fresh.
        assertEquals(Credential.Bearer(Provider.EXA, "access-1"), repo.credential(rejected = Credential.Bearer(Provider.EXA, "access-0")))

        assertEquals(1, exa.requestsTo("/oauth/token").size)
    }

    @Test
    fun twoMcpRequestsRefusedWithTheSameTokenRefreshOnce() = runTest {
        store.record = signedIn(expiresAt = now + 3_600_000)
        val tokens = bearerTokens(repo())

        assertEquals("access-0", tokens.token(rejected = null))
        assertEquals("access-1", tokens.token(rejected = "access-0"))
        assertEquals("access-1", tokens.token(rejected = "access-0"))

        assertEquals(1, exa.requestsTo("/oauth/token").size)
    }

    @Test
    fun a401ForTheCurrentTokenStillRefreshes() = runTest {
        store.record = signedIn(expiresAt = now + 3_600_000)
        val repo = repo()
        repo.credential(rejected = Credential.Bearer(Provider.EXA, "access-0"))
        exa.token = { jsonResponse(200, tokenJson("access-2", "refresh-2")) }

        assertEquals(Credential.Bearer(Provider.EXA, "access-2"), repo.credential(rejected = Credential.Bearer(Provider.EXA, "access-1")))
        assertEquals(2, exa.requestsTo("/oauth/token").size)
    }

    @Test
    fun invalidGrantSignsOut() = runTest {
        store.record = signedIn(expiresAt = now - 1)
        exa.token = { jsonResponse(400, """{"error":"invalid_grant","error_description":"Invalid refresh token"}""") }
        val repo = repo()
        assertTrue(repo.state.value is AuthState.SignedIn)

        val e = failure { repo.credential() }

        assertEquals(SearchException.Kind.UNAUTHORIZED, e.kind)
        assertEquals("Your Exa session has expired. Sign in again.", e.message)
        assertEquals(AuthState.SignedOut, repo.state.value)
        assertNull(store.record.tokens)
        assertEquals("mcp_test", store.record.clients[Provider.EXA]?.clientId)
        assertEquals(SearchException.Kind.UNAUTHORIZED, failure { repo.credential() }.kind)
    }

    @Test
    fun networkFailureDuringRefreshKeepsSession() = runTest {
        val dead = MockWebServer().apply { start() }
        val deadUrl = dead.url("/oauth/token").toString()
        dead.close()
        store.record = signedIn(expiresAt = now - 1, tokenEndpoint = deadUrl)
        val repo = repo()

        val e = failure { repo.credential() }

        assertEquals(SearchException.Kind.NETWORK, e.kind)
        assertTrue(repo.state.value is AuthState.SignedIn)
        assertEquals("refresh-0", store.record.tokens?.refreshToken)
    }

    @Test
    fun signOutRevokesRefreshTokenAndKeepsClient() = runTest {
        store.record = signedIn(expiresAt = now + 3_600_000)
        val repo = repo()

        repo.signOut(Provider.EXA)

        assertEquals(
            mapOf("token" to "refresh-0", "token_type_hint" to "refresh_token", "client_id" to "mcp_test"),
            revocation(),
        )
        assertEquals(AuthState.SignedOut, repo.state.value)
        assertEquals(AuthRecord(clients = mapOf(Provider.EXA to exaClient)), store.record)
        assertEquals(SearchException.Kind.UNAUTHORIZED, failure { repo.credential() }.kind)
    }

    @Test
    fun hangingRevokeCannotPreventLocalSignOut() = runTest {
        val hanging = MockWebServer().apply { start() }
        val release = CountDownLatch(1)
        try {
            hanging.enqueue(MockResponse.Builder().code(200).body(object : MockResponseBody {
                override val contentLength: Long = -1
                override fun writeTo(sink: okio.BufferedSink) {
                    release.await(20, TimeUnit.SECONDS)
                }
            }).build())
            store.record = signedIn(expiresAt = now + 3_600_000, revocationEndpoint = hanging.url("/revoke").toString())
            val repo = repo()

            val signOut = launch { repo.signOut(Provider.EXA) }
            signOut.join()
            signOut.cancel()

            assertEquals(AuthState.SignedOut, repo.state.value)
            assertNull(store.record.tokens)
            assertNull(store.record.apiKey)
            assertEquals(SearchException.Kind.UNAUTHORIZED, failure { repo.credential() }.kind)
        } finally {
            release.countDown() // The server waits only so long for an answer under way before it fails to close.
            hanging.close()
        }
    }

    @Test
    fun storedSessionIsRestored() = runTest {
        store.record = signedIn(expiresAt = now - 1) // expired access tokens still mean signed in
        assertEquals(
            AuthState.SignedIn(Session.Account(Provider.EXA, "Ada Lovelace", "ada@example.com", null)),
            repo().state.value,
        )
    }

    // --- API key -------------------------------------------------------------------------

    @Test
    fun apiKeyIsTrimmedValidatedAndStored() = runTest {
        val repo = repo()

        val session = repo.signInWithApiKey(Provider.EXA, "  exa-key-0123456789abcdef \n")

        assertEquals(Session.ApiKey(Provider.EXA, "••••cdef"), session)
        assertEquals(AuthState.SignedIn(session), repo.state.value)
        assertEquals("exa-key-0123456789abcdef", exa.requestsTo("/websets/v0/teams/me").single().headers["x-api-key"])
        assertEquals(Credential.ApiKey(Provider.EXA, "exa-key-0123456789abcdef"), repo.credential())
        assertEquals(StoredApiKey(Provider.EXA, "exa-key-0123456789abcdef"), store.record.apiKey)
    }

    @Test
    fun rejectedOrBlankKeyIsNotStored() = runTest {
        val repo = repo()

        assertEquals(SearchException.Kind.UNAUTHORIZED, failure { repo.signInWithApiKey(Provider.EXA, "   ") }.kind)
        assertTrue(exa.requestsTo("/websets/v0/teams/me").isEmpty())

        exa.apiKeyStatus = 401
        assertEquals(SearchException.Kind.UNAUTHORIZED, failure { repo.signInWithApiKey(Provider.EXA, "bad-key-000000000") }.kind)

        assertNull(store.record.apiKey)
        assertEquals(AuthState.SignedOut, repo.state.value)
    }

    @Test
    fun eachProvidersKeyIsCheckedAgainstItsOwnApi() = runTest {
        val repo = repo()

        assertEquals("Enter your Brave Search API key.", failure { repo.signInWithApiKey(Provider.BRAVE, " ") }.message)
        assertEquals(
            SearchException.Kind.UNAUTHORIZED,
            failure { repo.signInWithApiKey(Provider.PARALLEL, "wrong-parallel-key-000") }.kind,
        )
        assertEquals(
            SearchException.Kind.UNAUTHORIZED,
            failure { repo.signInWithApiKey(Provider.BRAVE, "BSA-wrong-key-00000000") }.kind,
        )
        assertEquals(AuthState.SignedOut, repo.state.value)

        val parallelSession = repo.signInWithApiKey(Provider.PARALLEL, "parallel-key-0123456789")
        assertEquals(Session.ApiKey(Provider.PARALLEL, "••••6789"), parallelSession)
        assertEquals(Credential.ApiKey(Provider.PARALLEL, "parallel-key-0123456789"), repo.credential())
        // A pasted key is never refreshed: forcing returns it unchanged.
        assertEquals(Credential.ApiKey(Provider.PARALLEL, "parallel-key-0123456789"), repo.credential(forceRefresh = true))

        val braveSession = repo.signInWithApiKey(Provider.BRAVE, "BSA-brave-key-0123456789")
        assertEquals(Session.ApiKey(Provider.BRAVE, "••••6789"), braveSession)
        assertEquals(AuthState.SignedIn(braveSession, listOf(parallelSession, braveSession)), repo.state.value)
        assertEquals(Credential.ApiKey(Provider.BRAVE, "BSA-brave-key-0123456789"), repo.credential())
        assertTrue(exa.requests.isEmpty())
    }

    // --- Several providers ---------------------------------------------------------------

    private val exaKey = "exa-key-0123456789abcdef"
    private val parallelKey = "parallel-key-0123456789"
    private val braveKey = "BSA-brave-key-0123456789"
    private val exaAccount = Session.Account(Provider.EXA, "Ada Lovelace", "ada@example.com", null)
    private val braveSession = Session.ApiKey(Provider.BRAVE, keyPreview(braveKey))

    private fun keySession(provider: Provider, key: String) = StoredSession(apiKey = StoredApiKey(provider, key))

    private fun signedInTo(active: Session, vararg all: Session) = AuthState.SignedIn(active, all.toList())

    /** The Exa account of [signedIn] and a Brave key, with [active] the active one. */
    private fun exaAccountAndBraveKey(active: Provider, exaExpiresAt: Long = now + 3_600_000) =
        signedIn(exaExpiresAt).let { it.copy(sessions = it.sessions + (Provider.BRAVE to keySession(Provider.BRAVE, braveKey)), active = active) }

    /** Waits in real time for the revocation request that sign-in or sign-out sends in the background. */
    private suspend fun revocation(): Map<String, String> = withContext(Dispatchers.IO) {
        withTimeout(5_000) { while (exa.requestsTo("/oauth/revoke").isEmpty()) delay(5) }
        exa.requestsTo("/oauth/revoke").single().form()
    }

    @Test
    fun signingInToAnotherProviderKeepsTheOthersSignedIn() = runTest {
        store.record = signedIn(expiresAt = now + 3_600_000)
        val repo = repo()

        // Exa account, then a Brave key.
        val brave = repo.signInWithApiKey(Provider.BRAVE, braveKey)
        assertEquals(signedInTo(brave, exaAccount, brave), repo.state.value)
        assertEquals(Credential.ApiKey(Provider.BRAVE, braveKey), repo.credential())
        assertEquals(Credential.Bearer(Provider.EXA, "access-0"), repo.credential(Provider.EXA))

        // Then a Parallel account through the device flow.
        devicePolls({ approvedAnswer() })
        val parallelSession = repo.authorize(Provider.PARALLEL, FakeBrowser())
        assertEquals(signedInTo(parallelSession, exaAccount, parallelSession, brave), repo.state.value)
        assertEquals(Credential.Bearer(Provider.PARALLEL, "parallel-key-1"), repo.credential())
        assertEquals(Credential.ApiKey(Provider.BRAVE, braveKey), repo.credential(Provider.BRAVE))
        assertEquals(Credential.Bearer(Provider.EXA, "access-0"), repo.credential(Provider.EXA))
        assertEquals(Provider.PARALLEL, store.record.active)
        assertEquals(setOf(Provider.EXA, Provider.PARALLEL), store.record.clients.keys)
    }

    @Test
    fun anAccountSignInByRedirectAddsToTheOthers() = runTest {
        store.record = AuthRecord(sessions = mapOf(Provider.BRAVE to keySession(Provider.BRAVE, braveKey)), active = Provider.BRAVE)
        val repo = repo()
        val browser = FakeBrowser()

        val signIn = async { repo.authorize(Provider.EXA, browser) }
        val state = browser.opened.await().toHttpUrl().queryParameter("state")
        repo.handleRedirect(redirect("code=code-1&state=$state"))
        val exaSession = signIn.await()

        assertEquals(signedInTo(exaSession, exaSession, braveSession), repo.state.value)
        assertEquals(Credential.Bearer(Provider.EXA, "access-1"), repo.credential())
        assertEquals(Credential.ApiKey(Provider.BRAVE, braveKey), repo.credential(Provider.BRAVE))
    }

    @Test
    fun aRefusalAfterProcessDeathShowsWhileAnotherProviderIsSignedIn() = runTest {
        store.record = AuthRecord(sessions = mapOf(Provider.BRAVE to keySession(Provider.BRAVE, braveKey)), active = Provider.BRAVE)
        val (restarted, state) = restartDuringSignIn()
        restarted.handleRedirect(redirect("error=access_denied&state=$state"))
        val failed = restarted.redirectState.first { it is RedirectState.Failed }

        assertEquals(RedirectState.Failed("Access to your Exa account wasn't granted.", Provider.EXA), failed)
        assertEquals(AuthState.SignedIn(braveSession), restarted.state.value)
    }

    @Test
    fun signingInAgainReplacesOnlyThatProvidersSession() = runTest {
        store.record = exaAccountAndBraveKey(active = Provider.BRAVE)
        val repo = repo()

        val exaKeySession = repo.signInWithApiKey(Provider.EXA, exaKey)

        assertEquals(signedInTo(exaKeySession, exaKeySession, braveSession), repo.state.value)
        assertEquals(Credential.ApiKey(Provider.EXA, exaKey), repo.credential())
        assertEquals(Credential.ApiKey(Provider.BRAVE, braveKey), repo.credential(Provider.BRAVE))
        assertEquals(
            mapOf(Provider.EXA to keySession(Provider.EXA, exaKey), Provider.BRAVE to keySession(Provider.BRAVE, braveKey)),
            store.record.sessions,
        )
        // The replaced account's refresh token is revoked, as on sign-out.
        assertEquals(mapOf("token" to "refresh-0", "token_type_hint" to "refresh_token", "client_id" to "mcp_test"), revocation())
    }

    @Test
    fun switchingChangesTheActiveProviderAndKeepsTheOthersUsable() = runTest {
        val repo = repo()
        val exaSession = repo.signInWithApiKey(Provider.EXA, exaKey)
        val parallelSession = repo.signInWithApiKey(Provider.PARALLEL, parallelKey)
        assertEquals(signedInTo(parallelSession, exaSession, parallelSession), repo.state.value)
        repo.signInWithApiKey(Provider.BRAVE, braveKey)
        assertEquals(signedInTo(braveSession, exaSession, parallelSession, braveSession), repo.state.value)
        assertEquals(Credential.ApiKey(Provider.BRAVE, braveKey), repo.credential())

        repo.switchTo(Provider.EXA)

        assertEquals(signedInTo(exaSession, exaSession, parallelSession, braveSession), repo.state.value)
        assertEquals(Credential.ApiKey(Provider.EXA, exaKey), repo.credential())
        // Requests that started with another provider keep getting its credential.
        assertEquals(Credential.ApiKey(Provider.PARALLEL, parallelKey), repo.credential(Provider.PARALLEL))
        assertEquals(Credential.ApiKey(Provider.BRAVE, braveKey), repo.credential(Provider.BRAVE))
        assertEquals(Credential.ApiKey(Provider.BRAVE, braveKey), repo.credential(rejected = Credential.ApiKey(Provider.BRAVE, braveKey)))
        assertEquals(Provider.EXA, store.record.active)
    }

    @Test
    fun switchingToAProviderNotSignedInIsRefused() = runTest {
        val repo = repo()
        val exaSession = repo.signInWithApiKey(Provider.EXA, exaKey)

        assertEquals(SearchException.Kind.UNAUTHORIZED, failure { repo.switchTo(Provider.BRAVE) }.kind)

        assertEquals(AuthState.SignedIn(exaSession), repo.state.value)
        assertEquals(Provider.EXA, store.record.active)
        assertEquals(SearchException.Kind.UNAUTHORIZED, failure { repo.credential(Provider.BRAVE) }.kind)
    }

    @Test
    fun signingOutOfTheActiveProviderMakesTheFirstOneLeftActive() = runTest {
        val repo = repo()
        val exaSession = repo.signInWithApiKey(Provider.EXA, exaKey)
        repo.signInWithApiKey(Provider.BRAVE, braveKey)
        repo.signInWithApiKey(Provider.PARALLEL, parallelKey)

        repo.signOut(Provider.PARALLEL)

        // Exa comes first in Provider order, though Brave was signed in more recently.
        assertEquals(signedInTo(exaSession, exaSession, braveSession), repo.state.value)
        assertEquals(Credential.ApiKey(Provider.EXA, exaKey), repo.credential())
        assertEquals(SearchException.Kind.UNAUTHORIZED, failure { repo.credential(Provider.PARALLEL) }.kind)
    }

    @Test
    fun signingOutOfAnInactiveProviderKeepsTheActiveOneUntilTheLastIsGone() = runTest {
        val repo = repo()
        val exaSession = repo.signInWithApiKey(Provider.EXA, exaKey)
        repo.signInWithApiKey(Provider.PARALLEL, parallelKey)
        repo.signInWithApiKey(Provider.BRAVE, braveKey)

        repo.signOut(Provider.PARALLEL)
        assertEquals(signedInTo(braveSession, exaSession, braveSession), repo.state.value)
        assertEquals(Credential.ApiKey(Provider.BRAVE, braveKey), repo.credential())

        repo.signOut(Provider.BRAVE)
        assertEquals(AuthState.SignedIn(exaSession), repo.state.value)

        repo.signOut(Provider.EXA)
        assertEquals(AuthState.SignedOut, repo.state.value)
        assertEquals(SearchException.Kind.UNAUTHORIZED, failure { repo.credential() }.kind)
        assertEquals(AuthRecord(), store.record)
    }

    @Test
    fun aFailedRefreshOfAnInactiveProviderSignsOutOnlyThatOne() = runTest {
        store.record = exaAccountAndBraveKey(active = Provider.BRAVE, exaExpiresAt = now - 1)
        exa.token = { oauthError("invalid_grant", "Invalid refresh token") }
        val repo = repo()

        val e = failure { repo.credential(Provider.EXA) }

        assertEquals("Your Exa session has expired. Sign in again.", e.message)
        assertEquals(AuthState.SignedIn(braveSession), repo.state.value)
        assertEquals(Credential.ApiKey(Provider.BRAVE, braveKey), repo.credential())
        assertEquals(setOf(Provider.BRAVE), store.record.sessions.keys)
        assertEquals(mapOf(Provider.EXA to exaClient), store.record.clients)
    }

    @Test
    fun aFailedRefreshOfTheActiveProviderMakesTheNextOneActive() = runTest {
        store.record = exaAccountAndBraveKey(active = Provider.EXA, exaExpiresAt = now - 1)
            .let { it.copy(clients = it.clients + (Provider.PARALLEL to parallelClient)) }
        exa.token = { oauthError("invalid_client", "Unknown client", status = 401) }
        val repo = repo()

        assertEquals(SearchException.Kind.UNAUTHORIZED, failure { repo.credential() }.kind)

        assertEquals(AuthState.SignedIn(braveSession), repo.state.value)
        assertEquals(Credential.ApiKey(Provider.BRAVE, braveKey), repo.credential())
        // An unknown client is forgotten for its own provider only.
        assertEquals(mapOf(Provider.PARALLEL to parallelClient), store.record.clients)
    }

    @Test
    fun twoProvidersRefreshAtTheSameTimeEachOnlyOnce() = runTest {
        val bothAsked = CountDownLatch(2)
        exa.token = { request ->
            bothAsked.countDown()
            // Each refresh waits for the other's request, so both finish only if they run at once.
            check(bothAsked.await(5, TimeUnit.SECONDS))
            val renewed = if (request.form()["client_id"] == "mcp_test") "exa-access-1" else "parallel-access-1"
            jsonResponse(200, tokenJson(renewed, "$renewed-refresh"))
        }
        // Parallel issues no refresh token today; here it stands in for any second provider that does.
        val parallelTokens = StoredTokens(
            provider = Provider.PARALLEL,
            accessToken = "parallel-access-0",
            refreshToken = "parallel-refresh-0",
            expiresAt = now - 1,
            clientId = "search-for-android-7",
            tokenEndpoint = "${exa.issuer}/oauth/token",
            revocationEndpoint = null,
        )
        store.record = signedIn(expiresAt = now - 1)
            .let { it.copy(sessions = it.sessions + (Provider.PARALLEL to StoredSession(tokens = parallelTokens, profile = Profile()))) }
        val repo = repo()

        val results = (List(3) { async { repo.credential(Provider.EXA) } } + List(3) { async { repo.credential(Provider.PARALLEL) } }).awaitAll()

        assertEquals(
            List(3) { Credential.Bearer(Provider.EXA, "exa-access-1") } + List(3) { Credential.Bearer(Provider.PARALLEL, "parallel-access-1") },
            results,
        )
        assertEquals(2, exa.requestsTo("/oauth/token").size)
    }

    @Test
    fun everySessionAndTheActiveOneAreRestoredAfterARestart() = runTest {
        val before = repo()
        val exaSession = before.signInWithApiKey(Provider.EXA, exaKey)
        before.signInWithApiKey(Provider.BRAVE, braveKey)
        before.switchTo(Provider.EXA)
        scopes.forEach { it.cancel() }

        // Through the stored JSON, as after a process restart.
        val stored = testJson.encodeToString(AuthRecordSerializer, store.record)
        val restarted = repo(InMemoryAuthStore(testJson.decodeFromString(AuthRecordSerializer, stored)))

        assertEquals(signedInTo(exaSession, exaSession, braveSession), restarted.state.value)
        assertEquals(Credential.ApiKey(Provider.EXA, exaKey), restarted.credential())
        assertEquals(Credential.ApiKey(Provider.BRAVE, braveKey), restarted.credential(Provider.BRAVE))
    }
}
