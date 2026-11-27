package com.searchapk.app

import okhttp3.HttpUrl
import okhttp3.OkHttpClient

/**
 * Per-build-type hook for adjusting the shared HTTP client.
 *
 * Debug talks to the providers directly, so there is nothing to add here. The
 * fixture build type replaces this file with one that redirects the providers'
 * hosts to the local fixture server.
 */
object BuildHooks {
    @Suppress("UNUSED_PARAMETER")
    fun configure(builder: OkHttpClient.Builder) = Unit

    /** Whether the app may use [url] when a provider's server names it (OAuth endpoints, the device sign-in page). */
    fun isTrustedEndpoint(url: HttpUrl): Boolean = url.isHttps
}
