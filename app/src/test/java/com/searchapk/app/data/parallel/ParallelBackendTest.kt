package com.searchapk.app.data.parallel

import android.app.Activity
import app.cash.turbine.test
import com.searchapk.app.core.AnswerEvent
import com.searchapk.app.core.AskRequest
import com.searchapk.app.core.AuthRepository
import com.searchapk.app.core.AuthState
import com.searchapk.app.core.Credential
import com.searchapk.app.core.DiscoverTopic
import com.searchapk.app.core.Focus
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.Session
import com.searchapk.app.core.Source
import com.searchapk.app.core.Turn
import com.searchapk.app.data.language.LanguageDirective
import com.searchapk.app.data.language.PORTUGUESE
import com.searchapk.app.data.language.PORTUGUESE_LEAD
import com.searchapk.app.data.language.PORTUGUESE_RELATED_RULE
import com.searchapk.app.data.language.PORTUGUESE_RULE
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class ParallelBackendTest {

    private lateinit var server: MockWebServer
    private lateinit var auth: FakeAuth
    private var serverClosed = false

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        auth = FakeAuth()
        serverClosed = false
    }

    @After
    fun tearDown() {
        if (!serverClosed) server.close()
    }

    @Test
    fun discoverBodyThatIsNotParallelJsonIsAnError() = runTest {
        for (body in listOf("<html><body>Sign in to the Wi-Fi</body></html>", """{"search_id":"s"}""")) {
            server.enqueue(MockResponse.Builder().setHeader("Content-Type", "text/html").body(body).build())
            val error = runCatching { backend().discover(DiscoverTopic.TOP) }.exceptionOrNull() as SearchException
            assertEquals(SearchException.Kind.SERVER, error.kind)
        }
    }

    @Test
    fun discoverWithAnEmptyResultsArrayIsAnEmptyFeed() = runTest {
        server.enqueue(jsonResponse("""{"search_id":"s","results":[]}"""))
        assertTrue(backend().discover(DiscoverTopic.TOP).isEmpty())
    }

    @Test
    fun fullStreamEmitsStatusesSourcesTextAndRelated() = runTest {
        val body = buildString {
            append(sseEvent("response.created", """{"type":"response.created","sequence_number":0}"""))
            append(sseEvent("response.in_progress", """{"type":"response.in_progress","sequence_number":1}"""))
            append(itemEvent("response.output_item.added", webSearchItem("ws_1", searchAction("parallel ai", "parallel search"))))
            append(sseEvent("response.web_search_call.in_progress", """{"type":"response.web_search_call.in_progress","sequence_number":3}"""))
            append(sseEvent("response.web_search_call.searching", """{"type":"response.web_search_call.searching","sequence_number":4}"""))
            append(messageAdded())
            append(sseEvent("response.content_part.added", """{"type":"response.content_part.added","sequence_number":6}"""))
            append(deltaEvent("Parallel "))
            append(deltaEvent("search works."))
            append(sseEvent("response.web_search_call.completed", """{"type":"response.web_search_call.completed","sequence_number":10}"""))
            append(itemEvent("response.output_item.done", webSearchItem("ws_1", searchAction("parallel ai", "parallel search"))))
            append(itemEvent("response.output_item.done", webSearchItem("ws_2", openPageAction("https://example.com/report"))))
            append(annotationEvent("https://docs.parallel.ai", "Parallel Docs", 0, 8))
            append(textDoneEvent("Parallel search works."))
            append(sseEvent("response.content_part.done", """{"type":"response.content_part.done","sequence_number":13}"""))
            append(itemEvent("response.output_item.done", messageItem()))
            append(completedEvent("Parallel search works."))
        }
        server.enqueue(sseResponse(body))
        server.enqueue(
            jsonResponse(
                relatedFromMessage(
                    "What else can Parallel do?",
                    "How does it cite sources?",
                    "Can I focus on academic papers?",
                ),
            ),
        )

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.Status("Searching for “parallel ai”"), awaitItem())
            assertEquals(AnswerEvent.Status("Writing the answer"), awaitItem())
            val reading = awaitItem() as AnswerEvent.Sources
            assertEquals(listOf("https://example.com/report"), reading.sources.map { it.url })
            assertEquals("example.com", reading.sources.single().title)
            val finalSources = awaitItem() as AnswerEvent.Sources
            assertEquals(
                listOf("https://docs.parallel.ai", "https://example.com/report"),
                finalSources.sources.map { it.url },
            )
            assertEquals("Parallel[1] search works.", (awaitItem() as AnswerEvent.TextDelta).text)
            assertEquals(
                AnswerEvent.Related(
                    listOf(
                        "What else can Parallel do?",
                        "How does it cite sources?",
                        "Can I focus on academic papers?",
                    ),
                ),
                awaitItem(),
            )
            awaitComplete()
        }
    }

    @Test
    fun annotationSpanningSplitDeltasMarksTheJoinedText() = runTest {
        val body = buildString {
            append(messageAdded())
            append(deltaEvent("Alpha "))
            append(deltaEvent("beta gamma"))
            append(deltaEvent(" delta."))
            append(annotationEvent("https://example.com/span", "Span", 3, 16))
            append(textDoneEvent("Alpha beta gamma delta."))
        }
        server.enqueue(sseResponse(body))
        server.enqueue(errorResponse(500))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.Status("Writing the answer"), awaitItem())
            val sources = awaitItem() as AnswerEvent.Sources
            assertEquals(listOf("https://example.com/span"), sources.sources.map { it.url })
            assertEquals("Alpha beta gamma[1] delta.", (awaitItem() as AnswerEvent.TextDelta).text)
            awaitComplete()
        }
    }

    @Test
    fun annotationsAfterTextAreApplied() = runTest {
        val body = buildString {
            append(messageAdded())
            append(deltaEvent("Hello world."))
            append(annotationEvent("https://example.com/hello", "Hello", 0, 5))
            append(textDoneEvent("Hello world."))
        }
        server.enqueue(sseResponse(body))
        server.enqueue(errorResponse(500))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.Status("Writing the answer"), awaitItem())
            awaitItem() as AnswerEvent.Sources
            assertEquals("Hello[1] world.", (awaitItem() as AnswerEvent.TextDelta).text)
            awaitComplete()
        }
    }

    @Test
    fun textOnlyInOutputTextDoneIsFlushed() = runTest {
        val body = buildString {
            append(sseEvent("response.created", """{"type":"response.created","sequence_number":0}"""))
            append(messageAdded())
            append(textDoneEvent("Only from done."))
        }
        server.enqueue(sseResponse(body))
        server.enqueue(errorResponse(500))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.Status("Writing the answer"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("Only from done."), awaitItem())
            awaitComplete()
        }
    }

    @Test
    fun completedResponseOutputIsFallbackWhenNoTextEvents() = runTest {
        server.enqueue(
            sseResponse(
                sseEvent("response.created", """{"type":"response.created","sequence_number":0}""") +
                    completedEvent(
                        "Completed text.",
                        listOf(citationObject("https://example.com/completed", "Completed", 0, 9)),
                    ),
            ),
        )
        server.enqueue(errorResponse(500))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            val sources = awaitItem() as AnswerEvent.Sources
            assertEquals(listOf("https://example.com/completed"), sources.sources.map { it.url })
            assertEquals("Completed[1] text.", (awaitItem() as AnswerEvent.TextDelta).text)
            awaitComplete()
        }
    }

    @Test
    fun streamEndWithoutTerminalEventStillFlushes() = runTest {
        val body = buildString {
            append(messageAdded())
            append(deltaEvent("ends without done"))
        }
        server.enqueue(sseResponse(body))
        server.enqueue(errorResponse(500))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.Status("Writing the answer"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("ends without done"), awaitItem())
            awaitComplete()
        }
    }

    @Test
    fun webActionWithActionOnlyOnDoneIsHandled() = runTest {
        val body = buildString {
            append(itemEvent("response.output_item.added", webSearchItem("ws_1")))
            append(itemEvent("response.output_item.done", webSearchItem("ws_1", openPageAction("https://example.com/late"))))
            append(textDoneEvent("Late page."))
        }
        server.enqueue(sseResponse(body))
        server.enqueue(errorResponse(500))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            val reading = awaitItem() as AnswerEvent.Sources
            assertEquals(listOf("https://example.com/late"), reading.sources.map { it.url })
            assertEquals(AnswerEvent.Status("Reading 1 source"), awaitItem())
            val finalSources = awaitItem() as AnswerEvent.Sources
            assertEquals(listOf("https://example.com/late"), finalSources.sources.map { it.url })
            assertEquals(AnswerEvent.TextDelta("Late page."), awaitItem())
            awaitComplete()
        }
    }

    @Test
    fun secondAttemptOpensTheInstructionsWithTheLanguageToo() = runTest {
        server.enqueue(sseResponse(answerStream("ok")))
        server.enqueue(errorResponse(500))

        backend().ask(askRequest().copy(languageRetry = true)).toList()

        val instructions = server.takeRequest().bodyJson().getString("instructions")
        assertTrue(instructions.startsWith("$PORTUGUESE_LEAD Answer in clear Markdown."))
        assertTrue(instructions.endsWith(PORTUGUESE_RULE))
        // Once in the lead and once in the closing rule: the first attempt's opening sentence is not sent as well.
        assertEquals(2, instructions.split(PORTUGUESE_NAME).size - 1)
    }

    @Test
    fun answerRequestCarriesModeEffortAndInstructions() = runTest {
        val expected = linkedMapOf(
            SearchMode.FAST to "low",
            SearchMode.SEARCH to "medium",
            SearchMode.PRO to "high",
            SearchMode.RESEARCH to "high",
        )
        for ((mode, effort) in expected) {
            server.enqueue(sseResponse(answerStream("ok")))
            server.enqueue(errorResponse(500))

            backend().ask(askRequest(mode = mode)).toList()

            val recorded = server.takeRequest()
            assertEquals("/v1/responses", recorded.url.encodedPath)
            assertEquals("text/event-stream", recorded.headers["Accept"])
            assertEquals("test-key", recorded.headers["x-api-key"])
            val body = recorded.bodyJson()
            assertEquals("parallel", body.getString("model"))
            assertEquals(effort, body.getJSONObject("reasoning").getString("effort"))
            assertTrue(body.getBoolean("stream"))
            assertEquals(setOf("model", "input", "instructions", "reasoning", "stream"), body.keys().asSequence().toSet())
            assertNull(recorded.headers["Accept-Language"])
            assertEquals("What is Parallel?\n\n${reminder()}", body.getString("input"))
            val instructions = body.getString("instructions")
            val opening = instructions.substringBefore(" Answer in clear Markdown.")
            assertTrue(opening.contains(PORTUGUESE_NAME))
            assertFalse(opening.startsWith("Important"))
            assertEquals(2, instructions.split(PORTUGUESE_NAME).size - 1)
            assertTrue(instructions.contains("citations are attached separately."))
            assertTrue(instructions.endsWith(PORTUGUESE_RULE))
            if (mode == SearchMode.RESEARCH) {
                assertTrue(instructions.contains("Write an in-depth report:"))
            } else {
                assertFalse(instructions.contains("in-depth report"))
            }
            server.takeRequest() // related call
        }
    }

    @Test
    fun focusAddsToolsOnlyForDomainFocusedModes() = runTest {
        server.enqueue(sseResponse(answerStream("ok")))
        server.enqueue(errorResponse(500))
        backend().ask(askRequest(focus = Focus.ACADEMIC)).toList()
        val academic = server.takeRequest().bodyJson()
        val tool = academic.getJSONArray("tools").getJSONObject(0)
        assertEquals("web_search", tool.getString("type"))
        val domains = tool.getJSONObject("filters").getJSONArray("allowed_domains")
        val domainList = (0 until domains.length()).map { domains.getString(it) }
        assertTrue(domainList.contains("arxiv.org"))
        assertTrue(domainList.contains(".edu"))
        assertTrue(academic.getString("instructions").contains("peer-reviewed papers"))
        server.takeRequest()

        server.enqueue(sseResponse(answerStream("ok")))
        server.enqueue(errorResponse(500))
        backend().ask(askRequest(focus = Focus.WEB)).toList()
        val web = server.takeRequest().bodyJson()
        assertFalse(web.has("tools"))
        assertFalse(web.getString("instructions").contains("Prefer "))
        server.takeRequest()
    }

    @Test
    fun historyBecomesMessageArrayWithLastThreeTurns() = runTest {
        val literal = "Read items[0], `values[1]` and [1](https://example.com/docs).\n```\nvalues[1]\n```"
        val history = listOf(
            turn(1, "question one", "answer one"),
            turn(2, "question two", "No sources [1]"),
            turn(3, "question three", "a".repeat(1600)),
            turn(4, "question four", "$literal\nSources [1, 2]").copy(
                sources = listOf(Source("https://a.example", "A"), Source("https://b.example", "B")),
            ),
        )
        server.enqueue(sseResponse(answerStream("ok")))
        server.enqueue(errorResponse(500))

        backend().ask(askRequest(query = "What next?", history = history)).toList()

        val body = server.takeRequest().bodyJson()
        val input = body.getJSONArray("input")
        assertEquals(7, input.length())
        val roles = (0 until input.length()).map { input.getJSONObject(it).getString("role") }
        assertEquals(
            listOf("user", "assistant", "user", "assistant", "user", "assistant", "user"),
            roles,
        )
        val contents = (0 until input.length()).map { input.getJSONObject(it).getString("content") }
        assertFalse(contents.any { it.contains("question one") })
        assertEquals("question two", contents[0])
        assertEquals("No sources [1]", contents[1])
        assertEquals("question three", contents[2])
        assertEquals(1501, contents[3].length)
        assertTrue(contents[3].startsWith("a".repeat(1500)))
        assertTrue(contents[3].endsWith("…"))
        assertFalse(contents[3].contains("["))
        assertEquals("$literal\nSources", contents[5])
        assertEquals("What next?\n\n${reminder()}", contents[6])
        server.takeRequest()
    }

    @Test
    fun historyDropsOldestTurnsOverBudget() = runTest {
        val history = listOf(
            turn(1, "x".repeat(8_000), ""),
            turn(2, "y".repeat(8_000), ""),
            turn(3, "z".repeat(8_000), ""),
        )
        server.enqueue(sseResponse(answerStream("ok")))
        server.enqueue(errorResponse(500))

        backend().ask(askRequest(query = "What next?", history = history)).toList()

        val body = server.takeRequest().bodyJson()
        val input = body.getJSONArray("input")
        assertEquals(3, input.length())
        assertEquals("y".repeat(8_000), input.getJSONObject(0).getString("content"))
        assertEquals("z".repeat(8_000), input.getJSONObject(1).getString("content"))
        assertEquals("What next?\n\n${reminder()}", input.getJSONObject(2).getString("content"))
        assertTrue(requestLength(body) <= 20_000)
        server.takeRequest()
    }

    @Test
    fun languageReminderCountsAgainstTheRequestBudget() = runTest {
        server.enqueue(sseResponse(answerStream("ok")))
        server.enqueue(errorResponse(500))
        backend().ask(askRequest(query = "What next?")).toList()
        val withoutHistory = requestLength(server.takeRequest().bodyJson())
        server.takeRequest()

        // Fills the request to exactly 20,000 characters, which the reminder must have been counted in.
        val fits = turn(1, "x".repeat(20_000 - withoutHistory), "")
        server.enqueue(sseResponse(answerStream("ok")))
        server.enqueue(errorResponse(500))
        backend().ask(askRequest(query = "What next?", history = listOf(fits))).toList()
        val full = server.takeRequest().bodyJson()
        assertEquals(2, full.getJSONArray("input").length())
        assertEquals(20_000, requestLength(full))
        server.takeRequest()

        val tooLong = turn(1, "x".repeat(20_000 - withoutHistory + 1), "")
        server.enqueue(sseResponse(answerStream("ok")))
        server.enqueue(errorResponse(500))
        backend().ask(askRequest(query = "What next?", history = listOf(tooLong))).toList()
        val input = server.takeRequest().bodyJson().getJSONArray("input")
        assertEquals(1, input.length())
        assertEquals("What next?\n\n${reminder()}", input.getJSONObject(0).getString("content"))
        server.takeRequest()
    }

    @Test
    fun anotherProvidersTurnsAreSentAsQuestionsOnly() = runTest {
        val history = listOf(
            turn(1, "brave question", "BRAVE-ANSWER-TEXT", Provider.BRAVE)
                .copy(sources = listOf(Source("https://brave.example", "BRAVE-SOURCE")), related = listOf("BRAVE-RELATED")),
            turn(2, "old question", "UNKNOWN-ANSWER-TEXT", provider = null),
            turn(3, "parallel question", "parallel answer"),
        )
        server.enqueue(sseResponse(answerStream("ok")))
        server.enqueue(errorResponse(500))

        backend().ask(askRequest(query = "What next?", history = history)).toList()

        val input = server.takeRequest().bodyJson().getJSONArray("input")
        val messages = (0 until input.length()).map { input.getJSONObject(it).let { m -> m.getString("role") to m.getString("content") } }
        assertEquals(
            listOf(
                "user" to "brave question",
                "user" to "old question",
                "user" to "parallel question",
                "assistant" to "parallel answer",
                "user" to "What next?\n\n${reminder()}",
            ),
            messages,
        )
        server.takeRequest()
    }

    @Test
    fun parallelCredentialsUseTheApiKeyHeader() = runTest {
        server.enqueue(sseResponse(answerStream("api key")))
        server.enqueue(errorResponse(500))

        backend().ask(askRequest()).toList()

        val apiKeyRequest = server.takeRequest()
        assertEquals("/v1/responses", apiKeyRequest.url.encodedPath)
        assertEquals("test-key", apiKeyRequest.headers["x-api-key"])
        assertEquals("text/event-stream", apiKeyRequest.headers["Accept"])
        server.takeRequest()

        auth.current = Credential.Bearer(Provider.PARALLEL, "oauth-token")
        server.enqueue(sseResponse(answerStream("bearer")))
        server.enqueue(errorResponse(500))

        backend().ask(askRequest()).toList()

        val bearerRequest = server.takeRequest()
        assertEquals("oauth-token", bearerRequest.headers["x-api-key"])
        server.takeRequest()
    }

    @Test
    fun otherProviderCredentialFailsWithoutNetwork() = runTest {
        auth.current = Credential.ApiKey(Provider.EXA, "exa-key")

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            val failure = awaitError() as SearchException
            assertEquals(SearchException.Kind.UNAUTHORIZED, failure.kind)
            assertEquals("Sign in to Parallel to continue.", failure.message)
        }
        assertEquals(0, server.requestCount)

        try {
            backend().discover(DiscoverTopic.TOP)
            fail("expected SearchException")
        } catch (error: SearchException) {
            assertEquals(SearchException.Kind.UNAUTHORIZED, error.kind)
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun providerSwitchBeforeRelatedRequestFailsWithoutSendingForeignCredential() = runTest {
        assertStaleRelatedCredentialRejected(Credential.Bearer(Provider.EXA, "foreign-token"))
    }

    @Test
    fun signOutBeforeRelatedRequestFailsWithoutSendingAnotherRequest() = runTest {
        assertStaleRelatedCredentialRejected(null)
    }

    private suspend fun assertStaleRelatedCredentialRejected(replacement: Credential?) {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            chain.proceed(chain.request()).also { auth.current = replacement }
        }.build()
        server.enqueue(sseResponse(answerStream("answer")))
        server.enqueue(errorResponse(500)) // A regression that sends the bonus request must not hang the test.

        try {
            backend(client = client).ask(askRequest()).toList()
            fail("expected the stale ask to fail")
        } catch (error: SearchException) {
            assertEquals(SearchException.Kind.UNAUTHORIZED, error.kind)
        }
        assertEquals(listOf(false, false), auth.calls)
        assertEquals(1, server.requestCount)
        assertEquals("test-key", server.takeRequest().headers["x-api-key"])
    }

    @Test
    fun unauthorizedOnceRetriesWithRefreshedCredential() = runTest {
        auth.refreshed = Credential.ApiKey(Provider.PARALLEL, "refreshed-key")
        server.enqueue(errorResponse(401, invalidKeyBody))
        server.enqueue(sseResponse(answerStream("recovered")))
        server.enqueue(errorResponse(500))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.Status("Writing the answer"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("recovered"), awaitItem())
            awaitComplete()
        }

        assertEquals(listOf(false, true), auth.calls.take(2))
        assertEquals(3, server.requestCount)
        assertEquals("test-key", server.takeRequest().headers["x-api-key"])
        assertEquals("refreshed-key", server.takeRequest().headers["x-api-key"])
        server.takeRequest() // the related call
    }

    @Test
    fun unauthorizedWithAnUnchangedKeyFailsWithoutResending() = runTest {
        server.enqueue(errorResponse(401, invalidKeyBody))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            val failure = awaitError() as SearchException
            assertEquals(SearchException.Kind.UNAUTHORIZED, failure.kind)
            assertEquals("Parallel rejected your API key. Sign in again to continue.", failure.message)
        }

        assertEquals(listOf(false, true), auth.calls)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun unauthorizedTwiceFailsAfterOneRetryWithARefreshedCredential() = runTest {
        auth.refreshed = Credential.Bearer(Provider.PARALLEL, "refreshed-token")
        server.enqueue(errorResponse(401, invalidKeyBody))
        server.enqueue(errorResponse(401, invalidKeyBody))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(SearchException.Kind.UNAUTHORIZED, (awaitError() as SearchException).kind)
        }

        assertEquals(listOf(false, true), auth.calls)
        assertEquals(2, server.requestCount)
        assertEquals("test-key", server.takeRequest().headers["x-api-key"])
        assertEquals("refreshed-token", server.takeRequest().headers["x-api-key"])
    }

    @Test
    fun liveUnauthorizedBodyUsesTheSignInMessage() = runTest {
        server.enqueue(errorResponse(401, liveInvalidKeyBody))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            val failure = awaitError() as SearchException
            assertEquals(SearchException.Kind.UNAUTHORIZED, failure.kind)
            assertEquals("Parallel rejected your API key. Sign in again to continue.", failure.message)
        }
    }

    @Test
    fun httpErrorCodesMapToKinds() = runTest {
        val cases = listOf(
            402 to SearchException.Kind.OUT_OF_CREDITS,
            429 to SearchException.Kind.RATE_LIMITED,
            500 to SearchException.Kind.SERVER,
            503 to SearchException.Kind.SERVER,
        )
        for ((code, kind) in cases) {
            server.enqueue(errorResponse(code, """{"error":{"message":"boom"}}"""))
            backend().ask(askRequest()).test {
                assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
                val failure = awaitError() as SearchException
                assertEquals(kind, failure.kind)
                when (code) {
                    402 -> assertEquals(
                        "Your Parallel account is out of credits. Add credits at platform.parallel.ai and try again.",
                        failure.message,
                    )
                    429 -> assertEquals(
                        "Parallel is rate-limiting requests. Try again in a moment.",
                        failure.message,
                    )
                    else -> assertEquals("Parallel had a server error. Try again in a moment.", failure.message)
                }
            }
        }
    }

    @Test
    fun badRequestUsesOpenAiEnvelopeMessage() = runTest {
        server.enqueue(
            errorResponse(
                400,
                """{"error":{"message":"The model is unavailable","type":"invalid_request_error","param":null,"code":null}}""",
            ),
        )

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            val failure = awaitError() as SearchException
            assertEquals(SearchException.Kind.UNKNOWN, failure.kind)
            assertEquals("Parallel rejected the request: The model is unavailable", failure.message)
        }
    }

    @Test
    fun inStreamFailureAfterDeltasEmitsNoText() = runTest {
        val body = buildString {
            append(sseEvent("response.created", """{"type":"response.created","sequence_number":0}"""))
            append(messageAdded())
            append(deltaEvent("partial"))
            append(failedEvent("server_error", "The research failed"))
        }
        server.enqueue(sseResponse(body))
        server.enqueue(errorResponse(500))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.Status("Writing the answer"), awaitItem())
            val failure = awaitError() as SearchException
            assertEquals(SearchException.Kind.SERVER, failure.kind)
            assertEquals("Parallel could not finish this answer: The research failed", failure.message)
        }
    }

    @Test
    fun responseFailureAfterTextDoneKeepsTextAndReportsFailure() = runTest {
        server.enqueue(sseResponse(textDoneEvent("Partial.") + failedEvent("insufficient_quota", "No credits")))
        server.enqueue(errorResponse(500))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("Partial."), awaitItem())
            assertEquals(SearchException.Kind.OUT_OF_CREDITS, (awaitError() as SearchException).kind)
        }
    }

    @Test
    fun errorAfterTextDoneKeepsTextAndReportsFailure() = runTest {
        val error = sseEvent("error", """{"type":"error","code":"rate_limit_exceeded"}""")
        server.enqueue(sseResponse(textDoneEvent("Partial.") + error))
        server.enqueue(errorResponse(500))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("Partial."), awaitItem())
            assertEquals(SearchException.Kind.RATE_LIMITED, (awaitError() as SearchException).kind)
        }
    }

    @Test
    fun incompleteUsesFinalTextInsteadOfRepeatingDeltasAndFails() = runTest {
        server.enqueue(sseResponse(deltaEvent("Par") + completedEvent("Partial.", status = "incomplete")))
        server.enqueue(errorResponse(500))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("Partial."), awaitItem())
            assertEquals(SearchException.Kind.SERVER, (awaitError() as SearchException).kind)
        }
    }

    @Test
    fun incompleteAfterTextDoneAddsOnlyRemainingTextAndCitations() = runTest {
        val final = completedEvent(
            "One. Two.",
            annotations = listOf(citationObject("https://example.com/two", "Two", 5, 8)),
            status = "incomplete",
        )
        server.enqueue(sseResponse(textDoneEvent("One. ") + final))
        server.enqueue(errorResponse(500))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("One. "), awaitItem())
            assertEquals(listOf("https://example.com/two"), (awaitItem() as AnswerEvent.Sources).sources.map { it.url })
            assertEquals(AnswerEvent.TextDelta("Two[1]."), awaitItem())
            assertEquals(SearchException.Kind.SERVER, (awaitError() as SearchException).kind)
        }
    }

    @Test
    fun inStreamRateLimitErrorEventMapsToRateLimited() = runTest {
        val body = buildString {
            append(messageAdded())
            append(textDoneEvent(""))
            append(
                sseEvent(
                    "error",
                    """{"type":"error","code":"rate_limit_exceeded","message":"Slow down","param":null}""",
                ),
            )
        }
        server.enqueue(sseResponse(body))
        server.enqueue(errorResponse(500))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.Status("Writing the answer"), awaitItem())
            val failure = awaitError() as SearchException
            assertEquals(SearchException.Kind.RATE_LIMITED, failure.kind)
            assertEquals("Parallel is rate-limiting requests. Try again in a moment.", failure.message)
        }
    }

    @Test
    fun relatedFailureDoesNotFailTheAnswer() = runTest {
        server.enqueue(sseResponse(answerStream("answer")))
        server.enqueue(errorResponse(500, """{"error":{"message":"down"}}"""))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.Status("Writing the answer"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("answer"), awaitItem())
            awaitComplete()
        }
    }

    @Test
    fun rejectedRelatedRequestWithCurrentCredentialDoesNotFailTheAnswer() = runTest {
        server.enqueue(sseResponse(answerStream("answer")))
        server.enqueue(errorResponse(401))

        val events = backend().ask(askRequest()).toList()

        assertEquals(listOf(AnswerEvent.TextDelta("answer")), events.filterIsInstance<AnswerEvent.TextDelta>())
        assertEquals(2, server.requestCount)
    }

    @Test
    fun relatedRequestUsesLowEffortJsonSchema() = runTest {
        server.enqueue(sseResponse(answerStream("answer")))
        server.enqueue(
            jsonResponse(
                relatedTopLevel(
                    "What next?",
                    "How does Parallel search?",
                    "Can I filter domains?",
                ),
            ),
        )

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.Status("Writing the answer"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("answer"), awaitItem())
            assertEquals(
                AnswerEvent.Related(
                    listOf("What next?", "How does Parallel search?", "Can I filter domains?"),
                ),
                awaitItem(),
            )
            awaitComplete()
        }

        val answer = server.takeRequest()
        assertTrue(answer.bodyJson().getBoolean("stream"))
        val related = server.takeRequest()
        assertEquals("/v1/responses", related.url.encodedPath)
        assertEquals("application/json", related.headers["Accept"])
        assertEquals("test-key", related.headers["x-api-key"])
        val body = related.bodyJson()
        assertEquals("parallel", body.getString("model"))
        assertEquals("low", body.getJSONObject("reasoning").getString("effort"))
        assertFalse(body.has("stream"))
        assertEquals(setOf("model", "reasoning", "instructions", "input", "text"), body.keys().asSequence().toSet())
        assertEquals("What is Parallel?", body.getString("input"))
        assertTrue(body.getString("instructions").endsWith(PORTUGUESE_RELATED_RULE))
        val format = body.getJSONObject("text").getJSONObject("format")
        assertEquals("json_schema", format.getString("type"))
        assertEquals("follow_up_questions", format.getString("name"))
        val schema = format.getJSONObject("schema")
        assertEquals("object", schema.getString("type"))
        val questions = schema.getJSONObject("properties").getJSONObject("questions")
        assertEquals("array", questions.getString("type"))
        assertTrue(questions.getString("description").contains(PORTUGUESE_NAME))
        assertEquals("string", questions.getJSONObject("items").getString("type"))
        assertTrue(questions.getJSONObject("items").getString("description").contains(PORTUGUESE_NAME))
        assertEquals(1, schema.getJSONArray("required").length())
        assertEquals("questions", schema.getJSONArray("required").getString(0))
        assertFalse(schema.getBoolean("additionalProperties"))
    }

    @Test
    fun relatedWithNoQuestionsEmitsNothing() = runTest {
        server.enqueue(sseResponse(answerStream("answer")))
        server.enqueue(jsonResponse(relatedTopLevel()))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.Status("Writing the answer"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("answer"), awaitItem())
            awaitComplete()
        }
    }

    @Test
    fun cancellingMidStreamCancelsRequest() = runBlocking {
        val release = CountDownLatch(1)
        val first = textDoneEvent("partial")
        val rest = deltaEvent("never")
        val body = object : MockResponseBody {
            override val contentLength: Long = (first + rest).toByteArray().size.toLong()

            override fun writeTo(sink: BufferedSink) {
                sink.writeUtf8(first)
                sink.flush()
                release.await(10, TimeUnit.SECONDS)
                try {
                    sink.writeUtf8(rest)
                    sink.flush()
                } catch (_: IOException) {
                    // The client cancels its request; the mock write may fail.
                }
            }
        }
        server.enqueue(sseResponse(body))
        server.enqueue(errorResponse(500))

        val received = CompletableDeferred<String>()
        val job = launch(Dispatchers.Default) {
            backend().ask(askRequest()).collect { event ->
                if (event is AnswerEvent.TextDelta) received.complete(event.text)
            }
        }
        try {
            assertEquals("partial", withTimeout(5_000) { received.await() })
            withTimeout(5_000) { job.cancelAndJoin() }
        } finally {
            release.countDown()
        }
        assertTrue(job.isCancelled)
    }

    @Test
    fun discoverRequestsRecentNewsAndMapsCleanedNewestFirst() = runTest {
        val response = JSONObject()
            .put("search_id", "search_" + "a".repeat(32))
            .put(
                "results",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("url", "https://news.example/older")
                            .put("title", "Older story")
                            .put("publish_date", "2026-11-18T10:00:00.000Z")
                            .put(
                                "excerpts",
                                JSONArray().put("Section Title: World > Tech\nContent:\nOlder body text"),
                            ),
                    )
                    .put(
                        JSONObject()
                            .put("url", "https://news.example/newest")
                            .put("title", "Newest story")
                            .put("publish_date", "2026-11-21T09:00:00+00:00")
                            .put(
                                "excerpts",
                                JSONArray().put(
                                    "Newest story\nContent:\n# Fresh details\n  about   the launch ... (content truncated)",
                                ),
                            ),
                    )
                    .put(
                        JSONObject()
                            .put("url", "https://news.example/middle")
                            .put("title", "Middle story")
                            .put("publish_date", "2026-11-20")
                            .put("excerpts", JSONArray().put("word ".repeat(80))),
                    )
                    .put(
                        JSONObject()
                            .put("url", "https://news.example/undated")
                            .put("title", "Undated story")
                            .put("publish_date", JSONObject.NULL)
                            .put("excerpts", JSONArray()),
                    )
                    .put(JSONObject().put("url", "https://news.example/blank").put("title", "   "))
                    .put(JSONObject().put("title", "No URL")),
            )
        server.enqueue(jsonResponse(response.toString()))

        val items = backend().discover(DiscoverTopic.TECH)

        assertEquals(
            listOf("Newest story", "Middle story", "Older story", "Undated story"),
            items.map { it.title },
        )
        assertEquals("https://news.example/newest", items[0].url)
        assertEquals("Fresh details about the launch", items[0].summary)
        assertEquals("2026-11-21T09:00:00+00:00", items[0].publishedDate)
        assertNull(items[0].image)
        assertNull(items[0].favicon)
        assertEquals("Older body text", items[2].summary)
        assertEquals("2026-11-18T10:00:00.000Z", items[2].publishedDate)
        assertTrue(items[1].summary!!.endsWith("…"))
        assertTrue(items[1].summary!!.length <= 301)
        assertNull(items[3].summary)
        assertNull(items[3].publishedDate)

        val recorded = server.takeRequest()
        assertEquals("/v1/search", recorded.url.encodedPath)
        assertEquals("application/json", recorded.headers["Accept"])
        assertEquals("test-key", recorded.headers["x-api-key"])
        val body = recorded.bodyJson()
        assertEquals(
            "The latest technology and science news today. Only news articles published in the last three days.",
            body.getString("objective"),
        )
        val queries = body.getJSONArray("search_queries")
        assertEquals(2, queries.length())
        assertEquals("technology news", queries.getString(0))
        assertEquals("science news", queries.getString(1))
        val advanced = body.getJSONObject("advanced_settings")
        assertEquals(20, advanced.getInt("max_results"))
        val afterDate = LocalDate.parse(advanced.getJSONObject("source_policy").getString("after_date"))
        val today = LocalDate.now(ZoneOffset.UTC)
        assertFalse(afterDate.isAfter(today))
        assertFalse(afterDate.isBefore(today.minusDays(4)))
        assertFalse(body.has("max_results"))
        assertFalse(body.has("source_policy"))
        assertFalse(body.has("fetch_policy"))
    }

    @Test
    fun connectionFailureMapsToNetwork() = runTest {
        val url = server.url("/").toString()
        server.close()
        serverClosed = true

        backend(baseUrl = url).ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            val failure = awaitError() as SearchException
            assertEquals(SearchException.Kind.NETWORK, failure.kind)
            assertEquals("Could not reach Parallel. Check your connection and try again.", failure.message)
        }
    }

    private fun RecordedRequest.bodyJson(): JSONObject = JSONObject(requireNotNull(body).utf8())

    private fun backend(
        baseUrl: String = server.url("/").toString(),
        client: OkHttpClient = OkHttpClient(),
    ): ParallelBackend = ParallelBackend(
        http = client,
        json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
        },
        auth = auth,
        baseUrl = baseUrl,
    )

    private fun askRequest(
        query: String = "What is Parallel?",
        mode: SearchMode = SearchMode.SEARCH,
        focus: Focus = Focus.WEB,
        history: List<Turn> = emptyList(),
    ) = AskRequest(query, history, mode, focus, Provider.PARALLEL, PORTUGUESE)

    /** How [PORTUGUESE] is named to a provider. */
    private val PORTUGUESE_NAME = "Portuguese (português, pt)"

    private fun reminder(): String = LanguageDirective.reminder(askRequest())

    /** Characters Parallel counts against its 20,000 limit: `instructions` plus every `input` message. */
    private fun requestLength(body: JSONObject): Int {
        val input = body.get("input")
        val inputLength = if (input is JSONArray) {
            (0 until input.length()).sumOf { input.getJSONObject(it).getString("content").length }
        } else {
            (input as String).length
        }
        return body.getString("instructions").length + inputLength
    }

    private fun turn(index: Int, query: String, answer: String, provider: Provider? = Provider.PARALLEL) = Turn(
        id = "turn-$index",
        query = query,
        mode = SearchMode.SEARCH,
        focus = Focus.WEB,
        createdAt = index.toLong(),
        answer = answer,
        provider = provider,
    )

    private fun sseEvent(type: String, json: String): String = "event: $type\ndata: $json\n\n"

    private fun itemEvent(type: String, item: JSONObject): String =
        sseEvent(
            type,
            JSONObject()
                .put("type", type)
                .put("sequence_number", 1)
                .put("item", item)
                .toString(),
        )

    private fun webSearchItem(id: String, action: JSONObject? = null): JSONObject =
        JSONObject()
            .put("id", id)
            .put("type", "web_search_call")
            .put("status", "completed")
            .apply { if (action != null) put("action", action) }

    private fun searchAction(vararg queries: String): JSONObject =
        JSONObject()
            .put("type", "search")
            .put("query", queries.first())
            .put("queries", JSONArray(queries.toList()))
            .put("sources", JSONObject.NULL)

    private fun openPageAction(url: String): JSONObject =
        JSONObject().put("type", "open_page").put("url", url)

    private fun messageItem(id: String = "msg_1"): JSONObject =
        JSONObject().put("id", id).put("type", "message").put("status", "completed")

    private fun messageAdded(): String =
        itemEvent("response.output_item.added", messageItem())

    private fun deltaEvent(text: String): String =
        sseEvent(
            "response.output_text.delta",
            JSONObject()
                .put("type", "response.output_text.delta")
                .put("sequence_number", 1)
                .put("delta", text)
                .toString(),
        )

    private fun annotationEvent(url: String, title: String?, start: Int, end: Int): String {
        val annotation = JSONObject()
            .put("type", "url_citation")
            .put("url", url)
            .put("start_index", start)
            .put("end_index", end)
        if (title != null) annotation.put("title", title)
        return sseEvent(
            "response.output_text.annotation.added",
            JSONObject()
                .put("type", "response.output_text.annotation.added")
                .put("sequence_number", 1)
                .put("annotation", annotation)
                .toString(),
        )
    }

    private fun textDoneEvent(text: String): String =
        sseEvent(
            "response.output_text.done",
            JSONObject()
                .put("type", "response.output_text.done")
                .put("sequence_number", 1)
                .put("text", text)
                .toString(),
        )

    private fun completedEvent(
        text: String,
        annotations: List<JSONObject> = emptyList(),
        status: String = "completed",
    ): String {
        val content = JSONObject()
            .put("type", "output_text")
            .put("text", text)
        if (annotations.isNotEmpty()) content.put("annotations", JSONArray(annotations))
        val message = JSONObject()
            .put("id", "msg_1")
            .put("type", "message")
            .put("status", "completed")
            .put("role", "assistant")
            .put("content", JSONArray().put(content))
        val response = JSONObject()
            .put("id", "resp_1")
            .put("object", "response")
            .put("status", status)
            .put("output", JSONArray().put(message))
        return sseEvent(
            "response.$status",
            JSONObject()
                .put("type", "response.$status")
                .put("sequence_number", 1)
                .put("response", response)
                .toString(),
        )
    }

    private fun citationObject(url: String, title: String, start: Int, end: Int): JSONObject =
        JSONObject()
            .put("type", "url_citation")
            .put("url", url)
            .put("title", title)
            .put("start_index", start)
            .put("end_index", end)

    private fun failedEvent(code: String, message: String): String {
        val response = JSONObject()
            .put("status", "failed")
            .put("error", JSONObject().put("code", code).put("message", message))
        return sseEvent(
            "response.failed",
            JSONObject()
                .put("type", "response.failed")
                .put("sequence_number", 1)
                .put("response", response)
                .toString(),
        )
    }

    private fun answerStream(text: String): String = buildString {
        append(sseEvent("response.created", """{"type":"response.created","sequence_number":0}"""))
        append(messageAdded())
        append(textDoneEvent(text))
    }

    private fun relatedTopLevel(vararg questions: String): String =
        JSONObject().put("output_text", questionsJson(*questions)).toString()

    private fun relatedFromMessage(vararg questions: String): String {
        val content = JSONObject()
            .put("type", "output_text")
            .put("text", questionsJson(*questions))
        val message = JSONObject()
            .put("id", "msg_2")
            .put("type", "message")
            .put("content", JSONArray().put(content))
        return JSONObject().put("output", JSONArray().put(message)).toString()
    }

    private fun questionsJson(vararg questions: String): String =
        JSONObject().put("questions", JSONArray(questions.toList())).toString()

    private fun sseResponse(body: String): MockResponse =
        MockResponse.Builder()
            .setHeader("Content-Type", "text/event-stream")
            .body(body)
            .build()

    private fun sseResponse(body: MockResponseBody): MockResponse =
        MockResponse.Builder()
            .setHeader("Content-Type", "text/event-stream")
            .body(body)
            .build()

    private fun jsonResponse(body: String, code: Int = 200): MockResponse =
        MockResponse.Builder()
            .code(code)
            .setHeader("Content-Type", "application/json")
            .body(body)
            .build()

    private fun errorResponse(code: Int, body: String = """{"error":{"message":"boom"}}"""): MockResponse =
        jsonResponse(body, code)

    private class FakeAuth(
        var current: Credential? = Credential.ApiKey(Provider.PARALLEL, "test-key"),
        var refreshed: Credential? = null,
    ) : AuthRepository {
        val calls = mutableListOf<Boolean>()
        override val state: StateFlow<AuthState> = MutableStateFlow(AuthState.SignedOut)

        override suspend fun signInWithAccount(provider: Provider, activity: Activity): Session.Account = error("unused")

        override suspend fun signInWithApiKey(provider: Provider, key: String): Session.ApiKey = error("unused")

        override suspend fun switchTo(provider: Provider) = Unit

        override suspend fun signOut(provider: Provider) = Unit

        /** [current] stands for Parallel's credential, of whatever shape a test puts there. */
        override suspend fun credential(provider: Provider, forceRefresh: Boolean): Credential = credential(forceRefresh)

        override suspend fun credential(forceRefresh: Boolean): Credential {
            calls += forceRefresh
            if (forceRefresh && refreshed != null) return refreshed!!
            return current ?: throw SearchException(SearchException.Kind.UNAUTHORIZED, "Signed out")
        }
    }

    private companion object {
        private const val invalidKeyBody =
            """{"error":{"message":"Invalid API key","type":"invalid_request_error","param":null,"code":"invalid_api_key"}}"""

        private const val liveInvalidKeyBody =
            """{"code":16,"message":"Invalid API key (C.1)"}"""
    }

    @Test
    fun emptyAnswerFailsInsteadOfCompleting() = runTest {
        server.enqueue(sseResponse(sseEvent("response.created", """{"type":"response.created"}""")))
        server.enqueue(errorResponse(500))
        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            val error = awaitError() as SearchException
            assertEquals(SearchException.Kind.SERVER, error.kind)
            assertEquals("Parallel didn't return an answer. Try again.", error.message)
        }
    }

    @Test
    fun slowRelatedQuestionsDoNotHoldAnswerOpen() = runBlocking {
        val release = CountDownLatch(1)
        server.enqueue(sseResponse(answerStream("answer")))
        server.enqueue(MockResponse.Builder().setHeader("Content-Type", "application/json").body(object : MockResponseBody {
            override val contentLength = -1L
            override fun writeTo(sink: BufferedSink) {
                try {
                    release.await(10, TimeUnit.SECONDS)
                    sink.writeUtf8(relatedTopLevel("Later?"))
                    sink.flush()
                } catch (_: IOException) { }
            }
        }).build())
        val events = withTimeout(10_000) { backend().ask(askRequest()).toList() }
        release.countDown()
        assertEquals(listOf(AnswerEvent.Status("Searching the web"), AnswerEvent.Status("Writing the answer"), AnswerEvent.TextDelta("answer")), events)
    }

    @Test
    fun doneMarkerEndsAnswerWithoutWaitingForEof() = runBlocking {
        val release = CountDownLatch(1)
        server.enqueue(sseResponse(object : MockResponseBody {
            override val contentLength = -1L
            override fun writeTo(sink: BufferedSink) {
                try {
                    sink.writeUtf8(answerStream("answer") + "data: [DONE]\n\n")
                    sink.flush()
                    release.await(5, TimeUnit.SECONDS)
                } catch (_: IOException) { }
            }
        }))
        server.enqueue(errorResponse(500))
        val events = withTimeout(10_000) { backend().ask(askRequest()).toList() }
        release.countDown()
        assertEquals(listOf(AnswerEvent.Status("Searching the web"), AnswerEvent.Status("Writing the answer"), AnswerEvent.TextDelta("answer")), events)
    }

}
