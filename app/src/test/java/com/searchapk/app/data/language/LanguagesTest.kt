package com.searchapk.app.data.language

import com.searchapk.app.core.AskRequest
import com.searchapk.app.core.Focus
import com.searchapk.app.core.SearchMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguagesTest {

    @Test
    fun `a tag is compared on its primary subtag`() {
        assertEquals("pt", Languages.primary("pt-BR"))
        assertEquals("zh", Languages.primary("zh-Hant-TW"))
        assertEquals("hi", Languages.primary("hi-Latn"))
        assertEquals("en", Languages.primary("EN_us"))
        assertEquals("fil", Languages.primary("fil"))
    }

    @Test
    fun `codes the platform still hands out are replaced by the current ones`() {
        assertEquals("he", Languages.primary("iw-IL"))
        assertEquals("id", Languages.primary("in"))
        assertEquals("fil", Languages.primary("tl"))
    }

    @Test
    fun `undetermined and malformed tags are no language`() {
        assertNull(Languages.primary("und"))
        assertNull(Languages.primary(""))
        assertNull(Languages.primary("x-private"))
        assertNull(Languages.primary("12"))
    }

    @Test
    fun `relatives count as the same language and neighbours do not`() {
        assertTrue(Languages.same("nb", "da"))
        assertTrue(Languages.same("no", "nn"))
        assertTrue(Languages.same("id", "ms"))
        assertTrue(Languages.same("hr", "sr"))
        assertTrue(Languages.same("bs", "hr"))
        assertTrue(Languages.same("zh", "yue"))
        assertFalse(Languages.same("pt", "es"))
        assertFalse(Languages.same("sv", "da"))
        assertFalse(Languages.same("uk", "ru"))
    }

    @Test
    fun `a look-alike speaks for the larger language only, and only where asked`() {
        assertTrue(Languages.supports("gl", "pt"))
        assertTrue(Languages.supports("ca", "es"))
        assertTrue(Languages.supports("da", "nb"))
        assertFalse(Languages.supports("pt", "gl"))
        assertFalse(Languages.supports("es", "pt"))
        assertFalse(Languages.supports("lb", "de"))
        assertFalse(Languages.same("gl", "pt"))
    }

    @Test
    fun `a language is described by its English name, its own name and its code`() {
        assertEquals("Portuguese (português, pt)", Languages.describe("pt"))
        assertEquals("Japanese (日本語, ja)", Languages.describe("ja"))
        assertEquals("German (Deutsch, de)", Languages.describe("de"))
        assertEquals("English (en)", Languages.describe("en"))
    }

    @Test
    fun `a language name in English is found as a whole word`() {
        assertTrue(Languages.namesLanguage("Explain quantum computing in Spanish", emptyList()))
        assertTrue(Languages.namesLanguage("translate \"good morning\" to JAPANESE, please", emptyList()))
        assertFalse(Languages.namesLanguage("What is the capital of Germany?", emptyList()))
        assertFalse(Languages.namesLanguage("How do lithium-ion batteries degrade over time?", emptyList()))
    }

    @Test
    fun `a language name is found in the language of the question or of the device`() {
        assertFalse(Languages.namesLanguage("Was heißt danke auf Japanisch?", emptyList()))
        assertTrue(Languages.namesLanguage("Was heißt danke auf Japanisch?", listOf("de")))
        assertTrue(Languages.namesLanguage("Responde em inglês, por favor", listOf("fr", "pt")))
        assertTrue(Languages.namesLanguage("¿Cómo se dice gracias en alemán?", listOf("es")))
    }

    @Test
    fun `a name written without spaces around it is still found`() {
        assertTrue(Languages.namesLanguage("この記事を英語で要約して", listOf("ja")))
        assertTrue(Languages.namesLanguage("请用中文回答", listOf("zh")))
        assertFalse(Languages.namesLanguage("東京の天気は？", listOf("ja")))
    }

    @Test
    fun `short names that are everyday words elsewhere are not language names`() {
        // "ido" is Spanish for "gone" and the Spanish name of the language Ido.
        assertFalse(Languages.namesLanguage("¿A dónde ha ido el dinero?", listOf("es")))
    }

    @Test
    fun `prose keeps the words and drops code, links, citations and markup`() {
        val markdown = """
            ## Visão geral

            As **baterias** degradam-se com o tempo [1][2, 3] — veja [este guia](https://example.com/guide?x=1) e https://example.org/a.

            ```kotlin
            val battery = Battery(capacity = 100) // the capacity fades
            ```

            Use `battery.health()` para medir. <br> | Ciclos | Capacidade |
        """.trimIndent()

        assertEquals(
            "Visão geral As baterias degradam-se com o tempo — veja este guia e Use para medir. Ciclos Capacidade",
            Languages.prose(markdown),
        )
    }

    @Test
    fun `a code block still open at the end of a stream is dropped`() {
        assertEquals("Exemplo:", Languages.prose("Exemplo:\n\n```python\nprint('the quick brown fox')\n"))
    }

    private fun skeleton(question: String) = Languages.outline(question).skeleton

    private fun isSentence(question: String) = Languages.outline(question).sentence

    @Test
    fun `names and terms are set aside from a question`() {
        assertEquals("Quem é", skeleton("Quem é Taylor Swift?"))
        assertEquals("Quelle est la capitale de", skeleton("Quelle est la capitale de l'Australie ?"))
        assertEquals("quanto custa um no", skeleton("quanto custa um iPhone 17 no Brasil"))
        // German nouns go with the names; the words that are only German stay.
        assertEquals("Wie installiere ich auf", skeleton("Wie installiere ich Docker auf Ubuntu 24?"))
        assertEquals("Giorgia", skeleton("Giorgia Meloni"))
    }

    @Test
    fun `a question without names is its own skeleton`() {
        assertEquals("qual é a capital da austrália?", skeleton("qual é a capital da austrália?"))
        assertEquals("iphone 17 pro max", skeleton("iphone 17 pro max"))
        // Without a lower-case letter, capitals mark nothing.
        assertEquals("QUAL É A CAPITAL DO BRASIL", skeleton("QUAL É A CAPITAL DO BRASIL"))
    }

    @Test
    fun `in a question that mixes scripts the words of the rarer one are set aside`() {
        assertEquals("Как установить на", skeleton("Как установить Docker на Ubuntu?"))
        assertEquals("とは何ですか", skeleton("TypeScriptとは何ですか"))
        assertEquals("क्या है?", skeleton("TypeScript क्या है?"))
        assertEquals("What does mean?", skeleton("What does 日本 mean?"))
    }

    @Test
    fun `a sentence has a question mark and two words of its own, or four words`() {
        assertTrue(isSentence("e o preço?"))
        assertTrue(isSentence("¿Quién es Lionel Messi?"))
        assertTrue(isSentence("como renovar meu passaporte"))
        assertFalse(isSentence("como tirar passaporte"))
        assertFalse(isSentence("rio de janeiro"))
        assertFalse(isSentence("Angela Merkel?"))
        assertFalse(isSentence("Luiz Inácio Lula da Silva"))
        assertFalse(isSentence("iphone 17 pro max"))
        assertFalse(isSentence("Wetter"))
    }

    @Test
    fun `Han characters count two to a word, and a script of one language is always a sentence`() {
        assertFalse(isSentence("村上春樹"))
        assertFalse(isSentence("北京 上海"))
        assertTrue(isSentence("中国的首都是哪里"))
        assertTrue(isSentence("北京天气？"))
        assertTrue(isSentence("東京の天気"))
        assertTrue(isSentence("서울 부산"))
    }

    @Test
    fun `the directive names the language and lets an explicit request win`() {
        val request = AskRequest("Qual é a capital de Portugal?", emptyList(), SearchMode.SEARCH, Focus.WEB, null, PORTUGUESE)

        assertEquals(PORTUGUESE_RULE, LanguageDirective.answer(request))
        assertEquals(PORTUGUESE_RELATED_RULE, LanguageDirective.related(request))
        assertNull(LanguageDirective.lead(request))
        assertEquals(PORTUGUESE_LEAD, LanguageDirective.lead(request.copy(languageRetry = true)))
    }

    @Test
    fun `a guessed language also yields to a question that is a clear sentence in another one`() {
        val guessed = PORTUGUESE.copy(fromQuestion = false, accepted = setOf("pt", "en"))
        val request = AskRequest("tesla stock", emptyList(), SearchMode.SEARCH, Focus.WEB, null, guessed)

        assertEquals(
            "Language: write the entire answer in Portuguese (português, pt), " +
                "even when the sources, the earlier conversation or these instructions are in another language. " +
                "Use a different language only when the user's latest question explicitly asks for it, " +
                "or is itself a full sentence clearly written in that other language.",
            LanguageDirective.answer(request),
        )
    }
}
