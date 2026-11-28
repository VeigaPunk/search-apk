package com.searchapk.app.data.exa.mcp

import com.searchapk.app.core.AnswerEvent
import com.searchapk.app.core.AskRequest
import com.searchapk.app.core.AuthRepository
import com.searchapk.app.core.Credential
import com.searchapk.app.core.DiscoverItem
import com.searchapk.app.core.DiscoverTopic
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchBackend
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.Source
import java.time.Clock
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

/**
 * Exa backend for users signed in with an Exa account: Exa's MCP server at [endpoint] with the
 * account's OAuth token.
 *
 * An answer runs `web_search_exa` first so sources show within a second or two, then
 * `agent_run` to write the answer (waiting on a long run with `runId`), which also returns
 * the cited sources and three follow-up questions through an `outputSchema`.
 */
class McpExaBackend internal constructor(
    http: OkHttpClient,
    private val json: Json,
    endpoint: String,
    tokens: AccessTokens,
    private val statusInterval: Duration = 5.seconds,
    private val pollInterval: Duration = 1.seconds,
    /** How long one answer may wait on its Agent run before it fails instead of polling for ever. */
    private val researchLimit: Duration = 30.minutes,
    private val clock: Clock = Clock.systemUTC(),
) : SearchBackend {

    constructor(
        http: OkHttpClient,
        json: Json,
        auth: AuthRepository,
        endpoint: String = "https://mcp.exa.ai/mcp",
    ) : this(http, json, endpoint, bearerTokens(auth))

    /** Default tool set: the search tools plus agent_run when the account has it. */
    private val answers = McpClient(http, json, endpoint.toHttpUrl(), tokens)

    /** An explicit tool list adds the opt-in advanced search, which has news filters. */
    private val news = McpClient(
        http,
        json,
        endpoint.toHttpUrl().newBuilder().setQueryParameter("tools", "$ADVANCED_SEARCH,$WEB_SEARCH").build(),
        tokens,
    )

    override fun ask(request: AskRequest): Flow<AnswerEvent> = channelFlow {
        presentable {
            send(AnswerEvent.Status("Searching the web"))
            val tools = answers.tools()
            val found = SearchResults.parseWebSearch(answers.callTool(WEB_SEARCH, Requests.webSearch(request, tools[WEB_SEARCH])).text)
            if (found.isNotEmpty()) send(AnswerEvent.Sources(found))

            val agent = tools[AGENT_RUN]
                ?: throw SearchException(SearchException.Kind.UNAUTHORIZED, "Exa Agent is not available for this account.")
            val opening = if (found.isEmpty()) "Researching…" else "Reading ${ResearchProgress.sources(found.size)}"
            send(AnswerEvent.Status(opening))
            val outcome = research(request, agent, opening)

            // Always, even empty: the answer's [n] markers refer to the run's sources, never to the early search list.
            send(AnswerEvent.Sources(withSearchDetails(outcome.sources, found)))
            answerBlocks(outcome.answer).forEach { send(AnswerEvent.TextDelta(it)) }
            if (outcome.related.isNotEmpty()) send(AnswerEvent.Related(outcome.related))
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Starts the Agent run and waits on it, keeping the status line moving until it completes.
     *
     * Stopping the answer, or reaching [researchLimit], cancels the `agent_run` call in flight, and
     * [McpClient] reports it with `notifications/cancelled`. The MCP server offers no way to cancel
     * the run itself: exa-mcp-server's agent_run treats an interrupted call as "not an explicit
     * cancellation request", so the run may go on (and bill) on Exa's side.
     */
    private suspend fun ProducerScope<AnswerEvent>.research(
        request: AskRequest,
        agent: McpTool,
        opening: String,
    ): AgentOutcome.Completed {
        val progress = ResearchProgress(opening, TimeSource.Monotonic.markNow())
        val onProgress: (String) -> Unit = { message -> progress.update(message)?.let { trySend(AnswerEvent.Status(it)) } }
        val ticker = launch {
            while (true) {
                delay(statusInterval)
                progress.next()?.let { trySend(AnswerEvent.Status(it)) }
            }
        }
        try {
            // A run the server keeps reporting as running must not hold the turn (and the network) open for ever.
            return withTimeoutOrNull(researchLimit) {
                var outcome = AgentOutcome.parse(
                    json,
                    answers.callTool(AGENT_RUN, Requests.agentRun(request, agent), longRunning = true, onProgress = onProgress),
                )
                while (outcome is AgentOutcome.Running) {
                    delay(pollInterval)
                    outcome = AgentOutcome.parse(
                        json,
                        answers.callTool(AGENT_RUN, Requests.agentResume(outcome.runId), longRunning = true, onProgress = onProgress),
                    )
                }
                outcome as AgentOutcome.Completed
            } ?: throw SearchException(SearchException.Kind.SERVER, McpErrors.AGENT_TIMEOUT)
        } finally {
            ticker.cancel()
        }
    }

    /** The Agent's citations, with favicon, image, date, author and snippet from the matching search result. */
    private fun withSearchDetails(cited: List<Source>, found: List<Source>): List<Source> {
        val byUrl = found.associateBy { SearchResults.normalizeUrl(it.url) }
        return cited.map { source ->
            val match = byUrl[SearchResults.normalizeUrl(source.url)] ?: return@map source
            match.copy(url = source.url, title = source.title.takeUnless { it == source.domain } ?: match.title)
        }
    }

    override suspend fun discover(topic: DiscoverTopic): List<DiscoverItem> = withContext(Dispatchers.IO) {
        presentable {
            val today = LocalDate.now(clock)
            val tools = news.tools()
            val items = if (ADVANCED_SEARCH in tools) {
                SearchResults.parseAdvanced(json, news.callTool(ADVANCED_SEARCH, Requests.discoverAdvanced(topic, today)).text)
            } else {
                val text = news.callTool(WEB_SEARCH, Requests.discoverWebSearch(topic, today, tools[WEB_SEARCH])).text
                SearchResults.parseWebSearch(text).map {
                    DiscoverItem(it.title, it.url, it.snippet, it.image, it.favicon, it.publishedDate)
                }
            }
            SearchResults.discoverFeed(items)
        }
    }

    /** Keeps the contract that only [SearchException] (or cancellation) leaves this backend. */
    private inline fun <T> presentable(block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: SearchException) {
        throw e
    } catch (e: Exception) {
        throw SearchException(SearchException.Kind.UNKNOWN, "Something went wrong while talking to Exa. Try again.", e)
    }
}

/** The Exa account's OAuth access token, active or not; an Exa API-key session cannot use this backend. */
internal fun bearerTokens(auth: AuthRepository) = AccessTokens { rejected ->
    val credential = if (rejected == null) auth.credential(Provider.EXA) else auth.credential(Credential.Bearer(Provider.EXA, rejected))
    if (credential is Credential.Bearer && credential.provider == Provider.EXA) {
        credential.accessToken
    } else {
        throw SearchException(SearchException.Kind.UNAUTHORIZED, "Sign in with your Exa account to use this feature.")
    }
}
