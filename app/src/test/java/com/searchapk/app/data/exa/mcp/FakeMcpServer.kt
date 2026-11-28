package com.searchapk.app.data.exa.mcp

import android.app.Activity
import com.searchapk.app.core.AuthRepository
import com.searchapk.app.core.AuthState
import com.searchapk.app.core.Credential
import com.searchapk.app.core.Provider
import com.searchapk.app.core.Session
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Headers

/** The app's Json configuration (AppContainer). */
internal val testJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
}

/** One JSON-RPC message the fake server received. */
internal class Rpc(val method: String, val id: Long?, val params: JsonObject?, val headers: Headers, val path: String) {
    val toolName: String? get() = params?.get("name").asString
    val arguments: JsonObject? get() = params?.get("arguments").asObject
}

/**
 * Exa MCP server stand-in: answers `initialize`, the `notifications/initialized` and
 * `notifications/cancelled` notifications and `tools/list`
 * like the real server and scripts `tools/call` per tool. Replies are SSE (`event: message`)
 * like mcp.exa.ai, or plain JSON when [jsonReplies] is set.
 */
internal class FakeMcpServer : Closeable {
    private val server = MockWebServer().apply { start() }
    val received = CopyOnWriteArrayList<Rpc>()
    var jsonReplies = false
    var toolsList: String = McpFixtures.TOOLS_LIST_OAUTH_RESULT

    /** Tool list for a session opened with an explicit `?tools=` list (Discover). */
    var explicitToolsList: String = McpFixtures.TOOLS_LIST_ADVANCED_RESULT
    private var sessionCounter = 0

    /** Runs before the default handling; return a response to override it. */
    @Volatile var intercept: (Rpc) -> MockResponse? = { null }
    private val toolReplies = ConcurrentHashMap<String, ConcurrentLinkedDeque<(Rpc) -> MockResponse>>()

    val endpoint: String get() = server.url("/mcp").toString()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = testJson.parseToJsonElement(request.body?.utf8().orEmpty()).jsonObject
                val rpc = Rpc(
                    method = body["method"].asString.orEmpty(),
                    id = (body["id"] as? JsonPrimitive)?.content?.toLongOrNull(),
                    params = body["params"].asObject,
                    headers = request.headers,
                    path = request.target,
                )
                received += rpc
                return intercept(rpc) ?: reply(rpc)
            }
        }
    }

    /** Queues replies for [tool]; the last one repeats once the others are used. */
    fun onTool(tool: String, vararg replies: (Rpc) -> MockResponse) {
        toolReplies.getOrPut(tool) { ConcurrentLinkedDeque() }.addAll(replies)
    }

    fun calls(method: String) = received.filter { it.method == method }

    fun toolCalls(tool: String) = received.filter { it.method == "tools/call" && it.toolName == tool }

    private fun reply(rpc: Rpc): MockResponse = when (rpc.method) {
        "initialize" -> {
            val result = testJson.parseToJsonElement(
                McpFixtures.INITIALIZE_SSE_BODY.lineSequence().first { it.startsWith("data: ") }.removePrefix("data: "),
            ).jsonObject["result"].toString()
            sessionCounter++
            result(rpc, result).newBuilder().setHeader("Mcp-Session-Id", "session-$sessionCounter").build()
        }
        "notifications/initialized", "notifications/cancelled" -> MockResponse.Builder().code(202).build()
        "tools/list" -> result(rpc, if ("tools=" in rpc.path) explicitToolsList else toolsList)
        "tools/call" -> {
            val queue = toolReplies[rpc.toolName]
            val next = if (queue != null && queue.size > 1) queue.pollFirst() else queue?.peekFirst()
            next?.invoke(rpc) ?: MockResponse.Builder().code(500).body("no script for ${rpc.toolName}").build()
        }
        else -> MockResponse.Builder().code(400).body("unexpected method '${rpc.method}' at ${rpc.path}").build()
    }

    /** A JSON-RPC reply to [rpc] carrying [resultJson], preceded by [notifications] on SSE. */
    fun result(rpc: Rpc, resultJson: String, notifications: List<String> = emptyList()): MockResponse =
        message(rpc, """{"result":$resultJson,"jsonrpc":"2.0","id":${rpc.id}}""", notifications)

    fun error(rpc: Rpc, errorJson: String): MockResponse =
        message(rpc, """{"jsonrpc":"2.0","error":$errorJson,"id":${rpc.id}}""")

    private fun message(rpc: Rpc, message: String, notifications: List<String> = emptyList()): MockResponse =
        if (jsonReplies) {
            MockResponse.Builder().setHeader("Content-Type", "application/json").body(message).build()
        } else {
            val events = (notifications + message).joinToString("") { "event: message\ndata: $it\n\n" }
            MockResponse.Builder().setHeader("Content-Type", "text/event-stream").body(events).build()
        }

    override fun close() = server.close()
}

/**
 * Signed in with an Exa account, and with another provider's key that [switchTo] can make active;
 * a forced refresh of Exa's credential hands out the next token.
 */
internal class FakeAuth(private val tokens: List<String> = listOf("token-1", "token-2")) : AuthRepository {
    /** Replaces Exa's credential, to give the backend one of the wrong kind. */
    @Volatile var credential: Credential? = null
    @Volatile var active = Provider.EXA
        private set
    val forceRefreshes = mutableListOf<Boolean>()
    private var index = 0

    override val state: StateFlow<AuthState> = MutableStateFlow(AuthState.SignedIn(Session.Account(Provider.EXA, "Ada", "ada@example.com", null)))

    override suspend fun signInWithAccount(provider: Provider, activity: Activity): Session.Account = error("unused")

    override suspend fun signInWithApiKey(provider: Provider, key: String): Session.ApiKey = error("unused")

    override suspend fun switchTo(provider: Provider) {
        active = provider
    }

    override suspend fun signOut(provider: Provider) = Unit

    override suspend fun signOut() = Unit

    override suspend fun credential(forceRefresh: Boolean): Credential = credential(active, forceRefresh)

    override suspend fun credential(provider: Provider, forceRefresh: Boolean): Credential {
        if (provider != Provider.EXA) return Credential.ApiKey(provider, "other-key")
        forceRefreshes += forceRefresh
        credential?.let { return it }
        if (forceRefresh) index = (index + 1).coerceAtMost(tokens.lastIndex)
        return Credential.Bearer(Provider.EXA, tokens[index])
    }

    override suspend fun credential(rejected: Credential): Credential = credential(rejected.provider, forceRefresh = true)
}
