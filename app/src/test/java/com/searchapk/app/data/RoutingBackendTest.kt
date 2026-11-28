package com.searchapk.app.data

import android.app.Activity
import app.cash.turbine.test
import com.searchapk.app.core.AnswerEvent
import com.searchapk.app.core.AskRequest
import com.searchapk.app.core.AuthRepository
import com.searchapk.app.core.AuthState
import com.searchapk.app.core.Credential
import com.searchapk.app.core.Provider
import com.searchapk.app.core.DiscoverItem
import com.searchapk.app.core.DiscoverTopic
import com.searchapk.app.core.SearchBackend
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.Focus
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.Session
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test

class RoutingBackendTest {

    private class FakeAuth(var credential: Credential?) : AuthRepository {
        override val state: StateFlow<AuthState> = MutableStateFlow(AuthState.SignedOut)
        override suspend fun signInWithAccount(provider: Provider, activity: Activity): Session.Account = error("unused")
        override suspend fun signInWithApiKey(provider: Provider, key: String): Session.ApiKey = error("unused")
        override suspend fun switchTo(provider: Provider) = Unit
        override suspend fun signOut(provider: Provider) = Unit
        override suspend fun signOut() = Unit
        override suspend fun credential(forceRefresh: Boolean): Credential =
            credential ?: throw SearchException(SearchException.Kind.UNAUTHORIZED, "Signed out")
        override suspend fun credential(provider: Provider, forceRefresh: Boolean): Credential = error("routing asks for the active credential")
    }

    private class FakeBackend(private val name: String) : SearchBackend {
        override fun ask(request: AskRequest): Flow<AnswerEvent> = flowOf(AnswerEvent.TextDelta(name))
        override suspend fun discover(topic: DiscoverTopic) = listOf(DiscoverItem(title = name, url = "https://$name.test"))
    }

    private val request = AskRequest("q", emptyList(), SearchMode.SEARCH, Focus.WEB)
    private val exaApi = FakeBackend("exa-api")
    private val exaMcp = FakeBackend("exa-mcp")
    private val parallel = FakeBackend("parallel")
    private val brave = FakeBackend("brave")

    private fun routing(auth: AuthRepository) =
        RoutingBackend(auth, exaApi = exaApi, exaMcp = exaMcp, parallel = parallel, brave = brave)

    private suspend fun routeOf(credential: Credential): String =
        routing(FakeAuth(credential)).discover(DiscoverTopic.TOP).single().title

    @Test
    fun exaApiKeyRoutesToApi() = runTest {
        val routing = routing(FakeAuth(Credential.ApiKey(Provider.EXA, "k")))
        routing.ask(request).test {
            assertEquals(AnswerEvent.TextDelta("exa-api"), awaitItem())
            awaitComplete()
        }
        assertEquals("exa-api", routing.discover(DiscoverTopic.TOP).single().title)
    }

    @Test
    fun exaBearerRoutesToMcp() = runTest {
        val routing = routing(FakeAuth(Credential.Bearer(Provider.EXA, "t")))
        routing.ask(request).test {
            assertEquals(AnswerEvent.TextDelta("exa-mcp"), awaitItem())
            awaitComplete()
        }
        assertEquals("exa-mcp", routing.discover(DiscoverTopic.TECH).single().title)
    }

    @Test
    fun parallelKeyAndAccountTokenShareOneBackend() = runTest {
        assertEquals("parallel", routeOf(Credential.ApiKey(Provider.PARALLEL, "k")))
        assertEquals("parallel", routeOf(Credential.Bearer(Provider.PARALLEL, "k")))
    }

    @Test
    fun braveKeyRoutesToBrave() = runTest {
        assertEquals("brave", routeOf(Credential.ApiKey(Provider.BRAVE, "k")))
    }

    @Test
    fun routeIsChosenPerCall() = runTest {
        val auth = FakeAuth(Credential.ApiKey(Provider.EXA, "k"))
        val routing = routing(auth)
        val flow = routing.ask(request) // cold: nothing is chosen until collected
        auth.credential = Credential.Bearer(Provider.PARALLEL, "t")
        flow.test {
            assertEquals(AnswerEvent.TextDelta("parallel"), awaitItem())
            awaitComplete()
        }
    }

    @Test
    fun signedOutFailsWithUnauthorized() = runTest {
        val routing = routing(FakeAuth(null))
        routing.ask(request).test {
            val error = awaitError()
            assertSame(SearchException.Kind.UNAUTHORIZED, (error as SearchException).kind)
        }
        try {
            routing.discover(DiscoverTopic.TOP)
            fail("expected SearchException")
        } catch (e: SearchException) {
            assertSame(SearchException.Kind.UNAUTHORIZED, e.kind)
        }
    }
}
