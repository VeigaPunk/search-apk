package com.searchapk.app.ui.thread

import com.searchapk.app.core.Focus
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.SearchThread
import com.searchapk.app.core.Turn
import com.searchapk.app.core.TurnStatus
import com.searchapk.app.ui.home.FakeEngine
import com.searchapk.app.ui.home.FakeThreads
import com.searchapk.app.ui.home.MainDispatcherRule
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
}
