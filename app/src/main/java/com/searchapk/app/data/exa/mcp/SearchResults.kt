package com.searchapk.app.data.exa.mcp

import com.searchapk.app.core.DiscoverItem
import com.searchapk.app.core.Source
import com.searchapk.app.data.publishedInstant
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Parses the result formats of Exa's MCP search tools. */
internal object SearchResults {
    private const val NOT_AVAILABLE = "N/A"
    private const val NO_RESULTS = "No search results found."
    private const val HEADER_LINES = 4
    private val WHITESPACE = Regex("""\s+""")
    private val MARKDOWN_LINK = Regex("""!?\[([^\]]*)]\([^)]*\)""")
    private val TITLE_SUFFIX = Regex("""\s+([|\-–—])\s+([^|\-–—]{1,40})$""")

    /**
     * `web_search_exa` text: optional `Note:` lines, then records separated by a `---` line between
     * blank lines, each `Title:`, `URL:`, `Published:`, `Author:` (`N/A` when unknown) followed by
     * `Highlights:` lines or a `Text:` block. Only the start of a record can hold its header: a
     * `Title:` / `URL:` pair inside page text stays page text, so a page cannot add a source.
     */
    fun parseWebSearch(text: String): List<Source> {
        val lines = text.lines()
        val records = mutableListOf<List<String>>()
        var start = 0
        for (i in lines.indices) {
            if (lines[i] == "---" && lines.getOrNull(i - 1)?.isEmpty() == true && lines.getOrNull(i + 1)?.isEmpty() == true) {
                records += lines.subList(start, i)
                start = i + 1
            }
        }
        records += lines.subList(start, lines.size)
        return records.mapNotNull { segment ->
            val head = segment.dropWhile { it.isBlank() || it.startsWith("Note: ") }
            if (head.getOrNull(0)?.startsWith("Title: ") == true && head.getOrNull(1)?.startsWith("URL: ") == true) record(head) else null
        }.distinctBy { normalizeUrl(it.url) }
    }

    private fun record(lines: List<String>): Source? {
        fun header(prefix: String) = lines.take(HEADER_LINES).firstOrNull { it.startsWith(prefix) }
            ?.removePrefix(prefix)?.trim()?.takeUnless { it.isEmpty() || it == NOT_AVAILABLE }

        val url = header("URL: ")?.takeIf(::isWebUrl) ?: return null
        val bodyStart = lines.indexOfFirst { it == "Highlights:" || it.startsWith("Text: ") }
        val body = if (bodyStart < 0) "" else lines.drop(bodyStart).joinToString("\n").removePrefix("Highlights:").removePrefix("Text: ")
        val source = Source(
            url = url,
            title = header("Title: ").orEmpty(),
            publishedDate = header("Published: "),
            author = header("Author: "),
            snippet = snippet(body),
        )
        return if (source.title.isEmpty()) source.copy(title = source.domain) else source
    }

    /**
     * `web_search_advanced_exa` text: the Exa search response as JSON (`results[]` with url, title, image,
     * highlights …), or the server's "No search results found." notice. Anything else is unreadable,
     * not an empty feed.
     */
    fun parseAdvanced(json: Json, text: String): List<DiscoverItem> {
        if (text.startsWith(NO_RESULTS)) return emptyList()
        val root = runCatching { json.parseToJsonElement(text) }.getOrNull().asObject ?: throw McpErrors.unreadable()
        val results = root["results"].asArray ?: throw McpErrors.unreadable()
        return results.mapNotNull { element ->
            val result = element.asObject ?: return@mapNotNull null
            val url = result["url"].asString?.takeIf(::isWebUrl) ?: return@mapNotNull null
            DiscoverItem(
                title = result["title"].asString?.trim().orEmpty(),
                url = url,
                summary = summaryOf(result),
                image = result["image"].asString?.takeIf(::isWebUrl),
                favicon = result["favicon"].asString?.takeIf(::isWebUrl),
                publishedDate = result["publishedDate"].asString,
            )
        }
    }

    private fun summaryOf(result: JsonObject): String? =
        result["summary"].asString?.let(::snippet)
            ?: result["highlights"].asArray?.mapNotNull { it.asString }?.joinToString("\n")?.let(::snippet)
            ?: result["text"].asString?.let(::snippet)

    /**
     * Discover feed: articles only (no home or section pages), one per URL and per headline,
     * newest first, at most [limit].
     */
    fun discoverFeed(items: List<DiscoverItem>, limit: Int = 20): List<DiscoverItem> =
        items.asSequence()
            .filter { it.title.isNotBlank() && isWebUrl(it.url) && !isIndexPage(it.url) }
            .map { it.copy(title = headline(it.title)) }
            .distinctBy { normalizeUrl(it.url) }
            .distinctBy { it.title.lowercase() }
            .sortedWith(compareByDescending { publishedInstant(it.publishedDate) ?: Instant.MIN })
            .take(limit)
            .toList()
    /** A one-paragraph preview of search highlights or page text, without Markdown furniture. */
    fun snippet(raw: String, max: Int = 240): String? {
        val text = raw.lineSequence()
            .map { it.trim() }
            .filterNot { it.isEmpty() || it == "..." || it == "---" || it.startsWith("|") || it.startsWith("![") }
            .map { it.trimStart('#', '>', ' ').replace(MARKDOWN_LINK, "$1").replace("**", "") }
            .joinToString(" ")
            .replace(WHITESPACE, " ")
            .trim()
        if (text.isEmpty()) return null
        if (text.length <= max) return text
        return text.take(max).substringBeforeLast(' ').trimEnd(',', ';', ':', '.', '…') + "…"
    }

    /** "Headline | Site Name" or "Headline - Site" → "Headline", leaving short titles alone. */
    fun headline(title: String): String {
        var result = title.trim()
        repeat(2) {
            val match = TITLE_SUFFIX.find(result) ?: return result
            val (separator, tail) = match.destructured
            val siteName = separator == "|" || (tail.first().isUpperCase() && tail.trim().split(' ').size <= 4)
            val head = result.substring(0, match.range.first).trim()
            if (!siteName || head.length < 25) return result
            result = head
        }
        return result
    }

    /** Host without "www.", path without trailing slash, no fragment or utm_* parameters. */
    fun normalizeUrl(url: String): String {
        val parsed = url.toHttpUrlOrNull() ?: return url.trim()
        val query = parsed.queryParameterNames
            .filterNot { it.startsWith("utm_") }
            .sorted()
            .joinToString("&") { name -> parsed.queryParameterValues(name).joinToString("&") { "$name=$it" } }
        return buildString {
            append(parsed.host.removePrefix("www."))
            append(parsed.encodedPath.trimEnd('/'))
            if (query.isNotEmpty()) append('?').append(query)
        }
    }

    fun isWebUrl(url: String): Boolean = url.toHttpUrlOrNull() != null

    /** Home pages and bare section pages such as `/tech` or `/news`. */
    private fun isIndexPage(url: String): Boolean {
        val segments = url.toHttpUrlOrNull()?.pathSegments?.filter { it.isNotEmpty() } ?: return true
        return segments.isEmpty() ||
            (segments.size == 1 && segments[0].length < 25 && segments[0].none { it == '-' || it == '_' || it.isDigit() })
    }
}
