package com.searchapk.app.data.threads

import android.content.Context
import android.util.Log
import com.searchapk.app.core.AppSettings
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchThread
import com.searchapk.app.core.SettingsRepository
import com.searchapk.app.core.ThreadRepository
import com.searchapk.app.core.Turn
import com.searchapk.app.core.TurnStatus
import com.searchapk.app.core.savesHistory
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/**
 * All threads live in memory as a [StateFlow] and are mirrored to one JSON file in app-private
 * storage.
 *
 * Writes are coalesced: [upsert] updates memory at once and signals a writer that saves the latest
 * snapshot, then waits [writeIntervalMs] before saving again, so a streaming answer costs a few
 * writes per second at most and the last change is always written. A failed save is retried with a
 * delay that doubles up to [WRITE_RETRY_MAX_DELAY_MS]; a store that could not be read is read again
 * before each save and never overwritten unread. Each save goes to a temp file that is fsynced and
 * renamed over the real one, so a crash never leaves a half-written file; a temp file left by a
 * failed save or by a process that died while writing is deleted by the next save, retried until
 * the deletion succeeds.
 *
 * Only kept turns ([AppSettings.savesHistory]) are written: a thread is stored with its kept turns
 * and left out when it has none, while memory keeps every turn for the session, including stored
 * turns of a provider that is no longer kept. Nothing is written until the settings have been read
 * from storage. A save reads the committed settings, takes memory, writes and renames the snapshot
 * while no settings change can commit ([SettingsRepository.withStableSettings]), so once a change has
 * returned no save under the earlier settings is still under way. A settings change wakes the writer,
 * so once it is idle the file holds memory under the latest committed settings, however quickly a
 * switch went off and back on.
 *
 * A damaged store is salvaged: the threads, and in a damaged thread the turns, that still decode
 * are kept in memory and the next save replaces the store with them, under the settings like any
 * save. No copy of a damaged store is made, and the copies earlier versions made are deleted.
 */
class ThreadRepositoryImpl internal constructor(
    private val file: File,
    private val json: Json,
    private val settings: SettingsRepository,
    scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val writeIntervalMs: Long = WRITE_INTERVAL_MS,
    // Malformed bytes decode to replacement characters and then fail as JSON, so a damaged file is salvaged.
    private val readStore: (File) -> String = { String(Files.readAllBytes(it.toPath())) },
) : ThreadRepository {

    constructor(context: Context, json: Json, settings: SettingsRepository, appScope: CoroutineScope) :
        this(File(context.filesDir, FILE_NAME), json, settings, appScope)

    private val state = MutableStateFlow<List<SearchThread>>(emptyList())
    override val threads: StateFlow<List<SearchThread>> = state.asStateFlow()

    /** Completes after the initial load attempt, even if the file is temporarily unreadable. */
    private val loadAttempted = CompletableDeferred<Unit>()

    /** True once the file has been read (or cleared); stays false while it is unreadable. */
    private val read = MutableStateFlow(false)
    override val loaded: StateFlow<Boolean> = read.asStateFlow()
    private val dirty = Channel<Unit>(Channel.CONFLATED)
    private val fileLock = Mutex()

    @Volatile private var needsReload = true

    /** Whether recovery copies of a damaged store, made by earlier versions, may still exist. Under [fileLock]. */
    private var oldCopiesLeft = true

    /**
     * Whether a temp file may still exist: one from a process that died while writing, or one whose
     * deletion failed. Under [fileLock].
     */
    private var tempLeft = true

    /**
     * Ids deleted in this process. Deletion is final: an upsert racing a delete (a turn finishing
     * as the user deletes its thread) must never bring the thread back. Guarded by [mutationLock].
     */
    private val deleted = HashSet<String>()
    private val mutationLock = Any()

    /**
     * What the file holds: [source] with the turns [policy] keeps, or all of [source] when [policy]
     * is null (as read, or cleared), saved while the settings were at [revision]. Null when unknown:
     * the next save writes. Set under [fileLock].
     */
    private class OnDisk(val source: List<SearchThread>, val policy: Set<Provider>?, val revision: Long)
    private val onDisk = MutableStateFlow<OnDisk?>(null)

    init {
        // Every committed settings change wakes the writer: the revision counts an undone change too, which
        // [AppSettings] equality would conflate into none. A published policy other than the one the file was
        // saved with does as well (a settings repository may keep no revision).
        scope.launch(io) {
            combine(settings.revision, settings.settings, onDisk) { revision, published, saved ->
                saved == null || saved.revision != revision || saved.policy != published.unsavedProviders
            }.collect { stale -> if (stale) dirty.trySend(Unit) }
        }
        scope.launch(io) {
            try {
                fileLock.withLock { load() }
            } catch (e: IOException) {
                Log.w(TAG, "Could not load threads; retaining the original store", e)
            }
            loadAttempted.complete(Unit)
            // Only settings read from storage decide what is written: the defaults could drop turns the user keeps.
            settings.loaded.first { it }
            var failures = 0
            while (true) {
                dirty.receive()
                failures = if (write()) 0 else failures + 1
                delay(if (failures == 0) writeIntervalMs else minOf(writeIntervalMs shl minOf(failures, 6), WRITE_RETRY_MAX_DELAY_MS))
            }
        }
    }

    override fun thread(id: String): Flow<SearchThread?> = flow {
        loadAttempted.await()
        emitAll(state.map { list -> list.firstOrNull { it.id == id } })
    }.distinctUntilChanged()

    override suspend fun upsert(thread: SearchThread) {
        awaitWritable()
        synchronized(mutationLock) {
            if (thread.id in deleted) return
            state.update { list -> sorted(list.filterNot { it.id == thread.id } + thread) }
        }
        dirty.trySend(Unit)
    }

    override suspend fun delete(id: String) {
        awaitWritable()
        synchronized(mutationLock) {
            deleted += id
            state.update { list -> list.filterNot { it.id == id } }
        }
        dirty.trySend(Unit)
    }

    override suspend fun clear() {
        loadAttempted.await()
        withContext(io) {
            fileLock.withLock {
                synchronized(mutationLock) {
                    state.value.mapTo(deleted) { it.id }
                    state.value = emptyList()
                }
                needsReload = false
                read.value = true
                try {
                    deleteOldCopies()
                    writeSnapshot(emptyList())
                    onDisk.value = OnDisk(emptyList(), null, settings.revision.value)
                } catch (e: IOException) {
                    // Memory is already empty; the writer retries the empty snapshot and the deletion.
                    Log.w(TAG, "Could not clear stored threads", e)
                    dirty.trySend(Unit)
                }
            }
        }
    }

    /** Writes the current snapshot now, bypassing the coalescing delay. */
    internal suspend fun flush() {
        awaitWritable()
        write()
    }

    /**
     * Retries a failed load before a mutation. While the store stays unreadable the mutation is kept
     * in memory only: [write] reads the store again first and never overwrites it unread.
     */
    private suspend fun awaitWritable() {
        loadAttempted.await()
        if (needsReload) withContext(io) {
            fileLock.withLock {
                if (needsReload) {
                    try {
                        load()
                    } catch (e: IOException) {
                        Log.w(TAG, "Thread store still unreadable; keeping changes in memory", e)
                    }
                }
            }
        }
    }

    /** Called under [fileLock]. Only a successful load or an explicit clear enables writes. */
    private fun load() {
        val text = try {
            readStore(file)
        } catch (_: NoSuchFileException) {
            null // A new library, not an existing library we failed to read.
        }
        val intact = if (text == null) emptyList() else try {
            json.decodeFromString(Store.serializer(), text).threads
        } catch (_: IllegalArgumentException) {
            null // kotlinx.serialization's SerializationException is an IllegalArgumentException.
        }
        val stored = intact ?: salvage(checkNotNull(text))
        val repaired = stored.map { it.withoutStreamingTurns() }
        // Threads changed while the store was unreadable are newer than their stored copies.
        val merged = synchronized(mutationLock) {
            val memory = state.value
            val next = sorted(memory + repaired.filter { kept -> kept.id !in deleted && memory.none { it.id == kept.id } })
            state.value = next
            next
        }
        needsReload = false
        // The file holds what was read, unless it was damaged; it is rewritten when memory or the settings call for it.
        val inStore = intact != null && merged == intact
        onDisk.value = if (inStore) OnDisk(merged, null, settings.revision.value) else null
        // After the threads, so no reader sees "loaded" with the list still empty.
        read.value = true
        if (!inStore) dirty.trySend(Unit)
    }

    /**
     * What a damaged store still holds: each thread that decodes and, of a thread that does not, the
     * turns that do. The rest is dropped. Only counts are logged: the store's text is the user's history.
     */
    private fun salvage(text: String): List<SearchThread> {
        val entries = try {
            json.parseToJsonElement(text).jsonObject["threads"]?.jsonArray
        } catch (_: IllegalArgumentException) {
            null // Not JSON, or not shaped like the store.
        }
        if (entries == null) {
            Log.w(TAG, "Thread store damaged beyond reading; dropped it")
            return emptyList()
        }
        var droppedTurns = 0
        val threads = entries.mapNotNull { entry ->
            decoded(SearchThread.serializer(), entry) ?: run {
                val fields = entry as? JsonObject ?: return@mapNotNull null
                val turns = fields["turns"] as? JsonArray ?: return@mapNotNull null
                val kept = turns.mapNotNull { decoded(Turn.serializer(), it) }
                if (kept.isEmpty()) return@mapNotNull null
                val thread = decoded(SearchThread.serializer(), JsonObject(fields + ("turns" to JsonArray(emptyList()))))
                    ?: return@mapNotNull null
                droppedTurns += turns.size - kept.size
                thread.copy(turns = kept)
            }
        }
        Log.w(TAG, "Thread store damaged; kept ${threads.size} of ${entries.size} threads, dropped $droppedTurns turns of kept threads")
        return threads
    }

    private fun <T> decoded(strategy: DeserializationStrategy<T>, element: JsonElement): T? = try {
        json.decodeFromJsonElement(strategy, element)
    } catch (_: IllegalArgumentException) {
        null
    }

    /**
     * Deletes the recovery copies earlier versions made of a damaged store: they were never read back
     * and can hold answers of a provider whose history is off. Only a directory that does not exist
     * counts as holding none; any failure to list it, stat an entry or delete one throws and leaves
     * [oldCopiesLeft] set, so the next save tries again. Called under [fileLock].
     */
    private fun deleteOldCopies() {
        oldCopiesLeft = true
        val name = Regex("${Regex.escape("${file.nameWithoutExtension}.corrupt-")}-?[0-9]+\\.json")
        val entries = try {
            Files.newDirectoryStream(file.toPath().resolveSibling("."))
        } catch (_: NoSuchFileException) {
            oldCopiesLeft = false
            return
        }
        entries.use {
            try {
                for (entry in it) {
                    if (!name.matches(entry.fileName.toString())) continue
                    val regular = try {
                        Files.readAttributes(entry, BasicFileAttributes::class.java).isRegularFile
                    } catch (_: NoSuchFileException) {
                        false // Gone since it was listed.
                    }
                    if (regular) Files.deleteIfExists(entry)
                }
            } catch (e: DirectoryIteratorException) {
                throw checkNotNull(e.cause) // The IOException behind it, so the save fails and is retried.
            }
        }
        oldCopiesLeft = false
    }

    /**
     * Deletes the temp file of a write that failed or was never finished: it can hold answers that
     * are no longer kept. A failure throws and leaves [tempLeft] set, so the next save tries again.
     * Called under [fileLock].
     */
    private fun deleteTemp() {
        Files.deleteIfExists(tempFile().toPath())
        tempLeft = false
    }

    /**
     * Removes what may be left over: the temp file and old recovery copies, each tried even when the
     * other cannot be removed. Throws the first failure; what failed stays marked. Called under [fileLock].
     */
    private fun removeLeftovers() {
        var failure: IOException? = null
        if (tempLeft) {
            try {
                deleteTemp()
            } catch (e: IOException) {
                failure = e
            }
        }
        if (oldCopiesLeft) {
            try {
                deleteOldCopies()
            } catch (e: IOException) {
                if (failure == null) failure = e else failure.addSuppressed(e)
            }
        }
        if (failure != null) throw failure
    }

    /**
     * False when the save failed, a store that could not be read included; the write is then
     * signalled again so it is retried.
     */
    private suspend fun write(): Boolean = withContext(io) {
        fileLock.withLock {
            // The writer waits for the settings; a direct flush before then leaves the write to it.
            if (!settings.loaded.value) return@withLock true
            try {
                try {
                    // A store that could not be read is read again first: it is never overwritten unread.
                    if (needsReload) load()
                    save()
                } finally {
                    // Also when the store needs no rewrite; a failure fails the save, so it is retried.
                    removeLeftovers()
                }
                true
            } catch (e: IOException) {
                // Memory stays authoritative; without a retry a finished answer could reload as stopped.
                Log.w(TAG, "Could not save threads", e)
                dirty.trySend(Unit)
                false
            }
        }
    }

    /**
     * Brings the file in line with memory under the settings committed now; nothing is written when
     * it already is. The caller holds [fileLock].
     */
    private suspend fun save() {
        // Before the settings: a change committed after this read raises the revision again and wakes the writer.
        val revision = settings.revision.value
        // From reading the committed settings to replacing the file, no settings change can commit: memory is
        // taken after the settings it is filtered by, so it holds nothing newer than them, and the file is
        // replaced before a change of them returns. A failed read fails the save, which is retried: no fallback
        // policy ever decides a write.
        settings.withStableSettings { current ->
            val policy = current.unsavedProviders
            val source = state.value
            val saved = onDisk.value
            // Recovery copies of earlier versions may hold answers of a provider just turned off.
            if (saved?.policy?.containsAll(policy) == false) oldCopiesLeft = true
            if (saved != null && saved.source === source && saved.policy == policy && saved.revision == revision) {
                return@withStableSettings
            }
            val inStore = saved != null && saved.source === source &&
                (saved.policy == policy || saved.policy == null && source.all { it.keptBy(current) === it })
            if (!inStore) writeSnapshot(source.mapNotNull { it.keptBy(current) })
            onDisk.value = OnDisk(source, policy, revision)
        }
    }

    /**
     * Writes [threads] to a temp file and renames it over the store. No temp file outlives the call:
     * one that failed may hold answers that are no longer kept. The caller holds [fileLock].
     */
    private fun writeSnapshot(threads: List<SearchThread>) {
        file.parentFile?.mkdirs()
        val tmp = tempFile()
        tempLeft = true
        try {
            FileOutputStream(tmp).use { out ->
                out.write(json.encodeToString(Store.serializer(), Store(threads = threads)).toByteArray())
                out.fd.sync()
            }
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            tempLeft = false
        } finally {
            if (tempLeft) deleteTemp()
        }
    }

    private fun tempFile() = File(file.parentFile, "${file.name}.tmp")

    @Serializable
    private data class Store(val version: Int = 1, val threads: List<SearchThread>)

    internal companion object {
        const val FILE_NAME = "threads.json"
        private const val TAG = "ThreadRepository"
        private const val WRITE_INTERVAL_MS = 400L
        private const val WRITE_RETRY_MAX_DELAY_MS = 30_000L

        private fun sorted(threads: List<SearchThread>) = threads.sortedByDescending { it.updatedAt }

        /** The thread as stored: only its kept turns, or null when it has none. */
        private fun SearchThread.keptBy(settings: AppSettings): SearchThread? {
            if (turns.isNotEmpty() && turns.all { settings.savesHistory(it.provider) }) return this
            val kept = turns.filter { settings.savesHistory(it.provider) }
            return if (kept.isEmpty()) null else copy(turns = kept)
        }

        /** A turn still streaming when the process died can never finish: show it as stopped. */
        private fun SearchThread.withoutStreamingTurns(): SearchThread =
            if (turns.none { it.status == TurnStatus.STREAMING }) {
                this
            } else {
                copy(
                    turns = turns.map {
                        if (it.status == TurnStatus.STREAMING) it.copy(status = TurnStatus.STOPPED, statusMessage = null) else it
                    },
                )
            }
    }
}
