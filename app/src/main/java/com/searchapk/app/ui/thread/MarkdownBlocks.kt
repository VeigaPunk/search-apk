package com.searchapk.app.ui.thread

import org.intellij.markdown.ast.ASTNode

/** One top-level block of an answer: [node] and the text its offsets point into. */
internal class MarkdownBlock(val node: ASTNode, val content: String)

/**
 * Keeps the blocks of a growing answer the same objects from one parse to the next.
 *
 * Every update of a streaming answer is parsed as a whole and yields new nodes for all of it,
 * although text is only added at the end. A block that has not changed is handed back as it was
 * before, so Compose skips it and only the block being written is laid out again.
 */
internal class MarkdownBlocks {
    private var blocks = emptyList<MarkdownBlock>()
    private var links: Any? = null

    /**
     * The top-level blocks of [root], parsed from [content]. [linkDefinitions] are the answer's
     * reference links: blocks resolve them while drawing, so a change of them renews every block.
     */
    fun update(root: ASTNode, content: String, linkDefinitions: Any?): List<MarkdownBlock> {
        val previous = if (links == linkDefinitions) blocks else emptyList()
        links = linkDefinitions
        val next = root.children.mapIndexed { index, node ->
            previous.getOrNull(index)?.takeIf { it.shows(node, content) } ?: MarkdownBlock(node, content)
        }
        // A kept block holds on to the text and tree it came from: past a few of those, start afresh.
        val parses = next.distinctBy { System.identityHashCode(it.content) }.size
        blocks = if (parses > MAX_PARSES) root.children.map { MarkdownBlock(it, content) } else next
        return blocks
    }

    private fun MarkdownBlock.shows(other: ASTNode, otherContent: String): Boolean =
        node.type == other.type && node.startOffset == other.startOffset && node.endOffset == other.endOffset &&
            content.regionMatches(node.startOffset, otherContent, other.startOffset, other.endOffset - other.startOffset)

    internal companion object {
        /** How many earlier parses the blocks may keep in memory. */
        const val MAX_PARSES = 8
    }
}
