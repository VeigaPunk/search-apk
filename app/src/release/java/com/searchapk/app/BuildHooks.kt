package com.searchapk.app

import okhttp3.HttpUrl
import okhttp3.OkHttpClient

/** Release talks to the providers directly; no HTTP client changes. */
object BuildHooks {
    @Suppress("UNUSED_PARAMETER")
    fun configure(builder: OkHttpClient.Builder) = Unit

    /** Whether the app may use [url] when a provider's server names it (OAuth endpoints, the device sign-in page). */
    fun isTrustedEndpoint(url: HttpUrl): Boolean = url.isHttps
}
