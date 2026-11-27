package com.searchapk.app.data.auth

import com.searchapk.app.core.SearchException
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Endpoints of the authorization server; metadata values win over the issuer-derived defaults.
 * The endpoint of the provider's [OAuthFlow] is always set; the other one only when the metadata names it.
 */
internal data class ServerMetadata(
    val authorizationEndpoint: String?,
    val deviceAuthorizationEndpoint: String?,
    val tokenEndpoint: String,
    val registrationEndpoint: String,
    val revocationEndpoint: String?,
)

/** A successful token endpoint response. [raw] keeps every field for profile extraction. */
internal data class TokenResponse(
    val accessToken: String,
    val refreshToken: String?,
    /** Seconds, when the server sent it. */
    val expiresIn: Long?,
    val raw: JsonObject,
)

/** A device authorization response (RFC 8628 §3.2). */
internal data class DeviceAuthorization(
    val deviceCode: String,
    val userCode: String,
    val verificationUri: String,
    /** [verificationUri] with the user code filled in, when the server offers one. */
    val verificationUriComplete: String?,
    /** Seconds until [deviceCode] expires. */
    val expiresIn: Long,
    /** Seconds to wait between token requests. */
    val interval: Long,
)

/** An OAuth error response (RFC 6749 §5.2) from a 4xx status. Never leaves the auth package. */
internal class OAuthProtocolException(
    val error: String,
    val description: String?,
    val status: Int,
) : Exception("$status $error${description?.let { ": $it" }.orEmpty()}")

/**
 * Talks to a provider's OAuth 2.1 authorization server as described by an [OAuthConfig]: discovery
 * (RFC 8414), dynamic client registration (RFC 7591), authorization code + PKCE, the device
 * authorization grant (RFC 8628), refresh and revocation (RFC 7009).
 *
 * Transport failures surface as [SearchException] (NETWORK, SERVER, RATE_LIMITED); OAuth error
 * bodies as [OAuthProtocolException] so the caller can decide what they mean for the session.
 *
 * A URL the server hands out is used only if [isTrustedEndpoint] accepts it: tokens and the PKCE
 * verifier are sent to these endpoints, and the token and revocation endpoints are stored with the session.
 */
internal class OAuthClient(
    private val http: OkHttpClient,
    private val json: Json,
    private val isTrustedEndpoint: (HttpUrl) -> Boolean,
) {
    private val noRedirects: OkHttpClient by lazy {
        http.newBuilder().followRedirects(false).followSslRedirects(false).build()
    }

    /** Revocation is best effort during sign-out, so it may not hold the user up for long. */
    private val revoker: OkHttpClient by lazy {
        http.newBuilder().callTimeout(5, TimeUnit.SECONDS).build()
    }

    /**
     * The server's metadata document; fields it omits or names an untrusted URL in (or an unusable
     * document) fall back to the provider's known paths. Without [OAuthConfig.discovery], the known
     * paths are used and no document is fetched.
     */
    suspend fun metadata(config: OAuthConfig): ServerMetadata {
        val base = config.issuer.trimEnd('/')
        val doc = if (!config.discovery) null else try {
            val result = http.send(Request.Builder().url("$base/.well-known/oauth-authorization-server").get().build())
            if (result.code in 200..299) json.parseToJsonElement(result.body).jsonObject else null
        } catch (e: IOException) {
            throw networkError(config, e)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
        val flow = config.flow
        return ServerMetadata(
            authorizationEndpoint = doc.trustedUrl("authorization_endpoint")
                ?: (flow as? OAuthFlow.AuthorizationCode)?.let { base + it.authorizationPath },
            deviceAuthorizationEndpoint = doc.trustedUrl("device_authorization_endpoint")
                ?: (flow as? OAuthFlow.DeviceCode)?.let { base + it.deviceAuthorizationPath },
            tokenEndpoint = doc.trustedUrl("token_endpoint") ?: base + config.tokenPath,
            registrationEndpoint = doc.trustedUrl("registration_endpoint") ?: base + config.registrationPath,
            revocationEndpoint = doc.trustedUrl("revocation_endpoint") ?: config.revocationPath?.let { base + it },
        )
    }

    /** Registers this app as a native public client for the provider's [OAuthFlow] and returns its `client_id`. */
    suspend fun register(config: OAuthConfig, registrationEndpoint: String): String {
        val body = when (val flow = config.flow) {
            is OAuthFlow.AuthorizationCode -> buildJsonObject {
                put("client_name", CLIENT_NAME)
                put("redirect_uris", JsonArray(listOf(JsonPrimitive(flow.redirectUri))))
                put("grant_types", grantTypes(config, "authorization_code"))
                put("response_types", JsonArray(listOf(JsonPrimitive("code"))))
                put("token_endpoint_auth_method", "none")
                put("scope", config.scope)
                put("application_type", "native")
            }
            is OAuthFlow.DeviceCode -> buildJsonObject {
                put("client_name", CLIENT_NAME)
                put("redirect_uris", JsonArray(listOf(JsonPrimitive(flow.registeredRedirectUri))))
                put("grant_types", grantTypes(config, DEVICE_CODE_GRANT))
                put("token_endpoint_auth_method", "none")
                put("application_type", "native")
            }
        }
        val request = Request.Builder()
            .url(registrationEndpoint)
            .header("Accept", "application/json")
            .post(body.toString().toRequestBody(JSON_MEDIA))
            .build()
        val response = execute(config, request)
        return response.string("client_id") ?: throw unexpectedResponse(config)
    }

    /** The authorization request URL (code flow, PKCE S256, the provider's scope and resource). */
    fun authorizeUrl(
        config: OAuthConfig,
        flow: OAuthFlow.AuthorizationCode,
        metadata: ServerMetadata,
        clientId: String,
        codeChallenge: String,
        state: String,
    ): HttpUrl =
        checkNotNull(metadata.authorizationEndpoint) { "metadata() sets the endpoint of the provider's flow" }
            .toHttpUrl().newBuilder()
            .addQueryParameter("response_type", "code")
            .addQueryParameter("client_id", clientId)
            .addQueryParameter("redirect_uri", flow.redirectUri)
            .addQueryParameter("scope", config.scope)
            .addQueryParameter("state", state)
            .addQueryParameter("code_challenge", codeChallenge)
            .addQueryParameter("code_challenge_method", "S256")
            .apply { config.resource?.let { addQueryParameter("resource", it) } }
            .build()

    /**
     * Whether the server accepts this authorization request. Exa answers a valid request with a
     * redirect to its sign-in page and renders an "Invalid authorization request" page (2xx/4xx)
     * when it does not know the client or its redirect URI.
     */
    suspend fun acceptsAuthorization(config: OAuthConfig, url: HttpUrl): Boolean {
        val result = try {
            noRedirects.send(Request.Builder().url(url).get().build())
        } catch (e: IOException) {
            throw networkError(config, e)
        }
        return when (result.code) {
            in 300..399 -> true
            in 500..599 -> throw serverError(config)
            else -> false
        }
    }

    /** Exchanges an authorization code for tokens; [redirectUri] is the one the authorization request carried. */
    suspend fun exchangeCode(
        config: OAuthConfig,
        tokenEndpoint: String,
        clientId: String,
        code: String,
        codeVerifier: String,
        redirectUri: String,
    ): TokenResponse =
        tokenRequest(
            config,
            tokenEndpoint,
            FormBody.Builder()
                .add("grant_type", "authorization_code")
                .add("code", code)
                .add("redirect_uri", redirectUri)
                .add("client_id", clientId)
                .add("code_verifier", codeVerifier)
                .apply { config.resource?.let { add("resource", it) } }
                .build(),
        )

    /**
     * Starts a device authorization (RFC 8628 §3.1) at [deviceAuthorizationEndpoint]. Parallel
     * accepts only a form body here. An untrusted `verification_uri` is an unexpected response; an
     * untrusted `verification_uri_complete` is dropped, so the user is sent to `verification_uri`.
     */
    suspend fun requestDeviceCode(config: OAuthConfig, deviceAuthorizationEndpoint: String, clientId: String): DeviceAuthorization {
        val form = FormBody.Builder()
            .add("client_id", clientId)
            .add("scope", config.scope)
            .apply { config.resource?.let { add("resource", it) } }
            .build()
        val request = Request.Builder()
            .url(deviceAuthorizationEndpoint)
            .header("Accept", "application/json")
            .post(form)
            .build()
        val body = execute(config, request)
        return DeviceAuthorization(
            deviceCode = body.string("device_code") ?: throw unexpectedResponse(config),
            userCode = body.string("user_code") ?: throw unexpectedResponse(config),
            // The app opens these pages in the browser: a scheme other than the trusted ones
            // (javascript:, intent:, file:) could launch another app or fail on the device.
            verificationUri = body.trustedUrl("verification_uri") ?: throw unexpectedResponse(config),
            verificationUriComplete = body.trustedUrl("verification_uri_complete"),
            expiresIn = body.long("expires_in")?.takeIf { it > 0 } ?: throw unexpectedResponse(config),
            // RFC 8628 §3.2: five seconds when the server does not say.
            interval = body.long("interval")?.takeIf { it > 0 } ?: 5,
        )
    }

    /**
     * One device access token request (RFC 8628 §3.4). Answers such as `authorization_pending` and
     * `slow_down` arrive as [OAuthProtocolException].
     */
    suspend fun pollDeviceToken(config: OAuthConfig, tokenEndpoint: String, clientId: String, deviceCode: String): TokenResponse =
        tokenRequest(
            config,
            tokenEndpoint,
            FormBody.Builder()
                .add("grant_type", DEVICE_CODE_GRANT)
                .add("device_code", deviceCode)
                .add("client_id", clientId)
                .apply { config.resource?.let { add("resource", it) } }
                .build(),
        )

    /** Uses a refresh token; the response may carry a rotated refresh token. */
    suspend fun refresh(config: OAuthConfig, tokenEndpoint: String, clientId: String, refreshToken: String): TokenResponse =
        tokenRequest(
            config,
            tokenEndpoint,
            FormBody.Builder()
                .add("grant_type", "refresh_token")
                .add("refresh_token", refreshToken)
                .add("client_id", clientId)
                .apply { config.resource?.let { add("resource", it) } }
                .build(),
        )

    /** Revokes [token]. Best effort: transport errors and a slow server (over 5 s) are ignored. */
    suspend fun revoke(revocationEndpoint: String, clientId: String, token: String, tokenTypeHint: String) {
        val form = FormBody.Builder()
            .add("token", token)
            .add("token_type_hint", tokenTypeHint)
            .add("client_id", clientId)
            .build()
        try {
            revoker.send(Request.Builder().url(revocationEndpoint).post(form).build())
        } catch (_: IOException) {
            // Signing out must not depend on the network; the token expires on its own.
        }
    }

    private suspend fun tokenRequest(config: OAuthConfig, tokenEndpoint: String, form: FormBody): TokenResponse {
        val request = Request.Builder()
            .url(tokenEndpoint)
            .header("Accept", "application/json")
            .post(form)
            .build()
        val body = execute(config, request)
        val accessToken = body.string("access_token") ?: throw unexpectedResponse(config)
        return TokenResponse(
            accessToken = accessToken,
            refreshToken = body.string("refresh_token"),
            expiresIn = body.long("expires_in"),
            raw = body,
        )
    }

    /** Sends [request] and returns its JSON object body, mapping every failure to the documented exceptions. */
    private suspend fun execute(config: OAuthConfig, request: Request): JsonObject {
        val result = try {
            http.send(request)
        } catch (e: IOException) {
            throw networkError(config, e)
        }
        val body = try {
            json.parseToJsonElement(result.body) as? JsonObject
        } catch (_: SerializationException) {
            null
        }
        return when (result.code) {
            in 200..299 -> body ?: throw unexpectedResponse(config)
            429 -> throw SearchException(SearchException.Kind.RATE_LIMITED, "Too many sign-in attempts. Wait a moment and try again.")
            in 400..499 -> throw OAuthProtocolException(
                error = body.string("error") ?: "http_${result.code}",
                description = body.string("error_description"),
                status = result.code,
            )
            else -> throw serverError(config)
        }
    }

    private fun JsonObject?.string(name: String): String? =
        (this?.get(name) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    /** A URL field, unless it is not a URL [isTrustedEndpoint] accepts. */
    private fun JsonObject?.trustedUrl(name: String): String? =
        string(name)?.takeIf { url -> url.toHttpUrlOrNull()?.let(isTrustedEndpoint) == true }

    /** A number, or a string holding one. */
    private fun JsonObject.long(name: String): Long? =
        (get(name) as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() }

    private fun grantTypes(config: OAuthConfig, grant: String) =
        JsonArray((if (config.refreshes) listOf(grant, "refresh_token") else listOf(grant)).map(::JsonPrimitive))

    private fun networkError(config: OAuthConfig, cause: IOException) = SearchException(
        SearchException.Kind.NETWORK,
        "Couldn't reach ${config.provider.label}. Check your connection and try again.",
        cause,
    )

    private fun serverError(config: OAuthConfig) = SearchException(
        SearchException.Kind.SERVER,
        "${config.provider.label}'s sign-in service is having trouble. Try again in a moment.",
    )

    private fun unexpectedResponse(config: OAuthConfig) = SearchException(
        SearchException.Kind.SERVER,
        "${config.provider.label}'s sign-in service sent an unexpected response. Try again.",
    )

    private companion object {
        val JSON_MEDIA = "application/json".toMediaType()
    }
}
