package com.searchapk.app.data.auth

import android.security.keystore.KeyPermanentlyInvalidatedException
import java.security.InvalidAlgorithmParameterException
import java.security.InvalidKeyException
import java.security.KeyStoreException
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KeystoreAuthStoreTest {

    private val iv = ByteArray(12) { (it + 1).toByte() }
    private val sealed = ByteArray(16 + 5) { (100 + it).toByte() }

    private fun record(version: Int = 1, ivLength: Int = 12, ivBytes: ByteArray = iv, rest: ByteArray = sealed) =
        byteArrayOf(version.toByte(), ivLength.toByte()) + ivBytes + rest

    @Test
    fun aWellFormedRecordSplitsIntoIvAndCiphertext() {
        val envelope = parseEnvelope(record())!!
        assertArrayEquals(iv, envelope.iv)
        assertArrayEquals(sealed, envelope.sealed)

        // A ciphertext may be empty; the tag may not.
        assertArrayEquals(ByteArray(16), parseEnvelope(record(rest = ByteArray(16)))!!.sealed)
    }

    @Test
    fun structurallyInvalidRecordsAreRejectedBeforeTheKeystore() {
        val invalid = mapOf(
            "empty" to ByteArray(0),
            "version only" to byteArrayOf(1),
            "unknown version" to record(version = 2),
            "IV length 0" to record(ivLength = 0, ivBytes = ByteArray(0), rest = ByteArray(40)),
            "IV length 1" to record(ivLength = 1, ivBytes = ByteArray(1), rest = ByteArray(40)),
            "IV length 16" to record(ivLength = 16, ivBytes = ByteArray(16), rest = ByteArray(40)),
            "negative IV length" to record(ivLength = -3, rest = ByteArray(40)),
            "truncated IV" to record().copyOf(2 + 7),
            "no room for the tag" to record(rest = ByteArray(15)),
        )
        invalid.forEach { (name, bytes) -> assertNull(name, parseEnvelope(bytes)) }
    }

    @Test
    fun onlyAnInvalidatedKeyOrABadTagIsPermanent() {
        assertEquals(DecryptFailure.KEY_INVALIDATED, decryptFailure(KeyPermanentlyInvalidatedException()))
        assertEquals(DecryptFailure.WRONG_KEY, decryptFailure(AEADBadTagException("Tag mismatch")))

        val passing = listOf(
            KeyStoreException("Keystore not initialized"),
            UnrecoverableKeyException("Failed to obtain information about key"),
            InvalidKeyException("Keystore operation failed"),
            InvalidAlgorithmParameterException("Unsupported IV length"),
            ProviderException("Keystore busy"),
            IllegalArgumentException("thrown by the provider"),
            IllegalStateException("Keystore locked"),
        )
        passing.forEach { assertEquals(it.javaClass.name, DecryptFailure.MAY_PASS, decryptFailure(it)) }
    }
}
