package com.searchapk.app.data.exa.api

import android.app.Activity
import app.cash.turbine.test
import com.searchapk.app.core.AnswerEvent
import com.searchapk.app.core.AskRequest
import com.searchapk.app.core.AuthRepository
import com.searchapk.app.core.AuthState
import com.searchapk.app.core.Credential
import com.searchapk.app.core.Provider
import com.searchapk.app.core.Source
import com.searchapk.app.core.DiscoverTopic
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.Focus
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.Session
import com.searchapk.app.core.Turn
import com.searchapk.app.data.language.PORTUGUESE
import com.searchapk.app.data.language.PORTUGUESE_LEAD
import com.searchapk.app.data.language.PORTUGUESE_RELATED_RULE
import com.searchapk.app.data.language.PORTUGUESE_RULE
import java.io.IOException
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.BufferedSink
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class ApiExaBackendTest {

    private lateinit var server: MockWebServer
    private lateinit var auth: FakeAuth

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        auth = FakeAuth()
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun discoverBodyThatIsNotExaJsonIsAnError() = runTest {
        for (body in listOf("<html><body>Sign in to the Wi-Fi</body></html>", """{"requestId":"r"}""")) {
            server.enqueue(MockResponse.Builder().setHeader("Content-Type", "text/html").body(body).build())
            val error = runCatching { backend().discover(DiscoverTopic.TOP) }.exceptionOrNull() as SearchException
            assertEquals(SearchException.Kind.SERVER, error.kind)
        }
    }

    @Test
    fun discoverWithAnEmptyResultsArrayIsAnEmptyFeed() = runTest {
        server.enqueue(jsonResponse("""{"requestId":"r","results":[]}"""))
        assertTrue(backend().discover(DiscoverTopic.TOP).isEmpty())
    }

    @Test
    fun streamsCitationsTextAndIgnoresCostInOrder() = runTest {
        val body = buildString {
            append(": keep-alive\n\n")
            append(sseData(citationsChunk(citationExa, citationLongDoc)))
            append(sseData(textChunk("Exa is ")))
            append(sseData("""{"costDollars":{"totalDollars":0.003},"requestId":"r1"}"""))
            append(sseData("""{"unexpected":{"unknown":true}}"""))
            append(sseData("""{"choices":[{"index":0,"delta":{"role":"assistant"},"finish_reason":null}]}"""))
            append(sseData(textChunk("great.")))
            append(sseData("[DONE]"))
        }
        server.enqueue(sseResponse(body))
        server.enqueue(errorResponse(500))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            val sources = awaitItem() as AnswerEvent.Sources
            assertEquals(listOf("https://exa.ai", "https://docs.exa.ai"), sources.sources.map { it.url })
            assertEquals("A search engine for AI.", sources.sources[0].snippet)
            assertEquals("Exa", sources.sources[0].title)
            assertEquals("https://exa.ai/favicon.ico", sources.sources[0].favicon)
            assertEquals("2026-11-20T00:00:00.000Z", sources.sources[0].publishedDate)
            assertEquals(300, sources.sources[1].snippet?.length)
            assertEquals(AnswerEvent.Status("Reading 2 sources"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("Exa is "), awaitItem())
            assertEquals(AnswerEvent.TextDelta("great."), awaitItem())
            awaitComplete()
        }
    }

    @Test
    fun citationsAfterTextDoNotEmitAReadingStatus() = runTest {
        server.enqueue(sseResponse(sseData(textChunk("Hello"), citationsChunk(citationExa))))
        server.enqueue(errorResponse(500))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("Hello"), awaitItem())
            val sources = awaitItem() as AnswerEvent.Sources
            assertEquals("https://exa.ai", sources.sources.single().url)
            awaitComplete()
        }
    }

    @Test
    fun sseEventSplitAcrossChunksParses() = runTest {
        val body = sseData(textChunk("split across chunks"), citationsChunk(citationExa)) + sseData("[DONE]")
        server.enqueue(
            MockResponse.Builder()
                .setHeader("Content-Type", "text/event-stream")
                .chunkedBody(body, 7)
                .build(),
        )
        server.enqueue(errorResponse(500))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("split across chunks"), awaitItem())
            awaitItem() as AnswerEvent.Sources
            awaitComplete()
        }
    }

    @Test
    fun inStreamErrorChunkFailsWithMappedKind() = runTest {
        server.enqueue(
            sseResponse(
                sseData(textChunk("partial")) +
                    sseData("""{"tag":"ERROR","payload":{"error":{"code":429,"message":"Slow down"},"requestId":"r"}}"""),
            ),
        )

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("partial"), awaitItem())
            val failure = awaitError() as SearchException
            assertEquals(SearchException.Kind.RATE_LIMITED, failure.kind)
            assertEquals("Exa couldn't finish this answer: Slow down.", failure.message)
        }
        assertEquals(1, server.requestCount)
    }
    @Test
    fun inStreamErrorWithoutUpstreamMessageIsACompleteSentence() = runTest {
        server.enqueue(
            sseResponse(sseData("""{"tag":"ERROR","payload":{"error":{"code":400,"message":"  "},"requestId":"r"}}""")),
        )

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            val failure = awaitError() as SearchException
            assertEquals(SearchException.Kind.UNKNOWN, failure.kind)
            assertEquals("Exa couldn't finish this answer.", failure.message)
        }
    }

    @Test
    fun unauthorizedWithAnUnchangedKeyFailsWithoutResending() = runTest {
        server.enqueue(errorResponse(401, invalidKeyBody))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            val failure = awaitError() as SearchException
            assertEquals(SearchException.Kind.UNAUTHORIZED, failure.kind)
            assertEquals("Your Exa API key was rejected. Check it in Settings.", failure.message)
        }

        assertEquals(listOf(false, true), auth.calls)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun unauthorizedTwiceFailsAfterOneRetryWithAChangedKey() = runTest {
        auth.refreshed = Credential.ApiKey(Provider.EXA, "refreshed-key")
        server.enqueue(errorResponse(401, invalidKeyBody))
        server.enqueue(errorResponse(401, invalidKeyBody))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            val failure = awaitError() as SearchException
            assertEquals(SearchException.Kind.UNAUTHORIZED, failure.kind)
        }

        assertEquals(listOf(false, true), auth.calls)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun unauthorizedOnceRetriesWithRefreshedCredential() = runTest {
        auth.refreshed = Credential.ApiKey(Provider.EXA, "refreshed-key")
        server.enqueue(errorResponse(401, invalidKeyBody))
        server.enqueue(sseResponse(sseData(textChunk("recovered"))))
        server.enqueue(errorResponse(500))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("recovered"), awaitItem())
            awaitComplete()
        }

        assertEquals(listOf(false, true), auth.calls.take(2))
        assertEquals(3, server.requestCount) // two answer attempts plus the related call
        assertEquals("test-key", server.takeRequest().headers["x-api-key"])
        assertEquals("refreshed-key", server.takeRequest().headers["x-api-key"])
        server.takeRequest() // the related call
    }

    @Test
    fun anAnswerKeepsTheExaKeyAfterTheUserSwitchesProvider() = runTest {
        auth.refreshed = Credential.ApiKey(Provider.EXA, "refreshed-key")
        val replies = ConcurrentLinkedQueue(
            listOf(errorResponse(401, invalidKeyBody), sseResponse(sseData(textChunk("recovered"))), errorResponse(500)),
        )
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                // The user makes another provider active while the first request is out.
                runBlocking { auth.switchTo(Provider.BRAVE) }
                return replies.poll() ?: errorResponse(500)
            }
        }

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("recovered"), awaitItem())
            awaitComplete()
        }

        // The refused answer, its retry, then the related call: all with Exa's key.
        assertEquals(Provider.BRAVE, auth.active)
        assertEquals(listOf("test-key", "refreshed-key", "refreshed-key"), List(server.requestCount) { server.takeRequest().headers["x-api-key"] })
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
            server.enqueue(errorResponse(code, """{"requestId":"r","error":"boom","tag":"ERROR"}"""))
            backend().ask(askRequest()).test {
                assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
                val failure = awaitError() as SearchException
                assertEquals(kind, failure.kind)
            }
        }
    }

    @Test
    fun unexpectedHttpErrorCarriesServerText() = runTest {
        server.enqueue(errorResponse(400, """{"requestId":"r","error":"Query is too weird","tag":"BAD_REQUEST"}"""))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            val failure = awaitError() as SearchException
            assertEquals(SearchException.Kind.UNKNOWN, failure.kind)
            assertEquals("Query is too weird", failure.message)
        }
    }

    @Test
    fun answerRequestCarriesModeModelAndApiKeyHeader() = runTest {
        val expected = linkedMapOf(
            SearchMode.FAST to "exa-fast",
            SearchMode.SEARCH to "exa",
            SearchMode.PRO to "exa-pro",
            SearchMode.RESEARCH to "exa-research",
        )
        for ((mode, model) in expected) {
            server.enqueue(sseResponse(sseData(textChunk("ok"))))
            server.enqueue(errorResponse(500))

            backend().ask(askRequest(mode = mode)).test {
                assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
                assertEquals(AnswerEvent.TextDelta("ok"), awaitItem())
                awaitComplete()
            }

            val answer = server.takeRequest()
            assertEquals("/answer", answer.url.encodedPath)
            assertEquals("test-key", answer.headers["x-api-key"])
            assertEquals("text/event-stream", answer.headers["Accept"])
            val body = answer.bodyJson()
            assertEquals(model, body.getString("model"))
            assertTrue(body.getBoolean("stream"))
            assertEquals("What is Exa?", body.getString("query"))
            assertFalse(body.has("userLocation"))
            val prompt = body.getString("systemPrompt")
            assertTrue(prompt.substringBefore("Answer in clear Markdown").contains(PORTUGUESE_NAME))
            assertTrue(prompt.endsWith(PORTUGUESE_RULE))
            server.takeRequest() // the follow-up-questions call
        }
    }

    @Test
    fun focusAddsOnlyTheMatchingSourcePreference() = runTest {
        server.enqueue(sseResponse(sseData(textChunk("ok"))))
        server.enqueue(errorResponse(500))
        backend().ask(askRequest(focus = Focus.ACADEMIC)).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("ok"), awaitItem())
            awaitComplete()
        }
        val academic = server.takeRequest().bodyJson().getString("systemPrompt")
        assertTrue(academic.contains("peer-reviewed papers"))
        server.takeRequest()

        server.enqueue(sseResponse(sseData(textChunk("ok"))))
        server.enqueue(errorResponse(500))
        backend().ask(askRequest(focus = Focus.WEB)).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("ok"), awaitItem())
            awaitComplete()
        }
        val web = server.takeRequest().bodyJson().getString("systemPrompt")
        assertFalse(web.contains("peer-reviewed papers"))
        assertFalse(web.contains("Prefer "))
    }

    @Test
    fun followUpQueryOpensWithTheLatestQuestionAndReplaysRecentTurnsAfterIt() = runTest {
        val longAnswer = "a".repeat(900)
        val history = listOf(
            turn(1, "question one", "answer one"),
            turn(2, "question two", "answer two"),
            turn(3, "question three", longAnswer),
            turn(4, "question four", "answer four"),
        )
        server.enqueue(sseResponse(sseData(textChunk("ok"))))
        server.enqueue(errorResponse(500))

        backend().ask(askRequest(history = history)).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("ok"), awaitItem())
            awaitComplete()
        }

        val query = server.takeRequest().bodyJson().getString("query")
        assertTrue(query.startsWith("What is Exa?\n"))
        assertFalse(query.contains("question one"))
        val positions = listOf("question two", "question three", "question four").map(query::indexOf)
        assertTrue(positions.all { it > 0 })
        assertEquals(positions.sorted(), positions)
        val truncated = query
            .substringAfter("Q: question three")
            .substringAfter("A: ")
            .substringBefore("\n\n")
        assertEquals(501, truncated.length)
        assertTrue(truncated.startsWith("a".repeat(500)))
        // The query is also what Exa searches with: the language is named in the system prompt only.
        assertFalse(query.contains("Portuguese"))

        // The follow-up-questions call gets the topic from the earlier questions, not their answers.
        val related = server.takeRequest().bodyJson().getString("query")
        assertTrue(related.startsWith("What is Exa?\n"))
        assertTrue(related.contains("question four"))
        assertFalse(related.contains("answer four"))
    }

    @Test
    fun followUpQueryStaysWithinTheLengthLimitWithLongHistory() = runTest {
        val history = (1..3).map { turn(it, "question $it " + "q".repeat(1_500), "b".repeat(900)) }
        server.enqueue(sseResponse(sseData(textChunk("ok"))))
        server.enqueue(errorResponse(500))

        backend().ask(askRequest(history = history)).toList()

        val query = server.takeRequest().bodyJson().getString("query")
        assertTrue(query.length <= 4000)
        assertTrue(query.startsWith("What is Exa?\n"))
        assertFalse(query.contains("question 1 "))
        assertTrue(query.contains("question 3 "))
    }

    @Test
    fun secondAttemptOpensTheSystemPromptWithTheLanguageOnce() = runTest {
        server.enqueue(sseResponse(sseData(textChunk("ok"))))
        server.enqueue(errorResponse(500))

        backend().ask(askRequest().copy(languageRetry = true)).toList()

        val prompt = server.takeRequest().bodyJson().getString("systemPrompt")
        assertTrue(prompt.startsWith("$PORTUGUESE_LEAD Answer in clear Markdown."))
        assertTrue(prompt.endsWith(PORTUGUESE_RULE))
        // The retry's lead replaces the first attempt's opening sentence: named at the start and the end only.
        assertEquals(2, prompt.split(PORTUGUESE_NAME).size - 1)
    }

    @Test
    fun anotherProvidersTurnsAreSentAsQuestionsOnly() = runTest {
        val history = listOf(
            turn(1, "brave question", "BRAVE-ANSWER-TEXT", Provider.BRAVE)
                .copy(sources = listOf(Source("https://brave.example", "BRAVE-SOURCE")), related = listOf("BRAVE-RELATED")),
            turn(2, "old question", "UNKNOWN-ANSWER-TEXT", provider = null),
            turn(3, "exa question", "exa answer"),
        )
        server.enqueue(sseResponse(sseData(textChunk("ok"))))
        server.enqueue(errorResponse(500))

        backend().ask(askRequest(history = history)).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("ok"), awaitItem())
            awaitComplete()
        }

        val query = server.takeRequest().bodyJson().getString("query")
        assertEquals(
            "What is Exa?\n\nEarlier in this conversation, for context (oldest first):\n\nQ: brave question\n\n" +
                "Q: old question\n\nQ: exa question\nA: exa answer",
            query,
        )
        server.takeRequest() // the related call
    }

    @Test
    fun relatedQuestionsComeFromASecondAnswerCall() = runTest {
        server.enqueue(sseResponse(sseData(textChunk("answer"))))
        server.enqueue(
            jsonResponse(
                """{"requestId":"r","answer":{"questions":["What is Exa?","How does Exa work?","Who built Exa?"]},"costDollars":{}}""",
            ),
        )

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("answer"), awaitItem())
            assertEquals(
                AnswerEvent.Related(listOf("What is Exa?", "How does Exa work?", "Who built Exa?")),
                awaitItem(),
            )
            awaitComplete()
        }

        val first = server.takeRequest().bodyJson()
        assertTrue(first.getBoolean("stream"))
        val related = server.takeRequest().bodyJson()
        assertEquals("exa-fast", related.getString("model"))
        assertFalse(related.optBoolean("stream", false))
        assertEquals("What is Exa?", related.getString("query"))
        assertTrue(related.getString("systemPrompt").contains("follow-up questions"))
        assertTrue(related.getString("systemPrompt").endsWith(PORTUGUESE_RELATED_RULE))
        val schema = related.getJSONObject("outputSchema")
        assertEquals("object", schema.getString("type"))
        val questions = schema.getJSONObject("properties").getJSONObject("questions")
        assertEquals("array", questions.getString("type"))
        assertTrue(questions.getString("description").contains(PORTUGUESE_NAME))
        assertEquals("string", questions.getJSONObject("items").getString("type"))
        assertTrue(questions.getJSONObject("items").getString("description").contains(PORTUGUESE_NAME))
    }

    @Test
    fun relatedFailureDoesNotFailTheAnswer() = runTest {
        server.enqueue(sseResponse(sseData(textChunk("answer"))))
        server.enqueue(errorResponse(500, """{"requestId":"r","error":"down","tag":"ERROR"}"""))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("answer"), awaitItem())
            awaitComplete()
        }
    }
    @Test
    fun slowRelatedQuestionsDoNotHoldTheAnswerOpen() = runBlocking {
        val relatedStarted = CountDownLatch(1)
        val releaseRelated = CountDownLatch(1)
        server.enqueue(sseResponse(sseData(textChunk("answer"))))
        server.enqueue(relatedResponseWithDelayedBody(relatedStarted, releaseRelated))

        val events = mutableListOf<AnswerEvent>()
        withTimeout(10_000) { backend().ask(askRequest()).collect(events::add) }
        releaseRelated.countDown()
        assertTrue(relatedStarted.await(1, TimeUnit.SECONDS))
        assertEquals(listOf(AnswerEvent.Status("Searching the web"), AnswerEvent.TextDelta("answer")), events)
    }

    @Test
    fun relatedWithEmptyQuestionsEmitsNothing() = runTest {
        server.enqueue(sseResponse(sseData(textChunk("answer"))))
        server.enqueue(jsonResponse("""{"requestId":"r","answer":{"questions":[]},"costDollars":{}}"""))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("answer"), awaitItem())
            awaitComplete()
        }
    }

    @Test
    fun emptyAnswerFailsInsteadOfCompleting() = runTest {
        server.enqueue(sseResponse(sseData(citationsChunk(citationExa))))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            awaitItem() as AnswerEvent.Sources
            assertEquals(AnswerEvent.Status("Reading 1 sources"), awaitItem())
            val failure = awaitError() as SearchException
            assertEquals(SearchException.Kind.SERVER, failure.kind)
            assertEquals("Exa didn't return an answer. Try again.", failure.message)
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun doneMarkerEndsTheAnswerWithoutWaitingForEof() = runBlocking {
        val release = CountDownLatch(1)
        server.enqueue(sseResponse(object : MockResponseBody {
            override val contentLength: Long = -1
            override fun writeTo(sink: BufferedSink) {
                try {
                    sink.writeUtf8(sseData(textChunk("answer"), "[DONE]"))
                    sink.flush()
                    release.await(5, TimeUnit.SECONDS)
                } catch (_: IOException) {
                    // Done closes the stream's body without requiring EOF.
                }
            }
        }))
        server.enqueue(errorResponse(500))

        val events = withTimeout(5_000) { backend().ask(askRequest()).toList() }
        release.countDown()
        assertEquals(listOf(AnswerEvent.Status("Searching the web"), AnswerEvent.TextDelta("answer")), events)
    }


    @Test
    fun discoverRequestsRecentNewsAndMapsNewestFirst() = runTest {
        server.enqueue(
            jsonResponse(
                """
                {"requestId":"r","results":[
                  {"title":"Older story","url":"https://news.example/older","publishedDate":"2026-11-18T10:00:00.000Z","summary":"Older summary","image":"https://img.example/1.jpg","favicon":"https://news.example/favicon.ico"},
                  {"title":"Newest story","url":"https://news.example/newest","publishedDate":"2026-11-21T09:00:00.000Z","summary":"Newest summary"},
                  {"title":"   ","url":"https://news.example/blank","publishedDate":"2026-11-22T09:00:00.000Z"},
                  {"url":"https://news.example/no-title","publishedDate":"2026-11-22T09:00:00.000Z"}
                ]}
                """.trimIndent(),
            ),
        )

        val items = backend().discover(DiscoverTopic.TECH)

        assertEquals(listOf("Newest story", "Older story"), items.map { it.title })
        assertEquals("Newest story", items[0].title)
        assertEquals("https://news.example/newest", items[0].url)
        assertEquals("Newest summary", items[0].summary)
        assertEquals("Older summary", items[1].summary)
        assertEquals("https://img.example/1.jpg", items[1].image)
        assertEquals("https://news.example/favicon.ico", items[1].favicon)

        val recorded = server.takeRequest()
        assertEquals("/search", recorded.url.encodedPath)
        assertEquals("test-key", recorded.headers["x-api-key"])
        assertEquals("application/json", recorded.headers["Accept"])
        val body = recorded.bodyJson()
        assertEquals("news", body.getString("category"))
        assertEquals(20, body.getInt("numResults"))
        assertTrue(body.getString("query").isNotBlank())
        assertTrue(body.getJSONObject("contents").has("summary"))
        val start = Instant.parse(body.getString("startPublishedDate"))
        val now = Instant.now()
        assertTrue(start.isBefore(now))
        assertTrue(start.isAfter(now.minus(4, ChronoUnit.DAYS)))
    }

    @Test
    fun discoverWithoutTitleIsEmptyList() = runTest {
        server.enqueue(
            jsonResponse(
                """{"requestId":"r","results":[{"url":"https://news.example/no-title"},{"title":"","url":"https://news.example/blank"}]}""",
            ),
        )

        assertTrue(backend().discover(DiscoverTopic.TOP).isEmpty())
    }

    @Test
    fun bearerCredentialFailsWithoutNetwork() = runTest {
        auth.current = Credential.Bearer(Provider.EXA, "oauth-token")

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            val failure = awaitError() as SearchException
            assertEquals(SearchException.Kind.UNAUTHORIZED, failure.kind)
        }
        assertEquals(0, server.requestCount)

        try {
            backend().discover(DiscoverTopic.TOP)
            fail("expected SearchException")
        } catch (error: SearchException) {
            assertEquals(SearchException.Kind.UNAUTHORIZED, error.kind)
        }
    }

    @Test
    fun foreignKeyIsRejectedBeforeRetryingAnUnauthorizedRequest() = runTest {
        auth.refreshed = Credential.ApiKey(Provider.BRAVE, "brave-key")
        server.enqueue(errorResponse(401, invalidKeyBody))
        server.enqueue(errorResponse(500))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(SearchException.Kind.UNAUTHORIZED, (awaitError() as SearchException).kind)
        }
        assertEquals(1, server.requestCount)
        assertEquals("test-key", server.takeRequest().headers["x-api-key"])
    }

    @Test
    fun switchingProviderBeforeRelatedQuestionsKeepsTextAndStopsTheTurn() = runTest {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            chain.proceed(chain.request()).also { auth.current = Credential.ApiKey(Provider.PARALLEL, "parallel-key") }
        }.build()
        server.enqueue(sseResponse(sseData(textChunk("answer"))))
        server.enqueue(errorResponse(500))

        backend(client).ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("answer"), awaitItem())
            assertEquals(SearchException.Kind.UNAUTHORIZED, (awaitError() as SearchException).kind)
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun cancellingMidStreamCancelsRequest() = runBlocking {
        val release = CountDownLatch(1)
        val first = sseData(textChunk("partial"))
        val rest = sseData(textChunk("never"))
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

    private fun RecordedRequest.bodyJson(): JSONObject = JSONObject(requireNotNull(body).utf8())

    private fun backend(client: OkHttpClient = OkHttpClient()): ApiExaBackend =
        ApiExaBackend(
            http = client,
            json = Json {
                ignoreUnknownKeys = true
                explicitNulls = false
            },
            auth = auth,
            baseUrl = server.url("/").toString(),
        )

    private fun askRequest(
        mode: SearchMode = SearchMode.SEARCH,
        focus: Focus = Focus.WEB,
        history: List<Turn> = emptyList(),
    ) = AskRequest("What is Exa?", history, mode, focus, Provider.EXA, PORTUGUESE)

    private fun turn(index: Int, query: String, answer: String, provider: Provider? = Provider.EXA) = Turn(
        id = "turn-$index",
        query = query,
        mode = SearchMode.SEARCH,
        focus = Focus.WEB,
        createdAt = index.toLong(),
        answer = answer,
        provider = provider,
    )

    private fun sseData(vararg payloads: String): String = buildString {
        for (payload in payloads) append("data: ").append(payload).append("\n\n")
    }

    private fun textChunk(text: String): String =
        """{"choices":[{"index":0,"delta":{"role":"assistant","content":${JSONObject.quote(text)}},"finish_reason":null}]}"""

    private fun citationsChunk(vararg citations: String): String =
        """{"citations":[${citations.joinToString(",")}]}"""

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
    private fun relatedResponseWithDelayedBody(started: CountDownLatch, release: CountDownLatch): MockResponse =
        MockResponse.Builder()
            .setHeader("Content-Type", "application/json")
            .body(object : MockResponseBody {
                override val contentLength: Long = -1

                override fun writeTo(sink: BufferedSink) {
                    started.countDown()
                    try {
                        release.await(10, TimeUnit.SECONDS)
                        sink.writeUtf8("""{"requestId":"r","answer":{"questions":["Later?"]}}""")
                        sink.flush()
                    } catch (_: IOException) {
                        // A timed-out bonus request is cancelled.
                    }
                }
            })
            .build()

    private fun jsonResponse(body: String, code: Int = 200): MockResponse =
        MockResponse.Builder()
            .code(code)
            .setHeader("Content-Type", "application/json")
            .body(body)
            .build()

    private fun errorResponse(code: Int, body: String = """{"requestId":"r","error":"boom","tag":"ERROR"}"""): MockResponse =
        jsonResponse(body, code)

    /**
     * [current] stands for Exa's stored credential, of whatever shape a test puts there, and a forced
     * refresh replaces it with [refreshed]; another provider's key answers once [switchTo] makes that
     * provider active.
     */
    private class FakeAuth(
        var current: Credential? = Credential.ApiKey(Provider.EXA, "test-key"),
        var refreshed: Credential? = null,
    ) : AuthRepository {
        val calls = mutableListOf<Boolean>()
        @Volatile var active = Provider.EXA
            private set
        override val state: StateFlow<AuthState> = MutableStateFlow(AuthState.SignedOut)

        override suspend fun signInWithAccount(provider: Provider, activity: Activity): Session.Account = error("unused")

        override suspend fun signInWithApiKey(provider: Provider, key: String): Session.ApiKey = error("unused")

        override suspend fun switchTo(provider: Provider) {
            active = provider
        }

        override suspend fun signOut(provider: Provider) = Unit

        override suspend fun credential(forceRefresh: Boolean): Credential = credential(active, forceRefresh)

        override suspend fun credential(provider: Provider, forceRefresh: Boolean): Credential {
            if (provider != Provider.EXA) return Credential.ApiKey(provider, "other-key")
            calls += forceRefresh
            if (forceRefresh && refreshed != null) current = refreshed
            return current ?: throw SearchException(SearchException.Kind.UNAUTHORIZED, "Signed out")
        }

        override suspend fun credential(rejected: Credential): Credential = credential(rejected.provider, forceRefresh = true)
    }

    private companion object {
        /** The answer language as the request names it. */
        private const val PORTUGUESE_NAME = "Portuguese (português, pt)"

        private const val invalidKeyBody =
            """{"requestId":"r","error":"Invalid API key","tag":"INVALID_API_KEY"}"""

        private const val citationExa =
            """{"title":"Exa","url":"https://exa.ai","favicon":"https://exa.ai/favicon.ico","publishedDate":"2026-11-20T00:00:00.000Z","author":"Exa","text":"A search engine for AI."}"""

        private val citationLongDoc =
            """{"title":"Docs","url":"https://docs.exa.ai","text":"${"x".repeat(400)}"}"""
    }
}
