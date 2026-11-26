package com.searchapk.app.data.parallel

import com.searchapk.app.core.Source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ParallelCitationsTest {

    @Test
    fun insertsMarkerBeforeClosingPeriod() {
        val answer = ParallelCitations.apply(
            text = "Jensen Huang is CEO.",
            citations = listOf(citation("https://nvidia.com", end = 19)),
            readPages = emptyList(),
        )

        assertEquals("Jensen Huang is CEO[1].", answer.text)
        assertEquals(listOf("https://nvidia.com"), answer.sources.map { it.url })
        assertEquals("nvidia.com", answer.sources.single().title)
    }

    @Test
    fun twoUrlsOnTheSameSpanGetConsecutiveNumbers() {
        val answer = ParallelCitations.apply(
            text = "Paris is big.",
            citations = listOf(
                citation("https://a.example", end = 12),
                citation("https://b.example", end = 12),
            ),
            readPages = emptyList(),
        )

        assertEquals("Paris is big[1][2].", answer.text)
        assertEquals(listOf("https://a.example", "https://b.example"), answer.sources.map { it.url })
    }

    @Test
    fun sameUrlCitedTwiceReusesOneNumber() {
        val answer = ParallelCitations.apply(
            text = "Cats are great. Dogs are too.",
            citations = listOf(
                citation("https://cats.example", end = 14),
                citation("https://cats.example", end = 29),
            ),
            readPages = emptyList(),
        )

        assertEquals("Cats are great[1]. Dogs are too.[1]", answer.text)
        assertEquals(listOf("https://cats.example"), answer.sources.map { it.url })
    }

    @Test
    fun numberingFollowsTextPositionNotListOrder() {
        val answer = ParallelCitations.apply(
            text = "alpha beta gamma delta.",
            citations = listOf(
                citation("https://delta.example", end = 22),
                citation("https://gamma.example", end = 16),
            ),
            readPages = emptyList(),
        )

        assertEquals("alpha beta gamma[1] delta[2].", answer.text)
        assertEquals(listOf("https://gamma.example", "https://delta.example"), answer.sources.map { it.url })
    }

    @Test
    fun spanEndingInNewlineKeepsMarkerBeforeTheNewline() {
        val answer = ParallelCitations.apply(
            text = "First line\nSecond line.",
            citations = listOf(citation("https://first.example", end = 11)),
            readPages = emptyList(),
        )

        assertEquals("First line[1]\nSecond line.", answer.text)
    }

    @Test
    fun endInsideWordSnapsToWordEnd() {
        val answer = ParallelCitations.apply(
            text = "Hello wonderful world.",
            citations = listOf(citation("https://wonderful.example", end = 10)),
            readPages = emptyList(),
        )

        assertEquals("Hello wonderful[1] world.", answer.text)
    }

    @Test
    fun endBeyondTextLengthClampsToEnd() {
        val answer = ParallelCitations.apply(
            text = "Short.",
            citations = listOf(citation("https://short.example", end = 999)),
            readPages = emptyList(),
        )

        assertEquals("Short.[1]", answer.text)
    }

    @Test
    fun negativeAndOversizedIndicesDoNotThrow() {
        val answer = ParallelCitations.apply(
            text = "Safe text.",
            citations = listOf(
                citation("https://start.example", start = Int.MIN_VALUE, end = -5),
                citation("https://end.example", start = 0, end = Int.MAX_VALUE),
            ),
            readPages = emptyList(),
        )

        assertEquals("[1]Safe text.[2]", answer.text)
        assertEquals(listOf("https://start.example", "https://end.example"), answer.sources.map { it.url })
    }

    @Test
    fun blankUrlIsIgnored() {
        val answer = ParallelCitations.apply(
            text = "Hello world.",
            citations = listOf(citation("   ", end = 5)),
            readPages = emptyList(),
        )

        assertEquals("Hello world.", answer.text)
        assertEquals(emptyList<Source>(), answer.sources)
    }

    @Test
    fun codePointIndicesLandAfterAnEmoji() {
        val answer = ParallelCitations.apply(
            text = "😀 Paris is big.",
            citations = listOf(citation("https://paris.example", end = 14)),
            readPages = emptyList(),
        )

        assertEquals("😀 Paris is big[1].", answer.text)
    }

    @Test
    fun uncitedReadPagesAreAppendedWithoutDuplicatingCitedUrls() {
        val other = Source(url = "https://other.example/y", title = "Other")
        val answer = ParallelCitations.apply(
            text = "Read this.",
            citations = listOf(citation("https://nature.com/x", end = 9)),
            readPages = listOf(
                Source(url = "https://nature.com/x/", title = "Nature slash"),
                other,
                Source(url = "https://other.example/y", title = "Other duplicate"),
            ),
        )

        assertEquals("Read this[1].", answer.text)
        assertEquals(listOf("https://nature.com/x", "https://other.example/y"), answer.sources.map { it.url })
        assertEquals(listOf("nature.com", "Other"), answer.sources.map { it.title })
        assertSame(other, answer.sources[1])
    }

    @Test
    fun noCitationsLeavesTextUnchangedAndKeepsReadPages() {
        val pages = listOf(Source(url = "https://a.example", title = "A"))
        val answer = ParallelCitations.apply(text = "Hello.", citations = emptyList(), readPages = pages)

        assertEquals("Hello.", answer.text)
        assertEquals(pages, answer.sources)
    }

    @Test
    fun emptyTextWithCitationsKeepsSourcesButWritesNoMarker() {
        val answer = ParallelCitations.apply(
            text = "",
            citations = listOf(
                citation("https://a.example", end = 5),
                citation("https://b.example", end = 6),
            ),
            readPages = emptyList(),
        )

        assertEquals("", answer.text)
        assertEquals(listOf("https://a.example", "https://b.example"), answer.sources.map { it.url })
    }

    @Test
    fun citedTitleIsFirstNonBlankTrimmedTitle() {
        val answer = ParallelCitations.apply(
            text = "Titled answer.",
            citations = listOf(
                citation("https://titled.example", end = 6, title = "  "),
                citation("https://titled.example", end = 13, title = "  Example  "),
            ),
            readPages = emptyList(),
        )

        assertEquals("Example", answer.sources.single().title)
    }

    @Test
    fun pageSourceUsesHostWithoutWwwAndFallsBackToUrl() {
        assertEquals("nature.com", ParallelCitations.pageSource("https://www.nature.com/x").title)
        assertEquals("https://www.nature.com/x", ParallelCitations.pageSource("https://www.nature.com/x").url)
        assertEquals("not a url", ParallelCitations.pageSource("not a url").title)
        assertEquals("not a url", ParallelCitations.pageSource("  not a url  ").title)
    }

    private fun citation(url: String, end: Int, start: Int = 0, title: String? = null) =
        UrlCitation(url = url, title = title, startIndex = start, endIndex = end)
}
