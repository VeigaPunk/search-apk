package com.searchapk.app.data.language

import app.cash.turbine.test
import com.searchapk.app.core.AnswerEvent
import com.searchapk.app.core.AnswerLanguage
import com.searchapk.app.core.AskRequest
import com.searchapk.app.core.DiscoverItem
import com.searchapk.app.core.DiscoverTopic
import com.searchapk.app.core.Focus
import com.searchapk.app.core.SearchBackend
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.Source
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LanguageGuardBackendTest {

    /** Backend whose answers are scripted per call; records each request and how each stream ended. */
    private class ScriptedBackend : SearchBackend {
        val requests = mutableListOf<AskRequest>()
        val endings = mutableListOf<Throwable?>()
        private val script = ArrayDeque<suspend FlowCollector<AnswerEvent>.() -> Unit>()

        fun then(block: suspend FlowCollector<AnswerEvent>.() -> Unit) = apply { script.addLast(block) }

        override fun ask(request: AskRequest): Flow<AnswerEvent> {
            requests += request
            val block = script.removeFirst()
            return flow { block() }.onCompletion { endings += it }
        }

        override suspend fun discover(topic: DiscoverTopic): List<DiscoverItem> = listOf(DiscoverItem(topic.label, "https://example.com"))
    }

    /** Reads the language off a marker word, like a detector that is always sure; text without one is undetermined. */
    private class MarkerDetector : LanguageDetector {
        val asked = mutableListOf<String>()
        override suspend fun detect(text: String): List<LanguageCandidate> {
            asked += text
            return when {
                "Lisboa" in text -> listOf(LanguageCandidate("pt", 0.99f))
                "Lisbon" in text -> listOf(LanguageCandidate("en", 0.99f))
                "København" in text -> listOf(LanguageCandidate("da", 0.58f), LanguageCandidate("no", 0.41f))
                "Tejo" in text -> listOf(LanguageCandidate("es", 0.55f), LanguageCandidate("pt", 0.44f))
                else -> emptyList()
            }
        }
    }

    private val detector = MarkerDetector()
    private val a = Source(url = "https://a.example/one", title = "A")
    private val b = Source(url = "https://b.example/two", title = "B")

    // Each is over the 120 letters the check waits for.
    private val portuguese = "Lisboa é a capital de Portugal e a maior cidade do país. " +
        "Fica na margem norte do estuário do rio, junto ao oceano Atlântico, e é o centro político e económico do país."
    private val english = "Lisbon is the capital of Portugal and the largest city in the country. " +
        "It lies on the northern bank of the river estuary, by the Atlantic Ocean, and is its political centre."
    private val portugueseQuestions = AnswerEvent.Related(listOf("Quantos habitantes tem Lisboa?", "Qual é o clima da cidade ao longo do ano?"))
    private val englishQuestions = AnswerEvent.Related(listOf("How many people live in Lisbon?", "What is the weather like through the year?"))

    private fun request(language: AnswerLanguage = PORTUGUESE) =
        AskRequest("Qual é a capital de Portugal?", emptyList(), SearchMode.SEARCH, Focus.WEB, null, language)

    private fun guard(backend: SearchBackend, detector: LanguageDetector = this.detector) =
        LanguageGuardBackend(backend, LanguageReader(detector))

    @Test
    fun `text is held until the first window is judged, then streams straight through`() = runTest {
        val upstream = Channel<AnswerEvent>(Channel.UNLIMITED)
        val backend = ScriptedBackend().then { upstream.consumeAsFlow().collect { emit(it) } }
        val head = portuguese.take(60)
        val rest = portuguese.drop(60)

        guard(backend).ask(request()).test {
            upstream.send(AnswerEvent.Status("Searching the web"))
            assertEquals(AnswerEvent.Status("Searching the web"), awaitItem())
            upstream.send(AnswerEvent.Sources(listOf(a)))
            assertEquals(AnswerEvent.Sources(listOf(a)), awaitItem())

            upstream.send(AnswerEvent.TextDelta(head))
            expectNoEvents()
            upstream.send(AnswerEvent.TextDelta(rest))
            assertEquals(AnswerEvent.TextDelta(portuguese), awaitItem())

            upstream.send(AnswerEvent.TextDelta(" Mais."))
            assertEquals(AnswerEvent.TextDelta(" Mais."), awaitItem())
            upstream.send(portugueseQuestions)
            assertEquals(portugueseQuestions, awaitItem())
            upstream.close()
            awaitComplete()
        }

        assertEquals(listOf(request()), backend.requests)
    }

    @Test
    fun `an answer in another language is discarded and asked for once more`() = runTest {
        var firstRanOn = false
        val backend = ScriptedBackend()
            .then {
                emit(AnswerEvent.Status("Searching the web"))
                emit(AnswerEvent.Sources(listOf(a)))
                emit(englishQuestions)
                emit(AnswerEvent.TextDelta(english))
                firstRanOn = true
                emit(AnswerEvent.TextDelta(" More."))
            }
            .then {
                emit(AnswerEvent.Status("Searching the web"))
                emit(AnswerEvent.Sources(listOf(b)))
                emit(AnswerEvent.TextDelta(portuguese))
                emit(portugueseQuestions)
            }

        val events = guard(backend).ask(request()).toList()

        assertEquals(
            listOf(
                AnswerEvent.Status("Searching the web"),
                AnswerEvent.Sources(listOf(a)),
                // Nothing of the discarded answer stays: no text, no follow-up questions, no sources.
                AnswerEvent.Sources(emptyList()),
                AnswerEvent.Status("The answer came back in English, not Portuguese. Asking again from the start"),
                AnswerEvent.Status("Asking again in Portuguese · Searching the web"),
                AnswerEvent.Sources(listOf(b)),
                AnswerEvent.TextDelta(portuguese),
                portugueseQuestions,
            ),
            events,
        )
        assertEquals(listOf(request(), request().copy(languageRetry = true)), backend.requests)
        assertFalse("the discarded stream was cancelled at the verdict", firstRanOn)
    }

    @Test
    fun `the second attempt is shown as it comes, whatever its language`() = runTest {
        val backend = ScriptedBackend()
            .then { emit(AnswerEvent.TextDelta(english)) }
            .then {
                emit(AnswerEvent.TextDelta("Lisbon "))
                emit(AnswerEvent.TextDelta(english))
                emit(englishQuestions)
            }

        val events = guard(backend).ask(request()).toList()

        assertEquals(2, backend.requests.size)
        // Unbuffered and not asked for a third time; only the follow-up questions in the wrong language are left out.
        assertEquals(listOf(AnswerEvent.TextDelta("Lisbon "), AnswerEvent.TextDelta(english)), events.drop(2))
    }

    @Test
    fun `an answer that ends inside the window is shown when it ends`() = runTest {
        val backend = ScriptedBackend().then {
            emit(AnswerEvent.TextDelta("Lisboa"))
            emit(AnswerEvent.TextDelta(" [1]."))
            emit(portugueseQuestions)
        }

        val events = guard(backend).ask(request()).toList()

        assertEquals(listOf(AnswerEvent.TextDelta("Lisboa [1]."), portugueseQuestions), events)
    }

    @Test
    fun `a short answer passes even when it looks like another language`() = runTest {
        val backend = ScriptedBackend().then { emit(AnswerEvent.TextDelta("Lisbon, since 1255.")) }

        val events = guard(backend).ask(request()).toList()

        assertEquals(listOf(AnswerEvent.TextDelta("Lisbon, since 1255.")), events)
        assertEquals(1, backend.requests.size)
    }

    @Test
    fun `an answer that ends inside the window in another language is still discarded`() = runTest {
        val shortEnglish = "Lisbon is the capital of Portugal and its largest city."
        val backend = ScriptedBackend()
            .then { emit(AnswerEvent.TextDelta(shortEnglish)) }
            .then { emit(AnswerEvent.TextDelta("Lisboa.")) }

        val events = guard(backend).ask(request()).toList()

        assertEquals(AnswerEvent.TextDelta("Lisboa."), events.last())
        assertFalse(AnswerEvent.TextDelta(shortEnglish) in events)
    }

    @Test
    fun `an answer whose language cannot be told passes`() = runTest {
        val unreadable = "x".repeat(200)
        val ambiguous = "Tejo ".repeat(40)
        val backend = ScriptedBackend()
            .then { emit(AnswerEvent.TextDelta(unreadable)) }
            .then { emit(AnswerEvent.TextDelta(ambiguous)) }

        assertEquals(listOf(AnswerEvent.TextDelta(unreadable)), guard(backend).ask(request()).toList())
        assertEquals(listOf(AnswerEvent.TextDelta(ambiguous)), guard(backend).ask(request()).toList())
        assertEquals(2, backend.requests.size)
    }

    @Test
    fun `an answer in a relative of the accepted language is not asked for again`() = runTest {
        val danish = "København er hovedstaden i Danmark. ".repeat(5)
        val backend = ScriptedBackend().then { emit(AnswerEvent.TextDelta(danish)) }

        val events = guard(backend).ask(request(answerIn("nb"))).toList()

        assertEquals(listOf(AnswerEvent.TextDelta(danish)), events)
        assertEquals(1, backend.requests.size)
    }

    @Test
    fun `any language accepted for a guessed target passes`() = runTest {
        val guessed = AnswerLanguage("pt", fromQuestion = false, accepted = setOf("pt", "de", "en"), namesLanguage = false)
        val backend = ScriptedBackend().then { emit(AnswerEvent.TextDelta(english)) }

        assertEquals(listOf(AnswerEvent.TextDelta(english)), guard(backend).ask(request(guessed)).toList())
        assertEquals(1, backend.requests.size)
    }

    @Test
    fun `nothing is checked when the question names a language`() = runTest {
        val backend = ScriptedBackend().then {
            emit(AnswerEvent.TextDelta("Lisbon "))
            emit(AnswerEvent.TextDelta(english))
            emit(englishQuestions)
        }

        val events = guard(backend).ask(request(PORTUGUESE.copy(namesLanguage = true))).toList()

        assertEquals(listOf(AnswerEvent.TextDelta("Lisbon "), AnswerEvent.TextDelta(english), englishQuestions), events)
        assertEquals(1, backend.requests.size)
        assertTrue(detector.asked.isEmpty())
    }

    @Test
    fun `text the app wrote itself is never a reason to ask again`() = runTest {
        val listing = AnswerEvent.TextDelta(english, appWritten = true)
        val backend = ScriptedBackend().then {
            emit(AnswerEvent.Sources(listOf(a)))
            emit(listing)
        }

        val events = guard(backend).ask(request()).toList()

        assertEquals(listOf(AnswerEvent.Sources(listOf(a)), listing), events)
        assertEquals(1, backend.requests.size)
    }

    @Test
    fun `code and links at the start are not read as the answer's language`() = runTest {
        // The code holds more than a window of English-looking letters, with the detector's English marker in it.
        val code = "```kotlin\n" + "val city = \"Lisbon\" // the capital of the country, on the river estuary\n".repeat(4) + "```\n\n"
        val backend = ScriptedBackend().then {
            emit(AnswerEvent.TextDelta(code))
            emit(AnswerEvent.TextDelta(portuguese))
        }

        val events = guard(backend).ask(request()).toList()

        assertEquals(listOf(AnswerEvent.TextDelta(code + portuguese)), events)
        assertEquals(1, backend.requests.size)
    }

    @Test
    fun `follow-up questions in another language are dropped, the answer stays`() = runTest {
        val backend = ScriptedBackend().then {
            emit(AnswerEvent.TextDelta(portuguese))
            emit(englishQuestions)
        }

        assertEquals(listOf(AnswerEvent.TextDelta(portuguese)), guard(backend).ask(request()).toList())
        assertEquals(1, backend.requests.size)
    }

    @Test
    fun `a provider failure reaches the collector unchanged, after the text that had arrived`() = runTest {
        val failure = SearchException(SearchException.Kind.RATE_LIMITED, "Slow down.")
        val backend = ScriptedBackend().then {
            emit(AnswerEvent.TextDelta("Lisboa é"))
            throw failure
        }

        guard(backend).ask(request()).test {
            assertEquals(AnswerEvent.TextDelta("Lisboa é"), awaitItem())
            assertSame(failure, awaitError())
        }
        assertEquals(1, backend.requests.size)
    }

    @Test
    fun `a failure of the second attempt reaches the collector unchanged`() = runTest {
        val failure = SearchException(SearchException.Kind.OUT_OF_CREDITS, "Out of credits.")
        val backend = ScriptedBackend()
            .then { emit(AnswerEvent.TextDelta(english)) }
            .then { throw failure }

        try {
            guard(backend).ask(request()).toList()
            fail("expected the failure")
        } catch (thrown: SearchException) {
            assertSame(failure, thrown)
        }
    }

    @Test
    fun `cancelling the collector cancels the provider's stream`() = runTest {
        val backend = ScriptedBackend().then {
            emit(AnswerEvent.TextDelta("Lisboa é"))
            awaitCancellation()
        }
        val seen = mutableListOf<AnswerEvent>()

        val job = launch { guard(backend).ask(request()).collect { seen += it } }
        runCurrent()
        job.cancel()
        job.join()

        assertTrue(job.isCancelled)
        assertTrue(backend.endings.single() is kotlinx.coroutines.CancellationException)
        assertTrue(seen.isEmpty())
        assertEquals(1, backend.requests.size)
    }

    @Test
    fun `a detector that throws never fails or repeats the ask`() = runTest {
        val broken = LanguageDetector { error("model not loaded") }
        val backend = ScriptedBackend().then {
            emit(AnswerEvent.TextDelta(english))
            emit(englishQuestions)
        }

        val events = guard(backend, broken).ask(request()).toList()

        assertEquals(listOf(AnswerEvent.TextDelta(english), englishQuestions), events)
        assertEquals(1, backend.requests.size)
    }

    @Test
    fun `discover is passed on`() = runTest {
        assertEquals("Tech & Science", guard(ScriptedBackend()).discover(DiscoverTopic.TECH).single().title)
    }
}
