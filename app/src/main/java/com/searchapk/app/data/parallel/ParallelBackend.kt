package com.searchapk.app.data.parallel

import com.searchapk.app.core.AnswerEvent
import com.searchapk.app.core.AskRequest
import com.searchapk.app.core.AuthRepository
import com.searchapk.app.core.Credential
import com.searchapk.app.core.DiscoverItem
import com.searchapk.app.core.DiscoverTopic
import com.searchapk.app.core.Focus
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchBackend
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.Source
import com.searchapk.app.data.historyFor
import com.searchapk.app.data.language.LanguageDirective
import com.searchapk.app.data.threads.stripHistoryCitations
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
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
 * Parallel backend for the API-key and OAuth routes: `POST /v1/responses` (SSE) for answers and
 * `POST /v1/search` for the Discover feed, both against [baseUrl].
 *
 * Parallel returns an OAuth access token that is itself an API key, so both credential shapes use
 * the `x-api-key` header. Every request fetches Parallel's credential through
 * [AuthRepository.credential], active or not, so a running answer keeps Parallel when the user
 * switches provider; a 401 is retried once only if the credential for the rejected one is different
 * (a refreshed OAuth token); an API key cannot be refreshed, so the rejected request is not resent.
 */
class ParallelBackend(
    private val http: OkHttpClient,
    private val json: Json,
    private val auth: AuthRepository,
    private val baseUrl: String = "https://api.parallel.ai",
) : SearchBackend {

    /** Research answers can stream for minutes, so the SSE calls must not inherit the shared read timeout. */
    private val streamingHttp: OkHttpClient = http.newBuilder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    override fun ask(request: AskRequest): Flow<AnswerEvent> = channelFlow {
        send(AnswerEvent.Status(STATUS_SEARCHING))
        try {
            coroutineScope {
                val related = streamAnswer(request, this) ?: return@coroutineScope
                val questions = withTimeoutOrNull(RELATED_TIMEOUT_MS) { related.await() }
                if (questions == null) {
                    related.cancel()
                    return@coroutineScope
                }
                val trimmed = questions.map { it.trim() }.filter { it.isNotEmpty() }.take(MAX_RELATED)
                if (trimmed.isNotEmpty()) send(AnswerEvent.Related(trimmed))
            }
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            // A producer failure can cancel the collector before it drains queued partial text.
            close(mapFailure(error))
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun discover(topic: DiscoverTopic): List<DiscoverItem> = withContext(Dispatchers.IO) {
        try {
            val body = buildJsonObject {
                put("objective", "${topicSentence(topic)}. Only news articles published in the last three days.")
                put("search_queries", buildJsonArray {
                    for (query in searchQueries(topic)) add(query)
                })
                put("advanced_settings", buildJsonObject {
                    put("max_results", DISCOVER_RESULTS)
                    put("source_policy", buildJsonObject {
                        put("after_date", LocalDate.now(ZoneOffset.UTC).minusDays(3).toString())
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

    private suspend fun ProducerScope<AnswerEvent>.streamAnswer(request: AskRequest, turnScope: CoroutineScope): Deferred<List<String>>? {
        val body = answerBody(request)
        var related: Deferred<List<String>>? = null
        withApiKeyRequest(streamingHttp, RESPONSES_PATH, body, ACCEPT_SSE) { response ->
            if (related == null && response.code == 200) {
                // Starts once the answer stream is accepted so the low-effort call runs alongside the research instead of after it.
                related = turnScope.async { fetchRelatedQuestions(request) }
            }
            val state = AnswerState()
            consumeSse(response.body.source()) { payload ->
                handleAnswerPayload(payload, state)
            }
            flushAnswer(state)
        }
        return related
    }

    private suspend fun fetchRelatedQuestions(request: AskRequest): List<String> = try {
        val language = LanguageDirective.language(request)
        val body = buildJsonObject {
            put("model", MODEL)
            put("reasoning", buildJsonObject { put("effort", "low") })
            // The question travels alone: English scaffolding in the same message outweighs a short question's language.
            put("instructions", "$RELATED_INSTRUCTIONS ${LanguageDirective.related(request)}")
            put("input", request.query)
            put(
                "text",
                buildJsonObject {
                    put(
                        "format",
                        buildJsonObject {
                            put("type", "json_schema")
                            put("name", "follow_up_questions")
                            put(
                                "schema",
                                buildJsonObject {
                                    put("type", "object")
                                    put("properties", buildJsonObject {
                                        put("questions", buildJsonObject {
                                            put("type", "array")
                                            // Parallel documents that field descriptions guide what is written into the field.
                                            put("description", "3 short follow-up questions, each written in $language.")
                                            put("items", buildJsonObject {
                                                put("type", "string")
                                                put("description", "One follow-up question written in $language.")
                                            })
                                        })
                                    })
                                    put("required", buildJsonArray { add("questions") })
                                    put("additionalProperties", false)
                                },
                            )
                        },
                    )
                },
            )
        }.toString()
        withApiKeyRequest(http, RESPONSES_PATH, body, ACCEPT_JSON) { response ->
            parseRelatedQuestions(response.body.string())
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        // A switched or signed-out session invalidates the ask. An HTTP failure from the bonus call does not.
        if (error is SearchException && error.kind == SearchException.Kind.UNAUTHORIZED) throw error
        emptyList()
    }

    private fun answerBody(request: AskRequest): String {
        val instructionText = instructions(request)
        return buildJsonObject {
            put("model", MODEL)
            put("input", inputFor(request, instructionText))
            put("instructions", instructionText)
            put("reasoning", buildJsonObject { put("effort", effortFor(request.mode)) })
            put("stream", true)
            val domains = allowedDomains(request.focus)
            if (domains != null) {
                put("tools", buildJsonArray {
                    add(
                        buildJsonObject {
                            put("type", "web_search")
                            put(
                                "filters",
                                buildJsonObject {
                                    put("allowed_domains", buildJsonArray {
                                        for (domain in domains) add(domain)
                                    })
                                },
                            )
                        },
                    )
                })
            }
        }.toString()
    }

    /**
     * The Responses API has no language field, so the language rides on the text: the final user
     * message ends with it, after any replayed answers that may be in another language.
     */
    private fun inputFor(request: AskRequest, instructions: String): JsonElement {
        val query = request.query.take(MAX_QUERY_LENGTH) + "\n\n" + LanguageDirective.reminder(request)
        if (request.history.isEmpty()) return JsonPrimitive(query)

        val turns = request.historyFor(Provider.PARALLEL).takeLast(MAX_HISTORY_TURNS).map { turn ->
            buildList {
                add("user" to turn.query.trim())
                val answer = historyAnswer(turn.answer, turn.sources.size)
                if (answer.isNotEmpty()) add("assistant" to answer)
            }
        }.toMutableList()
        while (turns.isNotEmpty() && contentLength(turns) + query.length + instructions.length > MAX_REQUEST_LENGTH) {
            turns.removeAt(0)
        }

        return buildJsonArray {
            for (turn in turns) {
                for ((role, content) in turn) {
                    add(
                        buildJsonObject {
                            put("role", role)
                            put("content", content)
                        },
                    )
                }
            }
            add(
                buildJsonObject {
                    put("role", "user")
                    put("content", query)
                },
            )
        }
    }

    private fun contentLength(turns: List<List<Pair<String, String>>>): Int =
        turns.sumOf { turn -> turn.sumOf { it.second.length } }

    private fun historyAnswer(answer: String, sourceCount: Int): String {
        val trimmed = stripHistoryCitations(answer, sourceCount).trim()
        return if (trimmed.length > MAX_HISTORY_ANSWER) trimmed.take(MAX_HISTORY_ANSWER) + "…" else trimmed
    }

    private suspend fun ProducerScope<AnswerEvent>.handleAnswerPayload(payload: String, state: AnswerState) {
        if (payload.isBlank() || payload == "[DONE]") return
        val event = parseJsonObject(payload) ?: return

        when (event.string("type")) {
            "response.output_item.added" -> {
                val item = event["item"] as? JsonObject ?: return
                if (item.string("type") == "message") {
                    if (!state.textStarted) {
                        state.textStarted = true
                        send(AnswerEvent.Status(STATUS_WRITING))
                    }
                } else {
                    handleWebAction(item, state)
                }
            }

            "response.output_item.done" -> {
                val item = event["item"] as? JsonObject ?: return
                handleWebAction(item, state)
            }

            "response.output_text.delta" -> {
                val delta = event.string("delta") ?: return
                state.text.append(delta)
            }

            "response.output_text.annotation.added" -> {
                val annotation = event["annotation"] as? JsonObject ?: return
                addCitation(annotation, state.citations, state.emittedCodePoints)
            }

            "response.output_text.done" -> {
                if (state.text.length == state.emittedLength) state.text.append(event.string("text").orEmpty())
                if (state.text.isNotEmpty()) flushAnswer(state)
            }

            "response.completed", "response.incomplete" -> {
                extractCompletedOutput(event["response"] as? JsonObject, state)
                if (event.string("type") == "response.incomplete") {
                    if (state.text.isNotEmpty()) flushAnswer(state)
                    throw SearchException(SearchException.Kind.SERVER, "Parallel returned an incomplete answer. Try again.")
                }
                flushAnswer(state)
            }

            "response.failed" -> {
                val response = event["response"] as? JsonObject
                val error = response?.get("error") as? JsonObject
                throw streamFailure(error?.primitiveText("code"), error?.nonBlank("message"))
            }

            "error" -> {
                val nested = event["error"] as? JsonObject
                throw streamFailure(
                    event.primitiveText("code") ?: nested?.primitiveText("code"),
                    event.nonBlank("message") ?: nested?.nonBlank("message"),
                )
            }
        }
    }

    /** Research progress; once the answer is being written, actions reported late only extend the source list. */
    private suspend fun ProducerScope<AnswerEvent>.handleWebAction(item: JsonObject, state: AnswerState) {
        if (item.string("type") != "web_search_call") return
        val action = item["action"] as? JsonObject ?: return
        val id = item.string("id")
        if (id != null && !state.seenActions.add(id)) return

        when (action.string("type")) {
            "search" -> {
                val query = firstQuery(action) ?: action.nonBlank("query") ?: return
                if (!state.textStarted) send(AnswerEvent.Status("Searching for “$query”"))
            }

            "open_page" -> {
                val url = action.nonBlank("url") ?: return
                if (state.readPageUrls.add(url)) {
                    state.readPages += ParallelCitations.pageSource(url)
                }
                send(AnswerEvent.Sources(state.readPages.toList()))
                state.sourcesSent = true
                if (!state.textStarted) send(AnswerEvent.Status(readingStatus(state.readPages.size)))
            }
        }
    }

    private fun firstQuery(action: JsonObject): String? =
        ((action["queries"] as? JsonArray)?.firstOrNull() as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    private fun addCitation(annotation: JsonObject, citations: MutableList<UrlCitation>, partOffset: Int) {
        if (annotation.string("type") != "url_citation") return
        val url = annotation.nonBlank("url") ?: return
        val start = (annotation["start_index"] as? JsonPrimitive)?.intOrNull ?: return
        val end = (annotation["end_index"] as? JsonPrimitive)?.intOrNull ?: return
        citations += UrlCitation(url, annotation.nonBlank("title"), partOffset + start, partOffset + end)
    }

    private fun extractCompletedOutput(response: JsonObject?, state: AnswerState) {
        val output = response?.get("output") as? JsonArray ?: return
        val finalText = StringBuilder()
        val finalCitations = mutableListOf<UrlCitation>()
        var partOffset = 0
        for (element in output) {
            val item = element as? JsonObject ?: continue
            if (item.string("type") != "message") continue
            val content = item["content"] as? JsonArray ?: continue
            for (partElement in content) {
                val part = partElement as? JsonObject ?: continue
                if (part.string("type") != "output_text") continue
                val text = part.string("text") ?: continue
                finalText.append(text)
                (part["annotations"] as? JsonArray)?.forEach { annotationElement ->
                    val annotation = annotationElement as? JsonObject ?: return@forEach
                    addCitation(annotation, finalCitations, partOffset)
                }
                partOffset += text.codePointCount(0, text.length)
            }
        }
        // A final snapshot repeats streamed parts. Never replace text already delivered to the collector.
        if (finalText.length < state.text.length || !finalText.regionMatches(0, state.text, 0, state.emittedLength)) return
        state.text.setLength(state.emittedLength)
        state.text.append(finalText, state.emittedLength, finalText.length)
        state.citations += finalCitations.filter { state.emittedLength == 0 || it.endIndex > state.emittedCodePoints }
    }

    private suspend fun ProducerScope<AnswerEvent>.flushAnswer(state: AnswerState) {
        if (state.emittedLength != 0 && state.emittedLength == state.text.length) return
        val cited = ParallelCitations.apply(
            text = state.text.toString(),
            citations = state.citations.toList(),
            readPages = state.readPages.toList(),
        )
        if ((cited.sources.isNotEmpty() || state.sourcesSent) && cited.sources != state.emittedSources) {
            send(AnswerEvent.Sources(cited.sources))
        }
        if (cited.text.isEmpty()) {
            throw SearchException(SearchException.Kind.SERVER, "Parallel didn't return an answer. Try again.")
        }
        // TextDelta is append-only. A marker at a word boundary may move when later text arrives;
        // if the rendered prefix changed, preserve it and append the new raw text rather than repeating it.
        val delta = if (cited.text.startsWith(state.emittedText)) {
            cited.text.substring(state.emittedText.length)
        } else {
            state.text.substring(state.emittedLength)
        }
        send(AnswerEvent.TextDelta(delta))
        state.emittedCodePoints += state.text.codePointCount(state.emittedLength, state.text.length)
        state.emittedLength = state.text.length
        state.emittedText += delta
        state.emittedSources = cited.sources
    }

    private fun readingStatus(count: Int): String =
        if (count == 1) "Reading 1 source" else "Reading $count sources"

    /**
     * Runs one logical API request with the current credential. On a 401 it asks for the credential
     * again and retries once, but only when that gives a different one (a refreshed OAuth token, or a
     * new sign-in meanwhile): resending the same API key would fail the same way.
     */
    private suspend fun <T> withApiKeyRequest(
        client: OkHttpClient,
        path: String,
        body: String,
        accept: String,
        handle: suspend (Response) -> T,
    ): T {
        var credential = parallelCredential()
        var retried = false
        while (true) {
            val request = postRequest(path, credential.secret(), body, accept)
            try {
                return withResponse(client, request) { response ->
                    if (response.code == 401) throw UnauthorizedSignal()
                    if (!response.isSuccessful) throw httpFailure(response)
                    handle(response)
                }
            } catch (denied: UnauthorizedSignal) {
                if (retried) throw denied
                val current = parallelCredential(rejected = credential)
                if (current == credential) throw denied
                credential = current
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

    /** Parallel's credential; after a 401 for [rejected], the one to retry with. */
    private suspend fun parallelCredential(rejected: Credential? = null): Credential {
        val credential = if (rejected == null) auth.credential(Provider.PARALLEL) else auth.credential(rejected)
        if (credential.provider == Provider.PARALLEL) return credential
        throw SearchException(
            SearchException.Kind.UNAUTHORIZED,
            "Sign in to Parallel to continue.",
        )
    }

    /** Parallel's OAuth access token is itself an API key, so both shapes go in `x-api-key`. */
    private fun Credential.secret(): String = when (this) {
        is Credential.ApiKey -> key
        is Credential.Bearer -> accessToken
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
     * other fields are ignored). Parallel names every event and repeats the
     * type inside the data JSON, which is what the handler reads.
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

    private fun instructions(request: AskRequest): String = buildString {
        // Parallel prepends the instructions to the request, so the language is named before the English scaffolding and again after it.
        append(LanguageDirective.lead(request) ?: languageOpening(request)).append(' ')
        append(BASE_INSTRUCTIONS)
        if (request.mode == SearchMode.RESEARCH) append(' ').append(RESEARCH_INSTRUCTIONS)
        focusHint(request.focus)?.let { append(' ').append(it) }
        append(' ').append(LanguageDirective.answer(request))
    }

    private fun languageOpening(request: AskRequest): String =
        "Write the entire answer in ${LanguageDirective.language(request)} unless the user's latest question explicitly asks for another language."

    private fun focusHint(focus: Focus): String? = when (focus) {
        Focus.WEB -> null
        Focus.ACADEMIC -> "Prefer peer-reviewed papers and scholarly sources."
        Focus.NEWS -> "Prefer recent reporting from established news outlets."
        Focus.SOCIAL -> "Prefer discussions on Reddit, X, Hacker News and forums."
        Focus.CODE -> "Prefer official documentation, GitHub and Stack Overflow."
    }

    private fun effortFor(mode: SearchMode): String = when (mode) {
        SearchMode.FAST -> "low"
        SearchMode.SEARCH -> "medium"
        SearchMode.PRO -> "high"
        SearchMode.RESEARCH -> "high"
    }

    private fun allowedDomains(focus: Focus): List<String>? = when (focus) {
        Focus.ACADEMIC -> ACADEMIC_DOMAINS
        Focus.SOCIAL -> SOCIAL_DOMAINS
        Focus.WEB, Focus.NEWS, Focus.CODE -> null
    }

    private fun streamFailure(code: String?, message: String?): SearchException {
        val normalized = code?.lowercase()
        val serverMessage = message?.trim()?.take(MAX_ERROR_LENGTH)?.takeIf { it.isNotEmpty() }
        return when {
            normalized == "429" || normalized?.contains("rate_limit") == true -> rateLimitedFailure()
            normalized == "402" ||
                normalized?.contains("insufficient") == true ||
                normalized?.contains("credit") == true ||
                normalized?.contains("quota") == true ||
                normalized?.contains("payment") == true -> outOfCreditsFailure()
            normalized == "401" || normalized?.contains("invalid_api_key") == true -> unauthorizedFailure()
            else -> SearchException(
                SearchException.Kind.SERVER,
                serverMessage?.let { "Parallel could not finish this answer: $it" } ?: SERVER_MESSAGE,
            )
        }
    }

    private fun httpFailure(response: Response): SearchException {
        val errorBody = try {
            response.body.string()
        } catch (_: IOException) {
            ""
        }
        return when (response.code) {
            401 -> unauthorizedFailure()
            402 -> outOfCreditsFailure()
            429 -> rateLimitedFailure()
            408, in 500..599 -> SearchException(SearchException.Kind.SERVER, SERVER_MESSAGE)
            else -> {
                val message = parseErrorMessage(errorBody)
                    ?.let { "Parallel rejected the request: $it" }
                    ?: UNKNOWN_MESSAGE
                SearchException(SearchException.Kind.UNKNOWN, message)
            }
        }
    }

    private fun parseErrorMessage(body: String): String? {
        val root = parseJsonObject(body) ?: return null
        val nested = root["error"] as? JsonObject
        return (nested?.nonBlank("message") ?: root.nonBlank("message") ?: root.nonBlank("error"))
            ?.take(MAX_ERROR_LENGTH)
    }

    private fun parseRelatedQuestions(body: String): List<String> {
        val root = parseJsonObject(body) ?: return emptyList()
        val raw = root.nonBlank("output_text") ?: messageOutputText(root) ?: return emptyList()
        val payload = parseJsonObject(raw) ?: return emptyList()
        val questions = payload["questions"] as? JsonArray ?: return emptyList()
        return questions.mapNotNull { element ->
            (element as? JsonPrimitive)?.takeIf { it.isString }?.content
        }
    }

    private fun messageOutputText(root: JsonObject): String? {
        val output = root["output"] as? JsonArray ?: return null
        val text = buildString {
            for (element in output) {
                val item = element as? JsonObject ?: continue
                if (item.string("type") != "message") continue
                val content = item["content"] as? JsonArray ?: continue
                for (partElement in content) {
                    val part = partElement as? JsonObject ?: continue
                    if (part.string("type") != "output_text") continue
                    append(part.string("text").orEmpty())
                }
            }
        }
        return text.takeIf { it.isNotBlank() }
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
                summary = excerptSummary(result["excerpts"] as? JsonArray, title),
                publishedDate = result.nonBlank("publish_date"),
            )
        }
    }

    private fun excerptSummary(excerpts: JsonArray?, title: String): String? {
        excerpts ?: return null
        for (element in excerpts) {
            val excerpt = (element as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
            val cleaned = cleanExcerpt(excerpt, title)
            if (cleaned.isNotEmpty()) return cleaned
        }
        return null
    }

    private fun cleanExcerpt(excerpt: String, title: String): String {
        val lines = excerpt.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("Section Title:") && it != "Content:" }
            .map { it.replace("... (content truncated)", "").trim() }
            .map { HEADING_MARKERS.replace(it, "") }
            .filter { it.isNotEmpty() }
            .toMutableList()
        if (lines.isNotEmpty() && lines.first() == title.trim()) lines.removeAt(0)
        val text = WHITESPACE.replace(lines.joinToString("\n"), " ").trim()
        return truncateSummary(text)
    }

    private fun truncateSummary(text: String): String {
        if (text.length <= MAX_SUMMARY_LENGTH) return text
        val boundary = text.lastIndexOf(' ', MAX_SUMMARY_LENGTH)
        val end = if (boundary > 0) boundary else MAX_SUMMARY_LENGTH
        return text.take(end).trimEnd() + "…"
    }

    private fun topicSentence(topic: DiscoverTopic): String = when (topic) {
        DiscoverTopic.TOP -> "The biggest news stories from around the world today"
        DiscoverTopic.TECH -> "The latest technology and science news today"
        DiscoverTopic.BUSINESS -> "The latest business, markets and finance news today"
        DiscoverTopic.CULTURE -> "The latest arts, culture and entertainment news today"
        DiscoverTopic.SPORTS -> "The latest sports news and results today"
    }

    private fun searchQueries(topic: DiscoverTopic): List<String> = when (topic) {
        DiscoverTopic.TOP -> listOf("world news today", "breaking news")
        DiscoverTopic.TECH -> listOf("technology news", "science news")
        DiscoverTopic.BUSINESS -> listOf("business news", "markets finance news")
        DiscoverTopic.CULTURE -> listOf("arts culture news", "entertainment news")
        DiscoverTopic.SPORTS -> listOf("sports news", "sports results")
    }

    private fun publishedInstant(value: String?): Instant? {
        if (value.isNullOrBlank()) return null
        return runCatching { Instant.parse(value) }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(value).toInstant() }.getOrNull()
            ?: runCatching { LocalDate.parse(value).atStartOfDay(ZoneOffset.UTC).toInstant() }.getOrNull()
    }

    private fun parseJsonObject(text: String): JsonObject? =
        runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonObject

    private fun mapFailure(error: Throwable): Throwable = when {
        error is CancellationException -> error
        error is UnauthorizedSignal -> unauthorizedFailure()
        error is SearchException -> error
        error is IOException -> networkFailure(error)
        else -> SearchException(SearchException.Kind.UNKNOWN, UNKNOWN_MESSAGE, error)
    }

    private fun unauthorizedFailure() = SearchException(
        SearchException.Kind.UNAUTHORIZED,
        "Parallel rejected your API key. Sign in again to continue.",
    )

    private fun outOfCreditsFailure() = SearchException(
        SearchException.Kind.OUT_OF_CREDITS,
        OUT_OF_CREDITS_MESSAGE,
    )

    private fun rateLimitedFailure() = SearchException(
        SearchException.Kind.RATE_LIMITED,
        RATE_LIMITED_MESSAGE,
    )

    private fun networkFailure(cause: IOException) = SearchException(
        SearchException.Kind.NETWORK,
        "Could not reach Parallel. Check your connection and try again.",
        cause,
    )

    /** HTTP 401, distinct from a local credential lookup failure until the public backend boundary. */
    private class UnauthorizedSignal : Exception()

    private class AnswerState {
        val text = StringBuilder()
        val citations = mutableListOf<UrlCitation>()
        val readPages = mutableListOf<Source>()
        val readPageUrls = mutableSetOf<String>()
        val seenActions = mutableSetOf<String>()
        var sourcesSent = false
        var textStarted = false
        var emittedLength = 0
        var emittedCodePoints = 0
        var emittedText = ""
        var emittedSources: List<Source>? = null
    }

    private companion object {
        const val RESPONSES_PATH = "/v1/responses"
        const val SEARCH_PATH = "/v1/search"
        const val MODEL = "parallel"
        const val ACCEPT_JSON = "application/json"
        const val ACCEPT_SSE = "text/event-stream"
        const val STATUS_SEARCHING = "Searching the web"
        const val STATUS_WRITING = "Writing the answer"
        const val DISCOVER_RESULTS = 20
        const val MAX_QUERY_LENGTH = 4000
        const val MAX_HISTORY_TURNS = 3
        const val MAX_HISTORY_ANSWER = 1500
        const val MAX_REQUEST_LENGTH = 20000
        const val MAX_SUMMARY_LENGTH = 300
        const val MAX_RELATED = 5
        const val RELATED_TIMEOUT_MS = 4_000L
        const val MAX_ERROR_LENGTH = 200

        const val BASE_INSTRUCTIONS =
            "Answer in clear Markdown. Lead with the direct answer, then add brief supporting detail. " +
                "Use short paragraphs; use headings and lists only when they make the answer easier to scan. " +
                "Do not write citation markers or a list of sources; citations are attached separately."
        const val RESEARCH_INSTRUCTIONS =
            "Write an in-depth report: open with a short summary, then cover the topic in sections with " +
                "headings, compare viewpoints and note open questions."
        const val RELATED_INSTRUCTIONS =
            "Suggest 3 short follow-up questions a curious reader might ask next about the user's question. Do not answer the question."

        const val OUT_OF_CREDITS_MESSAGE =
            "Your Parallel account is out of credits. Add credits at platform.parallel.ai and try again."
        const val RATE_LIMITED_MESSAGE = "Parallel is rate-limiting requests. Try again in a moment."
        const val SERVER_MESSAGE = "Parallel had a server error. Try again in a moment."
        const val UNREADABLE_MESSAGE = "Parallel sent a reply the app couldn't read. Try again."
        const val UNKNOWN_MESSAGE = "Something went wrong talking to Parallel."

        val JSON_MEDIA_TYPE = "application/json".toMediaType()
        val HEADING_MARKERS = Regex("""^#{1,6}\s*""")
        val WHITESPACE = Regex("""\s+""")

        val ACADEMIC_DOMAINS = listOf(
            "arxiv.org",
            "biorxiv.org",
            "medrxiv.org",
            "ncbi.nlm.nih.gov",
            "nature.com",
            "science.org",
            "sciencedirect.com",
            "springer.com",
            "wiley.com",
            "plos.org",
            "cell.com",
            "thelancet.com",
            "nejm.org",
            "jamanetwork.com",
            "bmj.com",
            "pnas.org",
            "acm.org",
            "ieee.org",
            "semanticscholar.org",
            "jstor.org",
            "ssrn.com",
            "openreview.net",
            "aclanthology.org",
            ".edu",
        )
        val SOCIAL_DOMAINS = listOf(
            "reddit.com",
            "news.ycombinator.com",
            "x.com",
            "twitter.com",
            "bsky.app",
            "threads.net",
            "mastodon.social",
            "stackexchange.com",
            "quora.com",
            "lobste.rs",
            "youtube.com",
        )
    }
}

private fun JsonObject.string(name: String): String? =
    (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.nonBlank(name: String): String? =
    string(name)?.trim()?.takeIf { it.isNotEmpty() }

private fun JsonObject.primitiveText(name: String): String? =
    (this[name] as? JsonPrimitive)?.content?.takeIf { it != "null" }
