package com.searchapk.app.data.auth

import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.Request
import okio.BufferedSink
import org.junit.Test

class HttpTest {
    @Test
    fun cancellationReleasesConnectionWhileResponseBodyIsStalled() = runBlocking {
        MockWebServer().use { server ->
            val finishBody = CountDownLatch(1)
            server.enqueue(MockResponse.Builder().body(object : MockResponseBody {
                override val contentLength = 2L
                override fun writeTo(sink: BufferedSink) {
                    sink.writeByte(1).flush()
                    finishBody.await()
                    sink.writeByte(2)
                }
            }).build())
            server.start()
            val reading = CompletableDeferred<Unit>()
            val released = CompletableDeferred<Unit>()
            val http = testHttp.newBuilder().eventListener(object : EventListener() {
                override fun responseBodyStart(call: Call) { reading.complete(Unit) }
                override fun connectionReleased(call: Call, connection: Connection) { released.complete(Unit) }
            }).build()
            val request = Request.Builder().url(server.url("/token")).build()
            val sender = launch { http.send(request) }
            try {
                withTimeout(5_000) {
                    reading.await()
                    sender.cancel()
                    released.await()
                    sender.join()
                }
            } finally {
                finishBody.countDown()
            }
        }
    }
}
