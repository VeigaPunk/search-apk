package com.searchapk.app.ui.thread

/**
 * Inline citation markers in answer Markdown.
 *
 * Answers cite sources as `[1]`, `[2, 3]` or `[1][2]`, where `n` refers to `sources[n - 1]`.
 * [linkify] rewrites every valid marker into one Markdown link per number, `[n](citation:n)`,
 * so the renderer can draw it as a citation pill and route its tap to the source.
 *
 * Left untouched: fenced and indented code blocks, inline code spans, escaped brackets, markers
 * with a number outside `1..sourceCount`, and anything that is part of a Markdown link
 * (`[1](url)`, `[text][1]`, `[1]: url`, link text such as `[see [1]](url)`).
 */
internal object Citations {
    const val SCHEME = "citation:"

    /** Citation number encoded in a link destination produced by [linkify], or null for any other link. */
    fun numberOf(destination: String): Int? =
        if (destination.startsWith(SCHEME)) destination.substring(SCHEME.length).toIntOrNull() else null

    fun linkify(markdown: String, sourceCount: Int) = rewrite(markdown, sourceCount) { n -> "[$n]($SCHEME$n)" }

    /** Rewrites each `[n]` to `[mapping(n)]`; a marker whose mapping is null (its source was dropped) is removed. */
    fun renumber(markdown: String, mapping: (Int) -> Int?) =
        rewrite(markdown, Int.MAX_VALUE) { n -> mapping(n)?.let { "[$it]" }.orEmpty() }

    /** Finished answers hide markers whose sources never arrived; streaming answers remain verbatim. */
    fun displayable(markdown: String, sourceCount: Int, streaming: Boolean): String =
        if (streaming) markdown else renumber(markdown) { n -> n.takeIf { it == 0 || it <= sourceCount } }

    private fun rewrite(markdown: String, sourceCount: Int, mapping: (Int) -> String): String {
        if ('[' !in markdown) return markdown
        val definitions = referenceLabels(markdown)
        val out = StringBuilder(markdown.length + 64)
        val prose = StringBuilder()
        fun flushProse() {
            if (prose.isNotEmpty()) {
                InlineScanner(prose.toString(), sourceCount, definitions, out, mapping).run()
                prose.setLength(0)
            }
        }

        var fence: Fence? = null
        var previousBlank = true
        var inIndentedCode = false
        /** Column where the current list item's text starts, 0 outside a list; code in it is indented 4 more. */
        var itemIndent = 0
        for (line in markdown.splitLinesKeepingEnds()) {
            val open = fence
            if (open != null) {
                out.append(line)
                if (open.closes(line)) fence = null
                previousBlank = false
                continue
            }
            val opening = Fence.openedBy(line)
            if (opening != null) {
                flushProse()
                out.append(line)
                fence = opening
                previousBlank = false
                inIndentedCode = false
                continue
            }
            val blank = line.isBlank()
            val indent = if (blank) 0 else line.leadingIndent()
            if (!blank && indent >= itemIndent + 4 && (previousBlank || inIndentedCode)) {
                flushProse()
                out.append(line)
                inIndentedCode = true
                previousBlank = false
                continue
            }
            if (!blank) {
                inIndentedCode = false
                itemIndent = ListMarker.matchAt(line, 0)?.value?.trimEnd('\n', '\r')?.length ?: minOf(itemIndent, indent)
            }
            if (!blank && DefinitionLine.matchesAt(line, 0)) {
                flushProse()
                out.append(line)
            } else {
                prose.append(line)
            }
            previousBlank = blank
        }
        flushProse()
        return out.toString()
    }

    private class InlineScanner(
        private val s: String,
        private val sourceCount: Int,
        private val definitions: Set<String>,
        private val out: StringBuilder,
        private val mapping: (Int) -> String,
    ) {
        private var i = 0
        private var lastCitationEnd = -1

        fun run() {
            while (i < s.length) {
                when (s[i]) {
                    '\\' -> copy(minOf(i + 2, s.length))
                    '`' -> codeSpan()
                    '<' -> autolink()
                    '[' -> bracket()
                    else -> copy(plainEnd())
                }
            }
        }

        /** End of the run of ordinary characters starting at [i]. */
        private fun plainEnd(): Int {
            var end = i + 1
            while (end < s.length) {
                when (s[end]) {
                    '\\', '`', '<', '[' -> return end
                }
                end++
            }
            return end
        }

        private fun copy(end: Int) {
            out.append(s, i, end)
            i = end
        }

        private fun codeSpan() {
            var run = i
            while (run < s.length && s[run] == '`') run++
            val length = run - i
            var search = run
            while (search < s.length) {
                val close = s.indexOf('`', search)
                if (close < 0) break
                var closeEnd = close
                while (closeEnd < s.length && s[closeEnd] == '`') closeEnd++
                if (closeEnd - close == length) {
                    copy(closeEnd)
                    return
                }
                search = closeEnd
            }
            // No closing run: the backticks are literal text.
            copy(run)
        }

        private fun autolink() {
            val match = Autolink.matchAt(s, i)
            if (match != null) copy(match.range.last + 1) else copy(i + 1)
        }

        private fun bracket() {
            val citation = Marker.matchAt(s, i)
            if (citation != null && convertCitation(citation)) return

            // Not a citation: copy whole links verbatim so markers inside them stay untouched.
            val close = matchingClose(i, '[', ']')
            if (close >= 0) {
                val next = s.getOrNull(close + 1)
                if (next == '(') {
                    val end = matchingClose(close + 1, '(', ')')
                    if (end >= 0) {
                        copy(end + 1)
                        return
                    }
                } else if (next == '[') {
                    val end = matchingClose(close + 1, '[', ']')
                    if (end >= 0) {
                        copy(end + 1)
                        return
                    }
                }
            }
            copy(i + 1)
        }

        private fun convertCitation(match: MatchResult): Boolean {
            val end = match.range.last + 1
            val next = s.getOrNull(end)
            val label = match.groupValues[1]
            // `[1](url)` is a link. (`[1]: url` definitions never get here: their lines are copied verbatim.)
            if (next == '(') return false
            if (definitions.isNotEmpty() && normalize(label) in definitions) return false
            if (definitions.isNotEmpty() && next == '[') {
                val labelEnd = matchingClose(end, '[', ']')
                if (labelEnd >= 0 && normalize(s.substring(end + 1, labelEnd)) in definitions) return false
            }
            if (i > 0 && s[i - 1] == ']' && lastCitationEnd != i) return false
            if (i > 0 && s[i - 1] == '!') return false

            val numbers = label.split(',').map { it.trim().toIntOrNull() ?: return false }
            if (numbers.any { it !in 1..sourceCount }) return false

            val before = out.length
            numbers.forEach { n -> out.append(mapping(n)) }
            // A removed marker takes the space in front of it along: "fact [3]." becomes "fact."
            if (out.length == before && out.endsWith(' ')) out.setLength(before - 1)
            i = end
            lastCitationEnd = end
            return true
        }

        /** Index of the bracket closing the one at [open], or -1 (stops at a paragraph break). */
        private fun matchingClose(open: Int, openChar: Char, closeChar: Char): Int {
            var depth = 0
            var j = open
            while (j < s.length) {
                val c = s[j]
                when {
                    c == '\\' -> j++
                    c == openChar -> depth++
                    c == closeChar -> {
                        depth--
                        if (depth == 0) return j
                    }
                    c == '\n' && s.getOrNull(j + 1).let { it == '\n' || it == '\r' } -> return -1
                }
                j++
            }
            return -1
        }
    }

    private class Fence(private val char: Char, private val length: Int) {
        fun closes(line: String): Boolean {
            val trimmed = line.trimEnd('\n', '\r')
            if (trimmed.leadingIndent() > 3) return false
            val body = trimmed.trimStart(' ')
            val run = body.takeWhile { it == char }.length
            return run >= length && body.substring(run).isBlank()
        }

        companion object {
            fun openedBy(line: String): Fence? {
                if (line.leadingIndent() > 3) return null
                val body = line.trimStart(' ')
                val char = body.firstOrNull()?.takeIf { it == '`' || it == '~' } ?: return null
                val run = body.takeWhile { it == char }.length
                if (run < 3) return null
                // A backtick fence's info string may not contain backticks.
                if (char == '`' && '`' in body.substring(run)) return null
                return Fence(char, run)
            }
        }
    }

    private val Marker = Regex("""\[\s*(\d{1,3}(?:\s*,\s*\d{1,3})*)\s*]""")
    private val Autolink = Regex("""<[A-Za-z][A-Za-z0-9+.\-]{1,31}:[^\s<>]*>""")
    private val DefinitionLine = Regex("""^ {0,3}\[[^\]]+]:""")
    private val DefinitionLabel = Regex("""^ {0,3}\[([^\]]+)]:""", RegexOption.MULTILINE)
    private val Whitespace = Regex("""\s+""")
    private val ListMarker = Regex("""[ \t]*(?:[-*+]|\d{1,9}[.)])(?:[ \t]{1,4}|\s|$)""")

    private fun referenceLabels(markdown: String): Set<String> =
        if ("]:" !in markdown) emptySet() else DefinitionLabel.findAll(markdown).mapTo(HashSet()) { normalize(it.groupValues[1]) }

    private fun normalize(label: String) = label.trim().replace(Whitespace, " ").lowercase()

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

    private fun String.splitLinesKeepingEnds(): List<String> {
        val lines = ArrayList<String>()
        var start = 0
        while (start < length) {
            val nl = indexOf('\n', start)
            val end = if (nl < 0) length else nl + 1
            lines += substring(start, end)
            start = end
        }
        return lines
    }
}
