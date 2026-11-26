package com.searchapk.app

import okhttp3.OkHttpClient

/**
 * Per-build-type hook for adjusting the shared HTTP client.
 *
 * Debug talks to Exa directly, so there is nothing to add here. The fixture
 * build type replaces this file with one that redirects Exa's hosts to the
 * local fixture server.
 */
object BuildHooks {
    @Suppress("UNUSED_PARAMETER")
    fun configure(builder: OkHttpClient.Builder) = Unit
}
