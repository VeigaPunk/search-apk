package com.searchapk.app.ui.library

import com.searchapk.app.core.AppSettings
import com.searchapk.app.core.SearchThread
import com.searchapk.app.core.TurnStatus
import com.searchapk.app.core.savesHistory
import com.searchapk.app.ui.home.localDate
import com.searchapk.app.ui.home.relativeTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

enum class RecencyGroup(val label: String) {
    TODAY("Today"),
    YESTERDAY("Yesterday"),
    PREVIOUS_7_DAYS("Previous 7 days"),
    OLDER("Older"),
}

/** Calendar-day bucket of [epochMillis] relative to [nowMillis] in [zone]. */
fun recencyGroup(epochMillis: Long, nowMillis: Long, zone: ZoneId): RecencyGroup =
    when (ChronoUnit.DAYS.between(localDate(epochMillis, zone), localDate(nowMillis, zone))) {
        in Long.MIN_VALUE..0L -> RecencyGroup.TODAY
        1L -> RecencyGroup.YESTERDAY
        in 2L..7L -> RecencyGroup.PREVIOUS_7_DAYS
        else -> RecencyGroup.OLDER
    }

data class LibraryRow(
    val id: String,
    val title: String,
    /** One line of plain text: the latest answer without Markdown or citation markers. */
    val preview: String,
    val timeLabel: String,
    val sourceCount: Int,
    /** The thread's last turn is still being answered. */
    val streaming: Boolean,
    /** False when none of the thread's turns is kept: it is shown for this session only and marked "Not saved". */
    val saved: Boolean = true,
)

data class LibrarySection(val group: RecencyGroup, val rows: List<LibraryRow>)

data class LibraryUiState(
    val sections: List<LibrarySection> = emptyList(),
    /** No saved threads at all (as opposed to none matching the search). */
    val empty: Boolean = true,
    /** False until the first grouping finishes, so neither empty state flashes on entry. */
    val loaded: Boolean = true,
) {
    val noMatches: Boolean get() = loaded && !empty && sections.isEmpty()
}

/**
 * The parts of a row that depend only on the thread, so they can be cached per `updatedAt`;
 * [searchText] is the lower-cased title and questions the search field matches against.
 */
internal class RowContent(val title: String, val preview: String, val sourceCount: Int, val streaming: Boolean, val searchText: String)

internal fun rowContent(thread: SearchThread): RowContent {
    val last = thread.turns.lastOrNull()
    val title = thread.title.ifBlank { thread.turns.firstOrNull()?.query.orEmpty() }.trim()
    val streaming = last?.status == TurnStatus.STREAMING
    val preview = when {
        last == null -> ""
        last.answer.isNotBlank() -> answerPreview(last.answer)
        streaming -> last.statusMessage ?: thread.turns.lastOrNull { it.answer.isNotBlank() }?.let { answerPreview(it.answer) } ?: "Searching…"
        else -> thread.turns.lastOrNull { it.answer.isNotBlank() }?.let { answerPreview(it.answer) } ?: last.error ?: "The answer couldn't be finished."
    }
    val sourceCount = thread.turns.flatMap { turn -> turn.sources.map { it.url } }.distinct().size
    val searchText = buildString {
        append(title.lowercase())
        thread.turns.forEach { append('\n').append(it.query.lowercase()) }
    }
    return RowContent(title, preview, sourceCount, streaming, searchText)
}

/** Whether any of [thread]'s turns is kept; a thread with none lives only until the app closes. */
internal fun keepsThread(thread: SearchThread, settings: AppSettings): Boolean =
    thread.turns.any { settings.savesHistory(it.provider) }

/**
 * Groups [threads] (filtered by [query] over titles and questions) into recency sections, newest
 * first; [settings] decides which rows are marked as not saved.
 */
internal fun buildLibrary(
    threads: List<SearchThread>,
    query: String,
    nowMillis: Long,
    zone: ZoneId,
    settings: AppSettings,
    content: (SearchThread) -> RowContent = ::rowContent,
): LibraryUiState {
    val needle = query.trim().lowercase()
    val sections = threads
        .sortedByDescending { it.updatedAt }
        .mapNotNull { thread ->
            val c = content(thread)
            if (needle.isNotEmpty() && needle !in c.searchText) return@mapNotNull null
            recencyGroup(thread.updatedAt, nowMillis, zone) to LibraryRow(
                id = thread.id,
                title = c.title,
                preview = c.preview,
                timeLabel = relativeTime(thread.updatedAt, nowMillis, zone),
                sourceCount = c.sourceCount,
                streaming = c.streaming,
                saved = keepsThread(thread, settings),
            )
        }
        .groupBy({ it.first }, { it.second })
        .toSortedMap()
        .map { (group, rows) -> LibrarySection(group, rows) }
    return LibraryUiState(sections = sections, empty = threads.isEmpty())
}

private val FencedCode = Regex("```[\\s\\S]*?(?:```|$)")
private val Image = Regex("!\\[[^\\]]*]\\([^)]*\\)")
private val LinkedCitation = Regex("\\s*\\[\\^?\\d+]\\([^)]*\\)")
private val Link = Regex("\\[([^\\]]+)]\\([^)]*\\)")
private val Citation = Regex("\\s*\\[\\^?\\d+(?:\\s*[,–-]\\s*\\^?\\d+)*]")
private val BracketCitation = Regex("\\s*【[^】]*】")
private val Html = Regex("<[^>]+>")
private val HorizontalRule = Regex("(?m)^\\s*(?:[-*_]\\s*){3,}$")
private val TableRule = Regex("(?m)^\\s*\\|?\\s*:?-{3,}:?\\s*(?:\\|\\s*:?-{3,}:?\\s*)*\\|?\\s*$")
private val LinePrefix = Regex("(?m)^\\s*(?:#{1,6}\\s+|>\\s?|[-*+]\\s+|\\d+[.)]\\s+)+")
private val HeadingLine = Regex("(?m)^\\s{0,3}#{1,6}\\s+([^\\r\\n]+)")
private val StrongOrStrike = Regex("(\\*\\*|__|~~)(.+?)\\1")
private val Emphasis = Regex("(?<![\\w*])[*_](?=\\S)(.+?)(?<=\\S)[*_](?![\\w*])")
private val Whitespace = Regex("\\s+")

/**
 * Plain one-line preview of a Markdown answer: code blocks, images, citation markers
 * (`[1]`, `[1, 2]`, `[^3]`, `[1](url)`, `【1】`), headings, quotes, list markers, tables and
 * emphasis are removed; link text is kept; whitespace collapses. Capped at [maxLength] chars.
 *
 * A long answer is read only as far as the preview needs: a streaming one is previewed again on
 * every update, and its opening lines nearly always fill the cap.
 */
fun answerPreview(markdown: String, maxLength: Int = 280): String {
    val lineEnd = if (markdown.length > PREVIEW_WINDOW) markdown.lastIndexOf('\n', PREVIEW_WINDOW) else -1
    val opening = if (lineEnd > 0) plainText(markdown.substring(0, lineEnd)) else ""
    val text = if (opening.length > maxLength) opening else plainText(markdown)
    return if (text.length <= maxLength) text else text.take(maxLength).trimEnd() + "…"
}

/** How much of an answer [answerPreview] reads before it falls back to the whole. */
private const val PREVIEW_WINDOW = 2_000

private fun plainText(markdown: String): String {
    var text = markdown
    text = FencedCode.replace(text, " ")
    text = Image.replace(text, "")
    text = LinkedCitation.replace(text, "")
    text = Link.replace(text, "$1")
    text = Citation.replace(text, "")
    text = BracketCitation.replace(text, "")
    text = Html.replace(text, "")
    text = HorizontalRule.replace(text, " ")
    text = TableRule.replace(text, " ")
    text = HeadingLine.replace(text) { it.groupValues[1].trimEnd() + ". " }
    text = LinePrefix.replace(text, "")
    text = text.replace('|', ' ').replace("`", "")
    text = StrongOrStrike.replace(text, "$2")
    text = Emphasis.replace(text, "$1")
    return Whitespace.replace(text, " ").trim()
}
