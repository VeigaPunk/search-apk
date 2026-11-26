package com.searchapk.app.data.parallel

import com.searchapk.app.core.Source
import java.net.URI
import java.util.TreeMap

/** One `url_citation` annotation; indices are Unicode code-point offsets into the answer text, end exclusive. */
internal data class UrlCitation(val url: String, val title: String?, val startIndex: Int, val endIndex: Int)

/** Answer text with `[n]` markers inserted and the source list those markers index (n = index + 1). */
internal data class CitedAnswer(val text: String, val sources: List<Source>)

/**
 * Inserts `[n]` citation markers into an answer and builds the source list they index.
 *
 * Markers are inserted at citation ends and numbering follows first appearance in the text, so
 * `[n]` always indexes `sources[n - 1]` and no marker exists without its source.
 */
internal object ParallelCitations {

    /** Renders [text] with markers for [citations], followed by every still-uncited entry of [readPages]. */
    fun apply(text: String, citations: List<UrlCitation>, readPages: List<Source>): CitedAnswer {
        val codePointCount = text.codePointCount(0, text.length)
        val ordered = citations.mapIndexedNotNull { index, citation ->
            val url = citation.url.trim()
            if (url.isEmpty()) {
                null
            } else {
                val end = citation.endIndex.coerceIn(0, codePointCount)
                val start = citation.startIndex.coerceIn(0, end)
                PositionedCitation(
                    url = url,
                    key = url.removeSuffix("/"),
                    title = citation.title?.trim()?.takeIf { it.isNotEmpty() },
                    position = markerOffset(text, text.offsetByCodePoints(0, end)),
                    start = start,
                    order = index,
                )
            }
        }.sortedWith(compareBy<PositionedCitation>({ it.position }, { it.start }, { it.order }))

        val firstTitles = HashMap<String, String>()
        for (citation in ordered) {
            val title = citation.title ?: continue
            if (citation.key !in firstTitles) firstTitles[citation.key] = title
        }

        val numberByKey = LinkedHashMap<String, Int>()
        val numbersAt = TreeMap<Int, MutableSet<Int>>()
        val citedSources = ArrayList<Source>()
        for (citation in ordered) {
            val number = numberByKey.getOrPut(citation.key) {
                citedSources += Source(
                    url = citation.url,
                    title = firstTitles[citation.key] ?: pageSource(citation.url).title,
                )
                citedSources.size
            }
            numbersAt.getOrPut(citation.position) { sortedSetOf<Int>() }.add(number)
        }

        val sources = ArrayList<Source>(citedSources.size + readPages.size)
        sources += citedSources
        val knownKeys = numberByKey.keys.toMutableSet()
        for (page in readPages) {
            if (knownKeys.add(page.url.trim().removeSuffix("/"))) sources += page
        }

        return CitedAnswer(text = insertMarkers(text, numbersAt), sources = sources)
    }

    /** Source for a page known only by URL: title = host without a leading "www.", or the URL when it has no host. */
    fun pageSource(url: String): Source {
        val trimmed = url.trim()
        val host = try {
            URI(trimmed).host
        } catch (_: Exception) {
            null
        }
        val title = host
            ?.trim()
            ?.removePrefix("www.")
            ?.takeIf { it.isNotEmpty() }
            ?: trimmed
        return Source(url = trimmed, title = title)
    }

    private fun insertMarkers(text: String, numbersAt: Map<Int, Set<Int>>): String {
        if (text.isEmpty() || numbersAt.isEmpty()) return text
        val builder = StringBuilder(text.length + numbersAt.size * 4)
        var cursor = 0
        for ((position, numbers) in numbersAt) {
            builder.append(text, cursor, position)
            for (number in numbers) builder.append('[').append(number).append(']')
            cursor = position
        }
        builder.append(text, cursor, text.length)
        return builder.toString()
    }

    private fun markerOffset(text: String, endOffset: Int): Int {
        var position = endOffset
        while (position > 0 && text[position - 1].isWhitespace()) position--
        while (
            position in 1 until text.length &&
            text[position - 1].isLetterOrDigit() &&
            text[position].isLetterOrDigit()
        ) {
            position++
        }
        return position
    }

    private data class PositionedCitation(
        val url: String,
        val key: String,
        val title: String?,
        val position: Int,
        val start: Int,
        val order: Int,
    )
}
