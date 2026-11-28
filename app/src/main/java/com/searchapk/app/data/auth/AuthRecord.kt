package com.searchapk.app.data.auth

import com.searchapk.app.core.Provider
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonTransformingSerializer

/**
 * Everything the auth layer persists, stored as one encrypted record (see [KeystoreAuthStore]).
 * [sessions] holds one session per signed-in provider; [active] names the one new requests go to.
 * [clients] survives sign-out so the app registers with each provider's authorization server only
 * once per install. At most one of [pending] and [device] is set: one sign-in attempt at a time.
 */
@Serializable
internal data class AuthRecord(
    val sessions: Map<Provider, StoredSession> = emptyMap(),
    val active: Provider? = null,
    val clients: Map<Provider, RegisteredClient> = emptyMap(),
    val pending: PendingAuthorization? = null,
    val device: PendingDeviceAuthorization? = null,
) {
    /** [active], or the first signed-in provider in [Provider] order should it name none; null when signed out. */
    fun activeProvider(): Provider? = active?.takeIf { it in sessions } ?: Provider.entries.firstOrNull { it in sessions }

    /** [session] replaces any earlier session of its provider, which becomes active. */
    fun signedIn(session: StoredSession): AuthRecord =
        copy(sessions = sessions + (session.provider to session), active = session.provider)

    /** Without [provider]'s session; when it was active, the first one left in [Provider] order becomes active. */
    fun signedOut(provider: Provider): AuthRecord {
        val left = sessions - provider
        return copy(sessions = left, active = active?.takeIf { it in left } ?: Provider.entries.firstOrNull { it in left })
    }
}

/** One provider's session: exactly one of [apiKey] and [tokens]; [profile] goes with [tokens]. */
@Serializable
internal data class StoredSession(
    val apiKey: StoredApiKey? = null,
    val tokens: StoredTokens? = null,
    val profile: Profile? = null,
) {
    val provider: Provider
        get() = apiKey?.provider ?: tokens?.provider ?: error("a stored session holds a key or tokens")
}

/**
 * Reads an [AuthRecord] written by any version. Up to 0.4.0 the record held one session at its
 * top level (`apiKey` or `tokens`, with `profile`): it becomes the only session, and the active one,
 * unless the record also holds `sessions`, which then win even when empty.
 *
 * A provider this version does not know (a later version may add one) is left out wherever it
 * appears, with its session, client or sign-in attempt, instead of making the whole record
 * unreadable; an unknown active provider gives way as in [AuthRecord.activeProvider]. A session
 * filed under a provider other than its own is left out too, and so is one that holds both a key
 * and tokens, or neither: the other sessions still load.
 */
internal object AuthRecordSerializer : JsonTransformingSerializer<AuthRecord>(AuthRecord.serializer()) {
    private val singleSessionFields = setOf("apiKey", "tokens", "profile")

    /** The provider names this version reads. */
    private val knownProviders: Set<String> = Provider.serializer().descriptor.elementNames.toSet()

    override fun transformDeserialize(element: JsonElement): JsonElement =
        if (element is JsonObject) knownOnly(withSessions(element)) else element

    /** [record] with a 0.4.0 top-level session moved into `sessions`. */
    private fun withSessions(record: JsonObject): JsonObject {
        if (singleSessionFields.none { it in record }) return record
        val rest = record - singleSessionFields
        if ("sessions" in record) return JsonObject(rest)
        val provider = listOf("apiKey", "tokens").firstNotNullOfOrNull { (record[it] as? JsonObject)?.get("provider") as? JsonPrimitive }
            ?: return JsonObject(rest)
        val session = JsonObject(record.filterKeys { it in singleSessionFields })
        return JsonObject(rest + mapOf("sessions" to JsonObject(mapOf(provider.content to session)), "active" to provider))
    }

    /** [record] without whatever names a provider this version does not know, or a session under another provider. */
    private fun knownOnly(record: JsonObject): JsonObject = JsonObject(
        record.filter { (name, value) ->
            when (name) {
                "active" -> value.providerName() in knownProviders
                "pending", "device" -> (value as? JsonObject)?.get("provider").providerName() in knownProviders
                else -> true
            }
        }.mapValues { (name, value) ->
            when (name) {
                "sessions" -> value.filterEntries { provider, session -> provider in knownProviders && session.credentialProviders() == listOf(provider) }
                "clients" -> value.filterEntries { provider, _ -> provider in knownProviders }
                else -> value
            }
        },
    )

    /** The provider each credential (key or tokens) of a stored session names; a valid session has exactly one. */
    private fun JsonElement.credentialProviders(): List<String?> =
        listOf("apiKey", "tokens").mapNotNull { (this as? JsonObject)?.get(it)?.takeUnless { credential -> credential is JsonNull } }
            .map { (it as? JsonObject)?.get("provider").providerName() }

    private fun JsonElement?.providerName(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonElement.filterEntries(keep: (String, JsonElement) -> Boolean): JsonElement =
        if (this is JsonObject) JsonObject(filter { (key, value) -> keep(key, value) }) else this
}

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
