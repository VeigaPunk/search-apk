package com.searchapk.app.data.exa.mcp

import android.util.Log
import com.searchapk.app.core.SearchException
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource

/**
 * Supplies the bearer token for one request; `null` sends none (keyless access, used only by the live
 * test). [rejected] is the token the server just refused with a 401, so it can be replaced.
 */
internal fun interface AccessTokens {
    suspend fun token(rejected: String?): String?
}

/** A tool from `tools/list`, with just enough of its input schema to adapt the arguments we send. */
internal class McpTool(val name: String, private val inputSchema: JsonObject?) {
    private val properties: JsonObject? get() = inputSchema?.get("properties").asObject

    fun accepts(argument: String): Boolean = properties?.containsKey(argument) == true

    /** The `enum` the schema declares for [argument], or null when it declares none. */
    fun allowedValues(argument: String): List<String>? =
        properties?.get(argument).asObject?.get("enum").asArray?.mapNotNull { it.asString }
}

/** A `tools/call` result: its text blocks joined, plus `structuredContent` and `_meta` when present. */
internal class ToolResult(
    val text: String,
    val structured: JsonObject?,
    val isError: Boolean,
    val meta: JsonObject?,
)

/**
 * Minimal MCP client for Exa's streamable-HTTP endpoint: JSON-RPC over POST, replies as
 * `application/json` or as an SSE stream (`data:` events, possibly several, with progress
 * notifications ahead of the reply).
 *
 * One session per access token: a different token (new sign-in or refresh) opens a new
 * session, an expired session is reopened once, and an HTTP 401 retries once with the token
 * that replaces the refused one. A request abandoned by its caller is reported to the server with
 * `notifications/cancelled`.
 */
internal class McpClient(
    http: OkHttpClient,
    private val json: Json,
    private val endpoint: HttpUrl,
    private val tokens: AccessTokens,
) {
    private val requestClient = http.newBuilder().readTimeout(60, TimeUnit.SECONDS).build()

    /** agent_run holds a call open for the server's call window and streams progress meanwhile. */
    private val longClient = http.newBuilder().readTimeout(5, TimeUnit.MINUTES).build()

    private val ids = AtomicLong()
    private val sessionLock = Mutex()
    private var session: McpSession? = null

    /** Runs `notifications/cancelled` after its caller is gone, so the notice never holds up the stop. */
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private class McpSession(val token: String?, val id: String?, val protocolVersion: String) {
        @Volatile var tools: Map<String, McpTool>? = null
    }

    private class Reply(val sessionId: String?, val message: JsonObject?)

    /** Raised for a non-2xx HTTP status; mapped to [SearchException] once retries are exhausted. */
    private class HttpStatusException(val code: Int, val detail: String?, val sessionExpired: Boolean) :
        Exception("HTTP $code")

    /** Tools the server offers to this token, fetched once per session. */
    suspend fun tools(): Map<String, McpTool> = withSession { session ->
        session.tools ?: listTools(session).also { session.tools = it }
    }

    /**
     * Calls [name]. A result flagged `isError` throws [SearchException]. With [onProgress], the call
     * carries a progress token and each `notifications/progress` message is passed on as it arrives.
     */
    suspend fun callTool(
        name: String,
        arguments: JsonObject,
        longRunning: Boolean = false,
        onProgress: ((String) -> Unit)? = null,
    ): ToolResult = withSession { session ->
        val params = buildJsonObject {
            put("name", name)
            put("arguments", arguments)
            if (onProgress != null) putJsonObject("_meta") { put("progressToken", "searchapk-${ids.incrementAndGet()}") }
        }
        val result = request(session, "tools/call", params, if (longRunning) longClient else requestClient, onProgress)
        toolResult(result).also { if (it.isError) throw McpErrors.tool(name, it) }
    }

    private suspend fun <T> withSession(block: suspend (McpSession) -> T): T {
        var rejected: String? = null
        var refreshed = false
        var reopened = false
        while (true) {
            val token = tokens.token(rejected)
            rejected = null
            try {
                return block(session(token))
            } catch (e: HttpStatusException) {
                when {
                    e.code == 401 && !refreshed -> {
                        refreshed = true
                        rejected = token
                        drop(token)
                    }
                    e.sessionExpired && !reopened -> {
                        reopened = true
                        drop(token)
                    }
                    else -> throw McpErrors.http(e.code, e.detail)
                }
            }
        }
    }

    private suspend fun session(token: String?): McpSession = sessionLock.withLock {
        session?.takeIf { it.token == token } ?: open(token).also { session = it }
    }

    private suspend fun drop(token: String?) = sessionLock.withLock {
        if (session?.token == token) session = null
    }

    private suspend fun open(token: String?): McpSession {
        val id = ids.incrementAndGet()
        val params = buildJsonObject {
            put("protocolVersion", PROTOCOL_VERSION)
            putJsonObject("capabilities") {}
            putJsonObject("clientInfo") {
                put("name", CLIENT_NAME)
                put("version", CLIENT_VERSION)
            }
        }
        val reply = post(requestClient, token, null, null, rpc(id, "initialize", params), id, null)
        val result = resultOf(reply.message)
        val session = McpSession(token, reply.sessionId, result["protocolVersion"].asString ?: PROTOCOL_VERSION)
        val initialized = buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", "notifications/initialized")
        }
        post(requestClient, token, session.id, session.protocolVersion, initialized, null, null)
        return session
    }

    private suspend fun listTools(session: McpSession): Map<String, McpTool> {
        val tools = LinkedHashMap<String, McpTool>()
        var cursor: String? = null
        val cursors = HashSet<String>()
        do {
            val params = cursor?.let { buildJsonObject { put("cursor", it) } }
            val result = request(session, "tools/list", params, requestClient, null)
            result["tools"].asArray?.forEach { element ->
                val tool = element.asObject ?: return@forEach
                val name = tool["name"].asString ?: return@forEach
                tools[name] = McpTool(name, tool["inputSchema"].asObject)
            }
            // A blank or already-seen cursor would page for ever; what has been listed so far is the list.
            cursor = result["nextCursor"].asString?.takeIf { it.isNotEmpty() && cursors.add(it) }
        } while (cursor != null)
        return tools
    }

    private suspend fun request(
        session: McpSession,
        method: String,
        params: JsonObject?,
        client: OkHttpClient,
        onProgress: ((String) -> Unit)?,
    ): JsonObject {
        val id = ids.incrementAndGet()
        val awaitingReply = AtomicBoolean(false)
        val reply = try {
            post(client, session.token, session.id, session.protocolVersion, rpc(id, method, params), id, onProgress, awaitingReply)
        } catch (e: CancellationException) {
            // Only a request that went out and is still unanswered: not one cancelled before it was
            // sent, nor one whose reply was read just as the caller stopped.
            if (awaitingReply.get()) notifyCancelled(session, id)
            throw e
        }
        return resultOf(reply.message)
    }

    /**
     * Tells the server that request [id] is abandoned. On Streamable HTTP a closed connection is not
     * a cancellation; `notifications/cancelled` is (MCP 2025-11-25, basic/utilities/cancellation).
     * Best effort: sent after the caller has stopped, bounded by [CANCEL_NOTICE_TIMEOUT_MS], and a
     * failure is only logged.
     */
    private fun notifyCancelled(session: McpSession, id: Long) {
        val notice = buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", "notifications/cancelled")
            putJsonObject("params") {
                put("requestId", id)
                put("reason", CANCEL_REASON)
            }
        }
        background.launch {
            try {
                withTimeout(CANCEL_NOTICE_TIMEOUT_MS) {
                    post(requestClient, session.token, session.id, session.protocolVersion, notice, null, null)
                }
            } catch (e: Exception) {
                // Only the type: the notice carried the access token.
                Log.w(TAG, "notifications/cancelled for request $id not delivered (${e.javaClass.name})")
            }
        }
    }

    private fun rpc(id: Long, method: String, params: JsonObject?) = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("method", method)
        if (params != null) put("params", params)
    }

    private fun resultOf(message: JsonObject?): JsonObject {
        val error = message?.get("error").asObject
        if (error != null) throw McpErrors.rpc(error["code"].asInt, error["message"].asString)
        return message?.get("result").asObject ?: throw McpErrors.unreadable()
    }

    private suspend fun post(
        client: OkHttpClient,
        token: String?,
        sessionId: String?,
        protocolVersion: String?,
        body: JsonObject,
        expectId: Long?,
        onProgress: ((String) -> Unit)?,
        awaitingReply: AtomicBoolean? = null,
    ): Reply {
        val request = Request.Builder()
            .url(endpoint)
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json, text/event-stream")
            .apply {
                if (token != null) header("Authorization", "Bearer $token")
                if (sessionId != null) header("Mcp-Session-Id", sessionId)
                if (protocolVersion != null) header("MCP-Protocol-Version", protocolVersion)
            }
            .build()
        return try {
            client.newCall(request).executeCancellable(awaitingReply) { response -> read(response, sessionId, expectId, onProgress) }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            throw McpErrors.network(e)
        }
    }

    /**
     * Runs the blocking call on IO; cancelling the caller cancels the call, which unblocks any read.
     * [awaitingReply] is set once the call executes and cleared when its response has been read or
     * the call failed on its own, so it stays set only for a call that our cancellation cut short.
     */
    private suspend fun <T> Call.executeCancellable(awaitingReply: AtomicBoolean?, read: (Response) -> T): T = coroutineScope {
        val call = this@executeCancellable
        val canceller = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            withContext(Dispatchers.IO) {
                awaitingReply?.set(true)
                try {
                    call.execute().use(read).also { awaitingReply?.set(false) }
                } catch (e: Throwable) {
                    if (!call.isCanceled()) awaitingReply?.set(false)
                    throw e
                }
            }
        } finally {
            canceller.cancel()
        }
    }

    private fun read(response: Response, sessionId: String?, expectId: Long?, onProgress: ((String) -> Unit)?): Reply {
        if (!response.isSuccessful) {
            val detail = errorDetail(response.peekBody(MAX_ERROR_BODY).string())
            val expired = sessionId != null &&
                (response.code == 404 || (response.code == 400 && detail?.contains("session", ignoreCase = true) == true))
            throw HttpStatusException(response.code, detail, expired)
        }
        val newSessionId = response.header("Mcp-Session-Id") ?: sessionId
        if (expectId == null) return Reply(newSessionId, null)
        val message = try {
            if (response.body.contentType()?.subtype == "event-stream") {
                readEvents(response.body.source(), expectId, onProgress)
            } else {
                match(json.parseToJsonElement(response.body.string()), expectId, onProgress)
            }
        } catch (e: SerializationException) {
            throw McpErrors.unreadable(e)
        } catch (e: IllegalArgumentException) {
            throw McpErrors.unreadable(e)
        }
        return Reply(newSessionId, message ?: throw McpErrors.endedEarly())
    }

    /** Reads SSE events until the reply to [expectId] arrives; null when the stream ends first. */
    private fun readEvents(source: BufferedSource, expectId: Long, onProgress: ((String) -> Unit)?): JsonObject? {
        val data = StringBuilder()
        while (true) {
            val line = source.readUtf8Line()
            if (line.isNullOrEmpty()) {
                if (data.isNotEmpty()) {
                    match(json.parseToJsonElement(data.toString()), expectId, onProgress)?.let { return it }
                    data.setLength(0)
                }
                if (line == null) return null
                continue
            }
            if (line.startsWith(':') || line.substringBefore(':') != "data") continue
            if (data.isNotEmpty()) data.append('\n')
            data.append(line.substringAfter(':', "").removePrefix(" "))
        }
    }

    /** The reply to [expectId] within [element] (a message or a batch); progress notifications go to [onProgress]. */
    private fun match(element: JsonElement, expectId: Long, onProgress: ((String) -> Unit)?): JsonObject? {
        val messages = element.asArray?.mapNotNull { it.asObject } ?: listOfNotNull(element.asObject)
        for (message in messages) {
            val id = message["id"] as? JsonPrimitive
            if (id != null && (id.longOrNull == expectId || id.contentOrNull == expectId.toString()) &&
                ("result" in message || "error" in message)
            ) {
                return message
            }
            if (message["method"].asString == "notifications/progress") {
                message["params"].asObject?.get("message").asString?.let { onProgress?.invoke(it) }
            }
        }
        return null
    }

    private fun errorDetail(body: String): String? {
        val parsed = runCatching { json.parseToJsonElement(body) }.getOrNull()
        return parsed.asObject?.get("error").asObject?.get("message").asString
            ?: parsed.asObject?.get("error").asString
            ?: body.takeIf { it.isNotBlank() && !body.trimStart().startsWith("<") }
    }

    private fun toolResult(result: JsonObject) = ToolResult(
        text = result["content"].asArray.orEmpty()
            .mapNotNull { block -> block.asObject?.takeIf { it["type"].asString == "text" }?.get("text").asString }
            .joinToString("\n"),
        structured = result["structuredContent"].asObject,
        isError = (result["isError"] as? JsonPrimitive)?.booleanOrNull == true,
        meta = result["_meta"].asObject,
    )

    private companion object {
        const val TAG = "McpClient"
        const val PROTOCOL_VERSION = "2025-11-25"
        const val CLIENT_NAME = "searchapk"
        val CLIENT_VERSION: String = com.searchapk.app.BuildConfig.VERSION_NAME
        const val MAX_ERROR_BODY = 16_384L
        const val CANCEL_NOTICE_TIMEOUT_MS = 10_000L
        const val CANCEL_REASON = "The user stopped the answer or it ran out of time."
        val JSON_MEDIA_TYPE = "application/json".toMediaType()
    }
}

internal val JsonElement?.asObject: JsonObject? get() = this as? JsonObject
internal val JsonElement?.asArray: JsonArray? get() = this as? JsonArray
internal val JsonElement?.asString: String? get() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
internal val JsonElement?.asInt: Int? get() = (this as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
