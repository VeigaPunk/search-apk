package com.searchapk.app.data.threads

import com.searchapk.app.core.AnswerEvent
import com.searchapk.app.core.AnswerLanguage
import com.searchapk.app.core.AskRequest
import com.searchapk.app.core.SearchBackend
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.Focus
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.SearchThread
import com.searchapk.app.core.ThreadEngine
import com.searchapk.app.core.Provider
import com.searchapk.app.core.ThreadRepository
import com.searchapk.app.core.Turn
import com.searchapk.app.core.TurnStatus
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Runs answers in [scope] (application scope) so they keep streaming when the screen changes.
 *
 * Each running turn has one job per thread. Backend events are applied to a local buffer; a
 * writer persists the buffer at most every [flushIntervalMs], so a stream of tiny text deltas
 * costs ~12 state updates per second while no text is lost: the final state is always written
 * when the turn ends (COMPLETE, FAILED or STOPPED).
 *
 * [answerLanguage] resolves, once per ask and before the backend is called, the language the
 * answer should be written in from the question and the thread's earlier turns.
 */
class ThreadEngineImpl internal constructor(
    private val threads: ThreadRepository,
    private val backend: SearchBackend,
    private val scope: CoroutineScope,
    /** The provider new questions go to; null when nobody is signed in. */
    private val activeProvider: suspend () -> Provider?,
    private val answerLanguage: suspend (query: String, history: List<Turn>) -> AnswerLanguage,
    private val clock: () -> Long,
    private val flushIntervalMs: Long,
) : ThreadEngine {

    constructor(
        threads: ThreadRepository,
        backend: SearchBackend,
        appScope: CoroutineScope,
        activeProvider: suspend () -> Provider?,
        answerLanguage: suspend (query: String, history: List<Turn>) -> AnswerLanguage,
    ) : this(threads, backend, appScope, activeProvider, answerLanguage, System::currentTimeMillis, FLUSH_INTERVAL_MS)

    private val jobs = ConcurrentHashMap<String, Job>()

    /**
     * The run allowed to write each turn, by turn id: the run of whoever created or last reset the
     * turn, taken under [writeLock] with that write. A run whose turn was taken over before it
     * started does not start; one replaced while running must not write over the turn afterwards,
     * not even as STOPPED. A run is started under [registration], with [jobs].
     */
    private val owners = ConcurrentHashMap<String, Any>()
    private val registration = Any()

    /** Serialises read-modify-write of threads so concurrent turns never overwrite each other. */
    private val writeLock = Mutex()

    override suspend fun ask(threadId: String?, query: String, mode: SearchMode, focus: Focus): String {
        val text = query.trim()
        require(text.isNotEmpty()) { "Query is blank" }
        if (threadId != null) jobs[threadId]?.cancelAndJoin()

        // Decided once: the turn is tagged with the provider its request is routed to.
        val provider = activeProvider()
        val now = clock()
        val turn = Turn(
            id = UUID.randomUUID().toString(),
            query = text,
            mode = mode,
            focus = focus,
            createdAt = now,
            status = TurnStatus.STREAMING,
            provider = provider,
        )
        val owner = Any()
        val thread = writeLock.withLock {
            val existing = threadId?.let(::find)
            val updated = if (existing != null) {
                existing.copy(turns = existing.turns + turn, updatedAt = now)
            } else {
                if (threadId != null) throw SearchException(SearchException.Kind.UNKNOWN, "This thread no longer exists.")
                SearchThread(
                    id = UUID.randomUUID().toString(),
                    title = titleFor(text),
                    turns = listOf(turn),
                    createdAt = now,
                    updatedAt = now,
                )
            }
            threads.upsert(updated)
            owners[turn.id] = owner
            updated
        }
        run(thread.id, turn, history = thread.turns.dropLast(1), owner)
        return thread.id
    }

    override fun stop(threadId: String) {
        jobs[threadId]?.cancel()
    }

    override suspend fun retry(threadId: String, turnId: String, provider: Provider?) {
        jobs[threadId]?.cancelAndJoin()
        // Unless one was picked, a retry goes to the provider active now, which may not be the one that failed.
        val target = provider ?: activeProvider()
        val owner = Any()
        val (turn, history) = writeLock.withLock {
            val thread = find(threadId) ?: return
            val index = thread.turns.indexOfFirst { it.id == turnId }
            if (index < 0) return
            val reset = thread.turns[index].copy(
                answer = "",
                sources = emptyList(),
                related = emptyList(),
                status = TurnStatus.STREAMING,
                statusMessage = null,
                error = null,
                provider = target,
            )
            threads.upsert(
                thread.copy(
                    turns = thread.turns.toMutableList().also { it[index] = reset },
                    updatedAt = clock(),
                ),
            )
            // From this reset on the turn is this retry's, whichever retry gets to start its run first.
            owners[turnId] = owner
            reset to thread.turns.take(index)
        }
        run(threadId, turn, history, owner)
    }

    private fun run(threadId: String, turn: Turn, history: List<Turn>, owner: Any) {
        // Two retries of one turn can race past their cancelAndJoin: the one that reset the turn last runs, and the
        // run left in [jobs] is that one. An earlier retry that gets here later finds its turn taken and stops.
        synchronized(registration) {
            if (owners[turn.id] !== owner) return
            start(threadId, turn, history, owner)
        }
    }

    @OptIn(DelicateCoroutinesApi::class)
    private fun start(threadId: String, turn: Turn, history: List<Turn>, owner: Any) {
        val buffer = TurnBuffer(turn)
        // ATOMIC: even if stop() lands before the job is dispatched, the body runs and marks the turn STOPPED.
        val job = scope.launch(start = CoroutineStart.ATOMIC) {
            val turnJob = this
            val final = try {
                coroutineScope {
                    // Deleting the thread ends its answer even without stop(): no more network, no more writes.
                    val deletion = launch {
                        threads.threads.first { list -> list.none { it.id == threadId } }
                        turnJob.cancel(ThreadDeleted())
                    }
                    val writer = launch {
                        buffer.changes.filter { it > 0 }.collect {
                            if (!persist(threadId, buffer.snapshot(), owner)) turnJob.cancel(ThreadDeleted())
                            delay(flushIntervalMs)
                        }
                    }
                    val request = AskRequest(turn.query, history, turn.mode, turn.focus, turn.provider, answerLanguage(turn.query, history))
                    backend.ask(request).collect(buffer::apply)
                    writer.cancel()
                    deletion.cancel()
                }
                buffer.snapshot().copy(status = TurnStatus.COMPLETE, statusMessage = null)
            } catch (e: CancellationException) {
                withContext(NonCancellable) {
                    persist(threadId, buffer.snapshot().copy(status = TurnStatus.STOPPED, statusMessage = null), owner)
                }
                throw e
            } catch (e: SearchException) {
                buffer.snapshot().copy(status = TurnStatus.FAILED, statusMessage = null, error = e.message)
            } catch (e: Exception) {
                buffer.snapshot().copy(status = TurnStatus.FAILED, statusMessage = null, error = GENERIC_ERROR)
            }
            // The answer is finished: a stop() arriving now must not leave the turn STREAMING.
            withContext(NonCancellable) { persist(threadId, final, owner) }
        }
        // One running turn per thread: two asks (or an ask and a retry) racing past their cancelAndJoin both
        // get here, and the turn that loses the race must not keep streaming where stop() cannot reach it.
        jobs.put(threadId, job)?.cancel()
        job.invokeOnCompletion {
            jobs.remove(threadId, job)
            owners.remove(turn.id, owner)
        }
    }

    /** Replaces the turn in its thread. False when the thread was deleted meanwhile or another run owns the turn. */
    private suspend fun persist(threadId: String, turn: Turn, owner: Any): Boolean = writeLock.withLock {
        if (owners[turn.id] !== owner) return false
        val thread = find(threadId) ?: return false
        val index = thread.turns.indexOfFirst { it.id == turn.id }
        if (index < 0) return false
        threads.upsert(
            thread.copy(
                turns = thread.turns.toMutableList().also { it[index] = turn },
                updatedAt = clock(),
            ),
        )
        true
    }

    private fun find(threadId: String): SearchThread? = threads.threads.value.firstOrNull { it.id == threadId }

    /**
     * Accumulates backend events for one turn. Text deltas are appended to a builder and only
     * folded into an immutable [Turn] when a snapshot is taken, so a long answer is not copied
     * on every delta.
     */
    private class TurnBuffer(initial: Turn) {
        private val lock = Any()
        private var turn = initial
        private val pending = StringBuilder()

        /** Bumped on every applied event; the writer collects it (conflated). */
        val changes = MutableStateFlow(0L)

        fun apply(event: AnswerEvent) {
            synchronized(lock) {
                when (event) {
                    is AnswerEvent.Status -> turn = turn.copy(statusMessage = event.message)
                    is AnswerEvent.Sources -> turn = turn.copy(sources = event.sources)
                    is AnswerEvent.TextDelta -> pending.append(event.text)
                    is AnswerEvent.Related -> turn = turn.copy(related = event.questions)
                }
            }
            changes.update { it + 1 }
        }

        fun snapshot(): Turn = synchronized(lock) {
            if (pending.isNotEmpty()) {
                turn = turn.copy(answer = turn.answer + pending)
                pending.setLength(0)
            }
            turn
        }
    }

    private class ThreadDeleted : CancellationException("Thread deleted while answering")

    internal companion object {
        const val FLUSH_INTERVAL_MS = 80L
        const val GENERIC_ERROR = "Something went wrong while answering. Try again."
        private const val TITLE_MAX = 80

        /** One line, at most [TITLE_MAX] characters, cut at a word boundary when possible. */
        fun titleFor(query: String): String {
            val line = query.trim().replace(Regex("""\s+"""), " ")
            if (line.length <= TITLE_MAX) return line
            val cut = line.take(TITLE_MAX - 1)
            val space = cut.lastIndexOf(' ')
            val head = if (space >= TITLE_MAX / 2) cut.substring(0, space) else cut
            return head.trimEnd(' ', ',', ';', ':', '-', '.') + "…"
        }
    }
}
