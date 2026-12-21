package com.searchapk.app.data.threads

import com.searchapk.app.core.AnswerEvent
import com.searchapk.app.core.AnswerLanguage
import com.searchapk.app.core.AskRequest
import com.searchapk.app.core.DiscoverItem
import com.searchapk.app.core.DiscoverTopic
import com.searchapk.app.core.SearchBackend
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.Focus
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.SearchThread
import com.searchapk.app.core.Provider
import com.searchapk.app.core.Source
import com.searchapk.app.core.ThreadRepository
import com.searchapk.app.core.Turn
import com.searchapk.app.core.TurnStatus
import com.searchapk.app.data.language.answerIn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThreadEngineImplTest {

    /** In-memory repository that also records every upsert, and any upsert of a deleted thread. */
    private class MemoryRepository : ThreadRepository {
        private val state = MutableStateFlow<List<SearchThread>>(emptyList())
        override val threads: StateFlow<List<SearchThread>> = state
        val upserts = mutableListOf<SearchThread>()
        private val deleted = mutableSetOf<String>()
        val resurrections = mutableListOf<SearchThread>()

        override fun thread(id: String): Flow<SearchThread?> = state.map { list -> list.firstOrNull { it.id == id } }
        override suspend fun upsert(thread: SearchThread) {
            upserts += thread
            if (thread.id in deleted) resurrections += thread
            state.update { list -> (list.filterNot { it.id == thread.id } + thread).sortedByDescending { it.updatedAt } }
        }
        override suspend fun delete(id: String) {
            deleted += id
            state.update { list -> list.filterNot { it.id == id } }
        }
        override suspend fun clear() {
            state.value.forEach { deleted += it.id }
            state.value = emptyList()
        }

        fun get(id: String): SearchThread? = state.value.firstOrNull { it.id == id }
    }

    /** Backend whose answers are scripted per call; records each request. */
    private class ScriptedBackend : SearchBackend {
        val requests = mutableListOf<AskRequest>()
        val script = ArrayDeque<suspend FlowCollector<AnswerEvent>.() -> Unit>()
        var cancelledOrDone = 0

        fun then(block: suspend FlowCollector<AnswerEvent>.() -> Unit) = apply { script.addLast(block) }

        override fun ask(request: AskRequest): Flow<AnswerEvent> {
            requests += request
            val block = script.removeFirst()
            return flow { block() }.onCompletion { cancelledOrDone++ }
        }

        override suspend fun discover(topic: DiscoverTopic): List<DiscoverItem> = emptyList()
    }

    private val a = Source(url = "https://a.example/one", title = "A")
    private val b = Source(url = "https://b.example/two", title = "B")

    /** The provider the engine is told is active. */
    private var active: Provider? = Provider.EXA

    /**
     * Stand-in for the application scope: runs on the test scheduler as foreground work (so
     * advanceUntilIdle drives it) without tying runTest's completion to answers left running.
     */
    private fun TestScope.engine(
        repo: ThreadRepository,
        backend: SearchBackend,
        activeProvider: suspend () -> Provider? = { active },
        answerLanguage: suspend (String, List<Turn>) -> AnswerLanguage = { _, _ -> answerIn("en") },
    ) = ThreadEngineImpl(
        repo,
        backend,
        CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)),
        activeProvider = activeProvider,
        answerLanguage = answerLanguage,
        clock = { testScheduler.currentTime },
        flushIntervalMs = 80,
    )

    private fun MemoryRepository.only(id: String): Turn = get(id)!!.turns.single()

    @Test
    fun `events are applied in order and the turn completes`() = runTest {
        val repo = MemoryRepository()
        val backend = ScriptedBackend().then {
            emit(AnswerEvent.Status("Searching the web"))
            emit(AnswerEvent.Sources(listOf(a)))
            emit(AnswerEvent.TextDelta("Exa is "))
            emit(AnswerEvent.Status("Writing"))
            emit(AnswerEvent.Sources(listOf(a, b)))
            emit(AnswerEvent.TextDelta("a search engine [1][2]."))
            emit(AnswerEvent.Related(listOf("Who founded Exa?")))
        }
        val id = engine(repo, backend).ask(null, "  What is Exa?  ", SearchMode.PRO, Focus.NEWS)
        advanceUntilIdle()

        val thread = repo.get(id)!!
        val turn = thread.turns.single()
        assertEquals("What is Exa?", thread.title)
        assertEquals("What is Exa?", turn.query)
        assertEquals(TurnStatus.COMPLETE, turn.status)
        assertEquals("Exa is a search engine [1][2].", turn.answer)
        assertEquals(listOf(a, b), turn.sources)
        assertEquals(listOf("Who founded Exa?"), turn.related)
        assertNull(turn.statusMessage)
        assertNull(turn.error)
        assertEquals(SearchMode.PRO, backend.requests.single().mode)
        assertEquals(Focus.NEWS, backend.requests.single().focus)
        assertTrue(backend.requests.single().history.isEmpty())
    }

    @Test
    fun `the answer language is resolved from the question and the earlier turns before the backend is asked`() = runTest {
        val repo = MemoryRepository()
        val backend = ScriptedBackend().then { emit(AnswerEvent.TextDelta("Lisboa.")) }.then { emit(AnswerEvent.TextDelta("Cerca de 545 mil.")) }
        val asked = mutableListOf<Pair<String, List<String>>>()
        val engine = engine(repo, backend) { query, history ->
            asked += query to history.map { it.query }
            answerIn(if (asked.size == 1) "pt" else "es")
        }

        val id = engine.ask(null, "Qual é a capital de Portugal?", SearchMode.SEARCH, Focus.WEB)
        advanceUntilIdle()
        engine.ask(id, "E a população?", SearchMode.SEARCH, Focus.WEB)
        advanceUntilIdle()

        assertEquals(
            listOf(
                "Qual é a capital de Portugal?" to emptyList(),
                "E a população?" to listOf("Qual é a capital de Portugal?"),
            ),
            asked,
        )
        assertEquals(listOf(answerIn("pt"), answerIn("es")), backend.requests.map { it.language })
    }

    @Test
    fun `ask returns with the streaming turn already saved`() = runTest {
        val repo = MemoryRepository()
        val backend = ScriptedBackend().then { awaitCancellation() }
        val id = engine(repo, backend).ask(null, "Pending question", SearchMode.SEARCH, Focus.WEB)

        val turn = repo.only(id)
        assertEquals(TurnStatus.STREAMING, turn.status)
        assertEquals("", turn.answer)
    }

    @Test
    fun `a long question becomes a single-line title of about 80 characters`() = runTest {
        val repo = MemoryRepository()
        val backend = ScriptedBackend().then { }
        val query = "Compare the\nenergy density, cost per kWh, cycle life and safety of " +
            "solid-state, LFP and NMC batteries for electric cars in 2025"
        val id = engine(repo, backend).ask(null, query, SearchMode.SEARCH, Focus.WEB)

        val title = repo.get(id)!!.title
        assertTrue(title, title.length <= 80)
        assertTrue(title, '\n' !in title)
        assertTrue(title, title.endsWith("…"))
        assertTrue(title, title.startsWith("Compare the energy density"))
    }

    @Test
    fun `an Exa failure marks the turn failed with its message and keeps partial text`() = runTest {
        val repo = MemoryRepository()
        val backend = ScriptedBackend().then {
            emit(AnswerEvent.Status("Searching"))
            emit(AnswerEvent.TextDelta("Partial"))
            throw SearchException(SearchException.Kind.OUT_OF_CREDITS, "You're out of Exa credits.")
        }
        val id = engine(repo, backend).ask(null, "q", SearchMode.SEARCH, Focus.WEB)
        advanceUntilIdle()

        val turn = repo.only(id)
        assertEquals(TurnStatus.FAILED, turn.status)
        assertEquals("You're out of Exa credits.", turn.error)
        assertEquals("Partial", turn.answer)
        assertNull(turn.statusMessage)
    }

    @Test
    fun `an unexpected failure marks the turn failed with a generic message`() = runTest {
        val repo = MemoryRepository()
        val backend = ScriptedBackend().then { error("boom") }
        val id = engine(repo, backend).ask(null, "q", SearchMode.SEARCH, Focus.WEB)
        advanceUntilIdle()

        val turn = repo.only(id)
        assertEquals(TurnStatus.FAILED, turn.status)
        assertEquals(ThreadEngineImpl.GENERIC_ERROR, turn.error)
    }

    @Test
    fun `stop keeps the partial answer and sources and cancels the backend`() = runTest {
        val repo = MemoryRepository()
        val backend = ScriptedBackend().then {
            emit(AnswerEvent.Status("Writing"))
            emit(AnswerEvent.Sources(listOf(a)))
            emit(AnswerEvent.TextDelta("Half an ans"))
            awaitCancellation()
        }
        val engine = engine(repo, backend)
        val id = engine.ask(null, "q", SearchMode.SEARCH, Focus.WEB)
        advanceUntilIdle()
        engine.stop(id)
        advanceUntilIdle()

        val turn = repo.only(id)
        assertEquals(TurnStatus.STOPPED, turn.status)
        assertEquals("Half an ans", turn.answer)
        assertEquals(listOf(a), turn.sources)
        assertNull(turn.statusMessage)
        assertEquals(1, backend.cancelledOrDone)
    }

    @Test
    fun `stop right after ask still ends the turn as stopped`() = runTest {
        val repo = MemoryRepository()
        val backend = ScriptedBackend().then { awaitCancellation() }
        val engine = engine(repo, backend)
        val id = engine.ask(null, "q", SearchMode.SEARCH, Focus.WEB)
        engine.stop(id)
        advanceUntilIdle()

        assertEquals(TurnStatus.STOPPED, repo.only(id).status)
    }

    @Test
    fun `a follow-up sends the earlier turns as history`() = runTest {
        val repo = MemoryRepository()
        val backend = ScriptedBackend()
            .then { emit(AnswerEvent.TextDelta("First answer")) }
            .then { emit(AnswerEvent.TextDelta("Second answer")) }
        val engine = engine(repo, backend)
        val id = engine.ask(null, "First", SearchMode.SEARCH, Focus.WEB)
        advanceUntilIdle()
        val first = repo.only(id)

        assertEquals(id, engine.ask(id, "Second", SearchMode.RESEARCH, Focus.ACADEMIC))
        advanceUntilIdle()

        val request = backend.requests.last()
        assertEquals("Second", request.query)
        assertEquals(listOf(first), request.history)
        assertEquals(SearchMode.RESEARCH, request.mode)
        assertEquals(Focus.ACADEMIC, request.focus)
        val turns = repo.get(id)!!.turns
        assertEquals(listOf("First answer", "Second answer"), turns.map { it.answer })
        assertTrue(turns.all { it.status == TurnStatus.COMPLETE })
    }

    @Test
    fun `asking while a turn runs stops that turn first`() = runTest {
        val repo = MemoryRepository()
        val backend = ScriptedBackend()
            .then {
                emit(AnswerEvent.TextDelta("Unfinished"))
                awaitCancellation()
            }
            .then { emit(AnswerEvent.TextDelta("Done")) }
        val engine = engine(repo, backend)
        val id = engine.ask(null, "First", SearchMode.SEARCH, Focus.WEB)
        advanceUntilIdle()
        engine.ask(id, "Second", SearchMode.SEARCH, Focus.WEB)
        advanceUntilIdle()

        val turns = repo.get(id)!!.turns
        assertEquals(listOf(TurnStatus.STOPPED, TurnStatus.COMPLETE), turns.map { it.status })
        assertEquals("Unfinished", turns[0].answer)
        assertEquals(TurnStatus.STOPPED, backend.requests.last().history.single().status)
    }

    @Test
    fun `retry clears the turn and re-runs it with the turns before it as history`() = runTest {
        val repo = MemoryRepository()
        val backend = ScriptedBackend()
            .then { emit(AnswerEvent.TextDelta("First answer")) }
            .then {
                emit(AnswerEvent.Sources(listOf(a)))
                emit(AnswerEvent.TextDelta("Broken"))
                emit(AnswerEvent.Related(listOf("stale")))
                throw SearchException(SearchException.Kind.NETWORK, "No internet connection.")
            }
            .then { awaitCancellation() }
        val engine = engine(repo, backend)
        val id = engine.ask(null, "First", SearchMode.SEARCH, Focus.WEB)
        advanceUntilIdle()
        engine.ask(id, "Second", SearchMode.PRO, Focus.CODE)
        advanceUntilIdle()
        val (first, failed) = repo.get(id)!!.turns
        assertEquals(TurnStatus.FAILED, failed.status)

        engine.retry(id, failed.id)
        runCurrent()

        val retried = repo.get(id)!!.turns[1]
        assertEquals(failed.id, retried.id)
        assertEquals(TurnStatus.STREAMING, retried.status)
        assertEquals("", retried.answer)
        assertTrue(retried.sources.isEmpty())
        assertTrue(retried.related.isEmpty())
        assertNull(retried.error)
        val request = backend.requests.last()
        assertEquals("Second", request.query)
        assertEquals(SearchMode.PRO, request.mode)
        assertEquals(Focus.CODE, request.focus)
        assertEquals(listOf(first), request.history)
        engine.stop(id)
    }

    @Test
    fun `a turn is tagged and routed with the provider active when it was asked`() = runTest {
        val repo = MemoryRepository()
        val backend = ScriptedBackend().then { emit(AnswerEvent.TextDelta("Exa's answer")) }
        val id = engine(repo, backend).ask(null, "q", SearchMode.SEARCH, Focus.WEB)
        // The user switches before the answer has started.
        active = Provider.BRAVE
        advanceUntilIdle()

        assertEquals(Provider.EXA, backend.requests.single().provider)
        assertEquals(Provider.EXA, repo.only(id).provider)
    }

    @Test
    fun `a retry goes to the provider active now and retags the turn`() = runTest {
        val repo = MemoryRepository()
        val backend = ScriptedBackend()
            .then { throw SearchException(SearchException.Kind.OUT_OF_CREDITS, "You're out of Exa credits.") }
            .then { emit(AnswerEvent.TextDelta("Parallel's answer")) }
        val engine = engine(repo, backend)
        val id = engine.ask(null, "q", SearchMode.SEARCH, Focus.WEB)
        advanceUntilIdle()
        assertEquals(Provider.EXA, repo.only(id).provider)

        active = Provider.PARALLEL
        engine.retry(id, repo.only(id).id)
        advanceUntilIdle()

        assertEquals(listOf(Provider.EXA, Provider.PARALLEL), backend.requests.map { it.provider })
        assertEquals(Provider.PARALLEL, repo.only(id).provider)
        assertEquals("Parallel's answer", repo.only(id).answer)
    }

    @Test
    fun `an answer rewritten by a picked provider leaves the active one alone`() = runTest {
        val repo = MemoryRepository()
        val backend = ScriptedBackend()
            .then { emit(AnswerEvent.TextDelta("Exa's answer")) }
            .then { emit(AnswerEvent.TextDelta("Brave's answer")) }
            .then { emit(AnswerEvent.TextDelta("Exa again")) }
        val engine = engine(repo, backend)
        val id = engine.ask(null, "q", SearchMode.SEARCH, Focus.WEB)
        advanceUntilIdle()

        engine.retry(id, repo.only(id).id, Provider.BRAVE)
        advanceUntilIdle()
        assertEquals(Provider.BRAVE, repo.only(id).provider)
        assertEquals("Brave's answer", repo.only(id).answer)

        engine.ask(id, "follow-up", SearchMode.SEARCH, Focus.WEB)
        advanceUntilIdle()
        assertEquals(listOf(Provider.EXA, Provider.BRAVE, Provider.EXA), backend.requests.map { it.provider })
    }

    @Test
    fun `retry runs the turn to completion`() = runTest {
        val repo = MemoryRepository()
        val backend = ScriptedBackend()
            .then { throw SearchException(SearchException.Kind.RATE_LIMITED, "Too many requests.") }
            .then { emit(AnswerEvent.TextDelta("Fresh answer")) }
        val engine = engine(repo, backend)
        val id = engine.ask(null, "q", SearchMode.SEARCH, Focus.WEB)
        advanceUntilIdle()
        engine.retry(id, repo.only(id).id)
        advanceUntilIdle()

        val turn = repo.only(id)
        assertEquals(TurnStatus.COMPLETE, turn.status)
        assertEquals("Fresh answer", turn.answer)
        assertNull(turn.error)
    }

    @Test
    fun `fast deltas are batched without losing text`() = runTest {
        val repo = MemoryRepository()
        val pieces = (0 until 2_000).map { "w$it " }
        val backend = ScriptedBackend().then {
            pieces.forEachIndexed { index, piece ->
                emit(AnswerEvent.TextDelta(piece))
                if (index % 4 == 0) delay(2) // ~2000 deltas over ~1 s
            }
        }
        val id = engine(repo, backend).ask(null, "q", SearchMode.SEARCH, Focus.WEB)
        advanceUntilIdle()

        assertEquals(pieces.joinToString(""), repo.only(id).answer)
        val streamingWrites = repo.upserts.count { it.id == id && it.turns.single().status == TurnStatus.STREAMING }
        // ~1 s of streaming at one write per 80 ms, plus the initial write: far fewer than 2000.
        assertTrue("streaming writes: $streamingWrites", streamingWrites in 2..20)
        // Every intermediate answer is a prefix of the final one: text only ever grows.
        val answers = repo.upserts.filter { it.id == id }.map { it.turns.single().answer }
        answers.zipWithNext().forEach { (before, after) -> assertTrue(after.startsWith(before)) }
    }

    @Test
    fun `deleting a running thread without stop ends it and never writes it again`() = runTest {
        val repo = MemoryRepository()
        var streamedPastDelete = false
        val backend = ScriptedBackend().then {
            emit(AnswerEvent.TextDelta("Some "))
            delay(1_000)
            streamedPastDelete = true
            emit(AnswerEvent.TextDelta("more"))
        }
        val id = engine(repo, backend).ask(null, "q", SearchMode.SEARCH, Focus.WEB)
        testScheduler.advanceTimeBy(500)
        runCurrent()
        assertEquals("Some ", repo.only(id).answer)

        repo.delete(id)
        advanceUntilIdle()

        assertNull(repo.get(id))
        assertTrue(repo.resurrections.toString(), repo.resurrections.isEmpty())
        assertTrue("the answer kept streaming after its thread was deleted", !streamedPastDelete)
        assertEquals(1, backend.cancelledOrDone)
    }

    @Test
    fun `stop then delete never brings the thread back`() = runTest {
        val repo = MemoryRepository()
        val backend = ScriptedBackend().then {
            emit(AnswerEvent.Sources(listOf(a)))
            emit(AnswerEvent.TextDelta("Partial"))
            awaitCancellation()
        }
        val engine = engine(repo, backend)
        val id = engine.ask(null, "q", SearchMode.SEARCH, Focus.WEB)
        advanceUntilIdle()

        // The Library sequence: stop, then delete straight away, before the engine reacts to the stop.
        engine.stop(id)
        repo.delete(id)
        advanceUntilIdle()

        assertNull(repo.get(id))
        assertTrue(repo.resurrections.toString(), repo.resurrections.isEmpty())
    }

    @Test
    fun `racing asks on one thread leave no turn that stop cannot end`() = runTest {
        val inner = MemoryRepository()
        // A real store's upsert can suspend (contended lock, IO); one tick is enough to open the window.
        val repo = object : ThreadRepository by inner {
            override suspend fun upsert(thread: SearchThread) {
                delay(1)
                inner.upsert(thread)
            }
        }
        val backend = ScriptedBackend()
            .then { emit(AnswerEvent.TextDelta("seed")) }
            .then { emit(AnswerEvent.TextDelta("first")); awaitCancellation() }
            .then { emit(AnswerEvent.TextDelta("second")); awaitCancellation() }
        val engine = engine(repo, backend)
        val id = engine.ask(null, "Seed", SearchMode.SEARCH, Focus.WEB)
        advanceUntilIdle()

        launch { engine.ask(id, "First follow-up", SearchMode.SEARCH, Focus.WEB) }
        launch { engine.ask(id, "Second follow-up", SearchMode.SEARCH, Focus.WEB) }
        advanceUntilIdle()
        engine.stop(id)
        advanceUntilIdle()

        val statuses = inner.get(id)!!.turns.map { it.query to it.status }
        assertTrue(statuses.toString(), statuses.none { it.second == TurnStatus.STREAMING })
    }

    @Test
    fun `of two overlapping retries of one turn the later one's answer stays`() = runTest {
        val repo = MemoryRepository()
        val releaseFirstRetry = CompletableDeferred<Unit>()
        val backend = ScriptedBackend()
            .then { throw SearchException(SearchException.Kind.NETWORK, "No internet connection.") }
            .then {
                try {
                    emit(AnswerEvent.TextDelta("Exa partial"))
                    awaitCancellation()
                } finally {
                    // The replaced run is slow to wind down: its STOPPED write comes after the other run finished.
                    withContext(NonCancellable) { releaseFirstRetry.await() }
                }
            }
            .then { emit(AnswerEvent.TextDelta("Brave answer")) }
        // Looking up the active provider suspends, so both retries get past the running-job check first.
        val providers = ArrayDeque(listOf(Provider.EXA, Provider.EXA, Provider.BRAVE))
        val engine = engine(repo, backend, activeProvider = {
            delay(1)
            providers.removeFirst()
        })
        val id = engine.ask(null, "q", SearchMode.SEARCH, Focus.WEB)
        advanceUntilIdle()
        val turnId = repo.only(id).id

        launch { engine.retry(id, turnId) }
        launch { engine.retry(id, turnId) }
        advanceUntilIdle()
        releaseFirstRetry.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf(Provider.EXA, Provider.EXA, Provider.BRAVE), backend.requests.map { it.provider })
        val turn = repo.only(id)
        assertEquals(Provider.BRAVE, turn.provider)
        assertEquals("Brave answer", turn.answer)
        assertEquals(TurnStatus.COMPLETE, turn.status)
    }

    @Test
    fun `of two overlapping retries the one that reset the turn last runs, even when it starts first`() = runTest {
        val inner = MemoryRepository()
        var hold: CompletableDeferred<Unit>? = null
        // Holds an upsert while the engine is in its write lock, when a test has set [hold].
        val repo = object : ThreadRepository by inner {
            override suspend fun upsert(thread: SearchThread) {
                hold?.let {
                    hold = null
                    it.await()
                }
                inner.upsert(thread)
            }
        }
        val backend = ScriptedBackend()
            .then { throw SearchException(SearchException.Kind.NETWORK, "No internet connection.") }
            .then { emit(AnswerEvent.TextDelta("Brave answer")) }
            .then { emit(AnswerEvent.TextDelta("Exa answer")) }
        val providers = ArrayDeque(listOf(Provider.EXA, Provider.EXA, Provider.BRAVE))
        val engine = engine(repo, backend, activeProvider = { providers.removeFirst() })
        val id = engine.ask(null, "q", SearchMode.SEARCH, Focus.WEB)
        advanceUntilIdle()
        val turnId = inner.only(id).id

        val earlierReset = CompletableDeferred<Unit>().also { hold = it }
        launch { engine.retry(id, turnId) } // to Exa
        runCurrent() // its reset is held, inside the lock
        // Waits for the lock and, unconfined, runs as soon as the earlier retry releases it: after the earlier
        // retry's reset and before its run starts. It resets the turn for Brave and starts its run first.
        launch(Dispatchers.Unconfined) { engine.retry(id, turnId) }
        earlierReset.complete(Unit)
        advanceUntilIdle()

        val turn = inner.only(id)
        assertEquals("the retry that reset the turn first took it over", Provider.BRAVE, turn.provider)
        assertEquals("Brave answer", turn.answer)
        assertEquals(TurnStatus.COMPLETE, turn.status)
    }
}
