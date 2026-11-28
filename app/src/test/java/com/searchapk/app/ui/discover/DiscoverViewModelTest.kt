package com.searchapk.app.ui.discover

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import com.searchapk.app.core.AppSettings
import com.searchapk.app.core.AuthState
import com.searchapk.app.core.DiscoverItem
import com.searchapk.app.core.DiscoverTopic
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.Session
import com.searchapk.app.core.Focus
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.Provider
import com.searchapk.app.ui.home.AskCall
import com.searchapk.app.ui.home.FakeBackend
import com.searchapk.app.ui.home.FakeEngine
import com.searchapk.app.ui.home.FakeSettings
import com.searchapk.app.ui.home.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class DiscoverViewModelTest {

    @get:Rule val main = MainDispatcherRule()

    private fun story(topic: DiscoverTopic, n: Int) =
        DiscoverItem(title = "${topic.label} story $n", url = "https://news.test/${topic.name.lowercase()}/$n")

    private val backend = FakeBackend { topic -> listOf(story(topic, 1), story(topic, 2)) }
    private val engine = FakeEngine { "t-9" }
    private val settings = FakeSettings(AppSettings(defaultMode = SearchMode.FAST))

    private val exa = Session.ApiKey(Provider.EXA, "••••9f2c")
    private val brave = Session.ApiKey(Provider.BRAVE, "••••3b2a")
    private val auth = MutableStateFlow<AuthState>(AuthState.SignedIn(exa))

    private fun viewModel(saved: SavedStateHandle = SavedStateHandle()) = DiscoverViewModel(backend, engine, settings, auth, saved)

    @Test
    fun switchingTheActiveProviderReloadsTheShownTopicAndDropsTheCache() = runTest {
        val vm = viewModel()
        vm.selectTopic(DiscoverTopic.TECH)
        backend.discoverCalls.clear()
        backend.stories = { topic -> listOf(story(topic, 7)) }

        auth.value = AuthState.SignedIn(brave, listOf(exa, brave))

        assertEquals(listOf(DiscoverTopic.TECH), backend.discoverCalls)
        assertEquals(DiscoverTopic.TECH, vm.state.value.topic)
        assertEquals(listOf("Tech & Science story 7"), vm.state.value.feed.items?.map { it.title })
        // Top's stories came from the previous provider; going back to it loads them again.
        vm.selectTopic(DiscoverTopic.TOP)
        assertEquals(listOf(DiscoverTopic.TECH, DiscoverTopic.TOP), backend.discoverCalls)
    }

    @Test
    fun anotherProvidersSessionChangingDoesNotReload() = runTest {
        viewModel()
        backend.discoverCalls.clear()

        auth.value = AuthState.SignedIn(exa, listOf(exa, brave))
        auth.value = AuthState.SignedIn(exa, listOf(exa, Session.ApiKey(Provider.BRAVE, "••••0000")))
        auth.value = AuthState.SignedIn(exa)

        assertTrue(backend.discoverCalls.isEmpty())
    }

    @Test
    fun aLoadForThePreviousProviderDoesNotLandAfterASwitch() = runTest {
        val stale = CompletableDeferred<List<DiscoverItem>>()
        backend.stories = { stale.await() }
        val vm = viewModel()

        backend.stories = { topic -> listOf(story(topic, 9)) }
        auth.value = AuthState.SignedIn(brave, listOf(exa, brave))
        stale.complete(listOf(story(DiscoverTopic.TOP, 1)))

        assertEquals(listOf("Top story 9"), vm.state.value.feed.items?.map { it.title })
    }

    @Test
    fun showsLoadingThenStories() = runTest {
        val gate = CompletableDeferred<List<DiscoverItem>>()
        backend.stories = { gate.await() }
        val vm = viewModel()

        val loading = vm.state.value.feed
        assertTrue(loading.loading)
        assertNull(loading.items)

        gate.complete(listOf(story(DiscoverTopic.TOP, 1)))
        val loaded = vm.state.value.feed
        assertFalse(loaded.loading)
        assertEquals(listOf("Top story 1"), loaded.items?.map { it.title })
        assertNull(loaded.error)
    }

    @Test
    fun failureShowsTheExaMessageAndRetryRecovers() = runTest {
        backend.stories = { throw SearchException(SearchException.Kind.RATE_LIMITED, "Exa is rate limiting requests right now.") }
        val vm = viewModel()

        assertEquals("Exa is rate limiting requests right now.", vm.state.value.feed.error)
        assertNull(vm.state.value.feed.items)
        assertFalse(vm.state.value.feed.loading)

        backend.stories = { topic -> listOf(story(topic, 1)) }
        vm.refresh()
        assertNull(vm.state.value.feed.error)
        assertEquals(1, vm.state.value.feed.items?.size)
    }

    @Test
    fun switchingBackToALoadedTopicUsesTheCache() = runTest {
        val vm = viewModel()
        vm.selectTopic(DiscoverTopic.TECH)
        vm.selectTopic(DiscoverTopic.TOP)
        vm.selectTopic(DiscoverTopic.TECH)

        assertEquals(listOf(DiscoverTopic.TOP, DiscoverTopic.TECH), backend.discoverCalls)
        assertEquals(DiscoverTopic.TECH, vm.state.value.topic)
        assertEquals("Tech & Science story 1", vm.state.value.feed.items?.first()?.title)
    }

    @Test
    fun refreshBypassesTheCacheAndKeepsStoriesOnScreenMeanwhile() = runTest {
        val vm = viewModel()
        val gate = CompletableDeferred<List<DiscoverItem>>()
        backend.stories = { gate.await() }

        vm.refresh()
        assertEquals(listOf(DiscoverTopic.TOP, DiscoverTopic.TOP), backend.discoverCalls)
        assertTrue(vm.state.value.feed.refreshing)
        assertEquals(2, vm.state.value.feed.items?.size)

        gate.complete(listOf(story(DiscoverTopic.TOP, 3)))
        assertFalse(vm.state.value.feed.refreshing)
        assertEquals(listOf("Top story 3"), vm.state.value.feed.items?.map { it.title })
    }

    @Test
    fun failedRefreshKeepsTheOldStories() = runTest {
        val vm = viewModel()
        backend.stories = { throw SearchException(SearchException.Kind.NETWORK, "No internet connection.") }
        vm.refresh()
        assertEquals("No internet connection.", vm.state.value.feed.error)
        assertEquals(2, vm.state.value.feed.items?.size)
    }

    @Test
    fun tappingAStoryAsksANewsQuestionAndOpensTheThread() = runTest {
        val vm = viewModel()
        val item = DiscoverItem(title = "Fed holds rates steady | Reuters", url = "https://www.reuters.com/fed")
        vm.openThread.test {
            vm.openStory(item)
            assertEquals("t-9", awaitItem())
        }
        assertEquals(listOf(AskCall(null, "Tell me about: Fed holds rates steady", SearchMode.FAST, Focus.NEWS)), engine.asks)
        assertNull(vm.state.value.openingUrl)
    }

    @Test
    fun failedStoryAskIsShown() = runTest {
        engine.answer = { throw SearchException(SearchException.Kind.UNAUTHORIZED, "Your Exa session expired. Sign in again.") }
        val vm = viewModel()
        vm.openStory(story(DiscoverTopic.TOP, 1))
        assertEquals("Your Exa session expired. Sign in again.", vm.state.value.actionError)
        assertNull(vm.state.value.openingUrl)
    }

    @Test
    fun storyQuestionReadsNaturally() {
        assertEquals(
            "Tell me about: Astronomers map the largest known structure",
            storyQuestion(DiscoverItem(title = "  Astronomers map the largest\nknown structure.  ", url = "https://nature.com/a")),
        )
        assertEquals(
            "Tell me about: EU agrees on USB-C for laptops",
            storyQuestion(DiscoverItem(title = "EU agrees on USB-C for laptops | The Verge", url = "https://theverge.com/a")),
        )
        assertEquals("Tell me about: theverge.com", storyQuestion(DiscoverItem(title = " ", url = "https://www.theverge.com/a")))
    }

    @Test
    fun selectedTopicIsRestoredFromSavedStateAndLoaded() = runTest {
        val saved = SavedStateHandle()
        viewModel(saved).selectTopic(DiscoverTopic.entries.last())
        backend.discoverCalls.clear()

        val restored = viewModel(saved)
        assertEquals(DiscoverTopic.entries.last(), restored.state.value.topic)
        assertEquals(listOf(DiscoverTopic.entries.last()), backend.discoverCalls)
    }

    @Test
    fun anUnknownSavedTopicFallsBackToTop() = runTest {
        val vm = viewModel(SavedStateHandle(mapOf("topic" to "GONE")))
        assertEquals(DiscoverTopic.TOP, vm.state.value.topic)
    }
}
