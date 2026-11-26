package com.searchapk.app.data.auth

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** RFC 7636 proof key (S256) plus the random `state` that binds a redirect to its request. */
internal data class Pkce(val verifier: String, val challenge: String) {
    companion object {
        private val random = SecureRandom()
        private val base64Url = Base64.getUrlEncoder().withoutPadding()

        /** A fresh verifier from 32 random bytes (43 base64url characters) and its S256 challenge. */
        fun generate(): Pkce {
            val verifier = randomToken(32)
            return Pkce(verifier, challengeFor(verifier))
        }

        /** `BASE64URL(SHA256(ASCII(verifier)))` without padding. */
        fun challengeFor(verifier: String): String =
            base64Url.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

        /** Unguessable base64url token of [bytes] random bytes. */
        fun randomToken(bytes: Int): String =
            base64Url.encodeToString(ByteArray(bytes).also(random::nextBytes))
    }
}
