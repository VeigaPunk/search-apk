package com.searchapk.app.data.exa.mcp

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import mockwebserver3.MockResponse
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

    @Test
    fun aRepeatedToolsListCursorEndsThePaging() = runBlocking {
        val page = JsonObject(
            testJson.parseToJsonElement(McpFixtures.TOOLS_LIST_OAUTH_RESULT).jsonObject + ("nextCursor" to JsonPrimitive("page-2")),
        ).toString()
        server.intercept = { rpc -> if (rpc.method == "tools/list") server.result(rpc, page) else null }

        val tools = withContext(Dispatchers.Default) { withTimeout(5_000) { client().tools() } }

        assertTrue(WEB_SEARCH in tools)
        assertEquals(listOf(null, "page-2"), server.calls("tools/list").map { it.params?.get("cursor").asString })
    }

    @Test
    fun a401NamesTheRefusedTokenWhenAskingForTheNextOne() = runBlocking {
        server.intercept = { rpc ->
            if (rpc.headers["Authorization"] == "Bearer token-1") MockResponse.Builder().code(401).build() else null
        }
        val asked = CopyOnWriteArrayList<String?>()
        val client = McpClient(OkHttpClient(), testJson, server.endpoint.toHttpUrl(), AccessTokens { rejected ->
            asked += rejected
            if (rejected == null) "token-1" else "token-2"
        })

        client.tools()

        assertEquals(listOf(null, "token-1"), asked)
    }
}
