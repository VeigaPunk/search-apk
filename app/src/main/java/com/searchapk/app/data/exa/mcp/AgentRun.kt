package com.searchapk.app.data.exa.mcp

import com.searchapk.app.core.SearchException
import com.searchapk.app.core.Source
import com.searchapk.app.ui.thread.Citations
import kotlin.time.TimeMark
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** What one `agent_run` call reported. */
internal sealed interface AgentOutcome {
    data class Running(val runId: String) : AgentOutcome

    data class Completed(val answer: String, val sources: List<Source>, val related: List<String>) : AgentOutcome

    companion object {
        /**
         * Reads the agent_run result package: `{success, id, status, outputReady, output: {text,
         * structured, grounding}, usage, costDollars}` as `structuredContent` (or, for clients
         * that only read text, the same object serialized in the text block).
         */
        fun parse(json: Json, result: ToolResult): AgentOutcome {
            val run = result.structured
                ?: runCatching { json.parseToJsonElement(result.text) }.getOrNull().asObject
                ?: throw McpErrors.unreadable()
            return when (run["status"].asString) {
                "running" -> Running(run["id"].asString ?: throw McpErrors.unreadable())
                "completed" -> completed(run["output"].asObject)
                "failed" -> throw McpErrors.agentFailed(run["error"].asObject)
                "cancelled" -> throw SearchException(SearchException.Kind.CANCELLED, "The Exa Agent run was cancelled before it finished.")
                else -> throw McpErrors.unreadable()
            }
        }

        /**
         * The answer comes from our `outputSchema` (`answer`, `sources`, `relatedQuestions`), so
         * its [n] citations match `sources`. A run that returned no structured answer falls back
         * to `output.text` with the run's grounding citations as sources and no related questions.
         */
        private fun completed(output: JsonObject?): Completed {
            val structured = output?.get("structured").asObject
            val structuredAnswer = structured?.get("answer").asString?.takeIf { it.isNotBlank() }
            val answer = (structuredAnswer ?: output?.get("text").asString?.takeIf { it.isNotBlank() })?.trim()
                ?: throw SearchException(SearchException.Kind.SERVER, "Exa Agent finished without writing an answer. Try again.")
            val grounded = output?.get("grounding").asArray.orEmpty().flatMap { citations(it.asObject?.get("citations").asArray) }
            val related = if (structuredAnswer == null) {
                emptyList()
            } else {
                structured?.get("relatedQuestions").asArray.orEmpty()
                    .mapNotNull { it.asString?.trim()?.takeIf(String::isNotEmpty) }
                    .distinct()
                    .take(5)
            }

            if (structuredAnswer == null) {
                return Completed(answer, grounded.distinctBy { SearchResults.normalizeUrl(it.url) }, related)
            }

            // [n] is resolved by position, so duplicates and unusable entries are folded out of the
            // list and the answer's markers are renumbered to match what is left.
            val entries = structured?.get("sources").asArray.orEmpty()
            val cited = mutableListOf<Source>()
            val byUrl = mutableMapOf<String, Int>()
            val positions = entries.map { element ->
                val source = citations(JsonArray(listOf(element))).singleOrNull() ?: return@map null
                byUrl.getOrPut(SearchResults.normalizeUrl(source.url)) {
                    cited += source
                    cited.size
                }
            }
            if (cited.isEmpty()) return Completed(answer, grounded.distinctBy { SearchResults.normalizeUrl(it.url) }, related)
            // A number past the end of `sources` never had a source: it stays as plain text.
            val renumbered = Citations.renumber(answer) { n -> if (n > positions.size) n else positions[n - 1] }
            return Completed(renumbered, cited, related)
        }

        private fun citations(array: JsonArray?): List<Source> = array.orEmpty().mapNotNull { element ->
            val citation = element.asObject ?: return@mapNotNull null
            val url = citation["url"].asString?.trim()?.takeIf(SearchResults::isWebUrl) ?: return@mapNotNull null
            val source = Source(url = url, title = citation["title"].asString?.trim().orEmpty())
            if (source.title.isEmpty()) source.copy(title = source.domain) else source
        }
    }
}

/** Splits an answer at blank lines so it is emitted in the blocks it was written in; the parts join back to [answer]. */
internal fun answerBlocks(answer: String): List<String> {
    val blocks = mutableListOf<String>()
    var start = 0
    Regex("""\n[ \t]*\n""").findAll(answer).forEach { gap ->
        blocks += answer.substring(start, gap.range.last + 1)
        start = gap.range.last + 1
    }
    if (start < answer.length) blocks += answer.substring(start)
    return blocks
}

/**
 * The status line while Exa Agent works: the opening line for a few seconds, then
 * "Researching…", then "Still working — 25 s", with the number of sources the Agent
 * reports in its progress notifications once it reports any.
 */
internal class ResearchProgress(private val opening: String, private val started: TimeMark) {
    @Volatile private var sourcesFound = 0
    private var shown = opening

    /** The current line when it differs from the last one returned; null when nothing changed. */
    @Synchronized
    fun next(): String? = line().takeIf { it != shown }?.also { shown = it }

    /** Takes a progress notification message; returns a new line when it reports more sources. */
    fun update(message: String): String? {
        val count = SOURCE_COUNT.find(message)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        if (count <= sourcesFound) return null
        sourcesFound = count
        return next()
    }

    private fun line(): String {
        val seconds = started.elapsedNow().inWholeSeconds
        val found = sourcesFound
        return when {
            seconds < OPENING_SECONDS -> if (found > 0) "Reading ${sources(found)}" else opening
            seconds < RESEARCHING_SECONDS -> if (found > 0) "Researching · ${sources(found)} found" else "Researching…"
            else -> "Still working — ${elapsed(seconds)}" + if (found > 0) " · ${sources(found)}" else ""
        }
    }

    companion object {
        private const val OPENING_SECONDS = 8
        private const val RESEARCHING_SECONDS = 20
        private val SOURCE_COUNT = Regex("""\b(\d+) sources?\b""")

        fun sources(count: Int) = if (count == 1) "1 source" else "$count sources"

        private fun elapsed(seconds: Long) =
            if (seconds < 60) "$seconds s" else "${seconds / 60} min ${(seconds % 60).toString().padStart(2, '0')} s"
    }
}
