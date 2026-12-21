package com.searchapk.app.data.threads

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import com.searchapk.app.core.AppSettings
import com.searchapk.app.core.Focus
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchMode
import com.searchapk.app.core.SearchThread
import com.searchapk.app.core.SettingsRepository
import com.searchapk.app.core.Source
import com.searchapk.app.core.ThemeMode
import com.searchapk.app.core.Turn
import com.searchapk.app.core.TurnStatus
import com.searchapk.app.core.savesHistory
import com.searchapk.app.data.settings.SettingsRepositoryImpl
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ThreadRepositoryImplTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
    }

    private val file: File get() = File(folder.root, ThreadRepositoryImpl.FILE_NAME)

    private val liveFile: File get() = File(folder.root, ThreadRepositoryImpl.LIVE_FILE_NAME)

    /** The default: Brave Search answers are not kept. */
    private val settings = StoredSettings()

    /**
     * Settings as the settings repository reports them; a test sets the value and when it has been read.
     * [stored] is what storage holds when [settings] lags it (null: [settings] is the store), and the
     * next [failingReads] reads of storage fail.
     */
    private class StoredSettings(value: AppSettings = AppSettings(), loaded: Boolean = true) : SettingsRepository {
        override val settings = MutableStateFlow(value)
        override val loaded = MutableStateFlow(loaded)
        var stored: AppSettings? = null
        var failingReads = 0
        override suspend fun committed(): AppSettings {
            if (failingReads > 0) {
                failingReads--
                throw IOException("Injected settings read failure")
            }
            return stored ?: settings.value
        }
        override suspend fun update(transform: (AppSettings) -> AppSettings) = settings.update(transform)
    }

    /** Never runs what it is given: a coroutine started on it stays where it is. */
    private class Stalled : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) = Unit
    }

    /** Runs its tasks only when told to, one at a time and in order, so a test can choose an interleaving. */
    private class Queue : CoroutineDispatcher() {
        private val tasks = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) = tasks.addLast(block)
        fun next() = tasks.removeFirst().run()
        fun drain() {
            while (tasks.isNotEmpty()) next()
        }
    }

    /**
     * Settings whose published copy never catches up with storage, as when the copy runs behind two
     * quick changes and sees only the last, which equals the first. Updates count in [revision].
     */
    private class LaggingSettings(published: AppSettings) : SettingsRepository {
        override val settings = MutableStateFlow(published)
        override val revision = MutableStateFlow(0L)
        private var stored = published
        override suspend fun committed() = stored
        override suspend fun update(transform: (AppSettings) -> AppSettings) {
            stored = transform(stored)
            revision.update { it + 1 }
        }
    }

    /**
     * Settings that, like the real repository, hold off an [update] while a stable read runs.
     * [afterRead] runs inside each read of the committed settings, after their value is taken.
     */
    private class GatedSettings(initial: AppSettings) : SettingsRepository {
        private val gate = Mutex()
        override val settings = MutableStateFlow(initial)
        override val revision = MutableStateFlow(0L)
        var afterRead: suspend () -> Unit = {}
        override suspend fun committed(): AppSettings {
            val value = settings.value
            afterRead()
            return value
        }
        override suspend fun <T> withStableSettings(block: suspend (AppSettings) -> T): T = gate.withLock { block(committed()) }
        override suspend fun update(transform: (AppSettings) -> AppSettings) = gate.withLock {
            settings.update(transform)
            revision.update { it + 1 }
        }
    }

    /** The writer loop runs on the test scheduler as foreground work, so advanceUntilIdle drives it. */
    private fun TestScope.repository(settings: SettingsRepository = this@ThreadRepositoryImplTest.settings): ThreadRepositoryImpl {
        val dispatcher = StandardTestDispatcher(testScheduler)
        return ThreadRepositoryImpl(file, json, settings, CoroutineScope(SupervisorJob() + dispatcher), io = dispatcher)
    }

    private fun TestScope.repositoryWithReadFailure(
        settings: SettingsRepository = this@ThreadRepositoryImplTest.settings,
        failing: () -> Boolean,
    ): ThreadRepositoryImpl {
        val dispatcher = StandardTestDispatcher(testScheduler)
        return ThreadRepositoryImpl(file, json, settings, CoroutineScope(SupervisorJob() + dispatcher), io = dispatcher, readStore = {
            if (failing()) throw IOException("Injected read failure")
            it.readText()
        })
    }

    /** Thread id to its turn ids, as written to the store file. */
    private fun storedTurnIds(): Map<String, List<String>> =
        json.parseToJsonElement(file.readText()).jsonObject.getValue("threads").jsonArray.associate { thread ->
            thread.jsonObject.getValue("id").jsonPrimitive.content to
                thread.jsonObject.getValue("turns").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }
        }

    private fun turn(
        id: String,
        status: TurnStatus = TurnStatus.COMPLETE,
        answer: String = "Answer $id",
        provider: Provider? = null,
    ) = Turn(
        id = id,
        query = "Question $id",
        mode = SearchMode.SEARCH,
        focus = Focus.WEB,
        createdAt = 1L,
        answer = answer,
        sources = listOf(Source(url = "https://example.com/$id", title = "Source $id", publishedDate = "2025-01-02")),
        related = listOf("Follow-up $id"),
        status = status,
        statusMessage = if (status == TurnStatus.STREAMING) "Writing" else null,
        provider = provider,
    )

    private fun thread(id: String, updatedAt: Long, vararg turns: Turn) =
        SearchThread(id = id, title = "Thread $id", turns = turns.toList(), createdAt = 1L, updatedAt = updatedAt)

    @Test
    fun `threads survive a restart`() = runTest {
        val first = repository()
        val a = thread("a", 100, turn("a1"), turn("a2", TurnStatus.FAILED).copy(error = "No internet connection."))
        val b = thread("b", 200, turn("b1"))
        first.upsert(a)
        first.upsert(b)
        advanceUntilIdle()

        val reopened = repository()
        advanceUntilIdle()
        assertEquals(listOf(b, a), reopened.threads.value)
        assertEquals(a, reopened.thread("a").first())
    }

    @Test
    fun `a turn that was streaming when the app died comes back stopped`() = runTest {
        val first = repository()
        first.upsert(thread("a", 100, turn("a1"), turn("a2", TurnStatus.STREAMING, answer = "Half")))
        advanceUntilIdle()

        val reopened = repository()
        advanceUntilIdle()
        val turns = reopened.thread("a").first()!!.turns
        assertEquals(listOf(TurnStatus.COMPLETE, TurnStatus.STOPPED), turns.map { it.status })
        assertEquals("Half", turns[1].answer)
        assertNull(turns[1].statusMessage)
    }

    @Test
    fun `a streaming answer is saved without rewriting the library`() = runTest {
        val repo = repository()
        val done = thread("done", 1, turn("d"))
        repo.upsert(done)
        advanceUntilIdle()
        val library = file.readBytes()

        repo.upsert(thread("a", 2, turn("a1", TurnStatus.STREAMING, answer = "Half")))
        advanceUntilIdle()
        repo.upsert(thread("a", 3, turn("a1", TurnStatus.STREAMING, answer = "Half an answer")))
        advanceUntilIdle()
        assertArrayEquals(library, file.readBytes())

        // Killed here: the text saved so far is back, and the side file is folded into the library.
        val reopened = repository()
        advanceUntilIdle()
        val expected = listOf(thread("a", 3, turn("a1", TurnStatus.STOPPED, answer = "Half an answer")), done)
        assertEquals(expected, reopened.threads.value)
        assertFalse(liveFile.exists())
        val again = repository()
        advanceUntilIdle()
        assertEquals(expected, again.threads.value)
    }

    @Test
    fun `the end of an answer moves it into the library`() = runTest {
        val repo = repository()
        advanceUntilIdle()
        repo.upsert(thread("a", 1, turn("a1", TurnStatus.STREAMING)))
        repo.upsert(thread("b", 2, turn("b1", TurnStatus.STREAMING, answer = "Half")))
        advanceUntilIdle()
        assertTrue(liveFile.exists())

        repo.upsert(thread("a", 3, turn("a1", answer = "final")))
        advanceUntilIdle()
        assertFalse(liveFile.exists())
        repo.upsert(thread("b", 4, turn("b1", TurnStatus.STREAMING, answer = "Half and more")))
        advanceUntilIdle()

        val reopened = repository()
        advanceUntilIdle()
        assertEquals(listOf("Half and more", "final"), reopened.threads.value.map { it.turns.single().answer })
    }

    @Test
    fun `a thread deleted while it streams leaves nothing on disk`() = runTest {
        val repo = repository()
        repo.upsert(thread("kept", 1, turn("k")))
        advanceUntilIdle()
        repo.upsert(thread("a", 2, turn("a1", TurnStatus.STREAMING, answer = "Secret")))
        advanceUntilIdle()
        assertTrue(liveFile.readText().contains("Secret"))
        repo.delete("a")
        advanceUntilIdle()

        assertTrue(folder.root.listFiles()!!.none { it.readText().contains("Secret") })
        val reopened = repository()
        advanceUntilIdle()
        assertEquals(listOf("kept"), reopened.threads.value.map { it.id })
    }

    @Test
    fun `an outdated side file is ignored`() = runTest {
        val repo = repository()
        advanceUntilIdle()
        repo.upsert(thread("a", 1, turn("a1", TurnStatus.STREAMING, answer = "Half")))
        advanceUntilIdle()
        val outdated = liveFile.readBytes()
        repo.upsert(thread("a", 2, turn("a1", answer = "final")))
        advanceUntilIdle()
        // As after a crash between saving the library and deleting the side file.
        liveFile.writeBytes(outdated)

        val reopened = repository()
        advanceUntilIdle()
        assertEquals("final", reopened.threads.value.single().turns.single().answer)
        assertFalse(liveFile.exists())
    }

    @Test
    fun `a damaged side file does not cost the library`() = runTest {
        val repo = repository()
        repo.upsert(thread("a", 1, turn("a1")))
        advanceUntilIdle()
        liveFile.writeText("{\"stamp\":1,")

        val reopened = repository()
        advanceUntilIdle()
        assertEquals(listOf("a"), reopened.threads.value.map { it.id })
    }

    @Test
    fun `a library saved before side files existed is read`() = runTest {
        val saved = thread("a", 1, turn("a1"))
        file.writeText("{\"version\":1,\"threads\":[${json.encodeToString(SearchThread.serializer(), saved)}]}")
        val repo = repository()
        advanceUntilIdle()
        assertEquals(listOf(saved), repo.threads.value)
    }

    /** Files in the store's directory that hold [text]. */
    private fun filesWith(text: String) = folder.root.walk().filter { it.isFile && text in it.readText() }.map { it.name }.toList()

    @Test
    fun `an answer that is not kept is in no file while it streams, and rewrites none`() = runTest {
        val repo = repository()
        val exa = thread("e", 1, turn("e1", provider = Provider.EXA))
        repo.upsert(exa)
        advanceUntilIdle()
        val library = file.readBytes()

        repo.upsert(thread("b", 2, turn("b1", TurnStatus.STREAMING, answer = "Secret", provider = Provider.BRAVE)))
        advanceUntilIdle()
        assertArrayEquals(library, file.readBytes())
        assertEquals(listOf(file), folder.root.listFiles()!!.toList())

        // The same in a thread that has a kept turn too: only that one is on disk.
        repo.upsert(exa.copy(updatedAt = 3, turns = exa.turns + turn("b2", TurnStatus.STREAMING, answer = "Secret", provider = Provider.BRAVE)))
        advanceUntilIdle()
        assertEquals(emptyList<String>(), filesWith("Secret"))
    }

    @Test
    fun `turning saving off while an answer streams takes it off the disk`() = runTest {
        val repo = repository()
        repo.upsert(thread("kept", 1, turn("k", provider = Provider.PARALLEL)))
        advanceUntilIdle()
        repo.upsert(thread("e", 2, turn("e1", TurnStatus.STREAMING, answer = "Secret", provider = Provider.EXA)))
        advanceUntilIdle()
        assertEquals(listOf(liveFile.name), filesWith("Secret"))

        settings.settings.value = AppSettings(unsavedProviders = setOf(Provider.BRAVE, Provider.EXA))
        advanceUntilIdle()
        assertEquals(emptyList<String>(), filesWith("Secret"))
        repo.upsert(thread("e", 3, turn("e1", TurnStatus.STREAMING, answer = "Secret and more", provider = Provider.EXA)))
        advanceUntilIdle()
        assertEquals(emptyList<String>(), filesWith("Secret"))
        assertEquals(mapOf("kept" to listOf("k")), storedTurnIds())
    }

    @Test
    fun `an answer replaced by one that is not kept leaves the library at once`() = runTest {
        val repo = repository()
        repo.upsert(thread("a", 1, turn("a1", answer = "Replaced", provider = Provider.EXA)))
        advanceUntilIdle()
        // Rewritten by Brave Search.
        repo.upsert(thread("a", 2, turn("a1", TurnStatus.STREAMING, provider = Provider.BRAVE)))
        advanceUntilIdle()

        assertEquals(emptyList<String>(), filesWith("Replaced"))
        assertEquals(emptyMap<String, List<String>>(), storedTurnIds())
    }

    @Test
    fun `clear also removes a side file, one never read included`() = runTest {
        val first = repository()
        advanceUntilIdle()
        first.upsert(thread("a", 1, turn("a1", TurnStatus.STREAMING, answer = "Secret")))
        advanceUntilIdle()
        val left = liveFile.readBytes()
        first.clear()
        assertEquals(emptyList<String>(), filesWith("Secret"))

        liveFile.writeBytes(left)
        val unread = repositoryWithReadFailure { true }
        unread.clear()
        assertEquals(emptyList<String>(), filesWith("Secret"))
    }

    @Test
    fun `a side file that could not be deleted goes once storage recovers`() = runTest {
        val outdated = repository().run {
            advanceUntilIdle()
            upsert(thread("a", 1, turn("a1", TurnStatus.STREAMING, answer = "Half")))
            advanceUntilIdle()
            val live = liveFile.readBytes()
            upsert(thread("a", 2, turn("a1", answer = "final")))
            advanceUntilIdle()
            live
        }
        liveFile.writeBytes(outdated)
        withDirectoryMode(folder.root, "r-xr-xr-x") { restore ->
            repository()
            runCurrent()
            assertTrue("the deletion was expected to fail", liveFile.exists())
            restore()
            testScheduler.advanceTimeBy(120_000)
            advanceUntilIdle()
        }
        assertFalse(liveFile.exists())
    }

    @Test
    fun `a damaged library still gets the side file that completes it`() = runTest {
        val repo = repository()
        repo.upsert(thread("a", 1, turn("a1")))
        advanceUntilIdle()
        repo.upsert(thread("b", 2, turn("b1", TurnStatus.STREAMING, answer = "Half")))
        advanceUntilIdle()
        damageStore { threads -> threads + JsonObject(emptyMap()) }

        val reopened = repository()
        advanceUntilIdle()
        assertEquals(listOf("b", "a"), reopened.threads.value.map { it.id })
        assertFalse(liveFile.exists())
    }

    /** Rewrites the stored threads through [change]: a store as a damaged file could hold it. */
    private fun damageStore(change: (List<JsonElement>) -> List<JsonElement>) {
        val root = json.parseToJsonElement(file.readText()).jsonObject
        file.writeText(JsonObject(root + ("threads" to JsonArray(change(root.getValue("threads").jsonArray)))).toString())
    }

    @Test
    fun `a store that is not JSON is dropped without a copy and the app starts empty`() = runTest {
        file.writeText("""{"version":1,"threads":[{"id":"a","title":""")
        val repo = repository()
        advanceUntilIdle()

        assertTrue(repo.threads.value.isEmpty())
        assertEquals("no copy of the damaged store is made", listOf(file), folder.root.listFiles()!!.toList())
        assertEquals(emptyMap<String, List<String>>(), storedTurnIds())

        // The repository keeps working and writes a valid file again.
        repo.upsert(thread("b", 1, turn("b1")))
        advanceUntilIdle()
        val reopened = repository()
        advanceUntilIdle()
        assertEquals(listOf("b"), reopened.threads.value.map { it.id })
    }

    @Test
    fun `a damaged store keeps the threads that still decode`() = runTest {
        val a = thread("a", 2, turn("a1"))
        val b = thread("b", 1, turn("b1"))
        repository().run {
            upsert(a)
            upsert(b)
        }
        advanceUntilIdle()
        damageStore { threads -> threads + JsonObject(mapOf("id" to JsonPrimitive("broken"))) }

        val repo = repository()
        advanceUntilIdle()

        assertEquals(listOf(a, b), repo.threads.value)
        assertEquals(mapOf("a" to listOf("a1"), "b" to listOf("b1")), storedTurnIds())
        assertEquals(listOf(file), folder.root.listFiles()!!.toList())
    }

    @Test
    fun `a damaged thread keeps the turns that still decode`() = runTest {
        val m1 = turn("m1")
        repository().upsert(thread("m", 1, m1, turn("m2")))
        advanceUntilIdle()
        damageStore { threads ->
            threads.map { thread ->
                val turns = thread.jsonObject.getValue("turns").jsonArray.map { turn ->
                    if (turn.jsonObject.getValue("id").jsonPrimitive.content != "m2") turn
                    else JsonObject(turn.jsonObject + ("mode" to JsonPrimitive("WARP")))
                }
                JsonObject(thread.jsonObject + ("turns" to JsonArray(turns)))
            }
        }

        val repo = repository()
        advanceUntilIdle()

        assertEquals(listOf(thread("m", 1, m1)), repo.threads.value)
        assertEquals(mapOf("m" to listOf("m1")), storedTurnIds())
    }

    @Test
    fun `a damaged store leaves an answer whose history is off in no file`() = runTest {
        val brave = storeBraveTurn() // kept while Brave Search answers were kept
        damageStore { threads -> threads + JsonObject(emptyMap()) }

        val repo = repository() // Brave Search answers are not kept now
        advanceUntilIdle()

        val holding = folder.root.walk().filter { it.isFile && it.readText().contains("Answer b1") }.toList()
        assertEquals("files holding the answer whose history is off", emptyList<File>(), holding)
        assertEquals(mapOf("b" to listOf("l1")), storedTurnIds())
        assertEquals("the answer is still shown this session", listOf(brave), repo.threads.value)
    }

    @Test
    fun `recovery copies of earlier versions are deleted once the settings are read, and by clear`() = runTest {
        repository().upsert(thread("kept", 1, turn("k")))
        advanceUntilIdle()
        val copies = listOf("threads.corrupt-1.json", "threads.corrupt--2.json")
            .map { File(folder.root, it).apply { writeText("older conversation") } }
        val unrelated = listOf("notes.corrupt-1.json", "threads.corrupt-draft.json", "threads.corrupt-1.json.bak")
            .map { File(folder.root, it).apply { writeText("keep") } }

        val reading = StoredSettings(loaded = false)
        val repo = repository(reading)
        advanceUntilIdle()
        assertTrue("copies were deleted before the settings were read", copies.all { it.exists() })

        reading.loaded.value = true
        advanceUntilIdle()
        assertEquals((unrelated + file).toSet(), folder.root.listFiles()!!.toSet())
        unrelated.forEach { assertEquals("keep", it.readText()) }
        assertEquals(listOf("kept"), repo.threads.value.map { it.id })

        copies[0].writeText("older conversation")
        repo.clear()
        assertEquals((unrelated + file).toSet(), folder.root.listFiles()!!.toSet())
        val afterClear = repository()
        advanceUntilIdle()
        assertTrue(afterClear.threads.value.isEmpty())
    }

    @Test
    fun `turning a provider's saving off deletes recovery copies of earlier versions again`() = runTest {
        repository()
        advanceUntilIdle()
        val copy = File(folder.root, "threads.corrupt-7.json").apply { writeText("older conversation") }

        settings.settings.value = AppSettings(unsavedProviders = setOf(Provider.BRAVE, Provider.EXA))
        advanceUntilIdle()

        assertFalse(copy.exists())
    }

    @Test
    fun `a recovery copy that clear could not delete goes with the next save`() = runTest {
        val repo = repository()
        repo.upsert(thread("a", 1, turn("a1")))
        advanceUntilIdle()
        val copy = File(folder.root, "threads.corrupt-1.json").apply { writeText("older conversation") }

        folder.root.setWritable(false) // e.g. storage briefly unavailable
        repo.clear()
        folder.root.setWritable(true)
        assertTrue(copy.exists())
        testScheduler.advanceTimeBy(60_000)
        advanceUntilIdle()

        assertFalse("the failed deletion was not retried", copy.exists())
    }

    @Test
    fun `a read failure preserves the file and keeps changes in memory until a successful reload`() = runTest {
        val saved = thread("saved", 1, turn("s"))
        repository().upsert(saved)
        advanceUntilIdle()
        val original = file.readBytes()
        var failing = true
        val repo = repositoryWithReadFailure { failing }
        val added = thread("added", 2, turn("a"))

        repo.upsert(added)
        repo.flush()
        testScheduler.advanceTimeBy(60_000) // the read is retried and still fails
        assertEquals(listOf(added), repo.threads.value)
        assertArrayEquals(original, file.readBytes())
        assertEquals(listOf(file), folder.root.listFiles()!!.toList())

        failing = false
        repo.upsert(added)
        advanceUntilIdle()
        val reopened = repository()
        advanceUntilIdle()
        assertEquals(listOf(added, saved), reopened.threads.value)
    }

    @Test
    fun `the store reports loaded only after it has been read`() = runTest {
        repository().upsert(thread("saved", 1, turn("s")))
        advanceUntilIdle()
        var failing = true
        val repo = repositoryWithReadFailure { failing }
        assertFalse(repo.loaded.value)
        testScheduler.advanceTimeBy(60_000) // the read is retried and still fails
        // Unreadable: the empty list is not "no threads".
        assertFalse(repo.loaded.value)

        failing = false
        repo.upsert(thread("added", 2, turn("a")))
        assertTrue(repo.loaded.value)
        assertEquals(listOf("added", "saved"), repo.threads.value.map { it.id })
    }

    @Test
    fun `a store that could not be read is read again when only a setting changes, then saved under it`() = runTest {
        storeBraveTurn()
        val original = file.readBytes()
        var failing = true
        val own = StoredSettings(AppSettings(unsavedProviders = emptySet()))
        val repo = repositoryWithReadFailure(own) { failing }
        runCurrent()

        own.settings.value = AppSettings() // Brave saving goes off; nothing in the library changes
        testScheduler.advanceTimeBy(60_000)
        assertArrayEquals("a store that could not be read was overwritten", original, file.readBytes())

        failing = false
        own.settings.value = AppSettings(unsavedProviders = setOf(Provider.BRAVE, Provider.PARALLEL))
        advanceUntilIdle()

        assertTrue("the store was never read again", repo.loaded.value)
        assertEquals(mapOf("b" to listOf("l1")), storedTurnIds())
    }

    @Test
    fun `explicit clear resets an unreadable store and enables new writes`() = runTest {
        repository().upsert(thread("old", 1, turn("o")))
        advanceUntilIdle()
        val repo = repositoryWithReadFailure { true }
        repo.clear()
        val fresh = thread("fresh", 2, turn("f"))
        repo.upsert(fresh)
        advanceUntilIdle()
        val reopened = repository()
        advanceUntilIdle()
        assertEquals(listOf(fresh), reopened.threads.value)
    }

    @Test
    fun `threads are ordered by most recent update`() = runTest {
        val repo = repository()
        repo.upsert(thread("old", 100, turn("o")))
        repo.upsert(thread("new", 300, turn("n")))
        repo.upsert(thread("mid", 200, turn("m")))
        assertEquals(listOf("new", "mid", "old"), repo.threads.value.map { it.id })

        repo.upsert(thread("old", 400, turn("o"), turn("o2")))
        assertEquals(listOf("old", "new", "mid"), repo.threads.value.map { it.id })
    }

    @Test
    fun `rapid upserts end with the latest state on disk`() = runTest {
        val repo = repository()
        repeat(200) { i -> repo.upsert(thread("a", i.toLong(), turn("a1", TurnStatus.STREAMING, answer = "x".repeat(i)))) }
        repo.upsert(thread("a", 999, turn("a1", answer = "final")))
        advanceUntilIdle()

        val reopened = repository()
        advanceUntilIdle()
        assertEquals("final", reopened.threads.value.single().turns.single().answer)
        assertTrue(folder.root.listFiles()!!.none { it.name.endsWith(".tmp") })
    }

    @Test
    fun `a deleted thread stays deleted even if a late write arrives`() = runTest {
        val repo = repository()
        repo.upsert(thread("a", 1, turn("a1", TurnStatus.STREAMING)))
        repo.upsert(thread("b", 2, turn("b1")))
        repo.delete("a")
        repo.upsert(thread("a", 3, turn("a1", TurnStatus.STOPPED)))
        advanceUntilIdle()

        assertEquals(listOf("b"), repo.threads.value.map { it.id })
        assertNull(repo.thread("a").first())
        val reopened = repository()
        advanceUntilIdle()
        assertEquals(listOf("b"), reopened.threads.value.map { it.id })
    }

    @Test
    fun `clear removes everything from memory and disk`() = runTest {
        val repo = repository()
        repo.upsert(thread("a", 1, turn("a1")))
        repo.clear()
        advanceUntilIdle()

        assertTrue(repo.threads.value.isEmpty())
        val reopened = repository()
        advanceUntilIdle()
        assertTrue(reopened.threads.value.isEmpty())
    }

    @Test
    fun `a failed save is retried without waiting for another change`() = runTest {
        val repo = repository()
        advanceUntilIdle()
        repo.upsert(thread("a", 100, turn("a1", TurnStatus.STREAMING)))
        advanceUntilIdle()

        folder.root.setWritable(false) // e.g. storage full or briefly unavailable
        repo.upsert(thread("a", 200, turn("a1", TurnStatus.COMPLETE)))
        runCurrent() // the save fails
        folder.root.setWritable(true) // storage is fine again; nothing else changes
        testScheduler.advanceTimeBy(60_000)
        advanceUntilIdle()

        val reopened = repository() // the process dies and restarts
        advanceUntilIdle()
        assertEquals(TurnStatus.COMPLETE, reopened.threads.value.single().turns.single().status)
    }

    @Test
    fun `a Brave answer is shown but never written, from its first save to its last`() = runTest {
        val repo = repository()
        repo.upsert(thread("b", 1, turn("b1", TurnStatus.STREAMING, answer = "Half", provider = Provider.BRAVE)))
        advanceUntilIdle()
        assertEquals(emptyMap<String, List<String>>(), storedTurnIds())

        // Another thread changing writes the whole library again.
        val exa = thread("e", 2, turn("e1", provider = Provider.EXA))
        repo.upsert(exa)
        val brave = thread("b", 3, turn("b1", answer = "Final", provider = Provider.BRAVE))
        repo.upsert(brave)
        advanceUntilIdle()

        assertEquals(mapOf("e" to listOf("e1")), storedTurnIds())
        assertFalse(file.readText().contains("b1"))
        assertEquals(listOf(brave, exa), repo.threads.value)
        assertEquals(brave, repo.thread("b").first())
    }

    @Test
    fun `a thread with Exa and Brave turns is stored with the Exa turn only`() = runTest {
        val repo = repository()
        val mixed = thread("m", 1, turn("e1", provider = Provider.EXA), turn("b1", provider = Provider.BRAVE))
        repo.upsert(mixed)
        advanceUntilIdle()

        assertEquals(mapOf("m" to listOf("e1")), storedTurnIds())
        assertEquals(listOf(mixed), repo.threads.value)
    }

    @Test
    fun `a thread with only Brave turns stays in memory and out of the file`() = runTest {
        val repo = repository()
        val exa = thread("e", 1, turn("e1", provider = Provider.EXA))
        val brave = thread("b", 2, turn("b1", provider = Provider.BRAVE), turn("b2", provider = Provider.BRAVE))
        repo.upsert(exa)
        repo.upsert(brave)
        advanceUntilIdle()

        assertEquals(mapOf("e" to listOf("e1")), storedTurnIds())
        assertEquals(listOf(brave, exa), repo.threads.value)
        assertEquals(brave, repo.thread("b").first())

        val reopened = repository()
        advanceUntilIdle()
        assertEquals(listOf(exa), reopened.threads.value)
    }

    @Test
    fun `a turn with no recorded provider is stored`() = runTest {
        val repo = repository()
        repo.upsert(thread("l", 1, turn("l1"), turn("b1", provider = Provider.BRAVE)))
        advanceUntilIdle()

        assertEquals(mapOf("l" to listOf("l1")), storedTurnIds())
    }

    @Test
    fun `turning Brave saving on stores the Brave answers already in memory`() = runTest {
        val repo = repository()
        val brave = thread("b", 1, turn("b1", provider = Provider.BRAVE))
        repo.upsert(brave)
        advanceUntilIdle()
        assertEquals(emptyMap<String, List<String>>(), storedTurnIds())

        settings.settings.value = AppSettings(unsavedProviders = emptySet())
        advanceUntilIdle()

        assertEquals(mapOf("b" to listOf("b1")), storedTurnIds())
        val reopened = repository()
        advanceUntilIdle()
        assertEquals(listOf(brave), reopened.threads.value)
    }

    @Test
    fun `turning Exa saving off removes its stored turns and keeps them in memory`() = runTest {
        val repo = repository()
        val exa = thread("e", 2, turn("e1", provider = Provider.EXA))
        val mixed = thread("m", 1, turn("l1"), turn("e2", provider = Provider.EXA))
        repo.upsert(exa)
        repo.upsert(mixed)
        advanceUntilIdle()
        assertEquals(mapOf("e" to listOf("e1"), "m" to listOf("l1", "e2")), storedTurnIds())

        settings.settings.value = AppSettings(unsavedProviders = setOf(Provider.BRAVE, Provider.EXA))
        advanceUntilIdle()

        assertEquals(mapOf("m" to listOf("l1")), storedTurnIds())
        assertEquals(listOf(exa, mixed), repo.threads.value)
    }

    /** Stores thread b, with a Brave Search turn, as when Brave Search answers were kept. */
    private suspend fun TestScope.storeBraveTurn(): SearchThread {
        val brave = thread("b", 1, turn("l1"), turn("b1", provider = Provider.BRAVE))
        repository(StoredSettings(AppSettings(unsavedProviders = emptySet()))).upsert(brave)
        advanceUntilIdle()
        return brave
    }

    @Test
    fun `until the settings are read a stored Brave turn stays in memory and in the file`() = runTest {
        val brave = storeBraveTurn()
        val stored = file.readBytes()
        // Not read yet: the defaults, which leave Brave Search answers out, are only a fallback.
        val reading = StoredSettings(loaded = false)
        val repo = repository(reading)
        advanceUntilIdle()
        repeat(5) { i ->
            repo.upsert(thread("e$i", 10L + i, turn("e$i", provider = Provider.EXA)))
            advanceUntilIdle()
        }
        repo.flush()

        assertEquals(brave, repo.threads.value.single { it.id == "b" })
        assertArrayEquals(stored, file.readBytes())

        // The stored settings keep Brave Search answers.
        reading.settings.value = AppSettings(unsavedProviders = emptySet())
        reading.loaded.value = true
        advanceUntilIdle()
        assertEquals(listOf("l1", "b1"), storedTurnIds().getValue("b"))
        assertEquals(6, storedTurnIds().size)
    }

    @Test
    fun `a stored Brave turn leaves the file once the settings are read with Brave off and stays in memory`() = runTest {
        val brave = storeBraveTurn()
        val reading = StoredSettings(loaded = false)
        val repo = repository(reading)
        advanceUntilIdle()
        assertEquals(mapOf("b" to listOf("l1", "b1")), storedTurnIds())

        // Brave was turned off and the process died before the next write.
        reading.loaded.value = true
        advanceUntilIdle()

        assertEquals(mapOf("b" to listOf("l1")), storedTurnIds())
        assertEquals(listOf(brave), repo.threads.value)
    }

    @Test
    fun `an unreadable store is never overwritten while a Brave answer is in memory`() = runTest {
        val saved = thread("saved", 1, turn("s", provider = Provider.EXA))
        repository().upsert(saved)
        advanceUntilIdle()
        val original = file.readBytes()
        var failing = true
        val ownSettings = StoredSettings()
        val repo = repositoryWithReadFailure(ownSettings) { failing }
        val brave = thread("b", 2, turn("b1", provider = Provider.BRAVE))

        repo.upsert(brave)
        ownSettings.settings.value = AppSettings(unsavedProviders = setOf(Provider.BRAVE, Provider.PARALLEL))
        repo.flush()
        testScheduler.advanceTimeBy(60_000) // the read is retried and still fails
        assertEquals(listOf(brave), repo.threads.value)
        assertArrayEquals(original, file.readBytes())
        assertEquals(listOf(file), folder.root.listFiles()!!.toList())

        failing = false
        repo.upsert(brave)
        advanceUntilIdle()
        assertEquals(listOf(brave, saved), repo.threads.value)
        assertEquals(mapOf("saved" to listOf("s")), storedTurnIds())
    }

    @Test
    fun `a retried save leaves out Brave turns`() = runTest {
        val repo = repository()
        advanceUntilIdle()
        repo.upsert(thread("m", 100, turn("e1", TurnStatus.STREAMING, provider = Provider.EXA)))
        advanceUntilIdle()

        folder.root.setWritable(false)
        repo.upsert(thread("m", 200, turn("e1", provider = Provider.EXA), turn("b1", provider = Provider.BRAVE)))
        runCurrent() // the save fails
        folder.root.setWritable(true)
        testScheduler.advanceTimeBy(60_000)
        advanceUntilIdle()

        assertEquals(mapOf("m" to listOf("e1")), storedTurnIds())
        val reopened = repository()
        advanceUntilIdle()
        assertEquals(listOf(TurnStatus.COMPLETE), reopened.threads.value.single().turns.map { it.status })
    }

    @Test
    fun `a save begun after a settings change returned uses the changed setting`() = runBlocking {
        val disk = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = PreferenceDataStoreFactory.create(scope = disk, produceFile = { File(folder.root, "settings.preferences_pb") })
            store.edit { it[SettingsRepositoryImpl.UNSAVED_PROVIDERS] = emptySet() } // Brave Search answers kept
            // The copy of the store into `settings` never runs: the published settings lag every change.
            val settings = SettingsRepositoryImpl(store, CoroutineScope(SupervisorJob() + Stalled()))
            val repo = ThreadRepositoryImpl(file, json, settings, disk, writeIntervalMs = 0)

            settings.update { AppSettings() } // Brave Search answers not kept: committed when update returns
            assertTrue(settings.settings.value.savesHistory(Provider.BRAVE))
            repo.upsert(thread("b", 1, turn("b1", provider = Provider.BRAVE)))
            repo.flush()

            assertFalse("a save begun after the change used the old setting", file.readText().contains("b1"))
        } finally {
            disk.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun `a save whose setting cannot be read waits for it instead of guessing`() = runTest {
        // Published: Brave Search answers kept. Stored: not kept.
        val lagging = StoredSettings(AppSettings(unsavedProviders = emptySet())).apply { stored = AppSettings() }
        val repo = repository(lagging)
        advanceUntilIdle()

        lagging.failingReads = 1
        repo.upsert(thread("b", 1, turn("b1", provider = Provider.BRAVE)))
        runCurrent() // the save cannot read the setting
        assertFalse("a save used a setting it could not read", file.exists() && file.readText().contains("b1"))

        testScheduler.advanceTimeBy(60_000) // the retry reads it
        advanceUntilIdle()
        assertEquals(emptyMap<String, List<String>>(), storedTurnIds())
    }

    private fun braveThread() = thread("b", 1, turn("b1", answer = "Brave answer", provider = Provider.BRAVE))

    @Test
    fun `a switch turned on and back off before the writer notices leaves no Brave answer on disk`() {
        val queue = Queue()
        val switch = StoredSettings()
        val repo = ThreadRepositoryImpl(file, json, switch, CoroutineScope(SupervisorJob() + queue), io = queue, writeIntervalMs = 0)
        queue.drain()

        runBlocking { repo.upsert(braveThread()) } // the writer is woken first
        switch.settings.value = AppSettings(unsavedProviders = emptySet()) // then the settings observer
        queue.next() // the writer saves under the setting committed now: Brave Search answers kept
        assertTrue(file.readText().contains("Brave answer"))
        switch.settings.value = AppSettings() // off again before the observer has run
        queue.drain()

        assertFalse("Brave remains on disk after the switch returned to off", file.readText().contains("Brave answer"))
    }

    @Test
    fun `a switch turned off and back on before the writer notices leaves the Brave answer on disk`() {
        val queue = Queue()
        val switch = StoredSettings(AppSettings(unsavedProviders = emptySet()))
        val repo = ThreadRepositoryImpl(file, json, switch, CoroutineScope(SupervisorJob() + queue), io = queue, writeIntervalMs = 0)
        queue.drain()

        runBlocking { repo.upsert(braveThread()) }
        switch.settings.value = AppSettings()
        queue.next() // saved without the Brave answer: not kept at that moment
        assertFalse(file.readText().contains("Brave answer"))
        switch.settings.value = AppSettings(unsavedProviders = emptySet())
        queue.drain()

        assertTrue("the kept Brave answer is missing after the switch returned to on", file.readText().contains("Brave answer"))
    }

    @Test
    fun `every committed change is saved even when the published settings never show it`() = runTest {
        val lagging = LaggingSettings(AppSettings())
        val repo = repository(lagging)
        repo.upsert(braveThread())
        advanceUntilIdle()
        assertFalse(file.readText().contains("Brave answer"))

        lagging.update { it.copy(unsavedProviders = emptySet()) }
        advanceUntilIdle()
        assertTrue("a committed change to keep Brave was not saved", file.readText().contains("Brave answer"))

        lagging.update { AppSettings() }
        advanceUntilIdle()
        assertFalse("a committed change back to off was not saved", file.readText().contains("Brave answer"))
    }

    private val tmp: File get() = File(folder.root, "${file.name}.tmp")

    @Test
    fun `an answer that arrives after saving was turned off is never written under the earlier setting`() = runTest {
        val policy = GatedSettings(AppSettings(unsavedProviders = emptySet()))
        val repo = repository(policy)
        advanceUntilIdle()
        var reads = 0
        var staged = false
        policy.afterRead = {
            when (++reads) {
                // A save has read "kept"; now saving is turned off and a new Brave answer arrives.
                1 -> {
                    launch {
                        policy.update { AppSettings() }
                        repo.upsert(braveThread())
                    }
                    yield()
                }
                2 -> staged = tmp.exists() && tmp.readText().contains("Brave answer")
            }
        }

        repo.upsert(thread("e", 1, turn("e1", provider = Provider.EXA)))
        advanceUntilIdle()

        assertFalse("an answer that arrived with saving off reached the temp file", staged)
        assertFalse(tmp.exists())
        assertFalse(file.readText().contains("Brave answer"))
    }

    @Test
    fun `once saving is turned back on, no snapshot built while it was off is written`() = runTest {
        val policy = GatedSettings(AppSettings(unsavedProviders = emptySet()))
        val repo = repository(policy)
        repo.upsert(braveThread())
        advanceUntilIdle()
        assertTrue(file.readText().contains("Brave answer"))
        var reads = 0
        var backOn = false
        var offWrittenAfterOn = false
        policy.afterRead = {
            // A snapshot without the answer staged once "on" has returned was built under "off".
            if (backOn && tmp.exists() && !tmp.readText().contains("Brave answer")) offWrittenAfterOn = true
            // The save under "off" has read it; saving is turned back on.
            if (++reads == 1) {
                launch {
                    policy.update { AppSettings(unsavedProviders = emptySet()) }
                    backOn = true
                }
                yield()
            }
        }

        policy.update { AppSettings() }
        advanceUntilIdle()

        assertTrue(backOn)
        assertFalse("a snapshot built while saving was off was written after it was turned back on", offWrittenAfterOn)
        assertTrue(file.readText().contains("Brave answer"))
    }

    @Test
    fun `a theme change waits for at most the one save under way, and memory changes never wait`() = runBlocking {
        val disk = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val encoding = CompletableDeferred<Unit>()
        val firstSave = CountDownLatch(1)
        val secondSave = CountDownLatch(1)
        val encodes = AtomicInteger()
        // The first and second saves are held while they encode this list.
        val sources = object : AbstractList<Source>() {
            override val size = 1
            override fun get(index: Int): Source {
                when (encodes.incrementAndGet()) {
                    1 -> {
                        encoding.complete(Unit)
                        firstSave.await(5, TimeUnit.SECONDS)
                    }
                    2 -> secondSave.await(5, TimeUnit.SECONDS)
                }
                return Source(url = "https://example.com/e1", title = "Source e1")
            }
        }
        try {
            val store = PreferenceDataStoreFactory.create(scope = disk, produceFile = { File(folder.root, "settings.preferences_pb") })
            val settings = SettingsRepositoryImpl(store, disk)
            val repo = ThreadRepositoryImpl(file, json, settings, disk, writeIntervalMs = 0)
            repo.upsert(thread("e", 1, turn("e1", provider = Provider.EXA).copy(sources = sources)))
            withTimeout(5_000) { encoding.await() }

            // Waits for the save under way: it is queued for the gate before the next save asks for it.
            val theme = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { settings.update { it.copy(theme = ThemeMode.DARK) } }
            assertNotNull("a memory change waited for a save", withTimeoutOrNull(5_000) { repo.upsert(thread("f", 2, turn("f1"))) })
            firstSave.countDown() // the next save, for the change just made, starts and is held in turn

            assertNotNull("the theme change waited for more than the save under way", withTimeoutOrNull(5_000) { theme.join() })
            assertEquals(ThemeMode.DARK, settings.committed().theme)
        } finally {
            firstSave.countDown()
            secondSave.countDown()
            disk.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun `a failed save leaves no temp file behind`() = runTest {
        val repo = repository()
        advanceUntilIdle()
        var first = true
        val sources = object : AbstractList<Source>() {
            override val size = 1
            override fun get(index: Int): Source {
                // A nonempty directory where the store goes makes the first save's rename fail.
                if (first) {
                    first = false
                    file.mkdirs()
                    File(file, "obstacle").writeText("x")
                }
                return Source(url = "https://example.com/e1", title = "Source e1")
            }
        }
        repo.upsert(thread("e", 1, turn("e1", provider = Provider.EXA).copy(sources = sources)))
        runCurrent() // the save fails

        try {
            assertFalse("a failed save left its temp file behind", tmp.exists())
        } finally {
            file.deleteRecursively() // the retry can succeed, so the writer goes idle
        }
    }

    /** Runs [block] with [directory]'s permissions set to [mode] until [block] calls `restore` or returns. */
    private inline fun <T> withDirectoryMode(directory: File, mode: String, block: (restore: () -> Unit) -> T): T {
        val original = Files.getPosixFilePermissions(directory.toPath())
        val restore = { Files.setPosixFilePermissions(directory.toPath(), original) }
        Files.setPosixFilePermissions(directory.toPath(), PosixFilePermissions.fromString(mode))
        try {
            return block { restore() }
        } finally {
            restore()
        }
    }

    @Test
    fun `a temp file that cannot be deleted at startup is deleted once storage recovers`() = runTest {
        file.writeText("""{"version":1,"threads":[]}""") // already what the settings call for
        tmp.writeText("Brave answer") // a process died while writing
        withDirectoryMode(folder.root, "r-xr-xr-x") { restore -> // readable, not writable
            repository()
            runCurrent()
            assertTrue("the deletion was expected to fail", tmp.exists())

            restore() // storage recovers; nothing else changes
            testScheduler.advanceTimeBy(120_000)
            advanceUntilIdle()
        }

        assertFalse("the writer went idle without deleting the temp file", tmp.exists())
    }

    @Test
    fun `recovery copies in a directory that could not be listed are deleted once it can be`() = runTest {
        val outer = File(folder.root, "outer").apply { mkdir() }
        val directory = File(outer, "store").apply { mkdir() }
        val store = File(directory, ThreadRepositoryImpl.FILE_NAME).apply { writeText("""{"version":1,"threads":[]}""") }
        val copy = File(directory, "threads.corrupt-7.json").apply { writeText("older conversation") }
        val dispatcher = StandardTestDispatcher(testScheduler)
        lateinit var repo: ThreadRepositoryImpl
        withDirectoryMode(outer, "---------") { restore -> // the store's directory cannot be reached
            repo = ThreadRepositoryImpl(store, json, settings, CoroutineScope(SupervisorJob() + dispatcher), io = dispatcher)
            runCurrent()
            assertFalse(repo.loaded.value)

            restore()
            testScheduler.advanceTimeBy(120_000)
            advanceUntilIdle()
        }
        assertTrue(repo.loaded.value)
        repo.upsert(thread("e", 1, turn("e1", provider = Provider.EXA)))
        advanceUntilIdle()

        assertTrue("the save after recovery did not reach the store", store.readText().contains("Answer e1"))
        assertFalse("a recovery copy survived its directory becoming reachable and a successful save", copy.exists())
    }
}
