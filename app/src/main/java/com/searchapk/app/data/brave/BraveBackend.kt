package com.searchapk.app.data.brave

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
import com.searchapk.app.data.AnswerLanguage
import com.searchapk.app.data.historyFor
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource

/**
 * Brave Search backend: Answers over `POST /res/v1/chat/completions` (SSE) and web/news search over
 * `GET /res/v1/{web,news}/search`, all against [baseUrl] with the key of the Brave session, active or
 * not, so a running answer keeps Brave when the user switches provider.
 *
 * A key whose plan refuses Answers is remembered in [answersRefused], so later questions from that key
 * go straight to web search. A 422 with `SUBSCRIPTION_TOKEN_INVALID` is retried once, and only when a
 * refreshed credential gives a different key.
 */
class BraveBackend(
    private val http: OkHttpClient,
    private val json: Json,
    private val auth: AuthRepository,
    private val baseUrl: String = "https://api.search.brave.com",
) : SearchBackend {

    /** Research answers can stream for minutes, so the SSE calls must not inherit the shared read timeout. */
    private val streamingHttp: OkHttpClient = http.newBuilder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    /** API keys whose plan turned out not to include Answers. */
    private val answersRefused: MutableSet<String> = ConcurrentHashMap.newKeySet()

    override fun ask(request: AskRequest): Flow<AnswerEvent> = channelFlow {
        withKey { key ->
            if (key in answersRefused) {
                searchFallback(key, request)
            } else {
                try {
                    answer(key, request)
                } catch (_: PlanRefusalSignal) {
                    answersRefused.add(key)
                    searchFallback(apiKey(), request)
                }
            }
        }
    }
        .flowOn(Dispatchers.IO)
        .catch { error ->
            // A cancelled collector must surface as cancellation, not as a network failure.
            currentCoroutineContext().ensureActive()
            throw mapFailure(error)
        }
        .onStart { emit(AnswerEvent.Status(STATUS_SEARCHING)) }

    override suspend fun discover(topic: DiscoverTopic): List<DiscoverItem> = withContext(Dispatchers.IO) {
        try {
            withKey { key ->
                val today = Instant.now().atZone(ZoneOffset.UTC).toLocalDate()
                val url = (baseUrl.trimEnd('/') + NEWS_SEARCH_PATH).toHttpUrl().newBuilder()
                    .addQueryParameter("q", topicQuery(topic))
                    .addQueryParameter("count", NEWS_RESULTS.toString())
                    .addQueryParameter("freshness", "${today.minusDays(FRESHNESS_DAYS)}to$today")
                    .addQueryParameter("spellcheck", "false")
                    .build()
                val items = withResponse(http, getRequest(url, key)) { response ->
                    if (!response.isSuccessful) throwHttpFailure(response, NEWS_PLAN_REFUSAL_MESSAGE)
                    parseNewsItems(response.body.string())
                }
                items.sortedWith(compareByDescending { publishedInstant(it.publishedDate) ?: Instant.MIN })
            }
        } catch (error: Exception) {
            throw mapFailure(error)
        }
    }

    private suspend fun ProducerScope<AnswerEvent>.answer(key: String, request: AskRequest) {
        val state = AnswerState(AnswerStreamParser(json))
        val httpRequest = Request.Builder()
            .url(baseUrl.trimEnd('/') + ANSWERS_PATH)
            .header(SUBSCRIPTION_HEADER, key)
            .header("Accept", ACCEPT_SSE)
            .post(answerBody(request).toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        withResponse(streamingHttp, httpRequest) { response ->
            if (!response.isSuccessful) throwChatFailure(response)
            consumeSse(response.body.source()) { payload -> handlePayload(payload, state) }
        }
        for (piece in state.parser.finish()) handlePiece(piece, state)
        if (state.blindspots.isNotEmpty()) {
            val prefix = if (state.textSeen) "\n\n## Knowledge gaps\n\n" else "## Knowledge gaps\n\n"
            send(AnswerEvent.TextDelta(prefix + state.blindspots.joinToString("\n\n")))
        }
        if (!state.textSeen) throw SearchException(SearchException.Kind.SERVER, "Brave Search didn't return an answer. Try again.")
    }

    private fun answerBody(request: AskRequest): JsonObject = buildJsonObject {
        put("model", MODEL)
        put("stream", true)
        put("messages", buildJsonArray {
            add(buildJsonObject {
                put("role", "user")
                put("content", answerMessage(request))
            })
        })
        when (request.mode) {
            SearchMode.RESEARCH -> put("enable_research", true)
            SearchMode.FAST -> {
                put("enable_citations", true)
                put("web_search_options", searchContext("low"))
            }
            SearchMode.SEARCH -> {
                put("enable_citations", true)
                put("web_search_options", searchContext("medium"))
            }
            SearchMode.PRO -> {
                put("enable_citations", true)
                put("web_search_options", searchContext("high"))
            }
        }
    }

    private fun searchContext(size: String): JsonObject = buildJsonObject { put("search_context_size", size) }

    private fun answerMessage(request: AskRequest): String {
        val query = composeQuery(request)
        val preference = when (request.focus) {
            Focus.WEB -> null
            Focus.ACADEMIC -> "Prefer peer-reviewed papers and scholarly sources."
            Focus.NEWS -> "Prefer recent reporting from established news outlets."
            Focus.SOCIAL -> "Prefer discussions on Reddit, X, Hacker News and forums."
            Focus.CODE -> "Prefer official documentation, GitHub and Stack Overflow."
        }
        // Brave supports exactly one user message, not a system message: the rule belongs after
        // the question and focus preference. There is no separate related-question request.
        return listOfNotNull(query, preference, AnswerLanguage.RULE).joinToString("\n\n")
    }

    private suspend fun ProducerScope<AnswerEvent>.handlePayload(payload: String, state: AnswerState) {
        if (payload.isBlank() || payload == DONE) return
        val chunk = parseJsonObject(payload) ?: return
        val error = chunk["error"] as? JsonObject
        if (error != null) throwStreamFailure(error, state)
        val choices = chunk["choices"] as? JsonArray ?: return
        for (element in choices) {
            val delta = (element as? JsonObject)?.get("delta") as? JsonObject ?: continue
            val content = delta.string("content")
            if (content.isNullOrEmpty()) continue
            for (piece in state.parser.feed(content)) handlePiece(piece, state)
        }
    }

    private suspend fun ProducerScope<AnswerEvent>.handlePiece(piece: StreamPiece, state: AnswerState) {
        when (piece) {
            is StreamPiece.Text -> if (piece.text.isNotEmpty()) {
                send(AnswerEvent.TextDelta(piece.text))
                state.textSeen = true
                state.textSent = true
            }
            is StreamPiece.Citation -> {
                val number = state.urlNumbers[piece.url] ?: run {
                    state.sources.add(
                        Source(
                            url = piece.url,
                            title = readableTitle(piece.url),
                            favicon = piece.favicon,
                            snippet = piece.snippet,
                        ),
                    )
                    val added = state.sources.size
                    state.urlNumbers[piece.url] = added
                    send(AnswerEvent.Sources(state.sources.toList()))
                    added
                }
                send(AnswerEvent.TextDelta("[$number]"))
                state.textSent = true
            }
            is StreamPiece.Progress -> if (!state.textSeen) send(AnswerEvent.Status(piece.message))
            is StreamPiece.Blindspots -> state.blindspots.add(piece.text)
        }
    }

    /** Web search used when the key's plan does not include Answers. */
    private suspend fun ProducerScope<AnswerEvent>.searchFallback(key: String, request: AskRequest) {
        val url = (baseUrl.trimEnd('/') + WEB_SEARCH_PATH).toHttpUrl().newBuilder()
            .addQueryParameter("q", fallbackQuery(request))
            .addQueryParameter("count", FALLBACK_RESULTS.toString())
            .addQueryParameter("text_decorations", "false")
            .addQueryParameter("result_filter", "web")
            .build()
        val results = withResponse(http, getRequest(url, key)) { response ->
            if (!response.isSuccessful) throwHttpFailure(response, FALLBACK_PLAN_REFUSAL_MESSAGE)
            parseWebSources(response.body.string())
        }
        if (results.isNotEmpty()) send(AnswerEvent.Sources(results))
        send(AnswerEvent.TextDelta(fallbackText(results, withNotice = !noticeShown(request))))
    }

    /**
     * Whether an earlier turn of the thread is a Brave digest, which carried the notice already. A turn
     * stored before turns recorded their provider counts too: only this backend writes the notice.
     */
    private fun noticeShown(request: AskRequest): Boolean = request.history.any { turn ->
        (turn.provider == Provider.BRAVE || turn.provider == null) && turn.answer.trimStart().startsWith(FALLBACK_INTRO)
    }

    /**
     * The digest: the notice that explains it, unless [withNotice] is false because the thread showed it
     * already, then one line per result. Later digests thus start with what was found, which is also
     * what the Library shows as the thread's preview.
     */
    private fun fallbackText(results: List<Source>, withNotice: Boolean): String {
        val body = if (results.isEmpty()) {
            FALLBACK_NO_RESULTS
        } else {
            results.mapIndexed { index, source ->
                val number = index + 1
                val title = plainDigestText(source.title).ifEmpty { plainDigestText(readableTitle(source.url)) }
                buildString {
                    append(number).append(". **").append(title).append("**")
                    source.snippet?.let(::plainDigestText)?.takeIf { it.isNotEmpty() }?.let { append(" — ").append(it) }
                    append(" [").append(number).append(']')
                }
            }.joinToString("\n")
        }
        return if (withNotice) "$FALLBACK_INTRO\n\n$body" else body
    }

    /**
     * A result's title or snippet as digest text that Markdown reads as plain words, so the only
     * citation markers in the digest are the ones it appends: a footnote `[2]` from a page becomes
     * `(2)`, a link's brackets become parentheses, backticks become apostrophes, and an asterisk or
     * underscore that could open or close emphasis goes ("5 * 3" and "snake_case" stay). Fields are
     * single lines inside a list item, so a `#` or a `|` can start neither a heading nor a table and
     * stays as it is.
     */
    private fun plainDigestText(text: String): String = text
        .replace('[', '(')
        .replace(']', ')')
        .replace('`', '\'')
        .replace(EMPHASIS_ASTERISK, "")
        .replace(EMPHASIS_UNDERSCORE, "")
        .replace(WHITESPACE, " ")
        .trim()
        // A trailing backslash would escape the `**` that closes the title.
        .trimEnd('\\')
        .trim()

    private fun parseWebSources(body: String): List<Source> {
        val results = ((parseJsonObject(body)?.get("web") as? JsonObject)?.get("results") as? JsonArray)
            ?: return emptyList()
        return results.mapNotNull { element ->
            val result = element as? JsonObject ?: return@mapNotNull null
            val url = result.nonBlank("url") ?: return@mapNotNull null
            val metaUrl = result["meta_url"] as? JsonObject
            val thumbnail = result["thumbnail"] as? JsonObject
            Source(
                url = url,
                title = clean(result.string("title")) ?: readableTitle(url),
                favicon = metaUrl?.nonBlank("favicon"),
                image = thumbnail?.nonBlank("src"),
                publishedDate = isoDate(result.nonBlank("page_age")),
                snippet = clean(result.string("description"))?.take(MAX_SNIPPET),
            )
        }.take(FALLBACK_RESULTS)
    }

    /** A body without a `results` array (a captive portal's page, say) is an error, not an empty feed. */
    private fun parseNewsItems(body: String): List<DiscoverItem> {
        val results = parseJsonObject(body)?.get("results") as? JsonArray
            ?: throw SearchException(SearchException.Kind.SERVER, UNREADABLE_MESSAGE)
        return results.mapNotNull { element ->
            val result = element as? JsonObject ?: return@mapNotNull null
            val url = result.nonBlank("url") ?: return@mapNotNull null
            val title = clean(result.string("title")) ?: return@mapNotNull null
            val metaUrl = result["meta_url"] as? JsonObject
            val thumbnail = result["thumbnail"] as? JsonObject
            DiscoverItem(
                title = title,
                url = url,
                summary = clean(result.string("description")),
                image = thumbnail?.nonBlank("src"),
                favicon = metaUrl?.nonBlank("favicon"),
                publishedDate = isoDate(result.nonBlank("page_age")),
            )
        }.take(NEWS_RESULTS)
    }

    /**
     * Runs one logical request with the current key. When the API rejects it, asks for the credential
     * again and retries once, but only when that gives a different key (a new sign-in meanwhile): an
     * API key cannot be refreshed, so resending the same one would fail the same way.
     */
    private suspend fun <T> withKey(block: suspend (String) -> T): T {
        var key = apiKey()
        var retried = false
        while (true) {
            try {
                return block(key)
            } catch (_: InvalidKeySignal) {
                if (retried) throw unauthorizedFailure()
                val current = apiKey(rejected = key)
                if (current == key) throw unauthorizedFailure()
                key = current
                retried = true
            }
        }
    }

    /** The Brave key; after a rejection of [rejected], the key to retry with. */
    private suspend fun apiKey(rejected: String? = null): String =
        when (val credential = if (rejected == null) auth.credential(Provider.BRAVE) else auth.credential(Credential.ApiKey(Provider.BRAVE, rejected))) {
            is Credential.ApiKey ->
                if (credential.provider == Provider.BRAVE) credential.key else throw missingKeyFailure()
            is Credential.Bearer -> throw missingKeyFailure()
        }

    private fun getRequest(url: HttpUrl, key: String): Request = Request.Builder()
        .url(url)
        .header(SUBSCRIPTION_HEADER, key)
        .header("Accept", ACCEPT_JSON)
        .get()
        .build()

    /** Maps a non-2xx chat response; plan refusal is signalled so [ask] can fall back to web search. */
    private fun throwChatFailure(response: Response): Nothing {
        throw when (val kind = classify(braveError(response.body.string()), response.code)) {
            ErrorKind.InvalidKey -> InvalidKeySignal()
            ErrorKind.PlanRefusal -> PlanRefusalSignal()
            is ErrorKind.Failure -> kind.exception
        }
    }

    /** Maps a non-2xx search response with the [planRefusalMessage] for this call site. */
    private fun throwHttpFailure(response: Response, planRefusalMessage: String): Nothing {
        throw when (val kind = classify(braveError(response.body.string()), response.code)) {
            ErrorKind.InvalidKey -> InvalidKeySignal()
            ErrorKind.PlanRefusal -> SearchException(SearchException.Kind.UNKNOWN, planRefusalMessage)
            is ErrorKind.Failure -> kind.exception
        }
    }

    /**
     * Maps an in-stream error chunk; it can never trigger a credential retry. A plan refusal falls
     * back to web search only before any answer text was sent: after that it ends the partial answer
     * as a failure rather than appending the search digest to it.
     */
    private fun throwStreamFailure(error: JsonObject, state: AnswerState): Nothing {
        val kind = classify(
            BraveError(
                status = (error["status"] as? JsonPrimitive)?.let(::intValue),
                code = error.string("code"),
                detail = error.string("detail"),
            ),
            httpStatus = null,
            defaultServer = true,
        )
        throw when (kind) {
            ErrorKind.InvalidKey -> unauthorizedFailure()
            ErrorKind.PlanRefusal ->
                if (state.textSent) SearchException(SearchException.Kind.UNKNOWN, STREAM_PLAN_REFUSAL_MESSAGE) else PlanRefusalSignal()
            is ErrorKind.Failure -> kind.exception
        }
    }

    private fun classify(error: BraveError, httpStatus: Int?, defaultServer: Boolean = false): ErrorKind {
        // Brave can return 401 for a plan restriction, not just for a rejected key.
        val status = when (error.code?.trim()) {
            CODE_SUBSCRIPTION_TOKEN_INVALID -> 401
            CODE_OPTION_NOT_IN_PLAN, CODE_RESOURCE_NOT_ALLOWED -> 403
            CODE_QUOTA_LIMITED -> 402
            CODE_RATE_LIMITED -> 429
            else -> error.status ?: httpStatus
        }
        return when {
            status == 401 -> ErrorKind.InvalidKey
            status == 403 -> ErrorKind.PlanRefusal
            status == 402 -> failure(SearchException.Kind.OUT_OF_CREDITS, OUT_OF_CREDITS_MESSAGE)
            status == 429 -> failure(SearchException.Kind.RATE_LIMITED, RATE_LIMITED_MESSAGE)
            defaultServer || (status != null && status in 500..599) -> failure(SearchException.Kind.SERVER, SERVER_MESSAGE)
            else -> failure(SearchException.Kind.UNKNOWN, unknownMessage(error.detail))
        }
    }

    private fun failure(kind: SearchException.Kind, message: String) =
        ErrorKind.Failure(SearchException(kind, message))

    private fun unknownMessage(detail: String?): String =
        detail?.trim()?.take(MAX_ERROR_DETAIL)?.takeIf { it.isNotEmpty() } ?: UNKNOWN_MESSAGE

    private fun braveError(body: String?): BraveError {
        val root = body?.let(::parseJsonObject) ?: return BraveError(null, null, null)
        val error = root["error"] as? JsonObject
        if (error != null) {
            return BraveError(
                status = (error["status"] as? JsonPrimitive)?.let(::intValue),
                code = error.string("code") ?: root.string("code"),
                detail = error.string("detail") ?: root.string("detail"),
            )
        }
        return BraveError(
            status = (root["status"] as? JsonPrimitive)?.let(::intValue),
            code = root.string("code"),
            detail = root.string("detail"),
        )
    }

    private fun intValue(primitive: JsonPrimitive): Int? =
        primitive.intOrNull ?: primitive.content.trim().toIntOrNull()

    private fun parseJsonObject(text: String): JsonObject? =
        runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonObject

    /**
     * Executes [request] on [Dispatchers.IO] and runs [handle] in a child coroutine so cancelling the
     * caller cancels the OkHttp call (and the blocking body read) instead of waiting for the next chunk.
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

    /** Minimal SSE reader: dispatches each `data:` event payload (comments and other fields are ignored). */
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
                    if (payload == DONE) return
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
        if (data.isNotEmpty()) onPayload(data.toString())
    }

    private fun composeQuery(request: AskRequest): String {
        if (request.history.isEmpty()) return request.query.take(MAX_QUERY_LENGTH)
        val suffix = "\n\nFollow-up question: ${request.query}"
        if (suffix.length >= MAX_QUERY_LENGTH) return request.query.take(MAX_QUERY_LENGTH)

        val header = "Earlier in this conversation:"
        val budget = MAX_QUERY_LENGTH - suffix.length
        val sections = ArrayDeque<String>()
        var used = header.length
        for (turn in request.historyFor(Provider.BRAVE).takeLast(MAX_HISTORY_TURNS).asReversed()) {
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

    private fun searchQuery(query: String): String = queryWords(query).joinToString(" ").takeCodePoints(MAX_SEARCH_QUERY_LENGTH)

    /**
     * `q` of the web-search fallback. A first question is sent as [searchQuery] makes it. A follow-up
     * is preceded by the thread's earlier questions (the last [MAX_HISTORY_TURNS], as on the Answers
     * path), which a keyword search needs to resolve "it" and the like. Within Brave's limits the most
     * recent are kept first and older ones drop out before the new question loses a word. Only the
     * questions are sent, never an answer, whichever provider gave it.
     */
    private fun fallbackQuery(request: AskRequest): String {
        val question = searchQuery(request.query)
        var words = queryWords(question).size
        var length = question.codePointLength()
        val earlier = ArrayDeque<String>()
        for (turn in request.history.takeLast(MAX_HISTORY_TURNS).asReversed()) {
            val previous = searchQuery(turn.query)
            if (previous.isEmpty() || previous.equals(question, ignoreCase = true) ||
                earlier.any { it.equals(previous, ignoreCase = true) }
            ) {
                continue
            }
            val previousWords = queryWords(previous).size
            if (words + previousWords > MAX_QUERY_WORDS || length + 1 + previous.codePointLength() > MAX_SEARCH_QUERY_LENGTH) break
            earlier.addFirst(previous)
            words += previousWords
            length += 1 + previous.codePointLength()
        }
        return (earlier + question).filter { it.isNotEmpty() }.joinToString(" ")
    }

    /** Words split on any Unicode white space (an ideographic space too), at most [MAX_QUERY_WORDS]. */
    private fun queryWords(text: String): List<String> =
        text.trim().split(QUERY_SPACE).filter { it.isNotEmpty() }.take(MAX_QUERY_WORDS)

    private fun topicQuery(topic: DiscoverTopic): String = when (topic) {
        DiscoverTopic.TOP -> "world news"
        DiscoverTopic.TECH -> "technology and science news"
        DiscoverTopic.BUSINESS -> "business and finance news"
        DiscoverTopic.CULTURE -> "arts, culture and entertainment news"
        DiscoverTopic.SPORTS -> "sports news"
    }

    /** Removes HTML tags and decodes the entities Brave emits; null when nothing readable is left. */
    private fun clean(value: String?): String? {
        if (value.isNullOrBlank()) return null
        return decodeHtmlEntities(value.replace(HTML_TAG, " "))
            .replace(WHITESPACE, " ")
            .trim()
            .takeIf { it.isNotEmpty() }
    }

    private fun isoDate(value: String?): String? {
        val instant = publishedInstant(value) ?: return null
        return ISO_DATE_FORMAT.format(instant)
    }

    private fun publishedInstant(value: String?): Instant? {
        if (value.isNullOrBlank()) return null
        return runCatching { Instant.parse(value) }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(value).toInstant() }.getOrNull()
            ?: runCatching { LocalDateTime.parse(value).toInstant(ZoneOffset.UTC) }.getOrNull()
            ?: runCatching { LocalDate.parse(value).atStartOfDay(ZoneOffset.UTC).toInstant() }.getOrNull()
    }

    private fun mapFailure(error: Throwable): Throwable = when {
        error is CancellationException -> error
        error is SearchException -> error
        error is InvalidKeySignal -> unauthorizedFailure()
        error is IOException -> networkFailure(error)
        else -> SearchException(SearchException.Kind.UNKNOWN, UNKNOWN_MESSAGE, error)
    }

    private fun unauthorizedFailure() = SearchException(
        SearchException.Kind.UNAUTHORIZED,
        "Your Brave Search API key was rejected. Check it in Settings.",
    )

    private fun missingKeyFailure() = SearchException(
        SearchException.Kind.UNAUTHORIZED,
        "This request needs a Brave Search API key. Sign in with a Brave Search API key to continue.",
    )

    private fun networkFailure(cause: IOException) = SearchException(
        SearchException.Kind.NETWORK,
        "Could not reach Brave Search. Check your connection and try again.",
        cause,
    )

    /** Internal marker for a rejected key that only [withKey] handles. */
    private class InvalidKeySignal : Exception()

    /** Internal marker for a plan refusal on the Answers endpoint. */
    private class PlanRefusalSignal : Exception()

    private data class BraveError(val status: Int?, val code: String?, val detail: String?)

    private sealed interface ErrorKind {
        data object InvalidKey : ErrorKind
        data object PlanRefusal : ErrorKind
        data class Failure(val exception: SearchException) : ErrorKind
    }

    private class AnswerState(val parser: AnswerStreamParser) {
        val sources: MutableList<Source> = mutableListOf()
        val urlNumbers: MutableMap<String, Int> = HashMap()
        val blindspots: MutableList<String> = mutableListOf()
        var textSeen: Boolean = false

        /** Any answer text sent, citation markers included. */
        var textSent: Boolean = false
    }

    private companion object {
        const val ANSWERS_PATH = "/res/v1/chat/completions"
        const val WEB_SEARCH_PATH = "/res/v1/web/search"
        const val NEWS_SEARCH_PATH = "/res/v1/news/search"
        const val SUBSCRIPTION_HEADER = "X-Subscription-Token"
        const val MODEL = "brave"
        const val ACCEPT_JSON = "application/json"
        const val ACCEPT_SSE = "text/event-stream"
        const val DONE = "[DONE]"
        const val STATUS_SEARCHING = "Searching the web"
        const val FALLBACK_RESULTS = 10
        const val NEWS_RESULTS = 20
        const val FRESHNESS_DAYS = 3L
        /** In characters (code points), so an emoji or a rare ideograph counts once and is never cut in half. */
        const val MAX_SEARCH_QUERY_LENGTH = 400
        const val MAX_QUERY_WORDS = 50
        const val MAX_SNIPPET = 300
        const val MAX_ERROR_DETAIL = 200
        const val MAX_QUERY_LENGTH = 4000
        const val MAX_HISTORY_TURNS = 3
        const val MAX_HISTORY_ANSWER = 500
        const val CODE_SUBSCRIPTION_TOKEN_INVALID = "SUBSCRIPTION_TOKEN_INVALID"
        const val CODE_OPTION_NOT_IN_PLAN = "OPTION_NOT_IN_PLAN"
        const val CODE_RESOURCE_NOT_ALLOWED = "RESOURCE_NOT_ALLOWED"
        const val CODE_QUOTA_LIMITED = "QUOTA_LIMITED"
        const val CODE_RATE_LIMITED = "RATE_LIMITED"
        const val OUT_OF_CREDITS_MESSAGE =
            "Your Brave Search API plan has used up its credits or usage limit. Add credits or raise the limit, then try again."
        const val RATE_LIMITED_MESSAGE = "Brave Search is rate-limiting requests. Try again in a moment."
        const val SERVER_MESSAGE = "Brave Search had a server error. Try again in a moment."
        const val UNREADABLE_MESSAGE = "Brave Search sent a reply the app couldn't read. Try again."
        const val UNKNOWN_MESSAGE = "Something went wrong talking to Brave Search."
        const val FALLBACK_INTRO =
            "Your Brave Search API key's plan doesn't include Answers, so here are the top search results instead."
        const val FALLBACK_NO_RESULTS = "Brave Search found no results for this question."
        const val FALLBACK_PLAN_REFUSAL_MESSAGE =
            "Your Brave Search API key's plan includes neither Answers nor web search. Use a key from a plan that includes them."
        const val STREAM_PLAN_REFUSAL_MESSAGE =
            "Brave Search stopped this answer partway: your API key's plan doesn't include it. Try another mode."
        const val NEWS_PLAN_REFUSAL_MESSAGE =
            "Your Brave Search API key's plan doesn't include news search, so Discover can't load stories. Use a key from a plan that includes the Search API."
        val JSON_MEDIA_TYPE = "application/json".toMediaType()
        val ISO_DATE_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)
    }
}

/** Host without a leading "www." plus a readable last path segment, e.g. "Lady gaga discography – example.com". */
internal fun readableTitle(url: String): String {
    val host = runCatching { URI(url).host }.getOrNull()
        ?.removePrefix("www.")
        ?.takeIf { it.isNotBlank() }
        ?: url
    val segment = runCatching { URI(url).path }.getOrNull()
        ?.split('/')
        ?.lastOrNull { it.isNotBlank() }
        ?: return host
    val decoded = runCatching { URLDecoder.decode(segment, "UTF-8") }.getOrDefault(segment)
    val stem = decoded.replace(TITLE_EXTENSION, "")
    if (!looksLikeWords(stem)) return host
    val words = stem
        .replace('-', ' ')
        .replace('_', ' ')
        .replace('+', ' ')
        .replace(WHITESPACE, " ")
        .trim()
    if (words.isEmpty()) return host
    return "${words.replaceFirstChar { it.uppercaseChar() }} – $host"
}

private fun looksLikeWords(stem: String): Boolean {
    if (stem.count { it.isLetter() } < 3) return false
    return !stem.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }
}

private val TITLE_EXTENSION = Regex("(?i)\\.(html?|php|aspx?|shtml)$")
private val HTML_TAG = Regex("<[^>]+>")
private val WHITESPACE = Regex("\\s+")
private val HTML_ENTITY = Regex("&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[a-zA-Z][a-zA-Z0-9]{1,9});")

/** The named entities search results use in titles and snippets; `nbsp` becomes a plain space. */
private val NAMED_ENTITIES: Map<String, String> = mapOf(
    "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ",
    "ndash" to "–", "mdash" to "—", "hellip" to "…", "middot" to "·", "bull" to "•",
    "lsquo" to "‘", "rsquo" to "’", "ldquo" to "“", "rdquo" to "”", "laquo" to "«", "raquo" to "»",
    "copy" to "©", "reg" to "®", "trade" to "™", "deg" to "°", "euro" to "€", "pound" to "£",
    "times" to "×", "eacute" to "é",
)

/**
 * Decodes named and numeric HTML entities in one pass, so `&amp;lt;` becomes `&lt;` and no
 * further. An entity that is unknown or names no character stays as written.
 */
internal fun decodeHtmlEntities(text: String): String = HTML_ENTITY.replace(text) { match ->
    val name = match.groupValues[1]
    when {
        name.startsWith("#x") || name.startsWith("#X") -> codePointText(name.drop(2).toIntOrNull(16))
        name.startsWith("#") -> codePointText(name.drop(1).toIntOrNull())
        else -> NAMED_ENTITIES[name]
    } ?: match.value
}

/** The character for [codePoint]; null for a control character, a surrogate or a value outside Unicode. */
private fun codePointText(codePoint: Int?): String? {
    if (codePoint == null || !Character.isValidCodePoint(codePoint)) return null
    if (codePoint == 0xA0) return " "
    if (codePoint in 0xD800..0xDFFF || Character.isISOControl(codePoint)) return null
    return String(Character.toChars(codePoint))
}

/** Unicode white space: on the JVM `\s` alone matches only ASCII spaces. */
private val QUERY_SPACE = Regex("[\\s\\p{Z}\\u0085]+")

private fun String.codePointLength(): Int = codePointCount(0, length)

/** At most the first [count] code points; [String.take] counts UTF-16 units and can split a surrogate pair. */
private fun String.takeCodePoints(count: Int): String =
    substring(0, offsetByCodePoints(0, minOf(count, codePointLength())))

/** An asterisk that is not surrounded by spaces, so Markdown could read it as emphasis. */
private val EMPHASIS_ASTERISK = Regex("""(?<!\s)\*|\*(?!\s)""")

/** An underscore that is not inside a word, so Markdown could read it as emphasis. */
private val EMPHASIS_UNDERSCORE = Regex("""(?<![\p{L}\p{N}])_|_(?![\p{L}\p{N}])""")

private fun JsonObject.string(name: String): String? =
    (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.nonBlank(name: String): String? =
    string(name)?.trim()?.takeIf { it.isNotEmpty() }
