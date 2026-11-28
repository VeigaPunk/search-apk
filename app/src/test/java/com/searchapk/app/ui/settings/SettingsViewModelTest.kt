package com.searchapk.app.ui.settings

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import com.searchapk.app.core.AppSettings
import com.searchapk.app.core.AuthState
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.SearchThread
import com.searchapk.app.core.Session
import com.searchapk.app.core.ThreadRepository
import com.searchapk.app.ui.components.ProviderStatus
import com.searchapk.app.ui.components.providerStatuses
import com.searchapk.app.ui.home.FakeAuth
import com.searchapk.app.ui.home.FakeSettings
import com.searchapk.app.ui.home.FakeThreads
import com.searchapk.app.ui.home.MainDispatcherRule
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class SettingsViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private val exa = Session.Account(Provider.EXA, "Ada Lovelace", "ada@example.com", null)
    private val parallel = Session.Account(Provider.PARALLEL, null, null, null)
    private val brave = Session.ApiKey(Provider.BRAVE, "••••3b2a")

    private fun viewModel(auth: FakeAuth, settings: FakeSettings = FakeSettings(), saved: SavedStateHandle = SavedStateHandle()) =
        SettingsViewModel(auth, settings, FakeThreads(), saved)

    @Test
    fun `a notice is delivered once, not again to a new collector`() = runTest {
        val vm = viewModel(FakeAuth())

        vm.notices.test {
            vm.clearHistory()
            assertEquals("History cleared", awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        // A recreated screen collects again and must not see the same notice.
        vm.notices.test { expectNoEvents() }
    }

    @Test
    fun `a failed sign-out is reported once`() = runTest {
        val auth = FakeAuth(AuthState.SignedIn(exa))
        auth.failure = SearchException(SearchException.Kind.NETWORK, "No internet connection.")
        val vm = viewModel(auth)

        vm.notices.test {
            vm.signOut(Provider.EXA)
            assertEquals("No internet connection.", awaitItem())
            expectNoEvents()
        }
        assertNull(vm.signingOut)
    }

    @Test
    fun `every provider is listed in order, with its session and the active one marked`() {
        val statuses = providerStatuses(AuthState.SignedIn(brave, listOf(exa, brave)))
        assertEquals(
            listOf(
                ProviderStatus(Provider.EXA, exa, active = false),
                ProviderStatus(Provider.PARALLEL, null, active = false),
                ProviderStatus(Provider.BRAVE, brave, active = true),
            ),
            statuses,
        )
        assertEquals(Provider.entries, providerStatuses(AuthState.SignedOut).map { it.provider })
        assertEquals(emptyList<ProviderStatus>(), providerStatuses(AuthState.SignedOut).filter { it.session != null || it.active })
    }

    @Test
    fun `the provider list follows the signed-in sessions`() = runTest {
        val auth = FakeAuth(AuthState.SignedIn(exa))
        val vm = viewModel(auth)

        vm.providers.test {
            assertEquals(listOf(Provider.EXA), awaitItem().filter { it.active }.map { it.provider })
            auth.mutableState.value = AuthState.SignedIn(parallel, listOf(exa, parallel))
            val next = awaitItem()
            assertEquals(listOf(Provider.PARALLEL), next.filter { it.active }.map { it.provider })
            assertEquals(listOf(Provider.EXA, Provider.PARALLEL), next.filter { it.session != null }.map { it.provider })
        }
    }

    @Test
    fun `switching makes the provider active without a notice`() = runTest {
        val auth = FakeAuth(AuthState.SignedIn(exa, listOf(exa, brave)))
        val vm = viewModel(auth)

        vm.notices.test {
            vm.switchTo(Provider.BRAVE)
            expectNoEvents()
        }
        assertEquals(listOf(Provider.BRAVE), auth.switches)
        assertEquals(brave, (auth.state.value as AuthState.SignedIn).session)
    }

    @Test
    fun `signing out of an inactive provider keeps the active one and says nothing`() = runTest {
        val auth = FakeAuth(AuthState.SignedIn(exa, listOf(exa, brave)))
        val vm = viewModel(auth)

        vm.notices.test {
            vm.signOut(Provider.BRAVE)
            expectNoEvents()
        }
        assertEquals(listOf(Provider.BRAVE), auth.signOuts)
        assertEquals(AuthState.SignedIn(exa, listOf(exa)), auth.state.value)
        assertNull(vm.signingOut)
    }

    @Test
    fun `signing out of the active provider names the one that is active now`() = runTest {
        val auth = FakeAuth(AuthState.SignedIn(exa, listOf(exa, parallel, brave)))
        val vm = viewModel(auth)

        vm.notices.test {
            vm.signOut(Provider.EXA)
            assertEquals("Signed out of Exa. Now searching with Parallel.", awaitItem())
            expectNoEvents()
        }
        assertEquals(listOf(Provider.EXA), auth.signOuts)
    }

    @Test
    fun `signing out of the last provider signs out without a notice`() = runTest {
        val auth = FakeAuth(AuthState.SignedIn(brave))
        val vm = viewModel(auth)

        vm.notices.test {
            vm.signOut(Provider.BRAVE)
            expectNoEvents()
        }
        assertEquals(listOf(Provider.BRAVE), auth.signOuts)
        assertEquals(AuthState.SignedOut, auth.state.value)
    }

    @Test
    fun `the thread count is unknown until the stored threads have loaded`() = runTest {
        val storeRead = MutableStateFlow(false)
        val stored = listOf("a", "b").map { SearchThread(id = it, title = it, turns = emptyList(), createdAt = 0, updatedAt = 0) }
        val threads = object : ThreadRepository by FakeThreads(stored) {
            override val loaded: StateFlow<Boolean> = storeRead
        }
        val vm = SettingsViewModel(FakeAuth(), FakeSettings(), threads, SavedStateHandle())

        vm.threadCount.test {
            assertNull(awaitItem())
            storeRead.value = true
            assertEquals(2, awaitItem())
        }
    }

    @Test
    fun `turning saving off asks first and changes nothing until confirmed`() {
        val settings = FakeSettings(AppSettings(unsavedProviders = emptySet()))
        val vm = viewModel(FakeAuth(), settings)

        vm.setSavesHistory(Provider.EXA, save = false)
        assertEquals(Provider.EXA, vm.stopSavingAsked)
        assertEquals(emptySet<Provider>(), settings.settings.value.unsavedProviders)

        vm.confirmStopSaving()
        assertNull(vm.stopSavingAsked)
        assertEquals(setOf(Provider.EXA), settings.settings.value.unsavedProviders)
    }

    @Test
    fun `stopping saving one provider leaves the others as they were`() {
        val settings = FakeSettings()
        val vm = viewModel(FakeAuth(), settings)

        vm.setSavesHistory(Provider.PARALLEL, save = false)
        vm.confirmStopSaving()
        assertEquals(setOf(Provider.PARALLEL, Provider.BRAVE), settings.settings.value.unsavedProviders)
    }

    @Test
    fun `cancelling keeps saving`() {
        val settings = FakeSettings()
        val vm = viewModel(FakeAuth(), settings)

        vm.setSavesHistory(Provider.EXA, save = false)
        vm.cancelStopSaving()
        assertNull(vm.stopSavingAsked)
        assertEquals(AppSettings(), settings.settings.value)
        // A later confirm has nothing to confirm.
        vm.confirmStopSaving()
        assertEquals(AppSettings(), settings.settings.value)
    }

    @Test
    fun `turning saving on is immediate`() {
        val settings = FakeSettings(AppSettings(unsavedProviders = setOf(Provider.EXA, Provider.BRAVE)))
        val vm = viewModel(FakeAuth(), settings)

        vm.setSavesHistory(Provider.BRAVE, save = true)
        assertNull(vm.stopSavingAsked)
        assertEquals(setOf(Provider.EXA), settings.settings.value.unsavedProviders)
    }

    @Test
    fun `the stop-saving question stays asked until answered and is not asked again after`() {
        val saved = SavedStateHandle()
        val vm = viewModel(FakeAuth(), saved = saved)

        vm.setSavesHistory(Provider.EXA, save = false)
        // Reading it (a recomposition after a rotation) does not consume it.
        assertEquals(Provider.EXA, vm.stopSavingAsked)
        assertEquals(Provider.EXA, vm.stopSavingAsked)
        // A view model recreated after process death asks the same question.
        assertEquals(Provider.EXA, viewModel(FakeAuth(), saved = saved).stopSavingAsked)

        vm.confirmStopSaving()
        assertNull(vm.stopSavingAsked)
        assertNull(viewModel(FakeAuth(), saved = saved).stopSavingAsked)
    }

    @Test
    fun `an unknown provider name in the saved state asks nothing`() {
        val vm = viewModel(FakeAuth(), saved = SavedStateHandle(mapOf("stop_saving" to "RETIRED_PROVIDER")))
        assertNull(vm.stopSavingAsked)
    }
}
