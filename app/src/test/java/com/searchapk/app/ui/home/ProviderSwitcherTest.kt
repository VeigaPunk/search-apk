package com.searchapk.app.ui.home

import com.searchapk.app.core.AuthState
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.Session
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProviderSwitcherTest {
    private val exa = Session.ApiKey(Provider.EXA, "••••9f2c")
    private val brave = Session.ApiKey(Provider.BRAVE, "••••3b2a")

    @Test
    fun `a refused switch is reported when the active provider stays the same`() = runTest {
        val auth = FakeAuth(AuthState.SignedIn(exa))
        auth.failure = SearchException(SearchException.Kind.UNAUTHORIZED, "Brave Search is not signed in.")

        assertEquals("Brave Search is no longer signed in.", switchProvider(auth, Provider.BRAVE))
    }

    @Test
    fun `a refused switch is silent when the active provider changed meanwhile`() = runTest {
        val auth = object : com.searchapk.app.core.AuthRepository by FakeAuth(AuthState.SignedIn(exa, listOf(exa, brave))) {
            val mutable = kotlinx.coroutines.flow.MutableStateFlow<AuthState>(AuthState.SignedIn(exa, listOf(exa, brave)))
            override val state = mutable

            override suspend fun switchTo(provider: Provider) {
                mutable.value = AuthState.SignedIn(brave, listOf(brave))
                throw SearchException(SearchException.Kind.UNAUTHORIZED, "Parallel is not signed in.")
            }
        }

        assertNull(switchProvider(auth, Provider.PARALLEL))
    }
}
