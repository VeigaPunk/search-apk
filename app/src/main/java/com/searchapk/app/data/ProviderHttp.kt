package com.searchapk.app.data

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.BufferedSource

/** The payload that ends a provider's event stream. */
private const val SSE_DONE = "[DONE]"

/**
 * Executes [request] on [Dispatchers.IO] and runs [handle] in a child coroutine, so cancelling the
 * caller cancels the OkHttp call (and the blocking body read) instead of waiting for the next
 * network chunk. A transport failure is thrown as what [networkFailure] makes of it.
 */
internal suspend fun <T> OkHttpClient.withResponse(
    request: Request,
    networkFailure: (IOException) -> Exception,
    handle: suspend (Response) -> T,
): T = coroutineScope {
    val call = newCall(request)
    val work = async(Dispatchers.IO) {
        try {
            call.execute().use { handle(it) }
        } catch (error: IOException) {
            currentCoroutineContext().ensureActive()
            throw networkFailure(error)
        }
    }
    try {
        work.await()
    } finally {
        call.cancel()
    }
}

/**
 * Minimal SSE reader: hands each event's `data:` payload to [onPayload] until the stream ends or
 * sends `[DONE]`. Comments and other fields are ignored; the providers repeat an event's type
 * inside its JSON.
 */
internal suspend fun BufferedSource.consumeSse(onPayload: suspend (String) -> Unit) {
    val data = StringBuilder()
    while (true) {
        currentCoroutineContext().ensureActive()
        val line = readUtf8Line()
        if (line.isNullOrEmpty()) {
            if (data.isNotEmpty()) {
                val payload = data.toString()
                data.setLength(0)
                if (payload == SSE_DONE) return
                onPayload(payload)
            }
            if (line == null) return
            continue
        }
        if (line.substringBefore(':') != "data") continue
        if (data.isNotEmpty()) data.append('\n')
        data.append(line.substringAfter(':', "").removePrefix(" "))
    }
}

/** [text] as a JSON object; null when it is not JSON or is another kind of value. */
internal fun Json.parseObject(text: String): JsonObject? =
    runCatching { parseToJsonElement(text) }.getOrNull() as? JsonObject

/** The string [name] holds; null when it is absent or not a string. */
internal fun JsonObject.string(name: String): String? =
    (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

/** Like [string], trimmed; null when nothing is left. */
internal fun JsonObject.nonBlank(name: String): String? =
    string(name)?.trim()?.takeIf { it.isNotEmpty() }
