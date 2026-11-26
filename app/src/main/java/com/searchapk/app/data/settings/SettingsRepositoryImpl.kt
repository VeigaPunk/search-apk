package com.searchapk.app.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.searchapk.app.core.AppSettings
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.SettingsRepository
import com.searchapk.app.core.ThemeMode
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * [AppSettings] in DataStore Preferences. The first value is read synchronously (bounded by
 * [INITIAL_READ_TIMEOUT_MS]) so the stored theme is in place before the first frame.
 */
class SettingsRepositoryImpl internal constructor(
    private val store: DataStore<Preferences>,
    scope: CoroutineScope,
) : SettingsRepository {

    constructor(context: Context, appScope: CoroutineScope) : this(
        PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            scope = CoroutineScope(appScope.coroutineContext + Dispatchers.IO),
            produceFile = { context.applicationContext.preferencesDataStoreFile(FILE_NAME) },
        ),
        appScope,
    )

    private val values = store.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it.toSettings() }

    override val settings: StateFlow<AppSettings> = values.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = runBlocking(Dispatchers.IO) {
            withTimeoutOrNull(INITIAL_READ_TIMEOUT_MS) { values.first() }
        } ?: AppSettings(),
    )

    override suspend fun update(transform: (AppSettings) -> AppSettings) {
        store.edit { prefs ->
            val next = transform(prefs.toSettings())
            prefs[THEME] = next.theme.name
            prefs[DEFAULT_MODE] = next.defaultMode.name
        }
    }

    private fun Preferences.toSettings(): AppSettings {
        val defaults = AppSettings()
        return AppSettings(
            theme = this[THEME]?.let { name -> ThemeMode.entries.firstOrNull { it.name == name } } ?: defaults.theme,
            defaultMode = this[DEFAULT_MODE]?.let { name -> SearchMode.entries.firstOrNull { it.name == name } }
                ?: defaults.defaultMode,
        )
    }

    internal companion object {
        const val FILE_NAME = "settings"
        const val INITIAL_READ_TIMEOUT_MS = 300L
        val THEME = stringPreferencesKey("theme")
        val DEFAULT_MODE = stringPreferencesKey("default_mode")
    }
}
