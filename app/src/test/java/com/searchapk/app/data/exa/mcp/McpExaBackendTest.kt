package com.searchapk.app.data.exa.mcp

import app.cash.turbine.test
import com.searchapk.app.core.AnswerEvent
import com.searchapk.app.core.AskRequest
import com.searchapk.app.core.Credential
import com.searchapk.app.core.Provider
import com.searchapk.app.core.DiscoverTopic
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.Focus
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.Source
import com.searchapk.app.core.Turn
import com.searchapk.app.data.language.LanguageDirective
import com.searchapk.app.data.language.PORTUGUESE
import com.searchapk.app.data.language.PORTUGUESE_LEAD
import com.searchapk.app.data.language.PORTUGUESE_RELATED_RULE
import com.searchapk.app.data.language.PORTUGUESE_RULE
import com.searchapk.app.data.language.answerIn
import com.searchapk.app.core.TurnStatus
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.putJsonObject
import mockwebserver3.MockResponse
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpExaBackendTest {
    private val server = FakeMcpServer()
    private val auth = FakeAuth()
    private val clock = Clock.fixed(Instant.parse("2026-11-21T23:30:00Z"), ZoneOffset.UTC)
    private val question = AskRequest("How do lithium-ion batteries degrade over time?", emptyList(), SearchMode.SEARCH, Focus.WEB, Provider.EXA, PORTUGUESE)

    private fun backend() = McpExaBackend(
        OkHttpClient(),
        testJson,
        server.endpoint,
        bearerTokens(auth),
        statusInterval = 50.milliseconds,
        pollInterval = 10.milliseconds,
        clock = clock,
    )

    private fun scriptSearch() = server.onTool(WEB_SEARCH, { server.result(it, McpFixtures.WEB_SEARCH_RESULT) })

    private fun scriptAgentCompletesAfterOnePoll() = server.onTool(
        AGENT_RUN,
        { rpc ->
            val notifications = testJson.parseToJsonElement(McpFixtures.AGENT_PROGRESS_NOTIFICATIONS).asArray!!.map { it.toString() }
            server.result(rpc, McpFixtures.AGENT_RUNNING_RESULT, notifications)
        },
        { server.result(it, McpFixtures.AGENT_COMPLETED_RESULT) },
    )

    @After
    fun tearDown() = server.close()

    /** Answers every advanced search with a tool result whose text block is [text]. */
    private fun advancedSearchAnswers(text: String) {
        server.intercept = { rpc ->
            if (rpc.toolName == ADVANCED_SEARCH) server.result(rpc, """{"content":[{"type":"text","text":${JsonPrimitive(text)}}]}""") else null
        }
    }

    @Test
    fun advancedSearchTextThatIsNotExaJsonIsAnError() = runTest {
        for (text in listOf("<html><body>Sign in to the Wi-Fi</body></html>", """{"requestId":"r"}""")) {
            advancedSearchAnswers(text)
            val error = runCatching { backend().discover(DiscoverTopic.TOP) }.exceptionOrNull() as SearchException
            assertEquals(SearchException.Kind.SERVER, error.kind)
        }
    }

    @Test
    fun advancedSearchWithNoResultsIsAnEmptyFeed() = runTest {
        for (text in listOf("""{"requestId":"r","results":[]}""", "No search results found.\nPlease try a different query or adjust your filters.")) {
            advancedSearchAnswers(text)
            assertTrue(backend().discover(DiscoverTopic.TOP).isEmpty())
        }
    }

    @Test
    fun askSearchesFirstThenWaitsOnTheAgentRunAndEmitsItsAnswer() = runTest {
        scriptSearch()
        scriptAgentCompletesAfterOnePoll()

        val events = backend().ask(question).toList()

        assertEquals(AnswerEvent.Status("Searching the web"), events[0])
        val searchSources = (events[1] as AnswerEvent.Sources).sources
        assertEquals(4, searchSources.size)
        assertEquals(AnswerEvent.Status("Reading 4 sources"), events[2])
        // The Agent's progress notifications ("… 2 sources …") move the status line.
        assertTrue(events.contains(AnswerEvent.Status("Reading 2 sources")))

        val tail = events.dropWhile { it !is AnswerEvent.Sources || it.sources == searchSources }
        val agentSources = (tail.first() as AnswerEvent.Sources).sources
        assertEquals(
            listOf(
                "https://pubs.rsc.org/cp/article/23/14/8200/720730/Lithium-ion-battery-degradation-what-you-need-to",
                "https://faraday.ac.uk/wp-content/uploads/2021/04/Faraday_Insights_10_web_FINAL.pdf",
                "https://batteryuniversity.com/article/bu-808-how-to-prolong-lithium-based-batteries",
            ),
            agentSources.map { it.url },
        )
        // A cited page that the search also found keeps the search's date, author and snippet.
        assertEquals("2021-03-22T04:35:52.000Z", agentSources[0].publishedDate)
        assertNotNull(agentSources[0].snippet)
        assertNull(agentSources[2].publishedDate)

        val text = tail.drop(1).takeWhile { it is AnswerEvent.TextDelta }.map { (it as AnswerEvent.TextDelta).text }
        assertEquals(5, text.size)
        assertEquals(
            "Lithium-ion batteries degrade through a few coupled mechanisms [1].\n\n## Main mechanisms\n\n" +
                "- **SEI growth** consumes cyclable lithium [1][2].\n- **Lithium plating** at low temperature or fast charge [1].\n\n" +
                "## What speeds it up\n\nHeat, high state of charge and fast charging [3].",
            text.joinToString(""),
        )
        assertEquals(
            AnswerEvent.Related(
                listOf(
                    "How can I slow down battery degradation on my phone?",
                    "What is lithium plating and why is it dangerous?",
                    "Do solid-state batteries degrade less?",
                ),
            ),
            events.last(),
        )

        val (create, resume) = server.toolCalls(AGENT_RUN)
        val createArgs = create.arguments!!
        assertEquals("How do lithium-ion batteries degrade over time?\n\n${LanguageDirective.reminder(question)}", createArgs["query"].asString)
        assertEquals("low", createArgs["effort"].asString)
        assertEquals(setOf("answer", "sources", "relatedQuestions"), createArgs["outputSchema"]!!.jsonObject["properties"]!!.jsonObject.keys)
        val properties = createArgs["outputSchema"]!!.jsonObject["properties"]!!.jsonObject
        assertTrue(properties["answer"].toString().contains("written in Portuguese (português, pt) unless"))
        assertTrue(properties["relatedQuestions"].toString().contains("written in Portuguese (português, pt)."))
        assertNotNull(create.params!!["_meta"].asObject!!["progressToken"])
        assertEquals(mapOf("runId" to "agent_run_01kfx3q9d2e8v7w6t5s4r3p2n1"), resume.arguments!!.mapValues { it.value.asString })
    }

    @Test
    fun aRunWithNoUsableSourcesReplacesTheSearchResults() = runTest {
        scriptSearch()
        val run = """{"status":"completed","id":"agent_run_1","output":{"structured":{"answer":"X [1]","sources":[{"url":"javascript:alert(1)"}]}}}"""
        server.onTool(AGENT_RUN, { server.result(it, """{"content":[{"type":"text","text":"done"}],"structuredContent":$run}""") })

        val events = backend().ask(question).toList()

        assertEquals(4, (events.first { it is AnswerEvent.Sources } as AnswerEvent.Sources).sources.size)
        // The answer's [1] must not point at an unrelated search result.
        assertEquals(AnswerEvent.Sources(emptyList()), events.last { it is AnswerEvent.Sources })
        assertEquals("X [1]", events.filterIsInstance<AnswerEvent.TextDelta>().joinToString("") { it.text })
    }

    @Test
    fun handshakeOpensOneSessionAndReusesItsHeaders() = runTest {
        scriptSearch()
        scriptAgentCompletesAfterOnePoll()
        val backend = backend()

        backend.ask(question).toList()
        backend.ask(question).toList()

        val initialize = server.calls("initialize").single().params!!
        assertEquals("searchapk", initialize["clientInfo"].asObject?.get("name").asString)
        assertEquals("2025-11-25", initialize["protocolVersion"].asString)
        assertEquals(1, server.calls("notifications/initialized").size)
        assertEquals(1, server.calls("tools/list").size)
        server.received.drop(1).forEach { rpc ->
            assertEquals("session-1", rpc.headers["Mcp-Session-Id"])
            // The server answered initialize with 2025-06-18; later requests use the negotiated version.
            assertEquals("2025-06-18", rpc.headers["MCP-Protocol-Version"])
        }
        server.received.forEach { assertEquals("Bearer token-1", it.headers["Authorization"]) }
        assertTrue(server.received.all { it.headers["Accept"] == "application/json, text/event-stream" })
    }

    @Test
    fun plainJsonRepliesWorkLikeSse() = runTest {
        server.jsonReplies = true
        scriptSearch()
        scriptAgentCompletesAfterOnePoll()

        val events = backend().ask(question).toList()

        assertEquals(4, (events[1] as AnswerEvent.Sources).sources.size)
        assertTrue(events.last() is AnswerEvent.Related)
    }

    @Test
    fun sseReplyIsPickedByIdAmongOtherEvents() = runTest {
        server.intercept = { rpc ->
            if (rpc.method == "tools/list") {
                val events = listOf(
                    """{"jsonrpc":"2.0","method":"notifications/tools/list_changed"}""",
                    """{"result":{"tools":[]},"jsonrpc":"2.0","id":999}""",
                    """{"result":${McpFixtures.TOOLS_LIST_OAUTH_RESULT},"jsonrpc":"2.0","id":${rpc.id}}""",
                ).joinToString("") { "event: message\nid: 1\ndata: $it\n\n" }
                MockResponse.Builder().setHeader("Content-Type", "text/event-stream").body(": keep-alive\n\n$events").build()
            } else {
                null
            }
        }
        scriptSearch()
        scriptAgentCompletesAfterOnePoll()

        assertTrue(backend().ask(question).toList().last() is AnswerEvent.Related)
    }

    @Test
    fun followUpCarriesTheConversationIntoSearchAndAgent() = runTest {
        scriptSearch()
        scriptAgentCompletesAfterOnePoll()
        val earlier = Turn(
            id = "t1",
            query = "Who is the CEO of OpenAI?",
            mode = SearchMode.SEARCH,
            focus = Focus.WEB,
            createdAt = 0,
            answer = "Sam Altman is the CEO of OpenAI [1]. " + "He co-founded the company in 2015. ".repeat(30),
            sources = listOf(Source("https://example.org", "Profile")),
            status = TurnStatus.COMPLETE,
            provider = Provider.EXA,
        )

        val followUp = AskRequest("How old is he?", listOf(earlier), SearchMode.FAST, Focus.NEWS, Provider.EXA, PORTUGUESE)
        backend().ask(followUp).toList()

        // The words of the query decide the language of the pages, so the earlier question stays out of it.
        val search = server.toolCalls(WEB_SEARCH).single().arguments!!
        assertEquals("How old is he?", search["query"].asString)
        assertTrue(search["objective"].asString!!.contains("\"Who is the CEO of OpenAI?\""))
        assertTrue(search["objective"].asString!!.contains(PORTUGUESE_PAGES))
        // Without an objective the previous question in the query is all that resolves "he".
        val bare = Requests.webSearch(followUp, tool(WEB_SEARCH, "query", "numResults"))
        assertEquals("Who is the CEO of OpenAI? How old is he?", bare["query"].asString)
        assertFalse(bare.containsKey("objective"))
        val agent = server.toolCalls(AGENT_RUN).first().arguments!!
        val query = agent["query"].asString!!
        assertTrue(query.startsWith("Conversation so far (oldest first):\nUser: Who is the CEO of OpenAI?\nAssistant: Sam Altman is the CEO of OpenAI."))
        assertTrue(query.endsWith("…\n\nFollow-up question: How old is he?\n\n${LanguageDirective.reminder(followUp)}"))
        assertEquals("minimal", agent["effort"].asString)
        assertTrue(agent["systemPrompt"].asString!!.contains("recent reporting"))
        assertTrue(agent["systemPrompt"].asString!!.endsWith("$PORTUGUESE_RULE $PORTUGUESE_RELATED_RULE"))
    }

    @Test
    fun objectiveNamesThePageLanguageWithinTheToolsLimit() {
        val search = tool(WEB_SEARCH, "query", "numResults", "objective")
        val turns = List(5) { Turn(id = "t$it", query = "earlier question $it ".repeat(50), mode = SearchMode.SEARCH, focus = Focus.WEB, createdAt = 0) }
        val long = AskRequest("pasted text ".repeat(500), turns, SearchMode.SEARCH, Focus.CODE, Provider.EXA, PORTUGUESE)

        val objective = Requests.webSearch(long, search)["objective"].asString!!

        // The tool's schema rejects an objective above 4096 characters.
        assertTrue(objective.length <= 4_096)
        assertTrue(objective.contains("earlier question 4"))
        assertTrue(objective.contains(PORTUGUESE_PAGES))
        // An English question already gets English pages only.
        val english = Requests.webSearch(question.copy(language = answerIn("en")), search)["objective"].asString!!
        assertFalse(english.contains("Prefer pages written in"))
    }

    @Test
    fun followUpKeepsLiteralMarkersAndNumericLinks() {
        val earlier = Turn(
            id = "cited", query = "Example?", mode = SearchMode.SEARCH, focus = Focus.WEB, createdAt = 0,
            answer = "Fact [1]. items[0] `items[1]` [1](https://example.org) [2]\n\n~~~\nitems[1]\n~~~",
            sources = listOf(Source("https://example.org", "Example")),
            provider = Provider.EXA,
        )
        val unsourced = earlier.copy(id = "unsourced", answer = "Keep [1].", sources = emptyList())
        val query = Requests.agentQuery(question.copy(history = listOf(earlier, unsourced)))

        assertTrue(query.contains("Assistant: Fact. items[0] `items[1]` [1](https://example.org) [2] ~~~ items[1] ~~~\n"))
        assertTrue(query.contains("Assistant: Keep [1].\n"))
    }

    @Test
    fun anotherProvidersTurnsAreSentAsQuestionsOnly() {
        fun turn(id: String, query: String, answer: String, provider: Provider?) = Turn(
            id = id, query = query, mode = SearchMode.SEARCH, focus = Focus.WEB, createdAt = 0, answer = answer,
            sources = listOf(Source("https://example.org", "SOURCE-$id")), related = listOf("RELATED-$id"), provider = provider,
        )
        val history = listOf(
            turn("parallel", "parallel question", "PARALLEL-ANSWER-TEXT", Provider.PARALLEL),
            turn("old", "old question", "UNKNOWN-ANSWER-TEXT", null),
            turn("exa", "exa question", "exa answer", Provider.EXA),
        )

        val query = Requests.agentQuery(question.copy(query = "What next?", history = history))

        assertEquals(
            "Conversation so far (oldest first):\nUser: parallel question\nUser: old question\nUser: exa question\n" +
                "Assistant: exa answer\n\nFollow-up question: What next?\n\n${LanguageDirective.reminder(question)}",
            query,
        )
    }

    @Test
    fun agentWithoutSystemPromptGetsTheLanguageRuleOnceAndTheReminder() = runTest {
        server.toolsList = McpFixtures.TOOLS_LIST_OAUTH_RESULT.replace("\"systemPrompt\":", "\"removedPrompt\":")
        scriptSearch()
        scriptAgentCompletesAfterOnePoll()

        backend().ask(question).toList()

        val agent = server.toolCalls(AGENT_RUN).first().arguments!!
        assertFalse(agent.containsKey("systemPrompt"))
        assertEquals(
            "$PORTUGUESE_RULE $PORTUGUESE_RELATED_RULE\n\n${question.query}\n\n${LanguageDirective.reminder(question)}",
            agent["query"].asString,
        )
    }

    @Test
    fun secondAttemptOpensWithTheLanguageToo() {
        val retry = question.copy(languageRetry = true)

        assertFalse(Requests.systemPrompt(question).contains(PORTUGUESE_LEAD))
        assertTrue(Requests.systemPrompt(retry).startsWith("$PORTUGUESE_LEAD You are the answer engine of a search app."))
        assertTrue(Requests.systemPrompt(retry).endsWith("$PORTUGUESE_RULE $PORTUGUESE_RELATED_RULE"))
        // Without `systemPrompt` the lead opens the query, ahead of the full rule; the reminder still closes it.
        assertEquals(
            "$PORTUGUESE_LEAD\n\n$PORTUGUESE_RULE $PORTUGUESE_RELATED_RULE\n\n${question.query}\n\n${LanguageDirective.reminder(retry)}",
            Requests.agentRun(retry, tool(AGENT_RUN, "query"))["query"].asString,
        )
    }

    @Test
    fun missingAgentFailsAfterTheSourcesWereShown() = runTest {
        server.toolsList = McpFixtures.TOOLS_LIST_KEYLESS_RESULT
        scriptSearch()

        backend().ask(question).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(4, (awaitItem() as AnswerEvent.Sources).sources.size)
            val error = awaitError() as SearchException
            assertEquals(SearchException.Kind.UNAUTHORIZED, error.kind)
            assertEquals("Exa Agent is not available for this account.", error.message)
        }
        assertTrue(server.toolCalls(AGENT_RUN).isEmpty())
    }

    @Test
    fun toolErrorResultBecomesSearchException() = runTest {
        server.onTool(WEB_SEARCH, { server.result(it, McpFixtures.INVALID_KEY_TOOL_RESULT) })

        backend().ask(question).test {
            awaitItem()
            val error = awaitError() as SearchException
            assertEquals(SearchException.Kind.UNAUTHORIZED, error.kind)
            assertEquals("Your Exa session expired. Sign in again.", error.message)
        }
    }

    @Test
    fun keylessRateLimitResultBecomesRateLimited() = runTest {
        val limited = """{"content":[{"type":"text","text":"You've hit Exa's free MCP rate limit."}],"isError":true,"_meta":{"ai.exa/rateLimited":true}}"""
        server.onTool(ADVANCED_SEARCH, { server.result(it, limited) })

        val error = runCatching { backend().discover(DiscoverTopic.TOP) }.exceptionOrNull() as SearchException
        assertEquals(SearchException.Kind.RATE_LIMITED, error.kind)
    }

    @Test
    fun failedAgentRunReportsItsReason() = runTest {
        scriptSearch()
        server.onTool(AGENT_RUN, { server.result(it, McpFixtures.AGENT_FAILED_RESULT) })

        val error = runCatching { backend().ask(question).toList() }.exceptionOrNull() as SearchException
        assertEquals(SearchException.Kind.RATE_LIMITED, error.kind)
        assertEquals("Too many Exa Agent runs are active on your account. Wait for one to finish, then try again.", error.message)
    }

    @Test
    fun jsonRpcErrorBecomesSearchException() = runTest {
        scriptSearch()
        server.onTool(AGENT_RUN, { server.error(it, McpFixtures.UNKNOWN_TOOL_ERROR) })

        val error = runCatching { backend().ask(question).toList() }.exceptionOrNull() as SearchException
        assertEquals(SearchException.Kind.UNKNOWN, error.kind)
        assertEquals("Exa couldn't handle the request: Unknown tool: agent_run.", error.message)
    }

    @Test
    fun unauthorizedRetriesOnceWithARefreshedToken() = runTest {
        server.intercept = { rpc ->
            if (rpc.headers["Authorization"] == "Bearer token-1") {
                MockResponse.Builder().code(401)
                    .setHeader("WWW-Authenticate", "Bearer error=\"invalid_token\"")
                    .setHeader("Content-Type", "application/json")
                    .body(McpFixtures.INVALID_TOKEN_401_BODY)
                    .build()
            } else {
                null
            }
        }
        scriptSearch()
        scriptAgentCompletesAfterOnePoll()

        assertTrue(backend().ask(question).toList().last() is AnswerEvent.Related)
        assertEquals(1, auth.forceRefreshes.count { it })
        assertEquals("Bearer token-2", server.calls("initialize").last().headers["Authorization"])
    }

    @Test
    fun anAnswerKeepsTheExaAccountAfterTheUserSwitchesProvider() = runTest {
        server.intercept = { rpc ->
            when {
                // The user makes another provider active while the search runs.
                rpc.toolName == WEB_SEARCH -> {
                    runBlocking { auth.switchTo(Provider.BRAVE) }
                    null
                }
                // Then Exa refuses the account's token once.
                rpc.toolName == AGENT_RUN && rpc.headers["Authorization"] == "Bearer token-1" ->
                    MockResponse.Builder().code(401)
                        .setHeader("WWW-Authenticate", "Bearer error=\"invalid_token\"")
                        .setHeader("Content-Type", "application/json")
                        .body(McpFixtures.INVALID_TOKEN_401_BODY)
                        .build()
                else -> null
            }
        }
        scriptSearch()
        scriptAgentCompletesAfterOnePoll()

        assertTrue(backend().ask(question).toList().last() is AnswerEvent.Related)
        assertEquals(Provider.BRAVE, auth.active)
        assertEquals(listOf("Bearer token-1", "Bearer token-2"), server.toolCalls(AGENT_RUN).map { it.headers["Authorization"] }.distinct())
        assertEquals(1, auth.forceRefreshes.count { it })
    }

    @Test
    fun unauthorizedTwiceAsksTheUserToSignInAgain() = runTest {
        server.intercept = { MockResponse.Builder().code(401).body(McpFixtures.INVALID_TOKEN_401_BODY).build() }

        val error = runCatching { backend().discover(DiscoverTopic.TECH) }.exceptionOrNull() as SearchException
        assertEquals(SearchException.Kind.UNAUTHORIZED, error.kind)
        assertEquals("Your Exa session expired. Sign in again.", error.message)
        assertEquals(2, server.received.size)
    }

    @Test
    fun expiredSessionIsReopenedOnce() = runTest {
        var expired = true
        server.intercept = { rpc ->
            if (rpc.method == "tools/call" && rpc.headers["Mcp-Session-Id"] == "session-1" && expired) {
                expired = false
                MockResponse.Builder().code(404).body("""{"jsonrpc":"2.0","error":{"code":-32001,"message":"Session not found"},"id":null}""").build()
            } else {
                null
            }
        }
        scriptSearch()
        scriptAgentCompletesAfterOnePoll()

        assertTrue(backend().ask(question).toList().last() is AnswerEvent.Related)
        assertEquals(2, server.calls("initialize").size)
        assertEquals("session-2", server.toolCalls(WEB_SEARCH).last().headers["Mcp-Session-Id"])
    }

    @Test
    fun httpStatusesMapToUserFacingKinds() = runTest {
        for ((code, kind) in listOf(402 to SearchException.Kind.OUT_OF_CREDITS, 429 to SearchException.Kind.RATE_LIMITED, 503 to SearchException.Kind.SERVER)) {
            server.intercept = { MockResponse.Builder().code(code).build() }
            val error = runCatching { backend().discover(DiscoverTopic.TOP) }.exceptionOrNull() as SearchException
            assertEquals(kind, error.kind)
        }
    }

    @Test
    fun unreachableServerIsANetworkError() = runTest {
        val endpoint = server.endpoint
        server.close()
        val backend = McpExaBackend(OkHttpClient(), testJson, endpoint, bearerTokens(auth))

        val error = runCatching { backend.discover(DiscoverTopic.TOP) }.exceptionOrNull() as SearchException
        assertEquals(SearchException.Kind.NETWORK, error.kind)
    }

    @Test
    fun wrongCredentialIsRejectedWithoutCallingTheServer() = runTest {
        for (credential in listOf(Credential.ApiKey(Provider.EXA, "key"), Credential.Bearer(Provider.PARALLEL, "token"))) {
            auth.credential = credential
            val error = runCatching { backend().discover(DiscoverTopic.TOP) }.exceptionOrNull() as SearchException
            assertEquals(SearchException.Kind.UNAUTHORIZED, error.kind)
            assertTrue(server.received.isEmpty())
        }
    }

    @Test
    fun switchingProviderDuringAgentRunStopsBeforeTheNextPoll() = runTest {
        scriptSearch()
        server.onTool(AGENT_RUN, { rpc ->
            auth.credential = Credential.Bearer(Provider.PARALLEL, "parallel-token")
            server.result(rpc, McpFixtures.AGENT_RUNNING_RESULT)
        }, { server.result(it, McpFixtures.AGENT_COMPLETED_RESULT) })

        val error = runCatching { backend().ask(question).toList() }.exceptionOrNull() as SearchException
        assertEquals(SearchException.Kind.UNAUTHORIZED, error.kind)
        assertEquals(1, server.toolCalls(AGENT_RUN).size)
        assertTrue(server.received.all { it.headers["Authorization"] == "Bearer token-1" })
    }

    @Test
    fun cancellingTheCollectorStopsPolling() = runTest {
        scriptSearch()
        server.onTool(
            AGENT_RUN,
            { server.result(it, McpFixtures.AGENT_RUNNING_RESULT) },
            { server.result(it, McpFixtures.AGENT_RUNNING_RESULT) },
            // The third call is still waiting on the server when the user stops.
            { server.result(it, McpFixtures.AGENT_RUNNING_RESULT).newBuilder().headersDelay(30, TimeUnit.SECONDS).build() },
        )
        val events = mutableListOf<AnswerEvent>()
        val job = launch(Dispatchers.Default) { backend().ask(question).collect { events += it } }

        withContext(Dispatchers.Default) {
            withTimeout(5_000) { while (server.toolCalls(AGENT_RUN).size < 3) delay(10) }
            withTimeout(2_000) { job.cancelAndJoin() }
            val calls = server.toolCalls(AGENT_RUN).size
            delay(300)
            assertEquals(calls, server.toolCalls(AGENT_RUN).size)
        }
        assertTrue(job.isCancelled)
        assertFalse(events.any { it is AnswerEvent.TextDelta })
        assertCancelNoticeFor(server.toolCalls(AGENT_RUN)[2])
    }

    @Test
    fun theResearchLimitCancelsTheCallInFlightAndTellsTheServer() = runTest {
        scriptSearch()
        server.onTool(
            AGENT_RUN,
            { server.result(it, McpFixtures.AGENT_RUNNING_RESULT).newBuilder().headersDelay(30, TimeUnit.SECONDS).build() },
        )
        val backend = McpExaBackend(
            OkHttpClient(),
            testJson,
            server.endpoint,
            bearerTokens(auth),
            statusInterval = 50.milliseconds,
            pollInterval = 10.milliseconds,
            researchLimit = 300.milliseconds,
            clock = clock,
        )

        val error = withContext(Dispatchers.Default) {
            withTimeout(5_000) { runCatching { backend.ask(question).toList() }.exceptionOrNull() }
        } as SearchException

        assertEquals(McpErrors.AGENT_TIMEOUT, error.message)
        assertCancelNoticeFor(server.toolCalls(AGENT_RUN).single())
    }

    /** The client sends `notifications/cancelled` for [call] on the same session, without delaying the stop. */
    private suspend fun assertCancelNoticeFor(call: Rpc) {
        val notice = withContext(Dispatchers.Default) {
            withTimeout(2_000) {
                while (server.calls("notifications/cancelled").isEmpty()) delay(10)
                server.calls("notifications/cancelled").single()
            }
        }
        assertNull(notice.id)
        assertEquals(call.id.toString(), (notice.params!!["requestId"] as JsonPrimitive).content)
        assertNotNull(notice.params!!["reason"].asString)
        assertEquals(call.headers["Mcp-Session-Id"], notice.headers["Mcp-Session-Id"])
        assertEquals(call.headers["Authorization"], notice.headers["Authorization"])
    }

    @Test
    fun discoverReturnsFreshArticlesNewestFirst() = runTest {
        server.onTool(ADVANCED_SEARCH, { server.result(it, McpFixtures.ADVANCED_NEWS_RESULT) })

        val items = backend().discover(DiscoverTopic.TECH)

        val call = server.toolCalls(ADVANCED_SEARCH).single()
        assertEquals("web_search_advanced_exa,web_search_exa", "http://mcp.test${call.path}".toHttpUrl().queryParameter("tools"))
        assertEquals("news", call.arguments!!["category"].asString)
        assertEquals("2026-11-19", call.arguments!!["startPublishedDate"].asString)

        // Home and section pages (phys.org/, science.org/news/all-news?…, theverge.com/tech) are not stories.
        assertFalse(items.any { it.url == "https://phys.org/" || it.url == "https://www.theverge.com/tech" })
        // The same BBC story under bbc.com and bbc.co.uk shows once.
        assertEquals(1, items.count { "cwm2jxd8k15mo" in it.url })
        assertEquals(items.map { it.url }.distinct(), items.map { it.url })
        val dates = items.map { Instant.parse(it.publishedDate) }
        assertEquals(dates.sortedDescending(), dates)
        assertTrue(items.size <= 20)
        val bepi = items.single { "d41586-026-03803-8" in it.url }
        assertEquals("BepiColombo finally reaches Mercury after eight-year odyssey", bepi.title)
        assertNotNull(bepi.image)
        assertTrue(bepi.summary!!.startsWith("After an epic eight-year journey"))
    }

    @Test
    fun discoverFallsBackToDatedWebSearchWithoutAdvancedSearch() = runTest {
        server.explicitToolsList = McpFixtures.TOOLS_LIST_KEYLESS_RESULT
        scriptSearch()

        val items = backend().discover(DiscoverTopic.SPORTS)

        val args = server.toolCalls(WEB_SEARCH).single().arguments!!
        assertTrue(args["query"].asString!!.endsWith("published November 21, 2026"))
        assertNotNull(args["objective"])
        assertEquals(4, items.size)
        assertEquals(listOf("2024-04-19T00:00:00.000Z", "2021-03-22T04:35:52.000Z", null, null), items.map { it.publishedDate })
    }
}

private const val PORTUGUESE_PAGES = "Prefer pages written in Portuguese (português, pt)"

/** A tool whose input schema declares [arguments]. */
private fun tool(name: String, vararg arguments: String) =
    McpTool(name, buildJsonObject { putJsonObject("properties") { arguments.forEach { putJsonObject(it) {} } } })
