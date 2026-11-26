package com.searchapk.app.data.threads

import org.intellij.markdown.MarkdownElementTypes as Md
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.getTextInNode
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.LinkMap
import org.intellij.markdown.parser.MarkdownParser

private val marker = Regex("""\[(\d+(?:\s*,\s*\d+)*)]""")

/** App citations parse as unresolved reference links. Real links and code keep their original bytes. */
internal fun stripHistoryCitations(answer: String, sourceCount: Int): String {
    if (sourceCount == 0 || !marker.containsMatchIn(answer)) return answer
    val root = MarkdownParser(GFMFlavourDescriptor()).buildMarkdownTreeFromString(answer)
    val links = LinkMap.buildLinkMap(root, answer)
    val result = StringBuilder()
    var copied = 0

    fun removeMarker(node: ASTNode) {
        val label = node.getTextInNode(answer)
        val numbers = marker.matchEntire(label)?.groupValues?.get(1) ?: return
        if (links.getLinkInfo(label) != null || numbers.split(',').any { (it.trim().toIntOrNull() ?: 0) !in 1..sourceCount }) return
        result.append(answer, copied, node.startOffset)
        val next = answer.getOrNull(node.endOffset)
        if (result.endsWith(' ') && (next == null || next.isWhitespace() || next in ".,;:!?")) result.setLength(result.length - 1)
        copied = node.endOffset
    }

    fun visit(node: ASTNode) {
        when (node.type) {
            Md.SHORT_REFERENCE_LINK -> removeMarker(node)
            Md.FULL_REFERENCE_LINK -> {
                // Adjacent citations [1][2] look like one reference link unless [2] has a definition.
                val parts = node.children
                if (parts.size == 2 && parts.all { marker.matches(it.getTextInNode(answer)) } &&
                    links.getLinkInfo(parts.last().getTextInNode(answer)) == null) parts.forEach(::removeMarker)
            }
            Md.CODE_FENCE, Md.CODE_BLOCK, Md.CODE_SPAN, Md.INLINE_LINK, Md.IMAGE, Md.LINK_DEFINITION -> Unit
            else -> node.children.forEach(::visit)
        }
    }
    visit(root)
    return if (copied == 0) answer else result.append(answer, copied, answer.length).toString()
}
