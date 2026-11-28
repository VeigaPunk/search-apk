package com.searchapk.app.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.searchapk.app.core.AppSettings
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.SettingsRepository
import com.searchapk.app.core.ThemeMode
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * [AppSettings] in DataStore Preferences. The first value is read synchronously (bounded by
 * [INITIAL_READ_TIMEOUT_MS]) so the stored theme is in place before the first frame; only that
 * first value falls back to the defaults when the read fails, and [loaded] stays false until a
 * value has been read from the store.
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

    /**
     * Stored settings as they change. A failed read emits nothing, so [settings] keeps its last
     * value, and is retried after a delay that doubles from [READ_RETRY_FIRST_DELAY_MS] up to
     * [READ_RETRY_MAX_DELAY_MS] (reset by the next successful read): later writes and reads still arrive.
     */
    private val values: Flow<AppSettings> = run {
        var failures = 0
        store.data
            .onEach { failures = 0 }
            .retryWhen { cause, _ ->
                if (cause !is IOException) return@retryWhen false
                delay(minOf(READ_RETRY_FIRST_DELAY_MS shl minOf(failures, 5), READ_RETRY_MAX_DELAY_MS))
                failures++
                true
            }
            .map { it.toSettings() }
    }

    /** The synchronous first read; null when it timed out or failed. */
    private val initial: AppSettings? = runBlocking(Dispatchers.IO) {
        withTimeoutOrNull(INITIAL_READ_TIMEOUT_MS) {
            try {
                store.data.first().toSettings()
            } catch (_: IOException) {
                null
            }
        }
    }

    private val state = MutableStateFlow(initial ?: AppSettings())
    override val settings: StateFlow<AppSettings> = state.asStateFlow()

    private val read = MutableStateFlow(initial != null)
    override val loaded: StateFlow<Boolean> = read.asStateFlow()

    private val commits = MutableStateFlow(0L)
    override val revision: StateFlow<Long> = commits.asStateFlow()

    /** Held while an update commits and while a [withStableSettings] block runs. */
    private val gate = Mutex()

    init {
        scope.launch {
            values.collect {
                state.value = it
                // After the value, so no reader sees "loaded" with the defaults still in place.
                read.value = true
            }
        }
    }

    /** DataStore's data reflects every edit that has returned; a failed read throws, with no fallback. */
    override suspend fun committed(): AppSettings = store.data.first().toSettings()

    override suspend fun <T> withStableSettings(block: suspend (AppSettings) -> T): T = gate.withLock { block(committed()) }

    override suspend fun update(transform: (AppSettings) -> AppSettings): Unit = gate.withLock {
        try {
            store.edit { prefs ->
                val next = transform(prefs.toSettings())
                prefs[THEME] = next.theme.name
                prefs[DEFAULT_MODE] = next.defaultMode.name
                prefs[UNSAVED_PROVIDERS] = next.unsavedProviders.mapTo(HashSet()) { it.name }
            }
        } finally {
            // After the commit, so whoever sees the new revision reads the new settings. Also after a
            // failed or cancelled edit, which may have been committed all the same.
            commits.update { it + 1 }
        }
    }

    private fun Preferences.toSettings(): AppSettings {
        val defaults = AppSettings()
        return AppSettings(
            theme = this[THEME]?.let { name -> ThemeMode.entries.firstOrNull { it.name == name } } ?: defaults.theme,
            defaultMode = this[DEFAULT_MODE]?.let { name -> SearchMode.entries.firstOrNull { it.name == name } }
                ?: defaults.defaultMode,
            // Absent (an install from before the setting): the default. Empty: every provider is kept.
            unsavedProviders = this[UNSAVED_PROVIDERS]
                ?.mapNotNullTo(HashSet()) { name -> Provider.entries.firstOrNull { it.name == name } }
                ?: defaults.unsavedProviders,
        )
    }

    internal companion object {
        const val FILE_NAME = "settings"
        const val INITIAL_READ_TIMEOUT_MS = 300L
        const val READ_RETRY_FIRST_DELAY_MS = 1_000L
        const val READ_RETRY_MAX_DELAY_MS = 30_000L
        val THEME = stringPreferencesKey("theme")
        val DEFAULT_MODE = stringPreferencesKey("default_mode")
        val UNSAVED_PROVIDERS = stringSetPreferencesKey("unsaved_providers")
    }
}
