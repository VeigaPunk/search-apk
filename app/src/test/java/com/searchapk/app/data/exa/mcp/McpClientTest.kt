package com.searchapk.app.data.exa.mcp

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** `notifications/cancelled` goes out only for a request that was sent and is still unanswered. */
class McpClientTest {
    private val server = FakeMcpServer()
    private val arguments = buildJsonObject { put("query", "lithium-ion battery degradation") }

    private fun client(http: OkHttpClient = OkHttpClient()) =
        McpClient(http, testJson, server.endpoint.toHttpUrl(), AccessTokens { "token-1" })

    @After
    fun tearDown() = server.close()

    @Test
    fun cancellingAfterTheReplyWasReadSendsNoNotice() = runBlocking {
        server.onTool(WEB_SEARCH, { server.result(it, McpFixtures.WEB_SEARCH_RESULT) })
        val caller = AtomicReference<Job>()
        val armed = AtomicBoolean(false)
        val http = OkHttpClient.Builder()
            .eventListener(object : EventListener() {
                // On the IO thread as the response closes, after its reply was read: the caller stops
                // while the finished call is handed back.
                override fun callEnd(call: Call) {
                    if (armed.get()) caller.get()?.cancel()
                }
            })
            .build()
        val client = client(http)
        client.tools() // opens the session

        armed.set(true)
        val job = launch(Dispatchers.Default, start = CoroutineStart.LAZY) { client.callTool(WEB_SEARCH, arguments) }
        caller.set(job)
        job.start()
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(1, server.toolCalls(WEB_SEARCH).size)
        delay(300)
        assertTrue(server.calls("notifications/cancelled").isEmpty())
    }

    @Test
    fun cancellingBeforeTheRequestIsSentSendsNoNotice() = runBlocking {
        server.onTool(WEB_SEARCH, { server.result(it, McpFixtures.WEB_SEARCH_RESULT) })
        val client = client()
        client.tools() // opens the session, so nothing suspends before the call would be sent

        val job = launch(Dispatchers.Default) {
            coroutineContext.job.cancel()
            client.callTool(WEB_SEARCH, arguments)
        }
        job.join()

        assertTrue(job.isCancelled)
        delay(300)
        assertTrue(server.toolCalls(WEB_SEARCH).isEmpty())
        assertTrue(server.calls("notifications/cancelled").isEmpty())
    }
}
