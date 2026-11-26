package com.searchapk.app.data.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import com.searchapk.app.core.AppSettings
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.ThemeMode
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
        assertEquals(AppSettings(), open().settings.value)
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
}
