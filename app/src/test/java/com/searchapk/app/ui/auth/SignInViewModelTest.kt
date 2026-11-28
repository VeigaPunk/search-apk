package com.searchapk.app.ui.auth

import android.app.Activity
import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import com.searchapk.app.core.AuthRepository
import com.searchapk.app.core.AuthState
import com.searchapk.app.core.Credential
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchException
import com.searchapk.app.core.Session
import com.searchapk.app.data.auth.ApiKeyValidator
import com.searchapk.app.data.auth.AuthRepositoryImpl
import com.searchapk.app.data.auth.DeviceSignIn
import com.searchapk.app.data.auth.FakeBrowser
import com.searchapk.app.data.auth.FakeParallel
import com.searchapk.app.data.auth.InMemoryAuthStore
import com.searchapk.app.data.auth.OAuthClient
import com.searchapk.app.data.auth.OAuthConfig
import com.searchapk.app.data.auth.testHttp
import com.searchapk.app.data.auth.testJson
import com.searchapk.app.data.auth.trustAnyEndpoint
import com.searchapk.app.ui.home.MainDispatcherRule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SignInViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    /** Records sign-in calls; each one waits on [gate] and then returns or throws [failure]. */
    private class FakeAuth : AuthRepository {
        val accountCalls = mutableListOf<Provider>()
        val keyCalls = mutableListOf<Pair<Provider, String>>()
        var gate = CompletableDeferred<Unit>().apply { complete(Unit) }
        var failure: SearchException? = null
        var accountCancelled = false
        val mutableState = MutableStateFlow<AuthState>(AuthState.SignedOut)
        override val state: StateFlow<AuthState> = mutableState

        override suspend fun signInWithAccount(provider: Provider, activity: Activity): Session.Account {
            accountCalls += provider
            try {
                gate.await()
            } catch (e: CancellationException) {
                accountCancelled = true
                throw e
            }
            failure?.let { throw it }
            return Session.Account(provider, null, null, null)
        }

        override suspend fun signInWithApiKey(provider: Provider, key: String): Session.ApiKey {
            keyCalls += provider to key
            gate.await()
            failure?.let { throw it }
            return Session.ApiKey(provider, "••••" + key.takeLast(4))
        }

        override suspend fun switchTo(provider: Provider) = Unit
        override suspend fun signOut(provider: Provider) = Unit
        override suspend fun credential(forceRefresh: Boolean): Credential = throw UnsupportedOperationException()
        override suspend fun credential(provider: Provider, forceRefresh: Boolean): Credential = throw UnsupportedOperationException()
    }

    private val auth = FakeAuth()
    private val activity = Activity()

    @Test
    fun `a sign-in for one more provider reports its completion once`() = runTest {
        // The add-provider screen's arguments seed the saved state with the provider to preselect.
        val vm = SignInViewModel(auth, SavedStateHandle(mapOf("provider" to Provider.BRAVE.name)))
        assertEquals(Provider.BRAVE, vm.provider)

        vm.signedIn.test {
            auth.failure = SearchException(SearchException.Kind.UNAUTHORIZED, "That key wasn't accepted.")
            vm.openKeySheet()
            vm.onKeyChange("bad")
            vm.signInWithKey()
            expectNoEvents()

            auth.failure = null
            vm.onKeyChange("BSA-1234")
            vm.signInWithKey()
            assertEquals(Provider.BRAVE, awaitItem())
            expectNoEvents()
        }
        // A screen recreated after rotation collects again and must not leave a second time.
        vm.signedIn.test { expectNoEvents() }
    }

    @Test
    fun `a cancelled account sign-in reports no completion`() = runTest {
        auth.failure = SearchException(SearchException.Kind.CANCELLED, "Sign-in was cancelled.")
        val vm = SignInViewModel(auth, SavedStateHandle(mapOf("provider" to Provider.PARALLEL.name)))
        vm.signedIn.test {
            vm.signInWithAccount(activity, SignInMethod.ACCOUNT)
            expectNoEvents()
            auth.failure = null
            vm.signInWithAccount(activity, SignInMethod.ACCOUNT)
            assertEquals(Provider.PARALLEL, awaitItem())
        }
    }

    @Test
    fun `a sign-in the repository finishes after process death leaves once, an earlier session does not`() = runTest {
        val brave = Session.ApiKey(Provider.BRAVE, "••••3b2a")
        auth.mutableState.value = AuthState.SignedIn(brave)
        val saved = SavedStateHandle(mapOf("provider" to Provider.EXA.name))
        SignInViewModel(auth, saved)

        // The process dies with Exa's page open; the screen comes back from its saved state.
        val restored = SignInViewModel(auth, saved)
        restored.signedIn.test {
            expectNoEvents()
            val exa = Session.Account(Provider.EXA, null, null, null)
            auth.mutableState.value = AuthState.SignedIn(exa, listOf(exa, brave))
            assertEquals(Provider.EXA, awaitItem())
            expectNoEvents()
        }
    }

    @Test
    fun `starts on the first provider and restores a saved choice`() {
        assertEquals(Provider.entries.first(), SignInViewModel(auth, SavedStateHandle()).provider)

        val saved = SavedStateHandle()
        SignInViewModel(auth, saved).chooseProvider(Provider.BRAVE)
        assertEquals(Provider.BRAVE, SignInViewModel(auth, saved).provider)
    }

    @Test
    fun `an unknown saved provider falls back to the first one`() {
        val vm = SignInViewModel(auth, SavedStateHandle(mapOf("provider" to "GONE")))
        assertEquals(Provider.entries.first(), vm.provider)
    }

    @Test
    fun `account sign-in goes to the chosen provider`() = runTest {
        val vm = SignInViewModel(auth, SavedStateHandle())
        vm.chooseProvider(Provider.PARALLEL)
        vm.signInWithAccount(activity, SignInMethod.ACCOUNT)
        assertEquals(listOf(Provider.PARALLEL), auth.accountCalls)
        assertNull(vm.busy)
    }

    @Test
    fun `routes the provider does not offer are ignored`() = runTest {
        val vm = SignInViewModel(auth, SavedStateHandle())
        vm.chooseProvider(Provider.BRAVE)
        vm.signInWithAccount(activity, SignInMethod.ACCOUNT)
        vm.chooseProvider(Provider.PARALLEL)
        vm.signInWithAccount(activity, SignInMethod.GOOGLE)
        assertTrue(auth.accountCalls.isEmpty())
    }

    @Test
    fun `the provider cannot change while a sign-in runs`() = runTest {
        auth.gate = CompletableDeferred()
        val vm = SignInViewModel(auth, SavedStateHandle())
        vm.signInWithAccount(activity, SignInMethod.EMAIL)
        assertEquals(SignInMethod.EMAIL, vm.busy)

        vm.chooseProvider(Provider.BRAVE)
        assertEquals(Provider.EXA, vm.provider)

        auth.gate.complete(Unit)
        assertNull(vm.busy)
        vm.chooseProvider(Provider.BRAVE)
        assertEquals(Provider.BRAVE, vm.provider)
    }

    @Test
    fun `a cancelled sign-in is silent, a failed one is shown until the provider changes`() = runTest {
        val vm = SignInViewModel(auth, SavedStateHandle())
        auth.failure = SearchException(SearchException.Kind.CANCELLED, "Sign-in was cancelled.")
        vm.signInWithAccount(activity, SignInMethod.GOOGLE)
        assertNull(vm.error)

        auth.failure = SearchException(SearchException.Kind.NETWORK, "No internet connection.")
        vm.signInWithAccount(activity, SignInMethod.GOOGLE)
        assertEquals("No internet connection.", vm.error)

        vm.chooseProvider(Provider.PARALLEL)
        assertNull(vm.error)
    }

    @Test
    fun `a key is checked against the chosen provider and closes the sheet`() = runTest {
        val vm = SignInViewModel(auth, SavedStateHandle())
        vm.chooseProvider(Provider.BRAVE)
        vm.openKeySheet()
        vm.onKeyChange("BSA-1234")
        vm.signInWithKey()
        assertEquals(listOf(Provider.BRAVE to "BSA-1234"), auth.keyCalls)
        assertFalse(vm.keySheetOpen)
        assertEquals("", vm.key)
    }

    @Test
    fun `a blank key names the provider and calls nothing`() {
        val vm = SignInViewModel(auth, SavedStateHandle())
        vm.chooseProvider(Provider.PARALLEL)
        vm.openKeySheet()
        vm.onKeyChange("  ")
        vm.signInWithKey()
        assertEquals("Enter your Parallel API key.", vm.keyError)
        assertTrue(auth.keyCalls.isEmpty())
        assertTrue(vm.keySheetOpen)
    }

    @Test
    fun `a rejected key keeps the sheet open with the message`() = runTest {
        auth.failure = SearchException(SearchException.Kind.UNAUTHORIZED, "That key wasn't accepted.")
        val vm = SignInViewModel(auth, SavedStateHandle())
        vm.openKeySheet()
        vm.onKeyChange("bad")
        vm.signInWithKey()
        assertEquals("That key wasn't accepted.", vm.keyError)
        assertTrue(vm.keySheetOpen)
        assertEquals("bad", vm.key)

        vm.onKeyChange("good")
        assertNull(vm.keyError)
    }

    @Test
    fun `a key sign-in clears the message of an earlier failed account sign-in`() = runTest {
        val vm = SignInViewModel(auth, SavedStateHandle())
        auth.failure = SearchException(SearchException.Kind.NETWORK, "No internet connection.")
        vm.signInWithAccount(activity, SignInMethod.GOOGLE)
        assertEquals("No internet connection.", vm.error)

        auth.failure = null
        vm.openKeySheet()
        vm.onKeyChange("exa-key")
        vm.signInWithKey()

        assertFalse(vm.keySheetOpen)
        assertNull(vm.error)
    }

    @Test
    fun `a typed key stays with the view model until the sheet closes, never in saved state`() {
        val saved = SavedStateHandle()
        val vm = SignInViewModel(auth, saved)
        vm.openKeySheet()
        vm.onKeyChange("half-typed")
        assertEquals("half-typed", vm.key)
        assertFalse(saved.keys().any { saved.get<Any>(it) == "half-typed" })

        vm.closeKeySheet()
        assertFalse(vm.keySheetOpen)
        assertEquals("", vm.key)
    }

    @Test
    fun `account buttons follow the provider's capabilities`() {
        assertEquals(listOf(SignInMethod.GOOGLE, SignInMethod.EMAIL), accountMethods(Provider.EXA))
        assertEquals(listOf(SignInMethod.ACCOUNT), accountMethods(Provider.PARALLEL))
        assertEquals(emptyList<SignInMethod>(), accountMethods(Provider.BRAVE))
        Provider.entries.forEach { provider ->
            assertEquals(provider.supportsAccountSignIn, accountMethods(provider).isNotEmpty())
        }
    }

    @Test
    fun `cancelling a waiting account sign-in is silent and frees the provider choice`() = runTest {
        auth.gate = CompletableDeferred()
        val vm = SignInViewModel(auth, SavedStateHandle())
        vm.chooseProvider(Provider.PARALLEL)
        vm.signInWithAccount(activity, SignInMethod.ACCOUNT)
        assertEquals(SignInMethod.ACCOUNT, vm.busy)

        vm.cancelAccountSignIn()

        assertTrue(auth.accountCancelled)
        assertNull(vm.busy)
        assertNull(vm.error)
        vm.chooseProvider(Provider.BRAVE)
        assertEquals(Provider.BRAVE, vm.provider)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a device sign-in shows its code and locks the chooser until it is cancelled`() = runTest {
        val parallel = FakeParallel()
        val store = InMemoryAuthStore()
        val browser = FakeBrowser()
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val appScope = CoroutineScope(SupervisorJob() + dispatcher)
        val now = 1_800_000_000_000L
        try {
            val repo = AuthRepositoryImpl(
                store = store,
                oauth = OAuthClient(testHttp, testJson, trustAnyEndpoint),
                keys = ApiKeyValidator(testHttp, testJson),
                json = testJson,
                browserFor = { browser },
                scope = appScope,
                io = dispatcher,
                clock = { now + testScheduler.currentTime },
                oauthConfigs = mapOf(Provider.PARALLEL to OAuthConfig.PARALLEL.copy(issuer = parallel.issuer)),
            )
            val vm = SignInViewModel(repo, SavedStateHandle())
            vm.chooseProvider(Provider.PARALLEL)
            assertNull(vm.device.value)

            vm.signInWithAccount(activity, SignInMethod.ACCOUNT)
            val page = browser.opened.await()

            assertEquals(DeviceSignIn(Provider.PARALLEL, FakeParallel.USER_CODE, page, now + 600_000), vm.device.value)
            assertEquals(SignInMethod.ACCOUNT, vm.busy)
            vm.chooseProvider(Provider.EXA)
            assertEquals(Provider.PARALLEL, vm.provider)

            vm.cancelAccountSignIn()
            // A token poll in flight resumes its cancellation on an IO thread, so the attempt ends
            // there shortly after; the view model clears `busy` last.
            withContext(Dispatchers.Default) {
                withTimeout(5_000) { while (vm.busy != null) delay(10) }
            }
            testScheduler.runCurrent()

            assertNull(vm.device.value)
            assertNull(vm.busy)
            assertNull(vm.error)
            assertNull(store.record.device)
            assertEquals(AuthState.SignedOut, repo.state.value)
        } finally {
            appScope.cancel()
            parallel.close()
        }
    }
}
