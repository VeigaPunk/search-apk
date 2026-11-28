package com.searchapk.app.ui.thread

import com.searchapk.app.core.AppSettings
import com.searchapk.app.core.SearchThread
import com.searchapk.app.core.Turn
import com.searchapk.app.core.TurnStatus
import com.searchapk.app.core.savesHistory
import com.searchapk.app.ui.components.providerNames

/** The thread as every export format writes it: only the turns whose answers are kept. */
internal fun exportedThread(thread: SearchThread, settings: AppSettings): SearchThread =
    thread.copy(turns = thread.turns.filter { settings.savesHistory(it.provider) })

private fun SearchThread.turnsNotKept(settings: AppSettings): List<Turn> = turns.filterNot { settings.savesHistory(it.provider) }

/** Why Export is off: the thread has turns but none of them is kept. Null when there is something to export. */
internal fun exportDisabledReason(thread: SearchThread, settings: AppSettings): String? {
    val notKept = thread.turnsNotKept(settings)
    if (notKept.isEmpty() || notKept.size < thread.turns.size) return null
    return "Answers from ${providerNames(notKept.mapNotNull { it.provider })} are not kept, so there is nothing to export."
}

/** The export sheet's line about the answers it leaves out, naming each provider once; null when none is. */
internal fun exportLeftOutNote(thread: SearchThread, settings: AppSettings): String? {
    val notKept = thread.turnsNotKept(settings)
    if (notKept.isEmpty()) return null
    val from = providerNames(notKept.mapNotNull { it.provider })
    return if (notKept.size == 1) "1 answer from $from is not included." else "${notKept.size} answers from $from are not included."
}

/** Why Share thread is off when the thread has turns but none of them is kept. */
internal fun shareDisabledReason(thread: SearchThread, settings: AppSettings): String? {
    val notKept = thread.turnsNotKept(settings)
    if (notKept.isEmpty() || notKept.size < thread.turns.size) return null
    return "Answers from ${providerNames(notKept.mapNotNull { it.provider })} are not kept, so there is nothing to share."
}

/** Export formats share one deterministic, title-derived safe filename. */
internal fun exportFileName(thread: SearchThread, extension: String): String {
    val name = thread.title.trim()
        .replace(Regex("[\u0000/\\:*?\"<>|]"), " - ")
        .replace(Regex("\\s+"), " ")
        .trim().take(60).trimEnd(' ', '.', '-')
    return name.ifBlank { "Search thread" } + "." + extension
}

internal enum class ExportStyle { TITLE, HEADING, QUESTION, BODY, SOURCE, NOTE }
internal data class ExportBlock(val text: String, val style: ExportStyle)
internal data class ExportParagraph(val blocks: List<ExportBlock>)

/** A thread titled after its first question does not repeat that heading in the export. */
private fun SearchThread.titledByFirstQuestion(): Boolean {
    val question = turns.firstOrNull()?.query?.trim()?.replace(Regex("\\s+"), " ") ?: return false
    val shown = title.trim()
    return question == shown || (shown.endsWith('…') && question.startsWith(shown.dropLast(1)))
}

private fun SearchThread.exportTitle(): String =
    if (titledByFirstQuestion()) turns.first().query.trim() else title.trim()

/** Styled content shared with the PDF renderer, without flattening answer line breaks. */
internal fun exportParagraphs(thread: SearchThread): List<ExportParagraph> = buildList {
    val skipFirstHeading = thread.titledByFirstQuestion()
    add(ExportParagraph(listOf(ExportBlock(thread.exportTitle(), ExportStyle.TITLE))))
    thread.turns.forEachIndexed { turnIndex, turn ->
        if (turnIndex > 0 || !skipFirstHeading) add(ExportParagraph(listOf(ExportBlock(turn.query.trim(), ExportStyle.QUESTION))))
        val answer = turn.answer.trim()
        if (answer.isNotEmpty()) {
            markdownToExportBlocks(answer).forEach { add(ExportParagraph(listOf(it))) }
            add(ExportParagraph(listOf(ExportBlock(turn.answerCredit(), ExportStyle.NOTE))))
        } else {
            add(ExportParagraph(listOf(ExportBlock(turn.emptyAnswerNote(), ExportStyle.NOTE))))
        }
        if (turn.sources.isNotEmpty()) {
            add(ExportParagraph(listOf(ExportBlock("Sources", ExportStyle.SOURCE)) + turn.sources.mapIndexed { index, source ->
                val title = source.title.trim().ifBlank { source.url.trim() }
                ExportBlock("[${index + 1}] $title — ${source.url.trim()}", ExportStyle.SOURCE)
            }))
        }
    }
}

internal fun threadMarkdown(thread: SearchThread): String = buildString {
    val skipFirstHeading = thread.titledByFirstQuestion()
    append("# ").append(exportHeading(thread.exportTitle())).append('\n')
    thread.turns.forEachIndexed { turnIndex, turn ->
        if (turnIndex > 0 || !skipFirstHeading) append("\n## ").append(exportHeading(turn.query)).append('\n')
        append('\n')
        val answer = turn.answer.trim()
        append(answer.ifEmpty { turn.emptyAnswerNote() }).append('\n')
        if (answer.isNotEmpty()) append('\n').append(turn.answerCredit()).append('\n')
        if (turn.sources.isNotEmpty()) {
            append("\nSources\n\n")
            turn.sources.forEachIndexed { index, source ->
                val title = source.title.trim().ifBlank { source.url.trim() }
                append(index + 1).append(". [").append(escapeMarkdownText(title, heading = false)).append("](")
                append(markdownDestination(source.url)).append(")\n")
            }
        }
    }
}

/** A literal single-line heading, with Markdown markers escaped instead of becoming structure. */
private fun exportHeading(value: String): String {
    val literal = value.trim().replace(Regex("\\s+"), " ")
    return escapeMarkdownText(literal, heading = true)
        .replace(Regex("^(\\d+)([.)])(?=\\s)")) { "${it.groupValues[1]}\\${it.groupValues[2]}" }
}

private fun escapeMarkdownText(value: String, heading: Boolean): String = buildString {
    value.forEach { char ->
        if (char in "\\`*[]<>_" || (heading && char in "#>")) append('\\')
        append(char)
    }
}

/** Angle brackets keep spaces and parentheses in one inline-link destination. */
private fun markdownDestination(url: String): String = buildString {
    append('<')
    url.trim().forEach { char ->
        when {
            char.isWhitespace() -> append("%20")
            char == '\\' -> append("%5C")
            char == '<' -> append("%3C")
            char == '>' -> append("%3E")
            else -> append(char)
        }
    }
    append('>')
}

internal fun threadPlainText(thread: SearchThread): String =
    exportParagraphs(thread).joinToString("\n\n") { it.blocks.joinToString("\n") { block -> block.text } } + "\n"

private fun Turn.emptyAnswerNote(): String = when (status) {
    TurnStatus.FAILED -> "Answer failed." + error?.trim()?.takeIf { it.isNotEmpty() }?.let { " $it" }.orEmpty()
    TurnStatus.STOPPED -> "Answer stopped before completion."
    else -> "No answer was saved."
}

/** Markdown to readable text with heading metadata retained for the styled PDF renderer. */
private fun markdownToExportBlocks(markdown: String): List<ExportBlock> {
    val headings = markdownHeadings(markdown)
    return markdownToPlainText(markdown).split("\n\n").map { paragraph ->
        val index = headings.indexOf(paragraph)
        if (index >= 0) {
            headings.removeAt(index)
            ExportBlock(paragraph, ExportStyle.HEADING)
        } else {
            ExportBlock(paragraph, ExportStyle.BODY)
        }
    }
}

/** Source headings outside code blocks, ordered as the converted paragraphs are encountered. */
private fun markdownHeadings(markdown: String): MutableList<String> {
    val headings = mutableListOf<String>()
    var fence: ExportFence? = null
    markdown.lineSequence().forEach { line ->
        val current = fence
        if (current != null) {
            if (current.closes(line)) fence = null
        } else {
            val opening = ExportFence.openedBy(line)
            if (opening != null) fence = opening
            else if (heading.containsMatchIn(line)) headings += stripInlineMarkup(line).trim()
        }
    }
    return headings
}

/** Markdown to readable text, retaining citation markers, table rows and code contents. */
internal fun markdownToPlainText(markdown: String): String {
    val lines = markdown.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    val out = StringBuilder()
    var fence: ExportFence? = null
    lines.forEach { line ->
        val current = fence
        if (current != null) {
            if (current.closes(line)) fence = null else out.append(line.trimEnd()).append('\n')
            return@forEach
        }
        val opening = ExportFence.openedBy(line)
        if (opening != null) {
            fence = opening
            return@forEach
        }
        if (tableDivider.matches(line) || horizontalRule.matches(line)) return@forEach
        var text = stripInlineMarkup(line)
        if (text.trimStart().startsWith('|')) {
            val cells = text.trim().trim('|').split('|').map { it.trim() }
            text = "| " + cells.joinToString(" | ") + " |"
        }
        out.append(text.trimEnd()).append('\n')
    }
    return out.toString().replace(Regex("\n{3,}"), "\n\n").trim('\n')
}
private class ExportFence(private val char: Char, private val length: Int) {
    fun closes(line: String): Boolean {
        val body = line.trimEnd('\n', '\r')
        if (body.leadingIndent() > 3) return false
        val text = body.trimStart(' ')
        val run = text.takeWhile { it == char }.length
        return run >= length && text.substring(run).isBlank()
    }

    companion object {
        fun openedBy(line: String): ExportFence? {
            if (line.leadingIndent() > 3) return null
            val text = line.trimStart(' ')
            val char = text.firstOrNull()?.takeIf { it == '`' || it == '~' } ?: return null
            val run = text.takeWhile { it == char }
            if (run.length < 3) return null
            if (char == '`' && '`' in text.substring(run.length)) return null
            return ExportFence(char, run.length)
        }
    }
}

private fun String.leadingIndent(): Int {
    var width = 0
    for (c in this) {
        when (c) {
            ' ' -> width++
            '\t' -> width += 4 - width % 4
            else -> return width
        }
    }
    return width
}

private fun stripInlineMarkup(input: String): String {
    var text = input.replace(heading, "").replace(quote, "")
    text = bullet.replace(text) { match ->
        val indent = match.groupValues[1]
        val marker = match.groupValues[3].ifEmpty { "-" }
        indent + marker + " "
    }
    text = text.replace(image) { match ->
        val alt = match.groupValues[1]
        if (alt.isEmpty()) "" else "$alt (${match.groupValues[2]})"
    }
    text = text.replace(link) { "${it.groupValues[1]} (${it.groupValues[2]})" }
    text = text.replace(inlineCode) { it.groupValues[2] }
    repeat(3) { text = emphasis.replace(text) { match -> match.groupValues[2].ifEmpty { match.groupValues[3] } } }
    return text
}

internal val TableDivider = Regex("^\\s*\\|?\\s*:?-{3,}:?\\s*(?:\\|\\s*:?-{3,}:?\\s*)*\\|?\\s*$")
private val tableDivider = TableDivider
private val horizontalRule = Regex("^\\s*(?:[-*_]\\s*){3,}$")
private val image = Regex("!\\[([^\\]]*)]\\(([^)]+)\\)")
private val link = Regex("\\[([^\\]]+)]\\(([^)]+)\\)")
private val heading = Regex("^\\s{0,3}#{1,6}\\s+")
private val quote = Regex("^(\\s*)>\\s?")
private val bullet = Regex("^(\\s*)(?:([-+*])|(\\d{1,9}[.)]))\\s+")
private val inlineCode = Regex("(\\`+)\\s*(.*?)\\s*\\1")
private val emphasis = Regex("(\\*\\*|__|~~)(.*?)\\1|(?<![\\w*])[*_](?=\\S)(.*?)(?<=\\S)[*_](?!\\w)")
