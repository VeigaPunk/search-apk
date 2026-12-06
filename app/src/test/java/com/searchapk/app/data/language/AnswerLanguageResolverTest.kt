package com.searchapk.app.data.language

import com.searchapk.app.core.AnswerLanguage
import com.searchapk.app.core.Focus
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.Turn
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Scores in these tests are ML Kit's for the same texts (2026-12-05), rounded. */
class AnswerLanguageResolverTest {

    /** Detector scripted per exact text; anything else is undetermined. */
    private class FakeDetector(vararg known: Pair<String, List<LanguageCandidate>>) : LanguageDetector {
        private val known = known.toMap()
        val asked = mutableListOf<String>()
        override suspend fun detect(text: String): List<LanguageCandidate> {
            asked += text
            return known[text].orEmpty()
        }
    }

    private fun scores(vararg candidates: Pair<String, Double>) = candidates.map { LanguageCandidate(it.first, it.second.toFloat()) }

    private fun sure(code: String) = scores(code to 0.99)

    private fun resolver(detector: LanguageDetector, vararg device: String) =
        AnswerLanguageResolver(LanguageReader(detector)) { device.toList() }

    private fun turn(query: String) =
        Turn(id = query, query = query, mode = SearchMode.SEARCH, focus = Focus.WEB, createdAt = 0)

    private fun fromQuestion(code: String) = AnswerLanguage(code, fromQuestion = true, accepted = setOf(code), namesLanguage = false)

    private fun guessed(code: String, vararg alsoAccepted: String) =
        AnswerLanguage(code, fromQuestion = false, accepted = setOf(code, *alsoAccepted), namesLanguage = false)

    // ---- sentences ------------------------------------------------------------------------

    @Test
    fun `a question in a clear language sets the target, whatever the device language`() = runTest {
        val question = "Como funciona a fotossíntese nas plantas?"
        val detector = FakeDetector(question to scores("pt-BR" to 0.89, "gl" to 0.09))

        assertEquals(fromQuestion("pt"), resolver(detector, "en-US", "de-DE").resolve(question, emptyList()))
    }

    @Test
    fun `a sentence at a middling score resolves when the doubt is a look-alike of its language`() = runTest {
        val question = "qual é a capital da austrália?"
        val detector = FakeDetector(question to scores("pt" to 0.74, "gl" to 0.13))

        assertEquals(fromQuestion("pt"), resolver(detector, "en-US").resolve(question, emptyList()))
    }

    @Test
    fun `a two-word query at the same score falls back to the device language`() = runTest {
        val detector = FakeDetector("capital austrália" to scores("pt" to 0.74, "gl" to 0.13))

        assertEquals(guessed("en", "pt", "gl"), resolver(detector, "en-US").resolve("capital austrália", emptyList()))
    }

    @Test
    fun `a sentence at a middling score stays undetermined when the doubt is an unrelated language`() = runTest {
        // A Portuguese question that ML Kit reads as Spanish because of the lower-case product names.
        val question = "como instalar o docker no ubuntu?"
        val detector = FakeDetector(question to scores("es" to 0.76, "pt" to 0.18, "gl" to 0.04))

        assertEquals(guessed("en", "es", "pt"), resolver(detector, "en-US").resolve(question, emptyList()))
        assertEquals(guessed("pt", "es"), resolver(detector, "pt-BR").resolve(question, emptyList()))
    }

    @Test
    fun `a look-alike is never read as the larger language's vote the other way round`() = runTest {
        val question = "com puc renovar el meu passaport?"
        val detector = FakeDetector(question to scores("ca" to 0.62, "es" to 0.30))

        assertFalse(resolver(detector, "en-US").resolve(question, emptyList()).fromQuestion)
    }

    @Test
    fun `three words without a question mark are not a sentence, with one they are`() = runTest {
        val detector = FakeDetector("jak zrobić szarlotkę" to sure("pl"), "jak zrobić szarlotkę?" to sure("pl"))
        val resolver = resolver(detector, "en-US")

        assertEquals(guessed("en", "pl"), resolver.resolve("jak zrobić szarlotkę", emptyList()))
        assertEquals(fromQuestion("pl"), resolver.resolve("jak zrobić szarlotkę?", emptyList()))
    }

    @Test
    fun `four words are a sentence without a question mark`() = runTest {
        val detector = FakeDetector("wie macht man apfelkuchen" to scores("de" to 0.98, "lb" to 0.01))

        assertEquals(fromQuestion("de"), resolver(detector, "en-US").resolve("wie macht man apfelkuchen", emptyList()))
    }

    // ---- names and borrowed terms inside a sentence ---------------------------------------

    @Test
    fun `a foreign name does not decide the language of the sentence around it`() = runTest {
        val detector = FakeDetector(
            "Quem é Taylor Swift?" to scores("en" to 0.87, "ca" to 0.03),
            "Quem é" to scores("pt" to 0.97, "ca" to 0.01),
        )

        assertEquals(fromQuestion("pt"), resolver(detector, "en-US").resolve("Quem é Taylor Swift?", emptyList()))
    }

    @Test
    fun `a sentence whose own words are too few to be sure of falls back, with both readings accepted`() = runTest {
        val detector = FakeDetector(
            "Wer ist Taylor Swift?" to scores("en" to 0.99),
            "Wer ist" to scores("de" to 0.70, "en" to 0.17),
        )

        assertEquals(guessed("en", "de"), resolver(detector, "en-US").resolve("Wer ist Taylor Swift?", emptyList()))
        assertEquals(guessed("de", "en"), resolver(detector, "de-DE").resolve("Wer ist Taylor Swift?", emptyList()))
    }

    @Test
    fun `weak own words still count when the whole question names the same language`() = runTest {
        // German capitalises its nouns, so "Preis" is set aside with the names.
        val detector = FakeDetector(
            "und der Preis?" to sure("de"),
            "und der" to scores("de" to 0.41, "da" to 0.32),
            "Wat is TypeScript?" to scores("en" to 0.79, "nl" to 0.15),
            "Wat is" to scores("en" to 0.28, "nl" to 0.27, "fy" to 0.13),
        )
        val resolver = resolver(detector, "fr-FR")

        assertEquals(fromQuestion("de"), resolver.resolve("und der Preis?", emptyList()))
        // Dutch, and both readings lean English: too weak together to say so.
        assertFalse(resolver.resolve("Wat is TypeScript?", emptyList()).fromQuestion)
    }

    @Test
    fun `Latin terms in a question in another script are set aside`() = runTest {
        val detector = FakeDetector(
            "TypeScript가 뭐예요?" to scores("lb" to 0.56, "ko" to 0.13),
            "가 뭐예요?" to sure("ko"),
            "Как установить Docker на Ubuntu?" to scores("ru" to 0.31, "sr" to 0.22, "bg" to 0.14),
            "Как установить на" to scores("ru" to 0.93, "bg" to 0.03),
        )
        val resolver = resolver(detector, "en-US")

        assertEquals(fromQuestion("ko"), resolver.resolve("TypeScript가 뭐예요?", emptyList()))
        assertEquals(fromQuestion("ru"), resolver.resolve("Как установить Docker на Ubuntu?", emptyList()))
    }

    // ---- names and keywords ---------------------------------------------------------------

    @Test
    fun `a name the detector is sure of in a language the user does not read falls back`() = runTest {
        val detector = FakeDetector(
            "Giorgia Meloni" to scores("it" to 0.97),
            "giorgia meloni" to scores("it" to 0.97),
            "machu picchu peru" to scores("co" to 0.93),
        )
        val resolver = resolver(detector, "de-DE")

        assertEquals(guessed("de", "it"), resolver.resolve("Giorgia Meloni", emptyList()))
        assertEquals(guessed("de", "it"), resolver.resolve("giorgia meloni", emptyList()))
        assertEquals(guessed("de", "co"), resolver.resolve("machu picchu peru", emptyList()))
    }

    @Test
    fun `four lower-case names in a row cannot be told from a sentence`() = runTest {
        val detector = FakeDetector("luiz inácio lula da silva" to scores("pt" to 0.96))

        // Known limit: typed as "Luiz Inácio Lula da Silva" the same query falls back.
        assertEquals(fromQuestion("pt"), resolver(detector, "de-DE").resolve("luiz inácio lula da silva", emptyList()))
        assertEquals(guessed("de"), resolver(FakeDetector(), "de-DE").resolve("Luiz Inácio Lula da Silva", emptyList()))
    }

    @Test
    fun `names in Latin letters are not read as the language whose script they are not in`() = runTest {
        val query = "tokyo osaka kyoto nagoya sapporo"
        val detector = FakeDetector(query to scores("ja-Latn" to 0.96, "ceb" to 0.02))

        assertEquals(guessed("en", "ja"), resolver(detector, "en-US").resolve(query, emptyList()))
    }

    @Test
    fun `a few Han characters are a name, more are a sentence`() = runTest {
        val detector = FakeDetector("村上春樹" to scores("zh" to 0.91, "ja" to 0.08), "中国的首都是哪里" to sure("zh"))
        val resolver = resolver(detector, "ja-JP")

        assertEquals(guessed("ja", "zh"), resolver.resolve("村上春樹", emptyList()))
        assertEquals(fromQuestion("zh"), resolver.resolve("中国的首都是哪里", emptyList()))
    }

    @Test
    fun `a script only one language uses needs no sentence`() = runTest {
        val detector = FakeDetector("東京の天気" to sure("ja"))

        assertEquals(fromQuestion("ja"), resolver(detector, "en-US").resolve("東京の天気", emptyList()))
    }

    @Test
    fun `one word is never read as a sentence, however sure the detector sounds`() = runTest {
        val detector = FakeDetector("Wetter" to scores("fy" to 0.85), "42?" to sure("en"))

        assertEquals(guessed("de", "fy"), resolver(detector, "de-DE").resolve("Wetter", emptyList()))
        // No letters at all: the detector is not even asked.
        assertEquals("de", resolver(detector, "de-DE").resolve("42?", emptyList()).code)
        assertEquals(listOf("Wetter"), detector.asked)
    }

    // ---- fallbacks ------------------------------------------------------------------------

    @Test
    fun `a short query takes the language of the most recent earlier question that has one`() = runTest {
        val detector = FakeDetector(
            "what is the capital of portugal?" to sure("en"),
            "wie viele menschen leben dort?" to sure("de"),
            "Tejo" to scores("es" to 0.4, "pt" to 0.3, "it" to 0.05),
        )
        val history = listOf(turn("what is the capital of portugal?"), turn("wie viele menschen leben dort?"), turn("Lisboa"))

        val language = resolver(detector, "fr-FR", "en-GB").resolve("Tejo", history)

        // The guess, every device language and what the query may be written in.
        assertEquals(guessed("de", "fr", "en", "es", "pt"), language)
        // Most recent first, and no further once one is found.
        assertEquals(listOf("Tejo", "Lisboa", "wie viele menschen leben dort?"), detector.asked)
    }

    @Test
    fun `without earlier questions a short query falls back to the device language`() = runTest {
        val detector = FakeDetector("tesla stock" to scores("en" to 0.73, "sv" to 0.09))

        assertEquals(guessed("pt", "es", "en"), resolver(detector, "pt-BR", "es-ES").resolve("tesla stock", emptyList()))
    }

    @Test
    fun `of the device languages one the query may be written in is preferred`() = runTest {
        val detector = FakeDetector("precio bitcoin hoy" to scores("en" to 0.62, "es" to 0.24))

        assertEquals(guessed("es", "de", "en"), resolver(detector, "de-DE", "es-MX").resolve("precio bitcoin hoy", emptyList()))
    }

    @Test
    fun `relatives share their confidence`() = runTest {
        val question = "hvor mange mennesker bor der i byen?"
        val detector = FakeDetector(question to scores("da" to 0.58, "no" to 0.41))

        assertEquals(fromQuestion("da"), resolver(detector, "en-US").resolve(question, emptyList()))
    }

    @Test
    fun `a relative of a device language is named as the device language`() = runTest {
        val question = "koliko ljudi živi u gradu?"
        val detector = FakeDetector(question to scores("hr" to 0.56, "bs" to 0.43))

        assertEquals(fromQuestion("sr"), resolver(detector, "en-US", "sr-Latn-RS").resolve(question, emptyList()))
    }

    @Test
    fun `a language named in the question is reported, in English or in the question's language`() = runTest {
        val english = "explain quantum computing in Spanish"
        val german = "Was heißt danke auf Japanisch?"
        val detector = FakeDetector(
            english to sure("en"),
            "explain quantum computing in" to sure("en"),
            german to sure("de"),
            "Was heißt danke auf" to sure("de"),
        )
        val resolver = resolver(detector, "en-US")

        assertTrue(resolver.resolve(english, emptyList()).namesLanguage)
        assertEquals(fromQuestion("de").copy(namesLanguage = true), resolver.resolve(german, emptyList()))
    }

    @Test
    fun `a language named in a device language is reported even when the query is too short to read`() = runTest {
        val language = resolver(FakeDetector(), "pt-PT").resolve("resumo em inglês", emptyList())

        assertTrue(language.namesLanguage)
        assertEquals("pt", language.code)
    }

    @Test
    fun `a detector that throws leaves the device language`() = runTest {
        val broken = LanguageDetector { error("model not loaded") }

        val language = resolver(broken, "it-IT").resolve("Qual è la capitale dell'Australia?", listOf(turn("Ciao")))

        assertEquals(guessed("it"), language)
    }

    @Test
    fun `a device without a usable language falls back to English`() = runTest {
        assertEquals("en", resolver(FakeDetector(), "und").resolve("tesla", emptyList()).code)
    }
}
