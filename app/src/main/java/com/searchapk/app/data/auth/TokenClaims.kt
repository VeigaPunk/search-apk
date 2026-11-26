package com.searchapk.app.data.auth

import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Reads account details from what a token response actually carries: an `id_token`, a JWT-shaped
 * access token (payload decoded without verification, for display only), and any `name` /
 * `email` / `picture` fields on the response itself or a nested `user` object. Opaque tokens and
 * missing claims simply yield nulls.
 */
internal object TokenClaims {

    fun profile(json: Json, response: TokenResponse): Profile {
        val sources = listOfNotNull(
            response.raw.string("id_token")?.let { jwtPayload(json, it) },
            jwtPayload(json, response.accessToken),
            response.raw,
            response.raw["user"] as? JsonObject,
        )
        return Profile(
            displayName = sources.firstNotNullOfOrNull { it.displayName() },
            email = sources.firstNotNullOfOrNull { claims -> claims.string("email")?.takeIf { '@' in it } },
            avatarUrl = sources.firstNotNullOfOrNull { claims ->
                listOf("picture", "avatar_url", "image").firstNotNullOfOrNull { claims.string(it) }
                    ?.takeIf { it.startsWith("https://") }
            },
        )
    }

    /** The decoded payload of a compact JWS, or null for anything that is not one. */
    fun jwtPayload(json: Json, token: String): JsonObject? {
        val parts = token.split('.')
        if (parts.size != 3) return null
        return try {
            json.parseToJsonElement(Base64.getUrlDecoder().decode(parts[1]).decodeToString()) as? JsonObject
        } catch (_: Exception) {
            null
        }
    }

    private fun JsonObject.displayName(): String? {
        string("name")?.let { return it }
        val given = listOfNotNull(string("given_name"), string("family_name")).joinToString(" ")
        if (given.isNotEmpty()) return given
        return listOf("nickname", "preferred_username").firstNotNullOfOrNull { key -> string(key)?.takeIf { '@' !in it } }
    }

    private fun JsonObject.string(name: String): String? =
        (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
}
