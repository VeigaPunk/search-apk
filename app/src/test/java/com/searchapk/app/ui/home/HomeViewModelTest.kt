package com.searchapk.app.ui.home

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import com.searchapk.app.core.AppSettings
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.Focus
import com.searchapk.app.core.SearchMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class HomeViewModelTest {

    @get:Rule val main = MainDispatcherRule()

    private val settings = FakeSettings(AppSettings(defaultMode = SearchMode.PRO))

    @Test
    fun submitAsksOnceInANewThreadAndOpensIt() = runTest {
        val engine = FakeEngine { "t-42" }
        val vm = HomeViewModel(engine, settings, SavedStateHandle())
        vm.openThread.test {
            vm.onQueryChange("  How do tides work?  ")
            vm.submit()
            assertEquals("t-42", awaitItem())
        }
        assertEquals(listOf(AskCall(null, "How do tides work?", SearchMode.PRO, Focus.WEB)), engine.asks)
        assertEquals("", vm.query)
        assertFalse(vm.state.value.submitting)
    }

    @Test
    fun pickedModeAndFocusOverrideTheDefaults() = runTest {
        val engine = FakeEngine()
        val vm = HomeViewModel(engine, settings, SavedStateHandle())
        vm.onModeChange(SearchMode.RESEARCH)
        vm.onFocusChange(Focus.ACADEMIC)
        vm.submitSuggestion("Why is the ocean salty when rivers aren't?")
        assertEquals(SearchMode.RESEARCH, engine.asks.single().mode)
        assertEquals(Focus.ACADEMIC, engine.asks.single().focus)
    }

    @Test
    fun modeFollowsTheSettingsDefaultUntilPicked() = runTest {
        val vm = HomeViewModel(FakeEngine(), settings, SavedStateHandle())
        assertEquals(SearchMode.PRO, vm.state.value.mode)
        settings.update { it.copy(defaultMode = SearchMode.FAST) }
        assertEquals(SearchMode.FAST, vm.state.value.mode)
    }

    @Test
    fun blankInputIsIgnored() = runTest {
        val engine = FakeEngine()
        val vm = HomeViewModel(engine, settings, SavedStateHandle())
        vm.onQueryChange("   \n ")
        vm.submit()
        vm.submitSuggestion("")
        assertTrue(engine.asks.isEmpty())
        assertFalse(vm.state.value.submitting)
    }

    @Test
    fun secondSubmitWhileTheFirstIsInFlightIsIgnored() = runTest {
        val gate = CompletableDeferred<String>()
        val engine = FakeEngine { gate.await() }
        val vm = HomeViewModel(engine, settings, SavedStateHandle())
        vm.onQueryChange("First question")
        vm.submit()
        assertTrue(vm.state.value.submitting)
        vm.onQueryChange("Second question")
        vm.submit()
        vm.submitSuggestion("A suggestion")
        assertEquals(listOf("First question"), engine.asks.map { it.query })

        vm.openThread.test {
            gate.complete("t-1")
            assertEquals("t-1", awaitItem())
        }
        assertFalse(vm.state.value.submitting)
    }

    @Test
    fun failureIsShownAndTheQuestionComesBackToTheField() = runTest {
        val engine = FakeEngine { throw SearchException(SearchException.Kind.OUT_OF_CREDITS, "You're out of Exa credits.") }
        val vm = HomeViewModel(engine, settings, SavedStateHandle())
        vm.onQueryChange("Plan a trip to Lisbon")
        vm.submit()

        assertEquals("You're out of Exa credits.", vm.state.value.error)
        assertEquals("Plan a trip to Lisbon", vm.query)
        assertFalse(vm.state.value.submitting)

        // Editing clears the error; a successful retry goes through.
        vm.onQueryChange("Plan a trip to Porto")
        assertNull(vm.state.value.error)
        engine.answer = { "t-2" }
        vm.openThread.test {
            vm.submit()
            assertEquals("t-2", awaitItem())
        }
        assertEquals(2, engine.asks.size)
    }

    @Test
    fun sharedTextWaitsInTheFieldAndKeepsADraft() {
        val engine = FakeEngine()
        val vm = HomeViewModel(engine, settings, SavedStateHandle())
        vm.addShared("https://a.test/tides")
        assertEquals("https://a.test/tides", vm.query)
        // Sharing the same thing twice does not repeat it.
        vm.addShared("https://a.test/tides")
        assertEquals("https://a.test/tides", vm.query)

        vm.onQueryChange("Summarise this: ")
        vm.addShared("The sea is salty.")
        assertEquals("Summarise this:\n\nThe sea is salty.", vm.query)
        assertTrue(engine.asks.isEmpty())
    }

    @Test
    fun draftIsRestoredFromSavedState() {
        val saved = SavedStateHandle()
        HomeViewModel(FakeEngine(), settings, saved).onQueryChange("Best hikes near")

        assertEquals("Best hikes near", HomeViewModel(FakeEngine(), settings, saved).query)
    }

    @Test
    fun pickedModeAndFocusAreRestoredFromSavedState() = runTest {
        val saved = SavedStateHandle()
        HomeViewModel(FakeEngine(), settings, saved).apply {
            onModeChange(SearchMode.RESEARCH)
            onFocusChange(Focus.ACADEMIC)
        }

        val restored = HomeViewModel(FakeEngine(), settings, saved)
        assertEquals(SearchMode.RESEARCH, restored.state.value.mode)
        assertEquals(Focus.ACADEMIC, restored.state.value.focus)
    }

    @Test
    fun unknownSavedNamesFallBackToTheDefaults() = runTest {
        val saved = SavedStateHandle(mapOf("mode" to "GONE", "focus" to "GONE"))
        val vm = HomeViewModel(FakeEngine(), settings, saved)
        assertEquals(SearchMode.PRO, vm.state.value.mode)
        assertEquals(Focus.WEB, vm.state.value.focus)
    }
}
