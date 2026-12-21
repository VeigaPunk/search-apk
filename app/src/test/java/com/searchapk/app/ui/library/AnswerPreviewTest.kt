package com.searchapk.app.ui.library

import org.junit.Assert.assertEquals
import com.searchapk.app.core.Focus
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.SearchThread
import com.searchapk.app.core.Turn
import com.searchapk.app.core.TurnStatus
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerPreviewTest {

    @Test
    fun markdownAndCitationsAreStripped() {
        val answer = """
            ## Short answer

            **Tides** are caused mainly by the Moon's gravity [1][2], with the Sun adding a smaller pull [^3].
            See [NOAA's explainer](https://oceanservice.noaa.gov/tides) for _more_ detail 【4】.

            - Spring tides happen at new and full moon[5, 6].
            > Neap tides are weaker.
        """.trimIndent()
        assertEquals(
            "Short answer. Tides are caused mainly by the Moon's gravity, with the Sun adding a smaller pull. " +
                "See NOAA's explainer for more detail. Spring tides happen at new and full moon. Neap tides are weaker.",
            answerPreview(answer),
        )
    }

    @Test
    fun codeImagesTablesAndLinkedCitationsAreDropped() {
        val answer = """
            ![chart](https://example.com/c.png)
            Use `launch` for fire-and-forget work [1](https://kotlinlang.org/docs).

            ```kotlin
            scope.launch { work() }
            ```

            | Builder | Returns |
            | --- | --- |
            | launch | Job |
        """.trimIndent()

        assertEquals("Use launch for fire-and-forget work. Builder Returns launch Job", answerPreview(answer))
    }

    @Test
    fun snakeCaseAndArithmeticSurvive() {
        assertEquals("Set max_tokens to 2*3 values", answerPreview("Set max_tokens to 2*3 values"))
    }

    @Test
    fun longAnswersAreCapped() {
        val preview = answerPreview("word ".repeat(200), maxLength = 40)
        assertTrue(preview.length <= 41)
        assertTrue(preview.endsWith("…"))
    }

    @Test
    fun aLongAnswerIsPreviewedLikeItsOpening() {
        val opening = "## Tides\n\n" + "**Tides** follow the Moon [1].\n".repeat(20)
        val filler = "More *detail* here [2].\n".repeat(1_000)
        assertEquals(answerPreview(opening), answerPreview(opening + filler))
    }

    @Test
    fun textAfterALongOpeningCodeBlockIsStillFound() {
        val answer = "```\n" + "code()\n".repeat(1_000) + "```\n\nThe loop runs a thousand times."
        assertEquals("The loop runs a thousand times.", answerPreview(answer))
    }

    @Test
    fun headingsGetABoundaryBeforeTheNextParagraph() {
        assertEquals("Short answer. Tides are caused by the Moon.", answerPreview("## Short answer\n\nTides are caused by the Moon."))
    }

    @Test
    fun aFailedLatestTurnPreviewsTheLastAnswerInsteadOfItsError() {
        val first = Turn(
            id = "first", query = "Question", mode = SearchMode.SEARCH, focus = Focus.WEB,
            createdAt = 0, answer = "A useful answer.", status = TurnStatus.COMPLETE,
        )
        val failed = first.copy(id = "second", answer = "", error = "The answer failed", status = TurnStatus.FAILED)
        val row = rowContent(SearchThread("t", "t", listOf(first, failed), createdAt = 0, updatedAt = 0))
        assertEquals("A useful answer.", row.preview)
    }
}
