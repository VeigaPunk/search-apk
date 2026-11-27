package com.searchapk.app

import okhttp3.OkHttpClient

/** Release talks to the providers directly; no HTTP client changes. */
object BuildHooks {
    @Suppress("UNUSED_PARAMETER")
    fun configure(builder: OkHttpClient.Builder) = Unit
}
