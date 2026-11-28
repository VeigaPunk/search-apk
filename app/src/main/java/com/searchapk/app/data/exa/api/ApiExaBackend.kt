package com.searchapk.app.data.exa.api

import com.searchapk.app.core.AnswerEvent
import com.searchapk.app.core.AskRequest
import com.searchapk.app.core.AuthRepository
import com.searchapk.app.core.Credential
import com.searchapk.app.core.DiscoverItem
import com.searchapk.app.core.DiscoverTopic
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchBackend
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.Focus
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.Source
import com.searchapk.app.data.AnswerLanguage
import com.searchapk.app.data.historyFor
import com.searchapk.app.data.publishedInstant
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource

/**
 * Exa backend for the API-key route: `POST /answer` (SSE) for answers and
 * `POST /search` for the Discover feed, both against [baseUrl].
 *
 * Every HTTP request fetches Exa's credential through [AuthRepository.credential], active or not,
 * so a running answer keeps Exa when the user switches provider; a 401 is retried once only if the
 * credential for the rejected key is a different key.
 */
class ApiExaBackend(
    private val http: OkHttpClient,
    private val json: Json,
    private val auth: AuthRepository,
    private val baseUrl: String = "https://api.exa.ai",
) : SearchBackend {

    /** Research answers can stream for minutes, so the SSE calls must not inherit the shared read timeout. */
    private val streamingHttp: OkHttpClient = http.newBuilder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    override fun ask(request: AskRequest): Flow<AnswerEvent> = channelFlow {
        send(AnswerEvent.Status(STATUS_SEARCHING))
        try {
            streamAnswer(composeQuery(request), request)
            emitRelatedQuestions(request.query)
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            // Closing rather than failing the producer lets the collector drain already-sent text.
            close(mapFailure(error))
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun discover(topic: DiscoverTopic): List<DiscoverItem> = withContext(Dispatchers.IO) {
        try {
            val body = buildJsonObject {
                put("query", topicQuery(topic))
                put("category", "news")
                put("numResults", DISCOVER_RESULTS)
                put("startPublishedDate", Instant.now().minus(3, ChronoUnit.DAYS).toString())
                put("contents", buildJsonObject {
                    put("summary", buildJsonObject {
                        put("query", "Summarize the key news in this article in two sentences.")
                    })
                })
            }.toString()
            val items = withApiKeyRequest(http, SEARCH_PATH, body, ACCEPT_JSON) { response ->
                parseSearchResults(response.body.string())
            }
            items.sortedWith(compareByDescending { publishedInstant(it.publishedDate) ?: Instant.MIN })
        } catch (error: Exception) {
            throw mapFailure(error)
        }
    }

    private suspend fun ProducerScope<AnswerEvent>.streamAnswer(query: String, request: AskRequest) {
        val body = buildJsonObject {
            put("query", query)
            put("stream", true)
            put("model", modelFor(request.mode))
            put("systemPrompt", systemPrompt(request.focus))
        }.toString()
        var textSeen = false
        withApiKeyRequest(streamingHttp, ANSWER_PATH, body, ACCEPT_SSE) { response ->
            consumeSse(response.body.source()) { payload ->
                textSeen = handleAnswerPayload(payload, textSeen)
            }
        }
        if (!textSeen) throw SearchException(SearchException.Kind.SERVER, "Exa didn't return an answer. Try again.")
    }

    /** Returns whether answer text has been emitted so far. */
    private suspend fun ProducerScope<AnswerEvent>.handleAnswerPayload(
        payload: String,
        textSeen: Boolean,
    ): Boolean {
        if (payload.isBlank() || payload == "[DONE]") return textSeen
        val chunk = parseJsonObject(payload) ?: return textSeen
        if (chunk.string("tag") == "ERROR") throw errorChunkFailure(chunk)

        var seenText = textSeen
        (chunk["choices"] as? JsonArray)?.forEach { element ->
            val content = ((element as? JsonObject)?.get("delta") as? JsonObject)?.string("content")
            if (!content.isNullOrEmpty()) {
                send(AnswerEvent.TextDelta(content))
                seenText = true
            }
        }

        val citations = chunk["citations"] as? JsonArray
        if (citations != null) {
            val sources = citations.mapNotNull { citationSource(it) }
            send(AnswerEvent.Sources(sources))
            if (!seenText && sources.isNotEmpty()) {
                send(AnswerEvent.Status("Reading ${sources.size} sources"))
            }
        }
        return seenText
    }

    private suspend fun ProducerScope<AnswerEvent>.emitRelatedQuestions(originalQuery: String) {
        val questions = try {
            withTimeout(RELATED_TIMEOUT_MS) {
                val body = buildJsonObject {
                    put(
                        "query",
                        "Suggest 3 short follow-up questions for the question below. ${AnswerLanguage.RELATED_RULE}\n\n" +
                            "Question: $originalQuery",
                    )
                    put("model", "exa-fast")
                    put("outputSchema", relatedOutputSchema())
                }.toString()
                withApiKeyRequest(http, ANSWER_PATH, body, ACCEPT_JSON) { response ->
                    parseRelatedQuestions(response.body.string())
                }
            }
        } catch (cancelled: CancellationException) {
            if (!currentCoroutineContext().isActive) throw cancelled
            // A slow bonus call must not hold the turn open.
            return
        } catch (failure: CredentialFailure) {
            throw failure
        } catch (_: Exception) {
            // Follow-up questions are a bonus; the answer itself already succeeded.
            return
        }
        val limited = questions.map { it.trim() }.filter { it.isNotEmpty() }.take(5)
        if (limited.isNotEmpty()) send(AnswerEvent.Related(limited))
    }

    /**
     * Runs one logical API request with the current key. On a 401 it asks for the credential again
     * and retries once, but only when that gives a different key (the user signed in with a new one
     * meanwhile): an API key cannot be refreshed, so resending the same one would fail the same way.
     */
    private suspend fun <T> withApiKeyRequest(
        client: OkHttpClient,
        path: String,
        body: String,
        accept: String,
        handle: suspend (Response) -> T,
    ): T {
        var key = apiKey()
        var retried = false
        while (true) {
            val request = postRequest(path, key, body, accept)
            try {
                return withResponse(client, request) { response ->
                    if (response.code == 401) throw UnauthorizedSignal()
                    if (!response.isSuccessful) throw httpFailure(response)
                    handle(response)
                }
            } catch (_: UnauthorizedSignal) {
                if (retried) throw unauthorizedFailure()
                val current = apiKey(rejected = key)
                if (current == key) throw unauthorizedFailure()
                key = current
                retried = true
            }
        }
    }

    /**
     * Executes [request] on [Dispatchers.IO] and runs [handle] in a child
     * coroutine so cancelling the caller cancels the OkHttp call (and the
     * blocking body read) instead of waiting for the next network chunk.
     */
    private suspend fun <T> withResponse(
        client: OkHttpClient,
        request: Request,
        handle: suspend (Response) -> T,
    ): T = coroutineScope {
        val call = client.newCall(request)
        val work = async(Dispatchers.IO) {
            val response = try {
                call.execute()
            } catch (error: IOException) {
                currentCoroutineContext().ensureActive()
                throw networkFailure(error)
            }
            try {
                handle(response)
            } catch (error: IOException) {
                currentCoroutineContext().ensureActive()
                throw networkFailure(error)
            } finally {
                response.close()
            }
        }
        try {
            work.await()
        } finally {
            call.cancel()
        }
    }

    /** The Exa API key; after a 401 for [rejected], the key to retry with. */
    private suspend fun apiKey(rejected: String? = null): String {
        val credential = try {
            if (rejected == null) auth.credential(Provider.EXA) else auth.credential(Credential.ApiKey(Provider.EXA, rejected))
        } catch (error: SearchException) {
            if (error.kind == SearchException.Kind.UNAUTHORIZED) throw CredentialFailure(error)
            throw error
        }
        if (credential is Credential.ApiKey && credential.provider == Provider.EXA) return credential.key
        throw CredentialFailure(SearchException(
            SearchException.Kind.UNAUTHORIZED,
            "This request needs an Exa API key. Sign in with an API key to continue.",
        ))
    }

    private fun postRequest(path: String, apiKey: String, body: String, accept: String): Request =
        Request.Builder()
            .url(baseUrl.trimEnd('/') + path)
            .header("x-api-key", apiKey)
            .header("Accept", accept)
            .post(body.toRequestBody(JSON_MEDIA_TYPE))
            .build()

    /**
     * Minimal SSE reader: dispatches each `data:` event payload (comments and
     * other fields are ignored), which is enough for Exa's one-JSON-per-event stream.
     */
    private suspend fun consumeSse(
        source: BufferedSource,
        onPayload: suspend (String) -> Unit,
    ) {
        val data = StringBuilder()
        while (true) {
            currentCoroutineContext().ensureActive()
            val line = source.readUtf8Line() ?: break
            if (line.isEmpty()) {
                if (data.isNotEmpty()) {
                    val payload = data.toString()
                    data.setLength(0)
                    if (payload == "[DONE]") return
                    onPayload(payload)
                }
                continue
            }
            if (line.startsWith(":")) continue
            val colon = line.indexOf(':')
            val field = if (colon >= 0) line.substring(0, colon) else line
            if (field != "data") continue
            var value = if (colon >= 0) line.substring(colon + 1) else ""
            if (value.startsWith(' ')) value = value.substring(1)
            if (data.isNotEmpty()) data.append('\n')
            data.append(value)
        }
        if (data.isNotEmpty() && data.toString() != "[DONE]") onPayload(data.toString())
    }
    private fun citationSource(element: JsonElement): Source? {
        val citation = element as? JsonObject ?: return null
        val url = citation.string("url")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val title = citation.string("title")?.trim()?.takeIf { it.isNotEmpty() } ?: url
        val snippet = citation.string("text")?.trim()?.take(MAX_SNIPPET)?.takeIf { it.isNotEmpty() }
        return Source(
            url = url,
            title = title,
            favicon = citation.nonBlank("favicon"),
            image = citation.nonBlank("image"),
            publishedDate = citation.nonBlank("publishedDate"),
            author = citation.nonBlank("author"),
            snippet = snippet,
        )
    }

    private fun errorChunkFailure(chunk: JsonObject): SearchException {
        val error = (chunk["payload"] as? JsonObject)?.get("error") as? JsonObject
        val code = (error?.get("code") as? JsonPrimitive)?.intOrNull
        val message = error?.string("message")?.trim()?.take(200)?.takeIf { it.isNotEmpty() }
        val answerFailure = message?.let { "Exa couldn't finish this answer: ${it.trimEnd('.')}." }
        return when {
            code == 401 -> unauthorizedFailure()
            code == 402 -> SearchException(SearchException.Kind.OUT_OF_CREDITS, answerFailure ?: OUT_OF_CREDITS_MESSAGE)
            code == 429 -> SearchException(SearchException.Kind.RATE_LIMITED, answerFailure ?: RATE_LIMITED_MESSAGE)
            code != null && code in 500..599 -> SearchException(SearchException.Kind.SERVER, answerFailure ?: SERVER_MESSAGE)
            else -> SearchException(SearchException.Kind.UNKNOWN, answerFailure ?: "Exa couldn't finish this answer.")
        }
    }

    private fun httpFailure(response: Response): SearchException {
        val errorText = try {
            parseErrorText(response.body.string())
        } catch (_: IOException) {
            null
        }
        return when (response.code) {
            401 -> unauthorizedFailure()
            402 -> SearchException(SearchException.Kind.OUT_OF_CREDITS, OUT_OF_CREDITS_MESSAGE)
            429 -> SearchException(SearchException.Kind.RATE_LIMITED, RATE_LIMITED_MESSAGE)
            in 500..599 -> SearchException(SearchException.Kind.SERVER, SERVER_MESSAGE)
            else -> SearchException(SearchException.Kind.UNKNOWN, errorText ?: UNKNOWN_MESSAGE)
        }
    }

    private fun parseErrorText(body: String): String? =
        parseJsonObject(body)?.string("error")?.trim()?.take(200)?.takeIf { it.isNotEmpty() }

    private fun parseRelatedQuestions(body: String): List<String> {
        val answer = parseJsonObject(body)?.let { it["answer"] as? JsonObject } ?: return emptyList()
        val questions = answer["questions"] as? JsonArray ?: return emptyList()
        return questions.mapNotNull { element ->
            (element as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
        }
    }

    /** A body without a `results` array (a captive portal's page, say) is an error, not an empty feed. */
    private fun parseSearchResults(body: String): List<DiscoverItem> {
        val results = parseJsonObject(body)?.get("results") as? JsonArray
            ?: throw SearchException(SearchException.Kind.SERVER, UNREADABLE_MESSAGE)
        return results.mapNotNull { element ->
            val result = element as? JsonObject ?: return@mapNotNull null
            val title = result.string("title")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val url = result.string("url")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            DiscoverItem(
                title = title,
                url = url,
                summary = result.nonBlank("summary"),
                image = result.nonBlank("image"),
                favicon = result.nonBlank("favicon"),
                publishedDate = result.nonBlank("publishedDate"),
            )
        }
    }

    private fun parseJsonObject(text: String): JsonObject? =
        runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonObject

    private fun composeQuery(request: AskRequest): String {
        if (request.history.isEmpty()) return request.query.take(MAX_QUERY_LENGTH)
        val suffix = "\n\nFollow-up question: ${request.query}"
        if (suffix.length >= MAX_QUERY_LENGTH) return request.query.take(MAX_QUERY_LENGTH)

        val header = "Earlier in this conversation:"
        val budget = MAX_QUERY_LENGTH - suffix.length
        val sections = ArrayDeque<String>()
        var used = header.length
        for (turn in request.historyFor(Provider.EXA).takeLast(3).asReversed()) {
            val section = buildString {
                append("Q: ").append(turn.query.trim())
                val answer = turn.answer.trim()
                if (answer.isNotEmpty()) {
                    append("\nA: ").append(answer.take(MAX_HISTORY_ANSWER))
                    if (answer.length > MAX_HISTORY_ANSWER) append('…')
                }
            }
            val cost = section.length + 2
            if (used + cost > budget) break
            sections.addFirst(section)
            used += cost
        }
        if (sections.isEmpty()) return request.query.take(MAX_QUERY_LENGTH)
        return buildString {
            append(header)
            for (section in sections) append("\n\n").append(section)
            append(suffix)
        }
    }

    private fun systemPrompt(focus: Focus): String {
        val base = "Answer in clear Markdown. Lead with the direct answer, then add brief supporting detail. " +
            "Use short paragraphs; use headings and lists only when they make the answer easier to scan."
        val preference = when (focus) {
            Focus.WEB -> null
            Focus.ACADEMIC -> "Prefer peer-reviewed papers and scholarly sources."
            Focus.NEWS -> "Prefer recent reporting from established news outlets."
            Focus.SOCIAL -> "Prefer discussions on Reddit, X, Hacker News and forums."
            Focus.CODE -> "Prefer official documentation, GitHub and Stack Overflow."
        }
        // The language rule goes last so it outweighs the English instructions above.
        return listOfNotNull(base, preference, AnswerLanguage.RULE).joinToString(" ")
    }

    private fun modelFor(mode: SearchMode): String = when (mode) {
        SearchMode.FAST -> "exa-fast"
        SearchMode.SEARCH -> "exa"
        SearchMode.PRO -> "exa-pro"
        SearchMode.RESEARCH -> "exa-research"
    }

    private fun topicQuery(topic: DiscoverTopic): String = when (topic) {
        DiscoverTopic.TOP -> "The biggest news stories from around the world today"
        DiscoverTopic.TECH -> "The latest technology and science news today"
        DiscoverTopic.BUSINESS -> "The latest business, markets and finance news today"
        DiscoverTopic.CULTURE -> "The latest arts, culture and entertainment news today"
        DiscoverTopic.SPORTS -> "The latest sports news and results today"
    }

    private fun relatedOutputSchema(): JsonObject = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {
            put("questions", buildJsonObject {
                put("type", "array")
                put("items", buildJsonObject { put("type", "string") })
            })
        })
        put("required", buildJsonArray { add("questions") })
    }


    private fun mapFailure(error: Throwable): Throwable = when {
        error is CancellationException -> error
        error is CredentialFailure -> error.failure
        error is SearchException -> error
        error is IOException -> networkFailure(error)
        else -> SearchException(SearchException.Kind.UNKNOWN, UNKNOWN_MESSAGE, error)
    }

    private fun unauthorizedFailure() = SearchException(
        SearchException.Kind.UNAUTHORIZED,
        "Your Exa API key was rejected. Check it in Settings.",
    )

    private fun networkFailure(cause: IOException) = SearchException(
        SearchException.Kind.NETWORK,
        "Could not reach Exa. Check your connection and try again.",
        cause,
    )

    /** A stale session must stop the turn even if it was noticed during the optional related call. */
    private class CredentialFailure(val failure: SearchException) : Exception(failure)

    /** Internal marker for a 401 that only [withApiKeyRequest] handles. */
    private class UnauthorizedSignal : Exception()

    private companion object {
        const val ANSWER_PATH = "/answer"
        const val SEARCH_PATH = "/search"
        const val ACCEPT_JSON = "application/json"
        const val ACCEPT_SSE = "text/event-stream"
        const val STATUS_SEARCHING = "Searching the web"
        const val DISCOVER_RESULTS = 20
        const val MAX_QUERY_LENGTH = 4000
        const val MAX_HISTORY_ANSWER = 500
        const val MAX_SNIPPET = 300
        const val OUT_OF_CREDITS_MESSAGE = "Your Exa account is out of credits. Add credits and try again."
        const val RATE_LIMITED_MESSAGE = "Exa is rate-limiting requests. Try again in a moment."
        const val SERVER_MESSAGE = "Exa had a server error. Try again in a moment."
        const val UNREADABLE_MESSAGE = "Exa sent a reply the app couldn't read. Try again."
        const val RELATED_TIMEOUT_MS = 4_000L
        const val UNKNOWN_MESSAGE = "Something went wrong talking to Exa."
        val JSON_MEDIA_TYPE = "application/json".toMediaType()
    }
}

private fun JsonObject.string(name: String): String? =
    (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.nonBlank(name: String): String? =
    string(name)?.trim()?.takeIf { it.isNotEmpty() }
