package com.searchapk.app.data.brave

import com.searchapk.app.data.brave.StreamPiece.Blindspots
import com.searchapk.app.data.brave.StreamPiece.Citation
import com.searchapk.app.data.brave.StreamPiece.Progress
import com.searchapk.app.data.brave.StreamPiece.Text
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerStreamParserTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun parser() = AnswerStreamParser(json)

    @Test
    fun plainTextPassesThrough() {
        val parser = parser()

        assertEquals(listOf<StreamPiece>(Text("Hello, world")), parser.feed("Hello, world"))
        assertEquals(emptyList<StreamPiece>(), parser.finish())
    }

    @Test
    fun wholeCitationChunkBecomesACitation() {
        val parser = parser()
        val chunk = """<citation>{"start_index":0,"end_index":5,"number":1,"url":"https://a.com","favicon":"https://a.com/favicon.ico","snippet":"<b>Hi</b>  there"}</citation>"""

        assertEquals(
            listOf<StreamPiece>(Citation("https://a.com", "https://a.com/favicon.ico", "Hi there")),
            parser.feed(chunk),
        )
    }

    @Test
    fun citationSplitAcrossThreeFeeds() {
        val parser = parser()

        assertEquals(emptyList<StreamPiece>(), parser.feed("<cita"))
        assertEquals(emptyList<StreamPiece>(), parser.feed("tion>{\"url\":\"https://a.com\",\"sni"))
        assertEquals(
            listOf<StreamPiece>(Citation("https://a.com", null, "x")),
            parser.feed("ppet\":\"x\"}</citation>"),
        )
        assertEquals(emptyList<StreamPiece>(), parser.finish())
    }

    @Test
    fun citationGluedBetweenTextIsSplitOut() {
        val parser = parser()
        val chunk = """Paris.<citation>{"url":"https://a.com"}</citation> Next"""

        assertEquals(
            listOf<StreamPiece>(Text("Paris."), Citation("https://a.com", null, null), Text(" Next")),
            parser.feed(chunk),
        )
    }

    @Test
    fun usageTagProducesNoPiece() {
        val parser = parser()
        val chunk = """<usage>{"X-Request-Requests":1,"X-Request-Total-Cost":0.015}</usage>"""

        assertEquals(emptyList<StreamPiece>(), parser.feed(chunk))
        assertEquals(emptyList<StreamPiece>(), parser.finish())
    }

    @Test
    fun ordinaryAngleBracketsPassThroughUnchanged() {
        val parser = parser()

        assertEquals(
            listOf<StreamPiece>(Text("a < b and <b>bold</b>")),
            parser.feed("a < b and <b>bold</b>"),
        )
        assertEquals(emptyList<StreamPiece>(), parser.finish())
    }

    @Test
    fun partialTagPrefixIsHeldUntilDisambiguated() {
        val parser = parser()

        assertEquals(listOf<StreamPiece>(Text("x ")), parser.feed("x <ci"))
        assertEquals(listOf<StreamPiece>(Text("<city")), parser.feed("ty"))
    }

    @Test
    fun answerMarkersAreRemovedAroundStreamedContent() {
        val parser = parser()
        val chunk = """<answer>Paris is <citation>{"url":"https://a.com","snippet":"s"}</citation> nice.</answer>"""

        assertEquals(
            listOf<StreamPiece>(
                Text("Paris is "),
                Citation("https://a.com", null, "s"),
                Text(" nice."),
            ),
            parser.feed(chunk),
        )
        assertEquals(emptyList<StreamPiece>(), parser.finish())
    }

    @Test
    fun textAroundADroppedMarkerIsMerged() {
        val parser = parser()

        assertEquals(listOf<StreamPiece>(Text("ab")), parser.feed("a</answer>b"))
    }

    @Test
    fun researchTagsBecomeProgressPieces() {
        val parser = parser()
        val chunk = "<analyzing>{}</analyzing><thinking>{}</thinking><progress>{}</progress>"

        assertEquals(
            listOf<StreamPiece>(
                Progress("Reading sources"),
                Progress("Choosing the best sources"),
                Progress("Researching"),
            ),
            parser.feed(chunk),
        )
    }

    @Test
    fun queriesArrayWithOneItemNamesIt() {
        val parser = parser()

        assertEquals(
            listOf<StreamPiece>(Progress("Searching for “kotlin coroutines”")),
            parser.feed("""<queries>["kotlin coroutines"]</queries>"""),
        )
    }

    @Test
    fun queriesArrayWithSeveralItemsCountsTheRest() {
        val parser = parser()

        assertEquals(
            listOf<StreamPiece>(Progress("Searching for “first” and 2 more")),
            parser.feed("""<queries>["first","second","third"]</queries>"""),
        )
    }

    @Test
    fun queriesObjectUsesItsFirstArrayValuedField() {
        val parser = parser()

        assertEquals(
            listOf<StreamPiece>(Progress("Searching for “alpha” and 1 more")),
            parser.feed("""<queries>{"plain":"ignored","queries":["alpha","beta"]}</queries>"""),
        )
    }

    @Test
    fun queriesPlainLinesAreUsedWhenTheBodyIsNotJson() {
        val parser = parser()

        assertEquals(
            listOf<StreamPiece>(Progress("Searching for “first query” and 1 more")),
            parser.feed("<queries>\n first query \n\n second query\n</queries>"),
        )
    }

    @Test
    fun noQueriesMeansSearchingTheWeb() {
        val parser = parser()

        assertEquals(listOf<StreamPiece>(Progress("Searching the web")), parser.feed("<queries>[]</queries>"))
        assertEquals(listOf<StreamPiece>(Progress("Searching the web")), parser.feed("<queries>\n \n</queries>"))
    }

    @Test
    fun blindspotsKeepTheirTextWhenItHasContent() {
        val parser = parser()

        assertEquals(
            listOf<StreamPiece>(Blindspots("gap one\ngap two")),
            parser.feed("<blindspots>  gap one\ngap two  </blindspots>"),
        )
        assertEquals(emptyList<StreamPiece>(), parser.feed("<blindspots>   </blindspots>"))
    }

    @Test
    fun invalidCitationBodiesAreDropped() {
        val parser = parser()

        assertEquals(emptyList<StreamPiece>(), parser.feed("<citation>{oops</citation>"))
        assertEquals(emptyList<StreamPiece>(), parser.feed("""<citation>{"favicon":"https://a.com/f.png"}</citation>"""))
        assertEquals(emptyList<StreamPiece>(), parser.feed("""<citation>{"url":"   "}</citation>"""))
        assertEquals(emptyList<StreamPiece>(), parser.feed("""<citation>{"url":5}</citation>"""))
    }

    @Test
    fun citationSnippetIsPlainTextCappedAtThreeHundredCharacters() {
        val parser = parser()
        val long = "x".repeat(400)
        val chunk = """<citation>{"url":"https://a.com","snippet":"<p>Hi</p>\n\n there $long"}</citation>"""

        val citation = parser.feed(chunk).single() as Citation

        assertEquals("https://a.com", citation.url)
        assertNull(citation.favicon)
        val snippet = requireNotNull(citation.snippet)
        assertEquals(300, snippet.length)
        assertTrue(snippet.startsWith("Hi there x"))
        assertTrue(!snippet.contains("<"))
    }

    @Test
    fun finishReleasesHeldText() {
        val parser = parser()

        assertEquals(listOf<StreamPiece>(Text("x ")), parser.feed("x <ci"))
        assertEquals(listOf<StreamPiece>(Text("<ci")), parser.finish())
        assertEquals(emptyList<StreamPiece>(), parser.finish())
    }

    @Test
    fun finishDropsAnUnterminatedCapturedTag() {
        val parser = parser()

        assertEquals(emptyList<StreamPiece>(), parser.feed("""<citation>{"url":"https://a.com"}"""))
        assertEquals(emptyList<StreamPiece>(), parser.finish())
        assertEquals(listOf<StreamPiece>(Text("plain")), parser.feed("plain"))
    }
}
