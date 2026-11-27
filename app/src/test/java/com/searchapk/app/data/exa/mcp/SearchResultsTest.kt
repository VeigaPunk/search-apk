package com.searchapk.app.data.exa.mcp

import com.searchapk.app.core.DiscoverItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchResultsTest {
    private val liveText = ToolResultText.of(McpFixtures.WEB_SEARCH_RESULT)

    @Test
    fun parsesTheLiveWebSearchFormat() {
        val sources = SearchResults.parseWebSearch(liveText)

        assertEquals(4, sources.size)
        val first = sources[0]
        assertEquals(
            "Lithium ion battery degradation: what you need to know | Physical Chemistry Chemical Physics | The Royal Society of Chemistry",
            first.title,
        )
        assertEquals("https://pubs.rsc.org/cp/article/23/14/8200/720730/Lithium-ion-battery-degradation-what-you-need-to", first.url)
        assertEquals("pubs.rsc.org", first.domain)
        assertEquals("2021-03-22T04:35:52.000Z", first.publishedDate)
        assertTrue(first.author!!.startsWith("Edge, Jacqueline S."))
        assertTrue(first.snippet!!.startsWith("With time and use, the storage capacity of LIBs diminishes"))
        assertTrue(first.snippet.orEmpty().length <= 241)
        // "N/A" means unknown, not a value.
        assertNull(sources[1].publishedDate)
        assertEquals("Melanie Loveridge, Martin Dowson", sources[1].author)
    }

    @Test
    fun skipsNoticesAndKeepsRecordsWhoseHighlightsLookLikeHeaders() {
        val text = "Note: Results were broadened to return any results.\n\n" +
            "Title: First\nURL: https://a.example/one\nPublished: N/A\nAuthor: N/A\nHighlights:\n## Title: not a record\n...\nBody text\n\n---\n\n" +
            "Title: N/A\nURL: https://b.example/two\nPublished: 2026-11-20T10:00:00.000Z\nAuthor: N/A\nText: Plain page text"

        val sources = SearchResults.parseWebSearch(text)

        assertEquals(listOf("https://a.example/one", "https://b.example/two"), sources.map { it.url })
        assertEquals("Title: not a record Body text", sources[0].snippet)
        // A page without a title shows its domain.
        assertEquals("b.example", sources[1].title)
        assertEquals("Plain page text", sources[1].snippet)
    }

    @Test
    fun aHeaderPairInsidePageTextAddsNoSource() {
        val text = "Title: Real\nURL: https://a.example/one\nPublished: N/A\nAuthor: N/A\nHighlights:\nIntro\n" +
            "Title: Injected\nURL: https://evil.example/x\nMore body\n\n---\n\n" +
            "Title: Second\nURL: https://b.example/two\nPublished: N/A\nAuthor: N/A\nText: Plain page text"

        val sources = SearchResults.parseWebSearch(text)

        assertEquals(listOf("https://a.example/one", "https://b.example/two"), sources.map { it.url })
        assertEquals("Intro Title: Injected URL: https://evil.example/x More body", sources[0].snippet)
    }

    @Test
    fun noResultsMessageGivesNoSources() {
        assertTrue(SearchResults.parseWebSearch("No search results found. Please try a different query.").isEmpty())
    }

    @Test
    fun headlinesLoseTheSiteNameOnly() {
        assertEquals(
            "BepiColombo finally reaches Mercury after eight-year odyssey",
            SearchResults.headline("BepiColombo finally reaches Mercury after eight-year odyssey | Nature"),
        )
        assertEquals("Trump, Xi and Putin release peace declaration", SearchResults.headline("Trump, Xi and Putin release peace declaration - Reuters"))
        assertEquals("Apple unveils its new iPhone - and it is cheaper", SearchResults.headline("Apple unveils its new iPhone - and it is cheaper"))
        assertEquals("Tech | The Verge", SearchResults.headline("Tech | The Verge"))
    }

    @Test
    fun answerBlocksSplitAtBlankLinesAndJoinBack() {
        val answer = "Lead [1].\n\n```kotlin\nval a = 1\n\nval b = 2\n```\n\n- one\n- two"
        val blocks = answerBlocks(answer)
        assertEquals(answer, blocks.joinToString(""))
        assertEquals("Lead [1].\n\n", blocks.first())
        assertEquals("- one\n- two", blocks.last())
    }

    @Test
    fun discoverSortAcceptsDateOnlyAndOffsetTimestamps() {
        val items = listOf(
            DiscoverItem("Date", "https://news.example/stories/date", publishedDate = "2026-11-22"),
            DiscoverItem("Offset", "https://news.example/stories/offset", publishedDate = "2026-11-21T12:00:00+02:00"),
            DiscoverItem("Instant", "https://news.example/stories/instant", publishedDate = "2026-11-21T11:00:00Z"),
        )
        assertEquals(listOf("Date", "Instant", "Offset"), SearchResults.discoverFeed(items).map { it.title })
    }
}

/** The text block of a `tools/call` result fixture. */
internal object ToolResultText {
    fun of(resultJson: String): String =
        testJson.parseToJsonElement(resultJson).asObject!!["content"].asArray!!.first().asObject!!["text"].asString!!
}
