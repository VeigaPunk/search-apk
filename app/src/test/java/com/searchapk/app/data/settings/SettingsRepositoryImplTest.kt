package com.searchapk.app.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import com.searchapk.app.core.AppSettings
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.ThemeMode
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SettingsRepositoryImplTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val scopes = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() = shutDown()

    private fun file() = File(tmp.root, "settings.preferences_pb")

    /** A repository over [file]; each call models a fresh process (the previous one is shut down first). */
    private fun open(): SettingsRepositoryImpl {
        shutDown()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        val store = PreferenceDataStoreFactory.create(scope = scope, produceFile = ::file)
        return SettingsRepositoryImpl(store, scope)
    }

    /** DataStore allows one active instance per file; wait until the previous one has fully stopped. */
    private fun shutDown() = runBlocking {
        scopes.forEach { it.coroutineContext[Job]!!.cancelAndJoin() }
        scopes.clear()
    }

    @Test
    fun startsWithDefaults() {
        val repository = open()
        assertEquals(AppSettings(), repository.settings.value)
        // Nothing stored is still a successful read.
        assertTrue(repository.loaded.value)
    }

    @Test
    fun updatesPersistAndAreReadyAtStartup() = runBlocking {
        val first = open()
        first.update { it.copy(theme = ThemeMode.DARK) }
        first.update { it.copy(defaultMode = SearchMode.RESEARCH) }
        assertEquals(AppSettings(ThemeMode.DARK, SearchMode.RESEARCH), first.settings.first { it.theme == ThemeMode.DARK && it.defaultMode == SearchMode.RESEARCH })

        // Next launch: the stored theme is the very first value, so no light/dark flash.
        assertEquals(AppSettings(ThemeMode.DARK, SearchMode.RESEARCH), open().settings.value)
    }

    @Test
    fun unknownStoredValuesFallBackToDefaults() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        PreferenceDataStoreFactory.create(scope = scope, produceFile = ::file).edit {
            it[SettingsRepositoryImpl.THEME] = "SEPIA"
            it[SettingsRepositoryImpl.DEFAULT_MODE] = "PRO"
        }

        assertEquals(AppSettings(ThemeMode.SYSTEM, SearchMode.PRO), open().settings.value)
    }

    @Test
    fun aStoreFromBeforeTheSettingKeepsBraveAnswersUnsaved() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        PreferenceDataStoreFactory.create(scope = scope, produceFile = ::file).edit {
            it[SettingsRepositoryImpl.THEME] = "DARK"
        }

        assertEquals(setOf(Provider.BRAVE), open().settings.value.unsavedProviders)
    }

    @Test
    fun unsavedProvidersPersist() = runBlocking {
        val first = open()
        first.update { it.copy(unsavedProviders = setOf(Provider.EXA, Provider.PARALLEL)) }
        first.settings.first { it.unsavedProviders == setOf(Provider.EXA, Provider.PARALLEL) }

        assertEquals(setOf(Provider.EXA, Provider.PARALLEL), open().settings.value.unsavedProviders)
    }

    @Test
    fun savingEveryProviderStaysSavingEveryProvider() = runBlocking {
        val first = open()
        first.update { it.copy(unsavedProviders = emptySet()) }
        first.update { it.copy(theme = ThemeMode.LIGHT) }
        first.settings.first { it.theme == ThemeMode.LIGHT }

        assertEquals(AppSettings(theme = ThemeMode.LIGHT, unsavedProviders = emptySet()), open().settings.value)
    }

    @Test
    fun anUnknownStoredProviderIsIgnored() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        PreferenceDataStoreFactory.create(scope = scope, produceFile = ::file).edit {
            it[SettingsRepositoryImpl.UNSAVED_PROVIDERS] = setOf("EXA", "GOOGLE")
        }

        assertEquals(setOf(Provider.EXA), open().settings.value.unsavedProviders)
    }

    @Test
    fun aFailedReadFallsBackToDefaultsAndLaterChangesStillArrive() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        val disk = PreferenceDataStoreFactory.create(scope = scope, produceFile = ::file)
        // Both the synchronous first read and the collection behind `settings` fail once.
        val failuresLeft = AtomicInteger(2)
        val flaky = object : DataStore<Preferences> {
            override val data: Flow<Preferences> = flow {
                if (failuresLeft.getAndDecrement() > 0) throw IOException("read failed")
                emitAll(disk.data)
            }

            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences) = disk.updateData(transform)
        }

        val repository = SettingsRepositoryImpl(flaky, scope)
        assertEquals(AppSettings(), repository.settings.value)
        // The defaults are only a fallback until a read succeeds.
        assertFalse(repository.loaded.value)

        repository.update { it.copy(theme = ThemeMode.DARK) }
        val next = withTimeout(5_000) { repository.settings.first { it.theme == ThemeMode.DARK } }
        assertEquals(AppSettings(ThemeMode.DARK, SearchMode.SEARCH), next)
        assertTrue(withTimeout(5_000) { repository.loaded.first { it } })
    }

    @Test
    fun aFailedReadAfterAKnownGoodValueKeepsItAndALaterReadStillArrives() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        // Every read of `data` takes its outcome from here, in order: stored preferences or a failure.
        val reads = Channel<Result<Preferences>>(Channel.UNLIMITED)
        val failedReads = AtomicInteger()
        val scripted = object : DataStore<Preferences> {
            override val data: Flow<Preferences> = flow {
                while (true) {
                    val read = reads.receive()
                    read.exceptionOrNull()?.let {
                        failedReads.incrementAndGet()
                        throw it
                    }
                    emit(read.getOrThrow())
                }
            }

            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = error("unused")
        }
        val stored = preferencesOf(SettingsRepositoryImpl.THEME to "DARK", SettingsRepositoryImpl.DEFAULT_MODE to "PRO")
        reads.send(Result.success(stored)) // the synchronous first read
        reads.send(Result.success(stored)) // the collection behind `settings`
        reads.send(Result.failure(IOException("read failed")))

        val repository = SettingsRepositoryImpl(scripted, scope)
        assertEquals(AppSettings(ThemeMode.DARK, SearchMode.PRO), repository.settings.value)
        assertTrue(repository.loaded.value)
        withTimeout(5_000) { while (failedReads.get() == 0) delay(10) }
        delay(100)
        assertEquals(AppSettings(ThemeMode.DARK, SearchMode.PRO), repository.settings.value)

        reads.send(Result.success(preferencesOf(SettingsRepositoryImpl.THEME to "LIGHT", SettingsRepositoryImpl.DEFAULT_MODE to "PRO")))
        val next = withTimeout(5_000) { repository.settings.first { it.theme == ThemeMode.LIGHT } }
        assertEquals(AppSettings(ThemeMode.LIGHT, SearchMode.PRO), next)
    }

    @Test
    fun committedSettingsAndTheRevisionFollowEveryUpdateBeforeThePublishedCopy() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        val store = PreferenceDataStoreFactory.create(scope = scope, produceFile = ::file)
        // Nothing copies the store into `settings`: the dispatcher of its collector never runs anything.
        val stalled = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = Unit
        }
        val repository = SettingsRepositoryImpl(store, CoroutineScope(SupervisorJob() + stalled))

        repository.update { it.copy(unsavedProviders = emptySet()) }
        assertEquals(emptySet<Provider>(), repository.committed().unsavedProviders)
        assertEquals(setOf(Provider.BRAVE), repository.settings.value.unsavedProviders)

        repository.update { it.copy(unsavedProviders = setOf(Provider.BRAVE)) } // undone: equal to the start
        repository.update { it } // nothing changed, still committed
        assertEquals("a change, its undo and a no-op are three commits", 3L, repository.revision.value)
    }

    @Test
    fun anUpdateCommitsOnlyOnceAStableReadHasFinished() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        val stored = MutableStateFlow(emptyPreferences())
        var commits = 0
        val memory = object : DataStore<Preferences> {
            override val data: Flow<Preferences> = stored
            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
                val next = transform(stored.value)
                commits++
                stored.value = next
                return next
            }
        }
        val repository = SettingsRepositoryImpl(memory, scope)
        val test = this

        lateinit var update: Job
        val seen = repository.withStableSettings { settings ->
            // Runs until it has to wait.
            update = test.launch(start = CoroutineStart.UNDISPATCHED) { repository.update { it.copy(unsavedProviders = emptySet()) } }
            assertEquals("an update committed during a stable read", 0, commits)
            settings
        }
        update.join()

        assertEquals(setOf(Provider.BRAVE), seen.unsavedProviders)
        assertEquals(emptySet<Provider>(), repository.committed().unsavedProviders)
    }
}
