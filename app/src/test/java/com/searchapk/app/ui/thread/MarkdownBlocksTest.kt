package com.searchapk.app.ui.thread

import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.MarkdownParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownBlocksTest {
    private val blocks = MarkdownBlocks()

    private fun update(content: String, links: Map<String, String?> = emptyMap()) =
        blocks.update(MarkdownParser(GFMFlavourDescriptor()).buildMarkdownTreeFromString(content), content, links)

    private fun List<MarkdownBlock>.texts() = map { it.content.substring(it.node.startOffset, it.node.endOffset) }

    @Test
    fun `text added at the end keeps the finished blocks`() {
        val before = update("# Title\n\nFirst paragraph.\n\nSecond")
        val after = update("# Title\n\nFirst paragraph.\n\nSecond one")

        assertSame(before.first(), after.first())
        assertEquals("First paragraph.", after.texts()[before.texts().indexOf("First paragraph.")])
        assertEquals(before.dropLast(1), after.dropLast(1))
        assertNotSame(before.last(), after.last())
        assertEquals("Second one", after.texts().last())
    }

    @Test
    fun `a block whose text changed in place is renewed`() {
        val before = update("One [4]\n\nTwo")
        val after = update("Uno [4]\n\nTwo")

        assertNotSame(before.first(), after.first())
        assertSame(before.last(), after.last())
        assertEquals("Uno [4]", after.texts().first())
    }

    @Test
    fun `a block that turns into another kind is renewed`() {
        update("Heading\n")
        assertEquals("SETEXT_1", update("Heading\n===").first().node.type.name)
    }

    @Test
    fun `a new link definition renews every block`() {
        val before = update("See [docs][d]\n\nMore")
        val after = update("See [docs][d]\n\nMore", mapOf("[d]" to "https://docs.example"))

        assertNotSame(before.first(), after.first())
    }

    @Test
    fun `every update shows its own text while few earlier parses are kept`() {
        val answer = (1..60).joinToString("\n\n") { "Paragraph $it with **bold** text." }
        for (end in 1..answer.length step 7) {
            val content = answer.substring(0, end)
            val shown = update(content)
            assertEquals(content, shown.texts().joinToString(""))
            assertTrue(shown.distinctBy { System.identityHashCode(it.content) }.size <= MarkdownBlocks.MAX_PARSES)
        }
    }
}
