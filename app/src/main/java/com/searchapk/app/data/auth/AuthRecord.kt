package com.searchapk.app.data.auth

import com.searchapk.app.core.Provider
import kotlinx.serialization.Serializable

/**
 * Everything the auth layer persists, stored as one encrypted record (see [KeystoreAuthStore]).
 * At most one of [apiKey] and [tokens] is set, and it decides the signed-in provider. [clients]
 * survives sign-out so the app registers with each provider's authorization server only once
 * per install. At most one of [pending] and [device] is set: one sign-in attempt at a time.
 */
@Serializable
internal data class AuthRecord(
    val apiKey: StoredApiKey? = null,
    val tokens: StoredTokens? = null,
    val profile: Profile? = null,
    val clients: Map<Provider, RegisteredClient> = emptyMap(),
    val pending: PendingAuthorization? = null,
    val device: PendingDeviceAuthorization? = null,
)

/** A key the user pasted, already validated against [provider]'s API. */
@Serializable
internal data class StoredApiKey(
    val provider: Provider,
    val key: String,
)

/** OAuth tokens plus the endpoints and client they belong to, so refresh and revoke need no discovery. */
@Serializable
internal data class StoredTokens(
    val provider: Provider,
    val accessToken: String,
    val refreshToken: String?,
    /** Epoch millis; [Long.MAX_VALUE] when the server did not say. */
    val expiresAt: Long,
    val clientId: String,
    val tokenEndpoint: String,
    val revocationEndpoint: String?,
    /** The access token's lifetime the server gave, in millis; null when it did not say (or before this was stored). */
    val lifetimeMs: Long? = null,
)

/** Account details found in the token response; any of them may be missing. */
@Serializable
internal data class Profile(
    val displayName: String? = null,
    val email: String? = null,
    val avatarUrl: String? = null,
)

/** A dynamically registered public client, tied to the registration endpoint that issued it. */
@Serializable
internal data class RegisteredClient(
    val clientId: String,
    val registrationEndpoint: String,
)

/**
 * An authorization request waiting for its redirect. Persisted so a redirect that arrives after the
 * process was killed can still be exchanged for tokens at [provider]'s [tokenEndpoint], with the
 * [redirectUri] the request carried.
 */
@Serializable
internal data class PendingAuthorization(
    val provider: Provider,
    val redirectUri: String,
    val state: String,
    val codeVerifier: String,
    val clientId: String,
    val tokenEndpoint: String,
    val revocationEndpoint: String?,
    /** Epoch millis. */
    val createdAt: Long,
)

/**
 * A device authorization (RFC 8628) waiting for the user to approve [userCode] at [pageUrl].
 * Persisted so a process killed while the browser was in front can still collect an approval at
 * [provider]'s [tokenEndpoint] when the app starts again.
 */
@Serializable
internal data class PendingDeviceAuthorization(
    val provider: Provider,
    val deviceCode: String,
    val userCode: String,
    /** The page that shows the approval, with [userCode] filled in when the server offers that. */
    val pageUrl: String,
    val clientId: String,
    val tokenEndpoint: String,
    val revocationEndpoint: String?,
    /** Time to wait between token requests, in millis. */
    val intervalMs: Long,
    /** Epoch millis after which the device code is no longer valid. */
    val expiresAt: Long,
)

/** Synchronous persistence for [AuthRecord]; callers run it off the main thread. */
internal interface AuthStore {
    /** The stored record, or an empty one when nothing (readable) is stored. */
    fun load(): AuthRecord

    /** Replaces the stored record. Throws on I/O or crypto failure. */
    fun save(record: AuthRecord)
}
