package com.searchapk.app.data.brave

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What one piece of Brave's answer stream means to the app. */
internal sealed interface StreamPiece {
    data class Text(val text: String) : StreamPiece
    data class Citation(val url: String, val favicon: String?, val snippet: String?) : StreamPiece
    data class Progress(val message: String) : StreamPiece
    data class Blindspots(val text: String) : StreamPiece
}

/**
 * Incremental parser for the `delta.content` strings of Brave's Answers stream. Tags may arrive whole in one
 * delta, split across several deltas, or glued to ordinary text; text is released as soon as it cannot be
 * the start of a tag.
 */
internal class AnswerStreamParser(private val json: Json) {
    private val buffer = StringBuilder()
    private var capturing: Tag? = null

    fun feed(content: String): List<StreamPiece> {
        buffer.append(content)
        val pieces = mutableListOf<StreamPiece>()
        while (true) {
            val tag = capturing
            if (tag != null) {
                val end = buffer.indexOf(tag.close)
                if (end < 0) break
                val body = buffer.substring(0, end)
                buffer.delete(0, end + tag.close.length)
                capturing = null
                pieceFor(tag.name, body)?.let { pieces.add(it) }
                continue
            }
            val opening = buffer.indexOf("<")
            if (opening < 0) {
                addText(pieces, buffer.toString())
                buffer.setLength(0)
                break
            }
            if (opening > 0) {
                addText(pieces, buffer.substring(0, opening))
                buffer.delete(0, opening)
            }
            val start = TAGS.firstOrNull { buffer.startsWithText(it.open) }
            if (start != null) {
                buffer.delete(0, start.open.length)
                capturing = start
                continue
            }
            val marker = MARKERS.firstOrNull { buffer.startsWithText(it) }
            if (marker != null) {
                buffer.delete(0, marker.length)
                continue
            }
            // A lone "<" (or the head of a tag) may still grow into a tag, so hold it until more text arrives.
            if (TOKENS.any { buffer.isProperPrefixOf(it) }) break
            addText(pieces, "<")
            buffer.deleteCharAt(0)
        }
        return pieces
    }

    /** End of stream: releases held text; drops an unterminated captured tag. */
    fun finish(): List<StreamPiece> {
        val pieces = mutableListOf<StreamPiece>()
        if (capturing == null) addText(pieces, buffer.toString())
        buffer.setLength(0)
        capturing = null
        return pieces
    }

    private fun pieceFor(tag: String, body: String): StreamPiece? = when (tag) {
        TAG_CITATION -> citation(body)
        TAG_USAGE -> null
        TAG_QUERIES -> queriesPiece(body)
        TAG_ANALYZING -> StreamPiece.Progress("Reading sources")
        TAG_THINKING -> StreamPiece.Progress("Choosing the best sources")
        TAG_PROGRESS -> StreamPiece.Progress("Researching")
        TAG_BLINDSPOTS -> body.trim().takeIf { it.isNotEmpty() }?.let { StreamPiece.Blindspots(it) }
        else -> null
    }

    private fun citation(body: String): StreamPiece.Citation? {
        val citation = runCatching { json.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: return null
        val url = citation.stringValue("url") ?: return null
        return StreamPiece.Citation(
            url = url,
            favicon = citation.stringValue("favicon"),
            snippet = citation.stringValue("snippet")?.let(::plainSnippet),
        )
    }

    private fun queriesPiece(body: String): StreamPiece.Progress {
        val queries = queriesOf(body)
        val message = when (queries.size) {
            0 -> "Searching the web"
            1 -> "Searching for “${queries.first().take(MAX_QUERY)}”"
            else -> "Searching for “${queries.first().take(MAX_QUERY)}” and ${queries.size - 1} more"
        }
        return StreamPiece.Progress(message)
    }

    private fun queriesOf(body: String): List<String> {
        val element = runCatching { json.parseToJsonElement(body) }.getOrNull()
        val values = when (element) {
            is JsonArray -> element.stringValues()
            is JsonObject -> (element.entries.firstOrNull { it.value is JsonArray }?.value as? JsonArray)
                ?.stringValues()
                .orEmpty()
            else -> body.lines()
        }
        return values.map { it.trim() }.filter { it.isNotEmpty() }
    }
}

/** A tag whose body is captured verbatim until its closing token arrives. */
private class Tag(val name: String) {
    val open = "<$name>"
    val close = "</$name>"
}

private const val TAG_CITATION = "citation"
private const val TAG_USAGE = "usage"
private const val TAG_QUERIES = "queries"
private const val TAG_ANALYZING = "analyzing"
private const val TAG_THINKING = "thinking"
private const val TAG_PROGRESS = "progress"
private const val TAG_BLINDSPOTS = "blindspots"

private const val MAX_SNIPPET = 300
private const val MAX_QUERY = 80

private val TAGS = listOf(
    Tag(TAG_CITATION),
    Tag(TAG_USAGE),
    Tag(TAG_QUERIES),
    Tag(TAG_ANALYZING),
    Tag(TAG_THINKING),
    Tag(TAG_PROGRESS),
    Tag(TAG_BLINDSPOTS),
)

/** `<answer>` markers carry no meaning for the app: the text between them streams like any other text. */
private val MARKERS = listOf("<answer>", "</answer>")

private val TOKENS = TAGS.flatMap { listOf(it.open, it.close) } + MARKERS

private val HTML_TAGS = Regex("<[^>]+>")
private val WHITESPACE = Regex("\\s+")

/** Appends [text] to [pieces], merging with a Text piece produced earlier by the same feed/finish call. */
private fun addText(pieces: MutableList<StreamPiece>, text: String) {
    if (text.isEmpty()) return
    val last = pieces.lastOrNull()
    if (last is StreamPiece.Text) {
        pieces[pieces.lastIndex] = StreamPiece.Text(last.text + text)
    } else {
        pieces.add(StreamPiece.Text(text))
    }
}

private fun StringBuilder.startsWithText(token: String): Boolean {
    if (length < token.length) return false
    for (index in token.indices) if (this[index] != token[index]) return false
    return true
}

private fun StringBuilder.isProperPrefixOf(token: String): Boolean {
    if (length >= token.length) return false
    for (index in 0 until length) if (this[index] != token[index]) return false
    return true
}

private fun JsonObject.stringValue(name: String): String? =
    (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }

private fun JsonArray.stringValues(): List<String> =
    mapNotNull { element -> (element as? JsonPrimitive)?.takeIf { it.isString }?.content }

private fun plainSnippet(snippet: String): String? =
    snippet.replace(HTML_TAGS, "")
        .replace(WHITESPACE, " ")
        .trim()
        .take(MAX_SNIPPET)
        .takeIf { it.isNotEmpty() }
