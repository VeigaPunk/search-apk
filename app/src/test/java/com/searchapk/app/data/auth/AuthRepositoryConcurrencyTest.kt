package com.searchapk.app.data.auth

import com.searchapk.app.core.AuthState
import com.searchapk.app.core.Credential
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.Session
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    private val braveKey = "BSA-brave-key-0123456789"
    private val braveSession = Session.ApiKey(Provider.BRAVE, keyPreview(braveKey))

    private fun keySession(provider: Provider, key: String) = StoredSession(apiKey = StoredApiKey(provider, key))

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
}
