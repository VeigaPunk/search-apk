package com.searchapk.app.data.auth

import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchException
import com.searchapk.app.forProviderRequests
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ApiKeyValidatorTest {

    private val exa = FakeExa()
    private val parallel = FakeParallel()
    private val brave = FakeBrave()
    private val validator = ApiKeyValidator(testHttp, testJson, testApiBaseUrls(exa, parallel, brave))

    @After
    fun tearDown() {
        exa.close()
        parallel.close()
        brave.close()
    }

    private suspend fun failureOf(provider: Provider, key: String): SearchException? = try {
        validator.validate(provider, key)
        null
    } catch (e: SearchException) {
        e
    }

    private suspend fun kindFor(status: Int): SearchException.Kind? {
        exa.apiKeyStatus = status
        return failureOf(Provider.EXA, "exa-key-0123456789")?.kind
    }

    @Test
    fun unauthorizedStatusesRejectTheKey() = runTest {
        assertEquals(SearchException.Kind.UNAUTHORIZED, kindFor(401))
        assertEquals(SearchException.Kind.UNAUTHORIZED, kindFor(403))
    }

    @Test
    fun otherNonRedirectAnswersAcceptTheKey() = runTest {
        assertEquals(null, kindFor(200))
        assertEquals(null, kindFor(400))
        assertEquals(null, kindFor(402))
        assertEquals(null, kindFor(500))
        // The check is a free read with the key in x-api-key.
        val request = exa.requestsTo("/websets/v0/teams/me").first()
        assertEquals("GET", request.method)
        assertEquals("exa-key-0123456789", request.headers["x-api-key"])
    }

    @Test
    fun redirectCannotValidateAKey() = runTest {
        assertEquals(SearchException.Kind.NETWORK, kindFor(302))
    }

    @Test
    fun providerClientDoesNotFollowCrossOriginRedirect() = runTest {
        MockWebServer().use { destination ->
            destination.start()
            destination.enqueue(MockResponse.Builder().code(200).build())
            parallel.apiAnswer = MockResponse.Builder().code(307)
                .addHeader("Location", destination.url("/elsewhere")).build()
            val check = ApiKeyValidator(testHttp.forProviderRequests(), testJson, testApiBaseUrls(exa, parallel, brave))
            val failure = runCatching { check.validate(Provider.PARALLEL, "parallel-key-0123456789") }.exceptionOrNull()
            assertEquals(0, destination.requestCount)
            assertEquals(SearchException.Kind.NETWORK, (failure as SearchException).kind)
        }
    }

    @Test
    fun parallelKeyIsCheckedWithAFreeReadAndRejectedOnlyOn401() = runTest {
        assertNull(failureOf(Provider.PARALLEL, "parallel-key-0123456789"))
        val request = parallel.requestsTo("/v1/monitors/stats").single()
        assertEquals("GET", request.method)
        assertEquals("parallel-key-0123456789", request.headers["x-api-key"])

        val rejected = failureOf(Provider.PARALLEL, "not-a-parallel-key-00000")!!
        assertEquals(SearchException.Kind.UNAUTHORIZED, rejected.kind)
        assertTrue(rejected.message, rejected.message!!.startsWith("Parallel didn't accept that API key"))

        // Anything but the invalid-key answer means the check could not judge the key.
        for (status in listOf(402, 403, 404, 429, 500)) {
            parallel.apiAnswer = jsonResponse(status, """{"type":"error","error":{"ref_id":"r","message":"x"}}""")
            assertNull("status $status", failureOf(Provider.PARALLEL, "parallel-key-0123456789"))
        }
    }

    @Test
    fun braveKeyIsRejectedOnlyOnTheInvalidTokenCode() = runTest {
        assertNull(failureOf(Provider.BRAVE, "BSA-brave-key-0123456789"))
        val request = brave.requestsTo("/res/v1/web/search").single()
        assertEquals("GET", request.method)
        assertEquals("BSA-brave-key-0123456789", request.headers["X-Subscription-Token"])
        assertNull(request.headers["x-api-key"])
        assertEquals("1", request.url.queryParameter("count"))
        assertTrue(!request.url.queryParameter("q").isNullOrEmpty())

        val rejected = failureOf(Provider.BRAVE, "BSA-unknown-key-000000")!!
        assertEquals(SearchException.Kind.UNAUTHORIZED, rejected.kind)
        assertTrue(rejected.message, rejected.message!!.startsWith("Brave Search didn't accept that API key"))

        // Keys are plan-scoped: a valid key refused by an endpoint outside its plan is still accepted,
        // whatever status carries the refusal.
        val notJudged = listOf(
            braveError(403, "OPTION_NOT_IN_PLAN", "The option is not subscribed in the plan."),
            braveError(401, "OPTION_NOT_IN_PLAN", "The option is not subscribed in the plan."),
            braveError(422, "VALIDATION", "Unable to validate request parameter(s)"),
            braveError(429, "RATE_LIMITED", "Request rate limit exceeded for plan."),
            MockResponse.Builder().code(502).body("<html>Bad gateway</html>").build(),
        )
        for (answer in notJudged) {
            brave.apiAnswer = answer
            assertNull(answer.toString(), failureOf(Provider.BRAVE, "BSA-brave-key-0123456789"))
        }
    }

    @Test
    fun networkFailureIsNetworkError() = runTest {
        val dead = MockWebServer().apply { start() }
        val url = dead.url("/").toString()
        dead.close()
        for (provider in Provider.entries) {
            try {
                ApiKeyValidator(testHttp, testJson, mapOf(provider to url)).validate(provider, "some-key-0123456789")
                fail("expected SearchException")
            } catch (e: SearchException) {
                assertEquals(SearchException.Kind.NETWORK, e.kind)
                assertEquals("Couldn't reach ${provider.label}. Check your connection and try again.", e.message)
            }
        }
    }

    @Test
    fun keyWithCharactersHeadersCannotCarryIsRejectedWithoutARequest() = runTest {
        for (provider in Provider.entries) {
            val e = failureOf(provider, "a key")!!
            assertEquals(SearchException.Kind.UNAUTHORIZED, e.kind)
            assertTrue(e.message, provider.label in e.message!!)
        }
        assertTrue(exa.requests.isEmpty())
        assertTrue(parallel.requests.isEmpty())
        assertTrue(brave.requests.isEmpty())
    }

    @Test
    fun previewNeverShowsMoreThanTheLastFourCharacters() {
        assertEquals("••••2a3b", keyPreview("3f9c2b7e-1d4a-4c8e-9b2f-7a6d5e4c2a3b"))
        for (length in 0..40) {
            val key = (1..length).joinToString("") { ('a' + (it % 26)).toString() }
            val preview = keyPreview(key)
            val revealed = preview.removePrefix("••••")
            assertTrue("length $length: $preview", revealed.length <= 4)
            assertTrue(key.endsWith(revealed))
            if (length > 0) assertFalse(revealed == key)
        }
    }
}
