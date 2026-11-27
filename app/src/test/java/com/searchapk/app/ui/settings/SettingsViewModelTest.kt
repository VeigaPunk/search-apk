package com.searchapk.app.ui.settings

import android.app.Activity
import app.cash.turbine.test
import com.searchapk.app.core.AuthRepository
import com.searchapk.app.core.AuthState
import com.searchapk.app.core.Credential
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.Session
import com.searchapk.app.ui.home.FakeSettings
import com.searchapk.app.ui.home.FakeThreads
import com.searchapk.app.ui.home.MainDispatcherRule
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SettingsViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private class FakeAuth(private val signOutFailure: SearchException? = null) : AuthRepository {
        override val state: StateFlow<AuthState> = MutableStateFlow(AuthState.SignedOut)
        override suspend fun signInWithAccount(provider: Provider, activity: Activity): Session.Account = throw UnsupportedOperationException()
        override suspend fun signInWithApiKey(provider: Provider, key: String): Session.ApiKey = throw UnsupportedOperationException()
        override suspend fun signOut() {
            signOutFailure?.let { throw it }
        }
        override suspend fun credential(forceRefresh: Boolean): Credential = throw UnsupportedOperationException()
    }

    @Test
    fun `a notice is delivered once, not again to a new collector`() = runTest {
        val vm = SettingsViewModel(FakeAuth(), FakeSettings(), FakeThreads())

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
        val failure = SearchException(SearchException.Kind.NETWORK, "No internet connection.")
        val vm = SettingsViewModel(FakeAuth(failure), FakeSettings(), FakeThreads())

        vm.notices.test {
            vm.signOut()
            assertEquals("No internet connection.", awaitItem())
            expectNoEvents()
        }
    }
}
