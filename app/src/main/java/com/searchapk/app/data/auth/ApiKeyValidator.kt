package com.searchapk.app.data.auth

import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchException
import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Checks a pasted API key with the cheapest authenticated read each provider offers, and rejects it
 * only on that provider's invalid-key answer. A redirect leaves the check unverified; other
 * answers are accepted because a valid key may not have access to the check's endpoint.
 *
 * - Exa: `GET /websets/v0/teams/me` ("Get team info"), no credits; 401/403 reject.
 * - Parallel: `GET /v1/monitors/stats` (monitor counts), no credits; 401 rejects.
 * - Brave Search: `GET /res/v1/web/search?q=…&count=1`, one query. Keys are plan-scoped, so an
 *   endpoint outside the key's plan refuses a valid key: only the `SUBSCRIPTION_TOKEN_INVALID`
 *   error code rejects.
 */
internal class ApiKeyValidator(
    private val http: OkHttpClient,
    private val json: Json,
    private val baseUrls: Map<Provider, String> = API_BASE_URLS,
) {
    suspend fun validate(provider: Provider, key: String) {
        if (key.any { it <= ' ' || it > '~' }) {
            throw SearchException(SearchException.Kind.UNAUTHORIZED, "That doesn't look like a valid ${provider.label} API key.")
        }
        val base = baseUrls.getValue(provider).trimEnd('/')
        val request = when (provider) {
            Provider.EXA -> Request.Builder().url("$base/websets/v0/teams/me").header("x-api-key", key)
            Provider.PARALLEL -> Request.Builder().url("$base/v1/monitors/stats").header("x-api-key", key)
            Provider.BRAVE -> Request.Builder().url("$base/res/v1/web/search?q=brave&count=1").header("X-Subscription-Token", key)
        }
            .header("Accept", "application/json")
            .get()
            .build()
        val result = try {
            http.send(request)
        } catch (e: IOException) {
            throw SearchException(
                SearchException.Kind.NETWORK,
                "Couldn't reach ${provider.label}. Check your connection and try again.",
                e,
            )
        }
        if (result.code in 300..399) {
            throw SearchException(SearchException.Kind.NETWORK, "${provider.label} redirected the key check. Try again later.")
        }
        rejection(provider, result)?.let { throw SearchException(SearchException.Kind.UNAUTHORIZED, it) }
    }

    /** The message for a refused key, or null when [result] does not say the key is invalid. */
    private fun rejection(provider: Provider, result: HttpResult): String? = when (provider) {
        Provider.EXA -> when (result.code) {
            401 -> "Exa didn't accept that API key. Check it at dashboard.exa.ai/api-keys."
            403 -> "This API key isn't allowed to use Exa's API. Check its team at dashboard.exa.ai."
            else -> null
        }
        Provider.PARALLEL ->
            if (result.code == 401) "Parallel didn't accept that API key. Check it at platform.parallel.ai." else null
        Provider.BRAVE ->
            if (braveErrorCode(result.body) == "SUBSCRIPTION_TOKEN_INVALID") {
                "Brave Search didn't accept that API key. Check it at api-dashboard.search.brave.com."
            } else {
                null
            }
    }

    /** `error.code` of a Brave `ErrorResponse` body, or null for any other body. */
    private fun braveErrorCode(body: String): String? = try {
        val error = (json.parseToJsonElement(body) as? JsonObject)?.get("error") as? JsonObject
        (error?.get("code") as? JsonPrimitive)?.contentOrNull
    } catch (_: IllegalArgumentException) {
        null
    }

    private companion object {
        val API_BASE_URLS = mapOf(
            Provider.EXA to "https://api.exa.ai",
            Provider.PARALLEL to "https://api.parallel.ai",
            Provider.BRAVE to "https://api.search.brave.com",
        )
    }
}

/** Masked form of [key] for display: never more than its last 4 characters, fewer for short keys. */
internal fun keyPreview(key: String): String = "••••" + key.takeLast(minOf(4, key.length / 4))
