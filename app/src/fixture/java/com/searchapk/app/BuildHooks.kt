package com.searchapk.app

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response

/**
 * Fixture build type: every request aimed at a provider host is sent to the local
 * fixture server instead. The Android emulator reaches the host machine at
 * 10.0.2.2; the port is the Gradle property `fixturePort` (default 8787).
 * Method, headers, query and body are preserved; requests to any other host
 * pass through untouched.
 */
object BuildHooks {
    private val base = BuildConfig.FIXTURE_BASE_URL.toHttpUrl()

    fun configure(builder: OkHttpClient.Builder) {
        builder.addInterceptor(FixtureInterceptor)
    }

    /**
     * Whether the app may use [url] when a provider's server names it. The fixture server names
     * plain-http URLs on its own origin (it stands in for the providers' sign-in servers), so
     * those are accepted here besides https.
     */
    fun isTrustedEndpoint(url: HttpUrl): Boolean =
        url.isHttps || (url.scheme == base.scheme && url.host == base.host && url.port == base.port)

    private object FixtureInterceptor : Interceptor {

        /** Provider host -> path prefix served by tools/fixture-server. */
        private val routePrefixes = mapOf(
            "api.exa.ai" to "/api",
            "mcp.exa.ai" to "/mcp-host",
            "auth.exa.ai" to "/auth",
            "api.parallel.ai" to "/parallel-api",
            "platform.parallel.ai" to "/parallel-auth",
            "api.search.brave.com" to "/brave-api",
        )

        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val prefix = routePrefixes[request.url.host] ?: return chain.proceed(request)

            val fixtureUrl = base.newBuilder()
                .encodedPath(prefix + request.url.encodedPath)
                .encodedQuery(request.url.encodedQuery)
                .build()

            // Host is derived from the new URL; keep authorization and body headers as-is.
            val redirected = request.newBuilder()
                .url(fixtureUrl)
                .removeHeader("Host")
                .build()
            return chain.proceed(redirected)
        }
    }
}
