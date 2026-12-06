package com.searchapk.app.data.exa.mcp

import app.cash.turbine.test
import com.searchapk.app.core.AnswerEvent
import com.searchapk.app.core.AskRequest
import com.searchapk.app.core.DiscoverTopic
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.Focus
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchMode
import com.searchapk.app.data.language.answerIn
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Drives the real client against https://mcp.exa.ai/mcp without credentials (Exa's free,
 * rate-limited keyless access). Runs only with `EXA_LIVE=1`; the app itself always sends the
 * account's bearer token.
 */
class McpLiveTest {
    private val endpoint = "https://mcp.exa.ai/mcp"
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    private val keyless = AccessTokens { null }

    @Before
    fun onlyWhenAskedFor() = assumeTrue("set EXA_LIVE=1 to run", System.getenv("EXA_LIVE") == "1")

    @Test
    fun webSearchResultsParse() = runTest(timeout = 60.seconds) {
        val client = McpClient(http, testJson, endpoint.toHttpUrl(), keyless)
        val tools = client.tools()
        assertTrue(tools.keys.toString(), WEB_SEARCH in tools)

        val request = AskRequest("How do lithium-ion batteries degrade over time?", emptyList(), SearchMode.SEARCH, Focus.WEB, Provider.EXA, answerIn("en"))
        val sources = SearchResults.parseWebSearch(client.callTool(WEB_SEARCH, Requests.webSearch(request, tools[WEB_SEARCH])).text)

        println("live web_search_exa: ${sources.size} sources")
        sources.forEach { println("  ${it.publishedDate ?: "-"}  ${it.domain}  ${it.title.take(70)}") }
        assertTrue(sources.size >= 3)
        assertTrue(sources.all { SearchResults.isWebUrl(it.url) && it.title.isNotBlank() })
        assertTrue(sources.count { it.snippet != null } >= sources.size / 2)
    }

    @Test
    fun discoverFeedIsFreshAndOrdered() = runTest(timeout = 60.seconds) {
        val items = McpExaBackend(http, testJson, endpoint, keyless).discover(DiscoverTopic.TECH)

        println("live discover TECH: ${items.size} items")
        items.forEach { println("  ${it.publishedDate}  ${it.domain}  ${it.title.take(70)}") }
        assertTrue(items.size in 5..20)
        assertEquals(items.size, items.map { SearchResults.normalizeUrl(it.url) }.distinct().size)
        val dates = items.mapNotNull { it.publishedDate?.let(Instant::parse) }
        assertEquals(dates.sortedDescending(), dates)
    }

    @Test
    fun keylessAskShowsSourcesThenNeedsAnAccountForTheAgent() = runTest(timeout = 60.seconds) {
        val backend = McpExaBackend(http, testJson, endpoint, keyless)
        backend.ask(AskRequest("What is the tallest building in Europe?", emptyList(), SearchMode.FAST, Focus.WEB, Provider.EXA, answerIn("en"))).test(timeout = 30.seconds) {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            val sources = (awaitItem() as AnswerEvent.Sources).sources
            println("live ask: ${sources.size} early sources, first ${sources.first().url}")
            val error = awaitError() as SearchException
            println("live ask: ${error.kind} ${error.message}")
            assertEquals("Exa Agent is not available for this account.", error.message)
        }
    }
}
