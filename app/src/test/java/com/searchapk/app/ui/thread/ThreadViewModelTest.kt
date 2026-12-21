package com.searchapk.app.ui.thread

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import com.searchapk.app.core.Focus
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.SearchThread
import com.searchapk.app.core.Turn
import com.searchapk.app.core.TurnStatus
import com.searchapk.app.ui.home.AskCall
import com.searchapk.app.ui.home.FakeEngine
import com.searchapk.app.ui.home.FakeThreads
import com.searchapk.app.ui.home.MainDispatcherRule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ThreadViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private fun TestScope.viewModel(thread: SearchThread, engine: FakeEngine) = ThreadViewModel(
        threadId = thread.id,
        threads = FakeThreads(listOf(thread)),
        engine = engine,
        appScope = this,
        savedState = SavedStateHandle(),
    )

    private fun thread(status: TurnStatus) = SearchThread(
        id = "thread",
        title = "Question",
        turns = listOf(
            Turn(
                id = "turn",
                query = "Question",
                mode = SearchMode.SEARCH,
                focus = Focus.WEB,
                createdAt = 0,
                status = status,
            ),
        ),
        createdAt = 0,
        updatedAt = 0,
    )

    @Test
    fun `a streaming turn rejects another question or retry`() = runTest {
        val engine = FakeEngine()
        val vm = viewModel(thread(TurnStatus.STREAMING), engine)

        assertFalse(vm.ask("Related question", SearchMode.PRO, Focus.NEWS))
        vm.retry("turn")
        assertEquals(emptyList<Any>(), engine.asks)
        assertEquals(emptyList<Any>(), engine.retries)
    }

    @Test
    fun `a complete turn accepts a follow-up`() = runTest {
        val engine = FakeEngine()
        val vm = viewModel(thread(TurnStatus.COMPLETE), engine)

        assertTrue(vm.ask("Related question", SearchMode.PRO, Focus.NEWS))

        testScheduler.advanceUntilIdle()
        assertEquals(1, engine.asks.size)
        assertEquals("thread", engine.asks.single().threadId)
        assertEquals("Related question", engine.asks.single().query)
        assertEquals(SearchMode.PRO, engine.asks.single().mode)
        assertEquals(Focus.NEWS, engine.asks.single().focus)
    }

    @Test
    fun `a rewrite goes to the picked provider, or to the active one when none is`() = runTest {
        val engine = FakeEngine()
        val vm = viewModel(thread(TurnStatus.COMPLETE), engine)

        vm.retry("turn", Provider.PARALLEL)
        vm.retry("turn")

        testScheduler.advanceUntilIdle()
        assertEquals(listOf(Triple("thread", "turn", Provider.PARALLEL), Triple("thread", "turn", null)), engine.retries)
    }

    @Test
    fun `a follow-up that fails to start comes back to the field with the error`() = runTest {
        val engine = FakeEngine { throw SearchException(SearchException.Kind.OUT_OF_CREDITS, "You're out of credits.") }
        val vm = viewModel(thread(TurnStatus.COMPLETE), engine)
        vm.onDraftChange("And in Porto?")

        vm.messages.test {
            vm.submitDraft(SearchMode.PRO, Focus.WEB)
            assertEquals("", vm.draft)
            assertEquals("You're out of credits.", awaitItem())
        }
        assertEquals("And in Porto?", vm.draft)
        assertEquals(listOf(AskCall("thread", "And in Porto?", SearchMode.PRO, Focus.WEB)), engine.asks)
    }

    @Test
    fun `a failed ask does not overwrite text typed since`() = runTest {
        val engine = FakeEngine { error("database closed") }
        val vm = viewModel(thread(TurnStatus.COMPLETE), engine)
        vm.onDraftChange("First question")

        vm.messages.test {
            vm.submitDraft(SearchMode.SEARCH, Focus.WEB)
            vm.onDraftChange("Second question")
            assertEquals("Something went wrong.", awaitItem())
        }
        assertEquals("Second question", vm.draft)
    }

    @Test
    fun `a draft is kept while a turn streams`() = runTest {
        val engine = FakeEngine()
        val vm = viewModel(thread(TurnStatus.STREAMING), engine)
        vm.onDraftChange("Next question")

        vm.submitDraft(SearchMode.SEARCH, Focus.WEB)

        assertEquals("Next question", vm.draft)
        assertEquals(emptyList<Any>(), engine.asks)
    }

    @Test
    fun `the draft is restored from saved state`() {
        val saved = SavedStateHandle()
        ThreadViewModel("thread", FakeThreads(), FakeEngine(), CoroutineScope(Job()), saved).onDraftChange("Half a question")

        val restored = ThreadViewModel("thread", FakeThreads(), FakeEngine(), CoroutineScope(Job()), saved)
        assertEquals("Half a question", restored.draft)
    }
}
