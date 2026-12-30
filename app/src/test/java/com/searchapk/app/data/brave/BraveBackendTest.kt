package com.searchapk.app.data.brave

import android.app.Activity
import app.cash.turbine.test
import com.searchapk.app.core.AnswerEvent
import com.searchapk.app.core.AnswerLanguage
import com.searchapk.app.core.AskRequest
import com.searchapk.app.core.AuthRepository
import com.searchapk.app.core.AuthState
import com.searchapk.app.core.Credential
import com.searchapk.app.core.DiscoverTopic
import com.searchapk.app.core.Focus
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.Session
import com.searchapk.app.core.Source
import com.searchapk.app.core.Turn
import com.searchapk.app.data.language.LanguageDirective
import com.searchapk.app.data.language.PORTUGUESE
import com.searchapk.app.data.language.PORTUGUESE_LEAD
import com.searchapk.app.data.language.PORTUGUESE_RULE
import com.searchapk.app.data.language.answerIn
import com.searchapk.app.ui.thread.Citations
import java.io.IOException
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.BufferedSink
import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.getTextInNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.MarkdownParser
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class BraveBackendTest {

    private lateinit var server: MockWebServer
    private lateinit var auth: FakeAuth

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        auth = FakeAuth()
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun discoverBodyThatIsNotBraveJsonIsAnError() = runTest {
        for (body in listOf("<html><body>Sign in to the Wi-Fi</body></html>", """{"type":"news"}""")) {
            server.enqueue(MockResponse.Builder().setHeader("Content-Type", "text/html").body(body).build())
            val error = runCatching { backend().discover(DiscoverTopic.TOP) }.exceptionOrNull() as SearchException
            assertEquals(SearchException.Kind.SERVER, error.kind)
        }
    }

    @Test
    fun discoverWithAnEmptyResultsArrayIsAnEmptyFeed() = runTest {
        server.enqueue(jsonResponse("""{"type":"news","results":[]}"""))
        assertTrue(backend().discover(DiscoverTopic.TOP).isEmpty())
    }

    @Test
    fun searchRequestCarriesTheBraveAnswerShape() = runTest {
        server.enqueue(sseResponse(sseData(textChunk("ok"))))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("ok"), awaitItem())
            awaitComplete()
        }

        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/res/v1/chat/completions", recorded.url.encodedPath)
        assertEquals("test-key", recorded.headers["X-Subscription-Token"])
        assertEquals("text/event-stream", recorded.headers["Accept"])

        val body = recorded.bodyJson()
        assertEquals("brave", body.getString("model"))
        assertTrue(body.getBoolean("stream"))
        assertTrue(body.getBoolean("enable_citations"))
        assertFalse(body.has("enable_research"))
        assertEquals(
            "medium",
            body.getJSONObject("web_search_options").getString("search_context_size"),
        )
        val messages = body.getJSONArray("messages")
        assertEquals(1, messages.length())
        val message = messages.getJSONObject(0)
        assertEquals("user", message.getString("role"))
        // One short line names the language after the question; the field carries it as well.
        assertEquals("What is Brave?\n\n${reminder()}", message.getString("content"))
        assertEquals("pt", body.getString("language"))
        assertFalse(body.has("country"))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun secondAttemptOpensWithTheLanguageToo() = runTest {
        server.enqueue(sseResponse(sseData(textChunk("ok"))))

        backend().ask(askRequest().copy(languageRetry = true)).toList()

        val body = server.takeRequest().bodyJson()
        val content = body.getJSONArray("messages").getJSONObject(0).getString("content")
        assertEquals("$PORTUGUESE_LEAD\n\nWhat is Brave?\n\n${reminder()}", content)
        assertEquals("pt", body.getString("language"))
    }

    @Test
    fun languageFieldIsWithheldWhenTheQuestionNamesALanguageOrBraveDoesNotListIt() = runTest {
        // "responda em inglês": the answer may be wanted in another language than the question's.
        val named = PORTUGUESE.copy(namesLanguage = true)
        // Indonesian is in none of Brave's language lists.
        val unlisted = answerIn("id")
        for (language in listOf(named, unlisted)) {
            for (mode in listOf(SearchMode.SEARCH, SearchMode.RESEARCH)) {
                server.enqueue(sseResponse(sseData(textChunk("ok"))))

                backend().ask(askRequest(mode = mode, language = language)).toList()

                val body = server.takeRequest().bodyJson()
                assertFalse(body.has("language"))
                val content = body.getJSONArray("messages").getJSONObject(0).getString("content")
                assertEquals("What is Brave?\n\n${reminder(language)}", content)
            }
        }
    }

    @Test
    fun modesChooseContextSizeAndResearchFlags() = runTest {
        val contexts = linkedMapOf(
            SearchMode.FAST to "low",
            SearchMode.PRO to "high",
        )
        for ((mode, size) in contexts) {
            server.enqueue(sseResponse(sseData(textChunk("ok"))))

            backend().ask(askRequest(mode = mode)).test {
                assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
                assertEquals(AnswerEvent.TextDelta("ok"), awaitItem())
                awaitComplete()
            }

            val body = server.takeRequest().bodyJson()
            assertTrue(body.getBoolean("enable_citations"))
            assertFalse(body.has("enable_research"))
            assertEquals(
                size,
                body.getJSONObject("web_search_options").getString("search_context_size"),
            )
            assertEquals("pt", body.getString("language"))
        }

        server.enqueue(sseResponse(sseData(textChunk("ok"))))
        backend().ask(askRequest(mode = SearchMode.RESEARCH)).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("ok"), awaitItem())
            awaitComplete()
        }
        val research = server.takeRequest().bodyJson()
        assertTrue(research.getBoolean("enable_research"))
        assertFalse(research.has("enable_citations"))
        assertFalse(research.has("web_search_options"))
        assertEquals("pt", research.getString("language"))
    }

    @Test
    fun historyAndFocusAreFoldedIntoTheSingleUserMessage() = runTest {
        server.enqueue(sseResponse(sseData(textChunk("ok"))))
        server.enqueue(sseResponse(sseData(textChunk("ok"))))

        val history = listOf(
            turn(1, "earlier question", "earlier answer"),
        )
        backend().ask(askRequest(query = "follow-up", history = history)).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("ok"), awaitItem())
            awaitComplete()
        }
        val followUp = server.takeRequest().bodyJson()
        // A follow-up is asked like a first question: the earlier turns must not pick the language.
        assertEquals("pt", followUp.getString("language"))
        val withHistory = followUp.getJSONArray("messages")
        assertEquals(1, withHistory.length())
        val historyMessage = withHistory.getJSONObject(0)
        assertEquals("user", historyMessage.getString("role"))
        val historyContent = historyMessage.getString("content")
        assertTrue(historyContent.contains("earlier question"))
        // The line naming the language follows the latest question, after the replayed turns.
        assertTrue(historyContent.endsWith("Follow-up question: follow-up\n\n${reminder()}"))
        assertFalse(historyContent.contains(PORTUGUESE_RULE))

        backend().ask(askRequest(focus = Focus.NEWS)).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("ok"), awaitItem())
            awaitComplete()
        }
        val newsMessages = server.takeRequest().bodyJson().getJSONArray("messages")
        assertEquals(1, newsMessages.length())
        val newsContent = newsMessages.getJSONObject(0).getString("content")
        assertEquals(
            "What is Brave?\n\nPrefer recent reporting from established news outlets.\n\n${reminder()}",
            newsContent,
        )
    }

    @Test
    fun anotherProvidersTurnsAreSentAsQuestionsOnly() = runTest {
        server.enqueue(sseResponse(sseData(textChunk("ok"))))
        val history = listOf(
            turn(1, "exa question", "EXA-ANSWER-TEXT", Provider.EXA)
                .copy(sources = listOf(Source("https://exa.example", "EXA-SOURCE")), related = listOf("EXA-RELATED")),
            turn(2, "old question", "UNKNOWN-ANSWER-TEXT", provider = null),
            turn(3, "brave question", "brave answer"),
        )

        backend().ask(askRequest(query = "follow-up", history = history)).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("ok"), awaitItem())
            awaitComplete()
        }

        val messages = server.takeRequest().bodyJson().getJSONArray("messages")
        assertEquals(1, messages.length())
        val content = messages.getJSONObject(0).getString("content")
        assertTrue(content, content.contains("Q: exa question\n\nQ: old question\n\nQ: brave question\nA: brave answer\n\nFollow-up question: follow-up"))
        assertFalse(content, content.contains("EXA-"))
        assertFalse(content, content.contains("UNKNOWN-"))
    }

    @Test
    fun streamsTextCitationSourcesAndIgnoresUsage() = runTest {
        val url = "https://www.example.com/news/lady-gaga-discography.html"
        val citation = citation(
            url = url,
            favicon = "https://imgs.search.brave.com/lady.png",
            snippet = "Lady Gaga <b>discography</b> on Wikipedia",
        )
        val usage =
            """<usage>{"X-Request-Requests":1,"X-Request-Queries":2,"X-Request-Tokens-In":1234,"X-Request-Tokens-Out":300,"X-Request-Total-Cost":0.01567}</usage>"""
        val body = sseData(
            textChunk("Paris is the capital."),
            textChunk(citation),
            textChunk(usage),
            textChunk(" More."),
            "[DONE]",
        )
        server.enqueue(sseResponse(body))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("Paris is the capital."), awaitItem())
            val sources = awaitItem() as AnswerEvent.Sources
            val source = sources.sources.single()
            assertEquals(url, source.url)
            assertEquals("https://imgs.search.brave.com/lady.png", source.favicon)
            assertEquals("Lady Gaga discography on Wikipedia", source.snippet)
            assertEquals("Lady gaga discography – example.com", source.title)
            assertEquals(AnswerEvent.TextDelta("[1]"), awaitItem())
            assertEquals(AnswerEvent.TextDelta(" More."), awaitItem())
            awaitComplete()
        }
    }

    @Test
    fun splitCitationsMatchWholeCitationsAndReuseNumbers() = runTest {
        val firstUrl = "https://example.com/a"
        val secondUrl = "https://example.org/second-article"
        val firstCitation = citation(
            url = firstUrl,
            favicon = "https://imgs.search.brave.com/a.png",
            snippet = "First source",
        )
        val secondCitation = citation(url = secondUrl)
        val glued = "Text.$firstCitation Next"
        val faviconKey = glued.indexOf("\"favicon\"")
        assertTrue(faviconKey > 0)
        val cut = faviconKey + 5
        val wholeBody = sseData(
            textChunk(glued),
            textChunk(firstCitation),
            textChunk(secondCitation),
        )
        val splitBody = sseData(
            textChunk(glued.substring(0, cut)),
            textChunk(glued.substring(cut)),
            textChunk(firstCitation),
            textChunk(secondCitation),
        )
        server.enqueue(sseResponse(wholeBody))
        server.enqueue(sseResponse(splitBody))

        val whole = backend().ask(askRequest()).toList()
        val split = backend().ask(askRequest()).toList()

        val firstSource = Source(
            url = firstUrl,
            title = readableTitle(firstUrl),
            favicon = "https://imgs.search.brave.com/a.png",
            snippet = "First source",
        )
        val secondSource = Source(
            url = secondUrl,
            title = readableTitle(secondUrl),
        )
        val expected = listOf(
            AnswerEvent.Status("Searching the web"),
            AnswerEvent.TextDelta("Text."),
            AnswerEvent.Sources(listOf(firstSource)),
            AnswerEvent.TextDelta("[1]"),
            AnswerEvent.TextDelta(" Next"),
            AnswerEvent.TextDelta("[1]"),
            AnswerEvent.Sources(listOf(firstSource, secondSource)),
            AnswerEvent.TextDelta("[2]"),
        )
        assertEquals(expected, whole)
        assertEquals(whole, split)
    }

    @Test
    fun readableTitleUsesTheLastPathSegmentAndHost() {
        assertEquals(
            "Lady gaga discography – example.com",
            readableTitle("https://www.example.com/news/lady-gaga-discography.html"),
        )
        assertEquals("example.com", readableTitle("https://example.com/"))
    }

    @Test
    fun researchProgressAnswerMarkersAndBlindspotsAreRendered() = runTest {
        val body = sseData(
            textChunk("""<queries>["brave search api"]</queries><progress>{}</progress>"""),
            textChunk("<answer>Brave is a search engine.</answer>"),
            textChunk("<blindspots>Pricing details are sparse.</blindspots>"),
            "[DONE]",
        )
        // The heading is the app's own text: in the answer language, or a bare rule where it has no translation.
        val headings = mapOf("pt" to "## Lacunas de conhecimento", "en" to "## Knowledge gaps", "fi" to "---")
        for ((code, heading) in headings) {
            server.enqueue(sseResponse(body))

            backend().ask(askRequest(mode = SearchMode.RESEARCH, language = answerIn(code))).test {
                assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
                assertEquals(AnswerEvent.Status("Searching for “brave search api”"), awaitItem())
                assertEquals(AnswerEvent.Status("Researching"), awaitItem())
                assertEquals(AnswerEvent.TextDelta("Brave is a search engine."), awaitItem())
                assertEquals(
                    AnswerEvent.TextDelta("\n\n$heading\n\nPricing details are sparse."),
                    awaitItem(),
                )
                awaitComplete()
            }
        }
    }

    @Test
    fun planRefusalFallsBackToWebSearchAndSticksPerKey() = runTest {
        val brave = backend()
        server.enqueue(errorResponse(400, planRefusalBody))
        server.enqueue(jsonResponse(webSearchBody))

        brave.ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            val sources = awaitItem() as AnswerEvent.Sources
            assertEquals(
                listOf("https://example.com/brave", "https://example.org/second"),
                sources.sources.map { it.url },
            )
            assertEquals("Brave search & answers", sources.sources[0].title)
            assertEquals("https://imgs.search.brave.com/favicon", sources.sources[0].favicon)
            assertEquals("https://imgs.search.brave.com/thumb", sources.sources[0].image)
            assertEquals("2026-11-20T08:00:00.000Z", sources.sources[0].publishedDate)
            assertEquals("Brave is & fast", sources.sources[0].snippet)
            val text = awaitItem() as AnswerEvent.TextDelta
            // The app wrote this listing: its language is no reason to ask again.
            assertTrue(text.appWritten)
            assertTrue(
                text.text.startsWith(
                    "O plano da sua chave de API do Brave Search não inclui o Answers, " +
                        "por isso aqui estão os principais resultados de pesquisa.\n\n1. **",
                ),
            )
            assertTrue(text.text.contains("1. **"))
            assertTrue(text.text.contains("[1]"))
            assertTrue(text.text.contains("[2]"))
            awaitComplete()
        }

        val chat = server.takeRequest()
        assertEquals("/res/v1/chat/completions", chat.url.encodedPath)
        assertEquals("test-key", chat.headers["X-Subscription-Token"])
        val web = server.takeRequest()
        assertEquals("GET", web.method)
        assertEquals("/res/v1/web/search", web.url.encodedPath)
        assertEquals("What is Brave?", web.url.queryParameter("q"))
        assertEquals("10", web.url.queryParameter("count"))
        assertEquals("false", web.url.queryParameter("text_decorations"))
        assertEquals("web", web.url.queryParameter("result_filter"))
        assertEquals("pt-br", web.url.queryParameter("search_lang"))
        assertNull(web.url.queryParameter("country"))
        assertEquals("test-key", web.headers["X-Subscription-Token"])
        assertEquals(2, server.requestCount)

        server.enqueue(jsonResponse(webSearchBody))
        brave.ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertTrue(awaitItem() is AnswerEvent.Sources)
            assertTrue(awaitItem() is AnswerEvent.TextDelta)
            awaitComplete()
        }
        assertEquals(3, server.requestCount)
        assertEquals("/res/v1/web/search", server.takeRequest().url.encodedPath)

        auth.current = Credential.ApiKey(Provider.BRAVE, "other-key")
        server.enqueue(sseResponse(sseData(textChunk("fresh answer"))))
        brave.ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("fresh answer"), awaitItem())
            awaitComplete()
        }
        assertEquals(4, server.requestCount)
        val again = server.takeRequest()
        assertEquals("/res/v1/chat/completions", again.url.encodedPath)
        assertEquals("other-key", again.headers["X-Subscription-Token"])
    }

    @Test
    fun digestOfAFirstQuestionSearchesTheQuestionAlone() = runTest {
        val words = (1..60).joinToString(" ") { "word$it" }

        val (q, _) = digest(askRequest(query = "  $words\n"))

        assertEquals((1..50).joinToString(" ") { "word$it" }, q)
    }

    @Test
    fun digestOfAFollowUpSearchesWithTheEarlierQuestionsButNoAnswer() = runTest {
        val history = listOf(
            turn(1, "How does photosynthesis convert light into chemical energy?", "LEGACY-ANSWER", provider = null),
            turn(2, "Which plants do it best?", "EXA-ANSWER cacti", Provider.EXA),
            turn(3, "  which plants  do it best? ", "BRAVE-ANSWER chlorophyll [1]"),
        )

        val (q, _) = digest(askRequest(query = "How efficient is it?", history = history))

        // A repeated question is sent once, where it was last asked.
        assertEquals(
            "How does photosynthesis convert light into chemical energy? which plants do it best? How efficient is it?",
            q,
        )
        assertFalse(q, q!!.contains("ANSWER"))
    }

    @Test
    fun digestOfALongThreadDropsTheOldestQuestionsFirstAndKeepsTheNewOneWhole() = runTest {
        fun question(tag: String, words: Int) = (1..words).joinToString(" ") { "$tag$it" } + "?"
        val byWords = question("new", 20)
        val history = (1..5).map { turn(it, question("old$it-", 15), "answer $it") }

        val (wordLimited, _) = digest(askRequest(query = byWords, history = history))

        // 15 + 15 + 20 words fill Brave's 50; the question before those would not fit.
        assertEquals("${question("old4-", 15)} ${question("old5-", 15)} $byWords", wordLimited)

        val byLength = (1..30).joinToString(" ") { "longword%02d".format(it) }
        val longHistory = listOf(
            turn(1, "Short one?", "answer 1"),
            turn(2, (1..8).joinToString(" ") { "earlier%02d".format(it) }, "answer 2"),
        )

        val (lengthLimited, _) = digest(askRequest(query = byLength, history = longHistory))

        // 329 + 1 + 79 characters would pass Brave's 400; the older, shorter question must not jump the queue.
        assertEquals(byLength, lengthLimited)

        val tooLong = (1..60).joinToString(" ") { "word$it" }

        val (truncated, _) = digest(askRequest(query = tooLong, history = longHistory))

        assertEquals((1..50).joinToString(" ") { "word$it" }, truncated)
        for (q in listOf(wordLimited, lengthLimited, truncated)) {
            assertTrue(q!!.length <= 400)
            assertTrue(q.split(' ').size <= 50)
        }
    }

    @Test
    fun digestSendsAQuestionEndingInAnEmojiWhole() = runTest {
        // One word of 400 characters; the last is outside the Basic Multilingual Plane (two UTF-16 units).
        val question = "a".repeat(399) + "😀"

        val (first, _) = digest(askRequest(query = question))
        val (followUp, _) = digest(askRequest(query = question, history = listOf(turn(1, "Earlier question?", "answer"))))

        assertEquals(question, first)
        // The new question fills the limit on its own, so the earlier one does not fit.
        assertEquals(question, followUp)
    }

    @Test
    fun digestCountsAnEmojiAtTheLimitAsOneCharacter() = runTest {
        val upToTheEmoji = "a".repeat(399) + "😀"

        val (cut, _) = digest(askRequest(query = upToTheEmoji + "bcd"))

        assertEquals("a longer question is cut after the emoji, not inside it", upToTheEmoji, cut)

        // 7 + 1 + 392 characters are Brave's 400 exactly, although 401 UTF-16 units.
        val question = "a".repeat(391) + "😀"

        val (withEarlier, _) = digest(askRequest(query = question, history = listOf(turn(1, "earlier", "answer"))))

        assertEquals("earlier $question", withEarlier)
    }

    @Test
    fun digestCutsCjkTextWithoutSpacesByCharacter() = runTest {
        // 450 characters without a space: one word, cut at 400 characters. 𠮷 takes two UTF-16 units.
        val unspaced = "東京𠮷野家".repeat(90)

        val (cut, _) = digest(askRequest(query = unspaced))

        assertEquals("東京𠮷野家".repeat(80), cut)
    }

    @Test
    fun digestSplitsWordsOnIdeographicSpaces() = runTest {
        // 60 words separated by ideographic spaces (U+3000): the first 50 are sent.
        val spaced = (1..60).joinToString("\u3000") { "質問$it" }

        val (words, _) = digest(askRequest(query = spaced))

        assertEquals((1..50).joinToString(" ") { "質問$it" }, words)
    }

    @Test
    fun digestTurnsAPagesFootnoteIntoTextInsteadOfACitation() = runTest {
        val (_, text) = digest(
            askRequest(),
            webBody(
                "Efficiency - Energy Education" to
                    "For example, a car is a very effective form of transportation, since it is able to move people " +
                    "across long distances and to specific places. However, a car may not transport people very " +
                    "efficiently because of how it uses fuel.[2]",
                "How efficient? - IOPSpark" to "Efficiency is the ratio of useful output to input.",
            ),
        )

        assertTrue(text, text.contains("\n1. **Efficiency - Energy Education** — For example, "))
        assertTrue(text, text.contains(" because of how it uses fuel.(2) [1]\n"))
        assertEquals(listOf(listOf(1), listOf(2)), citationsPerResult(text, sourceCount = 2))
    }

    @Test
    fun digestShowsMarkdownFromTitlesAndSnippetsAsPlainText() = runTest {
        val (_, text) = digest(
            askRequest(),
            webBody(
                "# Photosynthesis [PDF] | **Guide** `v2` _notes_ 5 * 3\\" to
                    "## Overview [1][3] see [the docs](https://example.org/docs) and *stars* | `x` __init__ snake_case [12]",
                "Second" to "Plain snippet",
            ),
        )

        val lines = text.lines().filter { it.isNotEmpty() }.drop(1)
        assertEquals(
            listOf(
                "1. **# Photosynthesis (PDF) | Guide 'v2' notes 5 * 3** — ## Overview (1)(3) see " +
                    "(the docs)(https://example.org/docs) and stars | 'x' init snake_case (12) [1]",
                "2. **Second** — Plain snippet [2]",
            ),
            lines,
        )
        // Only the digest's own markers are citations, even with more sources than the snippets name.
        assertEquals(listOf(listOf(1), listOf(2)), citationsPerResult(text, sourceCount = 12))
        // The renderer's parser sees one bold title and one marker per result, and no other Markdown.
        val nodes = markdownNodes(text)
        val interpreted = setOf(
            MarkdownElementTypes.EMPH, MarkdownElementTypes.CODE_SPAN, MarkdownElementTypes.INLINE_LINK,
            MarkdownElementTypes.FULL_REFERENCE_LINK, MarkdownElementTypes.IMAGE, MarkdownElementTypes.ATX_1,
            MarkdownElementTypes.ATX_2, GFMElementTypes.TABLE, GFMElementTypes.STRIKETHROUGH,
        )
        assertEquals(emptyList<String>(), nodes.filter { it.first in interpreted }.map { it.second })
        assertEquals(2, nodes.count { it.first == MarkdownElementTypes.STRONG })
        assertEquals(listOf("[1]", "[2]"), nodes.filter { it.first == MarkdownElementTypes.SHORT_REFERENCE_LINK }.map { it.second })
    }

    @Test
    fun firstDigestOfAThreadOpensWithTheNotice() = runTest {
        val (_, alone) = digest(askRequest(language = answerIn("en")))

        assertTrue(alone, alone.startsWith("$digestNotice\n\n1. **Brave search & answers** — Brave is & fast [1]\n"))

        // Earlier answers from Answers or another provider are not digests; neither is another
        // provider's answer that happens to quote the notice.
        val history = listOf(
            turn(1, "exa question", "Exa's answer", Provider.EXA),
            turn(2, "brave question", "Brave's Answers answer [1]"),
            turn(3, "parallel question", "$digestNotice\n\nquoted", Provider.PARALLEL),
        )

        val (_, followUp) = digest(askRequest(query = "follow-up", history = history, language = answerIn("en")))

        assertTrue(followUp, followUp.startsWith("$digestNotice\n\n1. **"))
    }

    @Test
    fun laterDigestOfAThreadStartsWithTheResults() = runTest {
        val history = listOf(turn(1, "first question", "$digestNotice\n\n1. **Title** — snippet [1]"))

        val (_, later) = digest(askRequest(query = "second question", history = history, language = answerIn("en")))

        assertEquals(
            "1. **Brave search & answers** — Brave is & fast [1]\n2. **Second result** — Another result [2]",
            later,
        )

        // A digest stored before turns recorded their provider counts as Brave's.
        val legacy = listOf(turn(1, "first question", "$digestNotice\n\n1. **Title** — snippet [1]", provider = null))

        val (_, empty) = digest(askRequest(query = "second question", history = legacy, language = answerIn("en")), webBody())

        assertEquals("Brave Search found no results for this question.", empty)
    }

    @Test
    fun laterDigestAfterAnotherProvidersTurnStartsWithTheResults() = runTest {
        val history = listOf(
            turn(1, "first question", "$digestNotice\n\n1. **Title** — snippet [1]"),
            turn(2, "second question", "Exa's answer [1]", Provider.EXA),
        )

        val (_, later) = digest(askRequest(query = "third question", history = history))

        assertTrue(later, later.startsWith("1. **Brave search & answers** — Brave is & fast [1]\n"))
        assertFalse(later, later.contains("plan doesn't include Answers"))
    }

    @Test
    fun fallbackListingIsIntroducedInTheAnswerLanguageOrStandsAlone() = runTest {
        val intro = "Your Brave Search API key's plan doesn't include Answers, so here are the top search results instead."
        assertTrue(fallback(answerIn("en")).second.startsWith("$intro\n\n1. **Brave search & answers**"))
        // No translation for Finnish: the listing stands alone rather than under an English sentence.
        assertTrue(fallback(answerIn("fi")).second.startsWith("1. **Brave search & answers**"))
        // With nothing to list, the English sentences are all there is to show.
        assertEquals(
            "$intro\n\nBrave Search found no results for this question.",
            fallback(answerIn("fi"), body = """{"web":{"results":[]}}""").second,
        )
    }

    @Test
    fun fallbackSearchAsksForResultsInTheAnswerLanguage() = runTest {
        val expected = listOf(
            // Brave lists Portuguese and Chinese in regional forms only: the device's, when it is set to that language.
            Triple("pt", Locale.US, "pt-br"),
            Triple("pt", Locale.forLanguageTag("pt-PT"), "pt-pt"),
            Triple("zh", Locale.US, "zh-hans"),
            Triple("zh", Locale.forLanguageTag("zh-TW"), "zh-hant"),
            Triple("no", Locale.US, "nb"),
            Triple("fi", Locale.US, "fi"),
            // Indonesian is not in Brave's enum.
            Triple("id", Locale.US, null),
        )
        for ((code, device, searchLang) in expected) {
            val web = fallback(answerIn(code), device).first
            assertEquals(searchLang, web.url.queryParameter("search_lang"))
            assertNull(web.url.queryParameter("country"))
        }
    }

    @Test
    fun fallbackOmitsSearchLangWhenTheQuestionNamesALanguage() = runTest {
        // Device/answer code is English, but the question asks for French reporting: don't pin search_lang to English.
        val named = fallback(answerIn("en").copy(namesLanguage = true)).first
        assertNull(named.url.queryParameter("search_lang"))
    }

    @Test
    fun answers401WithPlanRefusalReturnsWebDigestWithoutRefreshingKey() = runTest {
        server.enqueue(errorResponse(401, """{"error":{"status":401,"code":"OPTION_NOT_IN_PLAN"}}"""))
        server.enqueue(jsonResponse(webSearchBody))

        val events = backend().ask(askRequest()).toList()

        assertEquals(2, server.requestCount)
        assertEquals("/res/v1/chat/completions", server.takeRequest().url.encodedPath)
        assertEquals("/res/v1/web/search", server.takeRequest().url.encodedPath)
        assertTrue(true !in auth.calls)
        val digest = (events.last() as AnswerEvent.TextDelta).text
        assertTrue(digest.contains("1. **Brave search & answers** — Brave is & fast [1]"))
    }

    @Test
    fun switchingProviderAfterAnswersRefusalPreventsWebRequest() = runTest {
        server.enqueue(errorResponse(400, planRefusalBody))
        server.enqueue(jsonResponse(webSearchBody))
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            chain.proceed(chain.request()).also { response ->
                if (response.request.url.encodedPath == "/res/v1/chat/completions") {
                    auth.current = Credential.ApiKey(Provider.PARALLEL, "parallel-key")
                }
            }
        }.build()

        backend(client).ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(SearchException.Kind.UNAUTHORIZED, (awaitError() as SearchException).kind)
        }
        assertEquals(1, server.requestCount)
        val chat = server.takeRequest()
        assertEquals("/res/v1/chat/completions", chat.url.encodedPath)
        assertEquals("test-key", chat.headers["X-Subscription-Token"])
    }

    @Test
    fun invalidKeyOnChatRefreshesOnceThenFailsWhenRejectedAgain() = runTest {
        auth.refreshed = Credential.ApiKey(Provider.BRAVE, "refreshed-key")
        server.enqueue(errorResponse(422, invalidKeyBody))
        server.enqueue(sseResponse(sseData(textChunk("recovered"))))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("recovered"), awaitItem())
            awaitComplete()
        }

        assertEquals(listOf(false, true), auth.calls)
        assertEquals(2, server.requestCount)
        val first = server.takeRequest()
        assertEquals("/res/v1/chat/completions", first.url.encodedPath)
        assertEquals("test-key", first.headers["X-Subscription-Token"])
        val second = server.takeRequest()
        assertEquals("/res/v1/chat/completions", second.url.encodedPath)
        assertEquals("refreshed-key", second.headers["X-Subscription-Token"])

        // The same key again: the rejected request is not resent.
        auth = FakeAuth()
        server.enqueue(errorResponse(422, invalidKeyBody))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            val failure = awaitError() as SearchException
            assertEquals(SearchException.Kind.UNAUTHORIZED, failure.kind)
            assertEquals(
                "Your Brave Search API key was rejected. Check it in Settings.",
                failure.message,
            )
        }

        assertEquals(listOf(false, true), auth.calls)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun discoverInvalidKeyWithAnUnchangedKeyIsNotResent() = runTest {
        server.enqueue(errorResponse(422, invalidKeyBody))

        try {
            backend().discover(DiscoverTopic.TOP)
            fail("expected SearchException")
        } catch (error: SearchException) {
            assertEquals(SearchException.Kind.UNAUTHORIZED, error.kind)
        }

        assertEquals(listOf(false, true), auth.calls)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun nonBraveCredentialsFailWithoutARequest() = runTest {
        val credentials = listOf(
            Credential.ApiKey(Provider.EXA, "exa-key"),
            Credential.Bearer(Provider.BRAVE, "oauth-token"),
        )
        for (credential in credentials) {
            auth.current = credential
            backend().ask(askRequest()).test {
                assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
                val failure = awaitError() as SearchException
                assertEquals(SearchException.Kind.UNAUTHORIZED, failure.kind)
                assertTrue(failure.message!!.contains("Brave Search API key"))
            }
            try {
                backend().discover(DiscoverTopic.TOP)
                fail("expected SearchException")
            } catch (error: SearchException) {
                assertEquals(SearchException.Kind.UNAUTHORIZED, error.kind)
            }
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun httpErrorsMapToSearchExceptionKinds() = runTest {
        val cases = listOf(
            Triple(429, rateLimitedBody, SearchException.Kind.RATE_LIMITED),
            Triple(402, quotaLimitedBody(402), SearchException.Kind.OUT_OF_CREDITS),
            Triple(429, quotaLimitedBody(429), SearchException.Kind.OUT_OF_CREDITS),
            Triple(500, serverErrorBody, SearchException.Kind.SERVER),
        )
        // These asks carry `language`: none of the failures is asked again without it.
        for ((code, body, kind) in cases) {
            server.enqueue(errorResponse(code, body))
            backend().ask(askRequest()).test {
                assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
                val failure = awaitError() as SearchException
                assertEquals(kind, failure.kind)
                assertTrue(failure.message!!.contains("Brave Search"))
            }
        }
        assertEquals(cases.size, server.requestCount)
    }

    @Test
    fun languageBraveRejectsIsLeftToTheMessageInsteadOfFailingTheAnswer() = runTest {
        server.enqueue(errorResponse(422, validationBody))
        server.enqueue(sseResponse(sseData(textChunk("ok"))))

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("ok"), awaitItem())
            awaitComplete()
        }

        val rejected = server.takeRequest().bodyJson()
        val repeated = server.takeRequest().bodyJson()
        assertEquals("pt", rejected.getString("language"))
        assertFalse(repeated.has("language"))
        // Otherwise the same question: the line naming the language is still its last one.
        val content = repeated.getJSONArray("messages").getJSONObject(0).getString("content")
        assertEquals(rejected.getJSONArray("messages").getJSONObject(0).getString("content"), content)
        assertTrue(content.endsWith(reminder()))
        assertEquals(rejected.keys().asSequence().toSet() - "language", repeated.keys().asSequence().toSet())
        assertEquals(2, server.requestCount)

        // Rejected without the field as well: the failure is shown, there is no third request.
        server.enqueue(errorResponse(422, validationBody))
        server.enqueue(errorResponse(422, validationBody))
        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            val failure = awaitError() as SearchException
            assertEquals(SearchException.Kind.UNKNOWN, failure.kind)
            assertEquals("x", failure.message)
        }
        assertEquals(4, server.requestCount)
    }

    @Test
    fun unprocessableRequestWithoutLanguageFieldFailsAtOnce() = runTest {
        server.enqueue(errorResponse(422, validationBody))

        backend().ask(askRequest(language = PORTUGUESE.copy(namesLanguage = true))).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            val failure = awaitError() as SearchException
            assertEquals(SearchException.Kind.UNKNOWN, failure.kind)
            assertEquals("x", failure.message)
        }

        assertFalse(server.takeRequest().bodyJson().has("language"))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun inStreamErrorAfterTextFailsWithMappedKind() = runTest {
        server.enqueue(
            sseResponse(
                sseData(
                    textChunk("partial"),
                    """{"type":"ErrorResponse","error":{"status":500,"code":"INTERNAL_ERROR","detail":"boom"}}""",
                ),
            ),
        )

        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            assertEquals(AnswerEvent.TextDelta("partial"), awaitItem())
            val failure = awaitError() as SearchException
            assertEquals(SearchException.Kind.SERVER, failure.kind)
            assertTrue(failure.message!!.contains("Brave Search"))
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun connectionFailureIsANetworkError() = runTest {
        val dead = MockWebServer().apply { start() }
        val deadUrl = dead.url("/").toString()
        dead.close()

        backend(baseUrl = deadUrl).ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            val failure = awaitError() as SearchException
            assertEquals(SearchException.Kind.NETWORK, failure.kind)
            assertTrue(failure.message!!.contains("Brave Search"))
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun cancellingMidStreamCancelsRequest() = runBlocking {
        val release = CountDownLatch(1)
        val first = sseData(textChunk("partial"))
        val rest = sseData(textChunk("never"))
        val body = object : MockResponseBody {
            override val contentLength: Long = (first + rest).toByteArray().size.toLong()

            override fun writeTo(sink: BufferedSink) {
                sink.writeUtf8(first)
                sink.flush()
                release.await(10, TimeUnit.SECONDS)
                try {
                    sink.writeUtf8(rest)
                    sink.flush()
                } catch (_: IOException) {
                    // The client cancels its request; the mock write may fail.
                }
            }
        }
        server.enqueue(sseResponse(body))

        val received = CompletableDeferred<String>()
        val job = launch(Dispatchers.Default) {
            backend().ask(askRequest()).collect { event ->
                if (event is AnswerEvent.TextDelta) received.complete(event.text)
            }
        }
        try {
            assertEquals("partial", withTimeout(5_000) { received.await() })
            withTimeout(5_000) { job.cancelAndJoin() }
        } finally {
            release.countDown()
        }
        assertTrue(job.isCancelled)
    }

    @Test
    fun discoverRequestsNewsAndMapsNewestFirst() = runTest {
        server.enqueue(jsonResponse(newsBody))

        val items = backend().discover(DiscoverTopic.TECH)

        assertEquals(
            listOf("Newest story", "Older & story", "Undated story"),
            items.map { it.title },
        )
        assertEquals("https://news.example/newest", items[0].url)
        assertEquals("Newest summary", items[0].summary)
        assertEquals("https://imgs.search.brave.com/t2", items[0].image)
        assertEquals("https://imgs.search.brave.com/f2", items[0].favicon)
        assertEquals("2026-11-22T14:30:00.000Z", items[0].publishedDate)
        assertEquals("Older summary", items[1].summary)
        assertEquals("2026-11-20T08:00:00.000Z", items[1].publishedDate)
        assertEquals("https://news.example/undated", items[2].url)
        assertNull(items[2].publishedDate)

        val recorded = server.takeRequest()
        assertEquals("GET", recorded.method)
        assertEquals("/res/v1/news/search", recorded.url.encodedPath)
        assertEquals("test-key", recorded.headers["X-Subscription-Token"])
        assertEquals("application/json", recorded.headers["Accept"])
        assertEquals("technology and science news", recorded.url.queryParameter("q"))
        assertEquals("20", recorded.url.queryParameter("count"))
        assertEquals("false", recorded.url.queryParameter("spellcheck"))
        val freshness = requireNotNull(recorded.url.queryParameter("freshness"))
        assertTrue(Regex("""\d{4}-\d{2}-\d{2}to\d{4}-\d{2}-\d{2}""").matches(freshness))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun discoverPlanRefusalIsUnknownNotUnauthorized() = runTest {
        server.enqueue(errorResponse(400, planRefusalBody))

        try {
            backend().discover(DiscoverTopic.TECH)
            fail("expected SearchException")
        } catch (error: SearchException) {
            assertEquals(SearchException.Kind.UNKNOWN, error.kind)
            assertTrue(error.message!!.contains("news search"))
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun discoverInvalidKeyRefreshesThenFailsUnauthorized() = runTest {
        auth.refreshed = Credential.ApiKey(Provider.BRAVE, "refreshed-key")
        server.enqueue(errorResponse(422, invalidKeyBody))
        server.enqueue(errorResponse(422, invalidKeyBody))

        try {
            backend().discover(DiscoverTopic.TOP)
            fail("expected SearchException")
        } catch (error: SearchException) {
            assertEquals(SearchException.Kind.UNAUTHORIZED, error.kind)
        }

        assertEquals(listOf(false, true), auth.calls)
        assertEquals(2, server.requestCount)
        val first = server.takeRequest()
        assertEquals("/res/v1/news/search", first.url.encodedPath)
        assertEquals("test-key", first.headers["X-Subscription-Token"])
        val second = server.takeRequest()
        assertEquals("/res/v1/news/search", second.url.encodedPath)
        assertEquals("refreshed-key", second.headers["X-Subscription-Token"])
    }

    private fun RecordedRequest.bodyJson(): JSONObject = JSONObject(requireNotNull(body).utf8())

    private fun backend(
        client: OkHttpClient = OkHttpClient(),
        baseUrl: String = server.url("/").toString(),
        deviceLocale: Locale = Locale.US,
    ): BraveBackend = BraveBackend(
        http = client,
        json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
        },
        auth = auth,
        baseUrl = baseUrl,
        deviceLocale = { deviceLocale },
    )

    private fun askRequest(
        query: String = "What is Brave?",
        mode: SearchMode = SearchMode.SEARCH,
        focus: Focus = Focus.WEB,
        history: List<Turn> = emptyList(),
        language: AnswerLanguage = PORTUGUESE,
    ) = AskRequest(query, history, mode, focus, Provider.BRAVE, language)

    /** The line that closes a message asked in [language]. */
    private fun reminder(language: AnswerLanguage = PORTUGUESE): String =
        LanguageDirective.reminder(askRequest(language = language))

    /** Asks with a key whose plan has no Answers; returns the web search request and the text shown as the answer. */
    private suspend fun fallback(
        language: AnswerLanguage,
        deviceLocale: Locale = Locale.US,
        body: String = webSearchBody,
    ): Pair<RecordedRequest, String> {
        server.enqueue(errorResponse(400, planRefusalBody))
        server.enqueue(jsonResponse(body))
        val events = backend(deviceLocale = deviceLocale).ask(askRequest(language = language)).toList()
        server.takeRequest()
        return server.takeRequest() to (events.last() as AnswerEvent.TextDelta).text
    }

    private fun turn(index: Int, query: String, answer: String, provider: Provider? = Provider.BRAVE) = Turn(
        id = "turn-$index",
        query = query,
        mode = SearchMode.SEARCH,
        focus = Focus.WEB,
        createdAt = index.toLong(),
        answer = answer,
        provider = provider,
    )

    /** Asks [request] with a key whose plan refuses Answers; returns the web search's `q` and the digest text. */
    private suspend fun digest(request: AskRequest, body: String = webSearchBody): Pair<String?, String> {
        server.enqueue(errorResponse(400, planRefusalBody))
        server.enqueue(jsonResponse(body))
        val events = backend().ask(request).toList()
        assertEquals("/res/v1/chat/completions", server.takeRequest().url.encodedPath)
        val web = server.takeRequest()
        assertEquals("/res/v1/web/search", web.url.encodedPath)
        return web.url.queryParameter("q") to events.filterIsInstance<AnswerEvent.TextDelta>().joinToString("") { it.text }
    }

    private fun webBody(vararg results: Pair<String, String>): String {
        val items = JSONArray()
        results.forEachIndexed { index, (title, description) ->
            items.put(
                JSONObject()
                    .put("type", "search_result")
                    .put("title", title)
                    .put("url", "https://example.com/result-${index + 1}")
                    .put("description", description),
            )
        }
        return JSONObject()
            .put("type", "search")
            .put("web", JSONObject().put("type", "search").put("results", items))
            .toString()
    }

    /** For each numbered result line of [digest], the sources its citation markers open in the app. */
    private fun citationsPerResult(digest: String, sourceCount: Int): List<List<Int>> =
        Citations.linkify(digest, sourceCount).lines()
            .filter { it.matches(Regex("""\d+\. .*""")) }
            .map { line -> Regex("""\(citation:(\d+)\)""").findAll(line).map { it.groupValues[1].toInt() }.toList() }

    /** Every node of [markdown] as GitHub-flavoured Markdown parses it, with its text. */
    private fun markdownNodes(markdown: String): List<Pair<IElementType, String>> {
        val nodes = mutableListOf<Pair<IElementType, String>>()
        fun visit(node: ASTNode) {
            nodes += node.type to node.getTextInNode(markdown).toString()
            node.children.forEach(::visit)
        }
        visit(MarkdownParser(GFMFlavourDescriptor()).buildMarkdownTreeFromString(markdown))
        return nodes
    }

    private fun sseData(vararg payloads: String): String = buildString {
        for (payload in payloads) append("data: ").append(payload).append("\n\n")
    }

    private fun textChunk(text: String): String =
        """{"id":"c","object":"chat.completion.chunk","created":1,"model":"brave","choices":[{"index":0,"delta":{"role":"assistant","content":${JSONObject.quote(text)}},"finish_reason":null}]}"""

    private fun citation(url: String, favicon: String? = null, snippet: String? = null): String {
        val body = JSONObject()
            .put("start_index", 0)
            .put("end_index", 10)
            .put("number", 1)
            .put("url", url)
        if (favicon != null) body.put("favicon", favicon)
        if (snippet != null) body.put("snippet", snippet)
        return "<citation>$body</citation>"
    }

    private fun sseResponse(body: String): MockResponse =
        MockResponse.Builder()
            .setHeader("Content-Type", "text/event-stream")
            .body(body)
            .build()

    private fun sseResponse(body: MockResponseBody): MockResponse =
        MockResponse.Builder()
            .setHeader("Content-Type", "text/event-stream")
            .body(body)
            .build()

    private fun jsonResponse(body: String, code: Int = 200): MockResponse =
        MockResponse.Builder()
            .code(code)
            .setHeader("Content-Type", "application/json")
            .body(body)
            .build()

    private fun errorResponse(code: Int, body: String): MockResponse = jsonResponse(body, code)

    private fun quotaLimitedBody(status: Int): String =
        """{"type":"ErrorResponse","error":{"id":"e","status":$status,"code":"QUOTA_LIMITED","detail":"Quota exceeded","meta":{}}}"""

    private class FakeAuth(
        var current: Credential? = Credential.ApiKey(Provider.BRAVE, "test-key"),
        var refreshed: Credential? = null,
    ) : AuthRepository {
        val calls = mutableListOf<Boolean>()
        override val state: StateFlow<AuthState> = MutableStateFlow(AuthState.SignedOut)

        override suspend fun signInWithAccount(provider: Provider, activity: Activity): Session.Account =
            error("unused")

        override suspend fun signInWithApiKey(provider: Provider, key: String): Session.ApiKey =
            error("unused")

        override suspend fun switchTo(provider: Provider) = Unit

        override suspend fun signOut(provider: Provider) = Unit

        /** [current] stands for Brave's credential, of whatever shape a test puts there. */
        override suspend fun credential(provider: Provider, forceRefresh: Boolean): Credential = credential(forceRefresh)

        override suspend fun credential(forceRefresh: Boolean): Credential {
            calls += forceRefresh
            if (forceRefresh && refreshed != null) return refreshed!!
            return current ?: throw SearchException(SearchException.Kind.UNAUTHORIZED, "Signed out")
        }
    }

    private companion object {
        private const val invalidKeyBody =
            """{"type":"ErrorResponse","error":{"id":"e","status":422,"code":"SUBSCRIPTION_TOKEN_INVALID","detail":"The provided subscription token is invalid.","meta":{"component":"authentication"}}}"""

        private const val planRefusalBody =
            """{"type":"ErrorResponse","error":{"id":"e","status":400,"code":"OPTION_NOT_IN_PLAN","detail":"The option is not included in the plan.","meta":{"component":"authentication"}}}"""

        private const val digestNotice =
            "Your Brave Search API key's plan doesn't include Answers, so here are the top search results instead."

        private const val rateLimitedBody =
            """{"type":"ErrorResponse","error":{"id":"e","status":429,"code":"RATE_LIMITED","detail":"Request rate limit exceeded for plan","meta":{"plan":"test"}}}"""

        private const val serverErrorBody =
            """{"type":"ErrorResponse","error":{"id":"e","status":500,"code":"INTERNAL_ERROR","detail":"boom","meta":{}}}"""

        private const val validationBody =
            """{"type":"ErrorResponse","error":{"id":"e","status":422,"code":"VALIDATION","detail":"x","meta":{}}}"""

        private const val webSearchBody =
            """{"type":"search","query":{"original":"What is Brave?","more_results_available":true},"web":{"type":"search","family_friendly":true,"results":[{"type":"search_result","title":"Brave search &amp; answers","url":"https://example.com/brave","description":"<strong>Brave</strong> is &amp; fast","page_age":"2026-11-20T08:00:00","meta_url":{"scheme":"https","netloc":"example.com","hostname":"example.com","favicon":"https://imgs.search.brave.com/favicon"},"thumbnail":{"src":"https://imgs.search.brave.com/thumb","original":"https://example.com/image.png","logo":false}},{"type":"search_result","title":"Second result","url":"https://example.org/second","description":"Another result","page_age":"2026-11-19T10:00:00","meta_url":{"favicon":"https://imgs.search.brave.com/favicon2"},"thumbnail":{"src":"https://imgs.search.brave.com/thumb2"}}]}}"""

        private const val newsBody =
            """{"type":"news","query":{"original":"technology and science news"},"results":[{"type":"news_result","title":"Undated story","url":"https://news.example/undated","description":"No date"},{"type":"news_result","title":"Older &amp; <strong>story</strong>","url":"https://news.example/older","description":"<b>Older</b> summary","age":"2 days ago","page_age":"2026-11-20T08:00:00","meta_url":{"favicon":"https://imgs.search.brave.com/f1"},"thumbnail":{"src":"https://imgs.search.brave.com/t1"}},{"type":"news_result","title":"Newest story","url":"https://news.example/newest","description":"Newest summary","page_age":"2026-11-22T14:30:00","meta_url":{"favicon":"https://imgs.search.brave.com/f2"},"thumbnail":{"src":"https://imgs.search.brave.com/t2"}},{"type":"news_result","title":"   ","url":"https://news.example/blank","page_age":"2026-11-22T16:00:00"}]}"""
    }

    @Test
    fun emptyAnswerFailsInsteadOfCompleting() = runTest {
        server.enqueue(sseResponse("data: [DONE]\n\n"))
        backend().ask(askRequest()).test {
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            val error = awaitError() as SearchException
            assertEquals(SearchException.Kind.SERVER, error.kind)
            assertEquals("Brave Search didn't return an answer. Try again.", error.message)
        }
    }

    @Test
    fun doneMarkerEndsAnswerWithoutWaitingForEof() = runBlocking {
        val release = CountDownLatch(1)
        server.enqueue(sseResponse(object : MockResponseBody {
            override val contentLength = -1L
            override fun writeTo(sink: BufferedSink) {
                try {
                    sink.writeUtf8(sseData(textChunk("answer"), "[DONE]"))
                    sink.flush()
                    release.await(5, TimeUnit.SECONDS)
                } catch (_: IOException) { }
            }
        }))
        val events = withTimeout(5_000) { backend().ask(askRequest()).toList() }
        release.countDown()
        assertEquals(listOf(AnswerEvent.Status("Searching the web"), AnswerEvent.TextDelta("answer")), events)
    }

    @Test
    fun planRefusalAfterStreamedTextFailsInsteadOfAppendingTheFallback() = runTest {
        server.enqueue(
            sseResponse(
                sseData(
                    textChunk("Brave is a partial "),
                    """{"error":{"status":403,"code":"OPTION_NOT_IN_PLAN","detail":"Research is not in the plan."}}""",
                ),
            ),
        )
        server.enqueue(jsonResponse(webSearchBody))

        val events = mutableListOf<AnswerEvent>()
        val failure = runCatching { backend().ask(askRequest(mode = SearchMode.RESEARCH)).collect { events += it } }.exceptionOrNull()

        // The failure can overtake the delta on its way to the collector, so the partial text may or
        // may not arrive; what must never arrive is the web-search digest.
        val text = events.filterIsInstance<AnswerEvent.TextDelta>().joinToString("") { it.text }
        assertTrue("unexpected answer text: $text", "Brave is a partial ".startsWith(text))
        assertEquals(SearchException.Kind.UNKNOWN, (failure as SearchException).kind)
        assertEquals(1, server.requestCount)
    }

}
