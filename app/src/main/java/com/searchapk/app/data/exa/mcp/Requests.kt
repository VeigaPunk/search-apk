package com.searchapk.app.data.exa.mcp

import com.searchapk.app.core.AskRequest
import com.searchapk.app.core.DiscoverTopic
import com.searchapk.app.core.Focus
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.Turn
import com.searchapk.app.data.AnswerLanguage
import com.searchapk.app.data.historyFor
import com.searchapk.app.data.threads.stripHistoryCitations
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

internal const val WEB_SEARCH = "web_search_exa"
internal const val ADVANCED_SEARCH = "web_search_advanced_exa"
internal const val AGENT_RUN = "agent_run"

/** Tool arguments for the answer pipeline and the Discover feed. */
internal object Requests {
    private const val HISTORY_TURNS = 3
    private const val HISTORY_ANSWER_CHARS = 500
    private const val MAX_OBJECTIVE = 4_000
    private val WHITESPACE = Regex("""\s+""")

    // ---- web_search_exa -------------------------------------------------------------------

    /**
     * Early sources for [request]. A follow-up also carries the previous question so pronouns
     * ("how old is he?") still find the right pages; the objective explains the conversation
     * and the [Focus] source preference when the server's schema takes one.
     */
    fun webSearch(request: AskRequest, search: McpTool?): JsonObject = buildJsonObject {
        val question = request.query.trim()
        val previous = earlierQuestions(request.history).lastOrNull()
        put("query", if (previous == null) question else "${previous.take(200)} $question")
        put("numResults", numResults(request.mode))
        if (search?.accepts("objective") == true) put("objective", objective(request))
    }

    private fun numResults(mode: SearchMode) = when (mode) {
        SearchMode.FAST -> 6
        SearchMode.SEARCH -> 8
        SearchMode.PRO -> 10
        SearchMode.RESEARCH -> 12
    }

    private fun objective(request: AskRequest): String = buildString {
        append("Find pages that directly answer: \"").append(request.query.trim()).append('"')
        val earlier = earlierQuestions(request.history)
        if (earlier.isNotEmpty()) {
            append(". It is a follow-up in a conversation that earlier asked: ")
            append(earlier.joinToString("; ") { "\"${it.take(200)}\"" })
        }
        append(". Rank specific, authoritative pages first; skip thin, off-topic or duplicate pages.")
        sourcePreference(request.focus)?.let { append(' ').append(it) }
    }.take(MAX_OBJECTIVE)

    private fun earlierQuestions(history: List<Turn>) =
        history.map { it.query.trim() }.filter { it.isNotEmpty() }.takeLast(HISTORY_TURNS)

    // ---- agent_run ------------------------------------------------------------------------


    /**
     * A new Agent run that writes the answer, its sources and three follow-up questions. A
     * server without `systemPrompt` still gets the language rules in its query.
     */
    fun agentRun(request: AskRequest, agent: McpTool): JsonObject = buildJsonObject {
        if (agent.accepts("systemPrompt")) {
            put("query", agentQuery(request))
            put("systemPrompt", systemPrompt(request.mode, request.focus))
        } else {
            put("query", agentQuery(request) + "\n\n" + AnswerLanguage.RULE + " " + AnswerLanguage.RELATED_RULE)
        }
        if (agent.accepts("outputSchema")) put("outputSchema", ANSWER_SCHEMA)
        effort(request.mode, agent.allowedValues("effort"))?.let { put("effort", it) }
    }

    /** Continues waiting on a run that reported `status: "running"`. */
    fun agentResume(runId: String): JsonObject = buildJsonObject { put("runId", runId) }

    /**
     * Fixed-price efforts keep each mode's cost and latency predictable: FAST and SEARCH use the
     * two quickest efforts, PRO the API's recommended default, RESEARCH the most thorough fixed
     * effort. The metered `auto` / `ultra` efforts are never used. Falls back along the list
     * when the server's enum lacks a value; null (server default) when it has none of them.
     */
    fun effort(mode: SearchMode, allowed: List<String>?): String? {
        val preference = when (mode) {
            SearchMode.FAST -> listOf("minimal", "low")
            SearchMode.SEARCH -> listOf("low")
            SearchMode.PRO -> listOf("medium")
            SearchMode.RESEARCH -> listOf("xhigh", "high")
        }
        return if (allowed == null) preference.first() else preference.firstOrNull { it in allowed }
    }

    fun agentQuery(request: AskRequest): String = buildString {
        val earlier = request.historyFor(Provider.EXA).filter { it.query.isNotBlank() }.takeLast(HISTORY_TURNS)
        if (earlier.isNotEmpty()) {
            append("Conversation so far (oldest first):\n")
            earlier.forEach { turn ->
                append("User: ").append(turn.query.trim()).append('\n')
                compactAnswer(turn)?.let { append("Assistant: ").append(it).append('\n') }
            }
            append("\nFollow-up question: ")
        }
        append(request.query.trim())
    }

    private fun compactAnswer(turn: Turn): String? {
        val text = stripHistoryCitations(turn.answer, turn.sources.size).replace(WHITESPACE, " ").trim()
        if (text.isEmpty()) return null
        if (text.length <= HISTORY_ANSWER_CHARS) return text
        return text.take(HISTORY_ANSWER_CHARS).substringBeforeLast(' ') + "…"
    }

    fun systemPrompt(mode: SearchMode, focus: Focus): String = buildString {
        append(
            "You are the answer engine of a search app. Answer the user's question directly in well-structured Markdown: " +
                "lead with the answer in one or two sentences, then add short sections, bullet lists or a table only where they help. " +
                "No preamble and do not restate the question. ",
        )
        append(
            "Cite sources inline with bracketed numbers such as [1] or [2][3], where the number is the 1-based position of the source " +
                "in the `sources` array you return; list every cited source there exactly once, in citation order. ",
        )
        append("Put the whole Markdown answer in `answer`, and give three short follow-up questions the user is likely to ask next in `relatedQuestions`. ")
        append(
            when (mode) {
                SearchMode.FAST -> "Keep it brief: two to four sentences or a short list."
                SearchMode.SEARCH -> "Keep it concise, around 150 to 300 words."
                SearchMode.PRO -> "Give a thorough answer with short sections, checking key facts across several sources."
                SearchMode.RESEARCH ->
                    "Write an in-depth report with headings that compares sources and notes disagreements or open questions."
            },
        )
        sourcePreference(focus)?.let { append(' ').append(it) }
        // Last, so they outweigh the English instructions above and the language of the sources.
        append(' ').append(AnswerLanguage.RULE).append(' ').append(AnswerLanguage.RELATED_RULE)
    }

    private fun sourcePreference(focus: Focus): String? = when (focus) {
        Focus.WEB -> null
        Focus.ACADEMIC -> "Prefer scholarly sources: peer-reviewed papers, preprints such as arXiv, and university or research-institute pages."
        Focus.NEWS -> "Prefer recent reporting from established news outlets and give dates for time-sensitive facts."
        Focus.SOCIAL -> "Prefer discussions and first-hand experiences on Reddit, X, Hacker News and forums."
        Focus.CODE -> "Prefer official documentation, GitHub repositories and issues, and Stack Overflow; put code in fenced blocks."
    }

    /** Agent API `outputSchema`: the answer, its numbered sources and follow-up questions in one run. */
    val ANSWER_SCHEMA: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("answer") {
                put("type", "string")
                put("description", "The complete answer in Markdown with inline [n] citations, in the language of the user's latest question.")
            }
            putJsonObject("sources") {
                put("type", "array")
                put("maxItems", 20)
                put("description", "Every source cited in the answer, in citation order: [1] is the first entry.")
                putJsonObject("items") {
                    put("type", "object")
                    putJsonObject("properties") {
                        putJsonObject("url") {
                            put("type", "string")
                            put("format", "uri")
                        }
                        putJsonObject("title") { put("type", "string") }
                    }
                    putJsonArray("required") {
                        add("url")
                        add("title")
                    }
                }
            }
            putJsonObject("relatedQuestions") {
                put("type", "array")
                put("maxItems", 3)
                put("description", "Three short follow-up questions, in the language of the user's latest question.")
                putJsonObject("items") { put("type", "string") }
            }
        }
        putJsonArray("required") {
            add("answer")
            add("sources")
            add("relatedQuestions")
        }
    }

    // ---- Discover -------------------------------------------------------------------------
    private const val DISCOVER_DAYS = 2L
    private const val DISCOVER_RESULTS = 30

    private fun discoverQuery(topic: DiscoverTopic) = when (topic) {
        DiscoverTopic.TOP -> "Breaking news story about a major world event"
        DiscoverTopic.TECH -> "News article about a new development in technology or science"
        DiscoverTopic.BUSINESS -> "Financial news article about markets, companies or the economy"
        DiscoverTopic.CULTURE -> "News article about arts and culture: film, music, books, art or television"
        DiscoverTopic.SPORTS -> "Sports news report on a game result or a major sports story"
    }

    /** News category plus a published-date floor: the freshest feed the advanced search offers. */
    fun discoverAdvanced(topic: DiscoverTopic, today: LocalDate): JsonObject = buildJsonObject {
        put("query", discoverQuery(topic))
        put("category", "news")
        put("startPublishedDate", today.minusDays(DISCOVER_DAYS).toString())
        put("numResults", DISCOVER_RESULTS)
        put("enableHighlights", true)
        put("highlightsMaxCharacters", 300)
        put("type", "auto")
    }

    /** Fallback when the advanced search is not offered: a dated query on the plain search tool. */
    fun discoverWebSearch(topic: DiscoverTopic, today: LocalDate, search: McpTool?): JsonObject = buildJsonObject {
        val date = today.format(DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.US))
        put("query", "${discoverQuery(topic)}, published $date")
        put("numResults", DISCOVER_RESULTS)
        if (search?.accepts("objective") == true) {
            put(
                "objective",
                "Individual news articles published on or after ${today.minusDays(DISCOVER_DAYS)}; " +
                    "no home pages, section pages or roundups.",
            )
        }
    }
}
