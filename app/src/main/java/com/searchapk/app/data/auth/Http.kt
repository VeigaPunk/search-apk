package com.searchapk.app.data.auth

import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/** Status, body text and `Location` header of a finished exchange. */
internal class HttpResult(val code: Int, val body: String, val location: String?)

/**
 * Sends [request] and reads the whole (small) body off the main thread. Cancelling the caller
 * cancels the call. Throws [IOException] on transport failure.
 */
internal suspend fun OkHttpClient.send(request: Request): HttpResult = suspendCancellableCoroutine { cont ->
    val call = newCall(request)
    cont.invokeOnCancellation { call.cancel() }
    call.enqueue(
        object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val result = try {
                    response.use { HttpResult(it.code, it.body.string(), it.header("Location")) }
                } catch (e: Exception) {
                    cont.resumeWithException(e)
                    return
                }
                cont.resume(result)
            }
        },
    )
}
