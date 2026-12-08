package com.searchapk.app

import com.searchapk.app.data.language.AnswerLanguageResolver
import com.searchapk.app.data.language.LanguageReader
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** The fdroid build has no language detector: it must answer in the device language and never re-ask. */
class FlavorTest {
    private val reader = LanguageReader(Flavor.languageDetector())

    @Test
    fun `a clear sentence is answered in the first device language`() = runTest {
        val answer = AnswerLanguageResolver(reader) { listOf("pt-BR", "en-US") }
            .resolve("How does photosynthesis work in plants?", history = emptyList())
        assertEquals("pt", answer.code)
        assertFalse(answer.fromQuestion)
        assertEquals(setOf("pt", "en"), answer.accepted)
    }

    @Test
    fun `no answer is ever judged to be in the wrong language`() = runTest {
        val prose = "Die Photosynthese ist ein Prozess, bei dem Pflanzen Lichtenergie in chemische Energie umwandeln."
        assertNull(reader.outside(prose, accepted = setOf("pt")))
    }
}
