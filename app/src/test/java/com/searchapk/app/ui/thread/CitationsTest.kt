package com.searchapk.app.ui.thread

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CitationsTest {

    private fun cite(n: Int) = "[$n](citation:$n)"

    private fun linkify(text: String, sources: Int = 3) = Citations.linkify(text, sources)

    @Test
    fun `markers in range become citation links`() {
        assertEquals("Exa is a search engine${cite(1)}.", linkify("Exa is a search engine[1]."))
        assertEquals("Fast ${cite(3)} and good ${cite(2)}", linkify("Fast [3] and good [2]"))
    }

    @Test
    fun `markers out of range stay as written`() {
        assertEquals("Claim [4].", linkify("Claim [4]."))
        assertEquals("Claim [0].", linkify("Claim [0]."))
        assertEquals("Claim [1].", linkify("Claim [1].", sources = 0))
    }

    @Test
    fun `grouped markers become one link per number`() {
        assertEquals("Both${cite(1)}${cite(2)}.", linkify("Both[1, 2]."))
        assertEquals("Both ${cite(1)}${cite(3)}.", linkify("Both [1][3]."))
        assertEquals("Spaced ${cite(2)}${cite(3)}", linkify("Spaced [ 2 ,3 ]"))
    }

    @Test
    fun `a group with any number out of range stays as written`() {
        assertEquals("Mixed [2, 9].", linkify("Mixed [2, 9]."))
    }

    @Test
    fun `fenced code blocks are left alone`() {
        val text = """
            Use arrays[1]:
            ```kotlin
            val x = list[1]
            ```
            ~~~
            y[2]
            ~~~
            Done [2].
        """.trimIndent()
        val expected = """
            Use arrays${cite(1)}:
            ```kotlin
            val x = list[1]
            ```
            ~~~
            y[2]
            ~~~
            Done ${cite(2)}.
        """.trimIndent()
        assertEquals(expected, linkify(text))
    }

    @Test
    fun `an unclosed fence while streaming protects the rest`() {
        assertEquals("See ${cite(1)}\n```\nxs[1]\n", linkify("See [1]\n```\nxs[1]\n"))
    }

    @Test
    fun `inline code and indented code are left alone`() {
        assertEquals("Call `xs[1]` and ``a[2]`` here ${cite(3)}", linkify("Call `xs[1]` and ``a[2]`` here [3]"))
        assertEquals("Intro ${cite(1)}\n\n    code[2]\n", linkify("Intro [1]\n\n    code[2]\n"))
    }

    @Test
    fun `paragraphs inside a list item are cited and its code is left alone`() {
        assertEquals("1. Item ${cite(1)}\n\n    More ${cite(2)}\n", linkify("1. Item [1]\n\n    More [2]\n"))
        assertEquals("- Item\n\n      code[2]\n", linkify("- Item\n\n      code[2]\n"))
        assertEquals("- A\n    - B\n\n      More ${cite(3)}\n", linkify("- A\n    - B\n\n      More [3]\n"))
        assertEquals("- Item\n\nOutside\n\n    code[2]\n", linkify("- Item\n\nOutside\n\n    code[2]\n"))
    }

    @Test
    fun `tabs in list items count as columns`() {
        assertEquals("-\tItem\n\n\tMore ${cite(2)}\n\n\t\tcode[2]\n", linkify("-\tItem\n\n\tMore [2]\n\n\t\tcode[2]\n"))
    }

    @Test
    fun `fenced code inside a list item is left alone`() {
        fun text(first: String, second: String) = "1. Run $first\n\n    ```py\n    a[1]\n\n        b[2]\n    ```\n\n    Then $second\n"
        assertEquals(text(cite(1), cite(2)), linkify(text("[1]", "[2]")))
        // Still streaming: the fence is open, so everything in it is code.
        assertEquals("- Run\n\n  ~~~\n  a[1]\n\n      b[2]", linkify("- Run\n\n  ~~~\n  a[1]\n\n      b[2]"))
        // The next item ends a fence that was never closed.
        assertEquals("- Run\n\n  ~~~\n  a[1]\n- Next ${cite(2)}", linkify("- Run\n\n  ~~~\n  a[1]\n- Next [2]"))
    }

    @Test
    fun `a finished answer keeps bracketed numbers in a list item's code`() {
        val text = "1. Run\n\n    ```py\n    first = xs[7]\n    ```\n"
        assertEquals(text, Citations.displayable(text, sourceCount = 2, streaming = false))
    }

    @Test
    fun `existing links are left alone`() {
        assertEquals("[1](https://a.example)", linkify("[1](https://a.example)"))
        assertEquals("[see [1]](https://a.example) then ${cite(2)}", linkify("[see [1]](https://a.example) then [2]"))
        assertEquals("![1](https://img.example/x.png)", linkify("![1](https://img.example/x.png)"))
        assertEquals("<https://a.example/[1]>", linkify("<https://a.example/[1]>"))
    }

    @Test
    fun `reference links and their definitions are left alone`() {
        val text = "Read [the docs][1] and [2].\n\n[1]: https://docs.example\n[2]: https://two.example\n"
        assertEquals(text, linkify(text))
    }

    @Test
    fun `escaped and partial markers are left alone`() {
        assertEquals("""Literal \[1] here""", linkify("""Literal \[1] here"""))
        assertEquals("Streaming [1", linkify("Streaming [1"))
        assertEquals("Footnote [^1]", linkify("Footnote [^1]"))
    }

    @Test
    fun `finished answer without sources removes markers without duplicate spaces`() {
        assertEquals(
            "Sales rose. Costs fell.\n\nA third claim.",
            Citations.displayable("Sales rose [1]. Costs fell[2][3].\n\nA third claim [4].", sourceCount = 0, streaming = false),
        )
    }

    @Test
    fun `finished answer removes only unmatched markers`() {
        assertEquals(
            "First [1], second [2], grouped [1], absent. Zero [0].",
            Citations.displayable("First [1], second [2], grouped [1, 3], absent [3]. Zero [0].", 2, streaming = false),
        )
    }

    @Test
    fun `streaming answer keeps unmatched markers`() {
        val text = "Partial [1], then [2][3]."
        assertEquals(text, Citations.displayable(text, sourceCount = 0, streaming = true))
    }

    @Test
    fun `finished answer does not remove bracketed numbers from code or links`() {
        val text = "Inline `[1]`, a [1](https://a.example), and a [reference][1].\n\n" +
            "```text\nvalues[2]\n```\n\n[1]: https://a.example\n"
        assertEquals(text, Citations.displayable(text, sourceCount = 0, streaming = false))
    }

    @Test
    fun `citation numbers are read back only from citation links`() {
        assertEquals(12, Citations.numberOf("citation:12"))
        assertNull(Citations.numberOf("https://example.com"))
        assertNull(Citations.numberOf("citation:x"))
    }
}
