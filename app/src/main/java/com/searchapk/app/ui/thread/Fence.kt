package com.searchapk.app.ui.thread

/**
 * An open Markdown code fence indented by [indent]. Inside a list, a line that starts left of
 * [itemIndent], the column its item's text starts at, leaves the item and so ends the fence.
 */
internal class Fence private constructor(private val char: Char, private val length: Int, private val indent: Int, val itemIndent: Int) {
    fun closes(line: String): Boolean {
        val trimmed = line.trimEnd('\n', '\r')
        if (trimmed.leadingIndent() > indent + 3) return false
        val body = trimmed.trimStart(' ', '\t')
        val run = body.takeWhile { it == char }.length
        return run >= length && body.substring(run).isBlank()
    }

    companion object {
        /** The fence [line] opens, or null; [itemIndent] is 0 outside a list. */
        fun openedBy(line: String, itemIndent: Int): Fence? {
            val indent = line.leadingIndent()
            if (indent > itemIndent + 3) return null
            val body = line.trimStart(' ', '\t')
            val char = body.firstOrNull()?.takeIf { it == '`' || it == '~' } ?: return null
            val run = body.takeWhile { it == char }.length
            if (run < 3) return null
            // A backtick fence's info string may not contain backticks.
            if (char == '`' && '`' in body.substring(run)) return null
            return Fence(char, run, indent, if (indent >= itemIndent) itemIndent else 0)
        }
    }
}

/** A list item's marker with the spaces after it: where it ends, the item's text starts. */
internal val ListMarker = Regex("""[ \t]*(?:[-*+]|\d{1,9}[.)])(?:[ \t]{1,4}|\s|$)""")

internal fun String.leadingIndent(): Int = columns(end = indexOfFirst { it != ' ' && it != '\t' }.let { if (it < 0) length else it })

/** Columns the text before [end] takes, with tab stops every 4. */
internal fun String.columns(end: Int = length): Int {
    var width = 0
    for (i in 0 until end) width += if (this[i] == '\t') 4 - width % 4 else 1
    return width
}
