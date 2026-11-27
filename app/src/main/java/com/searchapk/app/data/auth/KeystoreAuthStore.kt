package com.searchapk.app.data.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.json.Json

/**
 * [AuthStore] that encrypts the whole record with an AES-256-GCM key held in the Android Keystore
 * (the key never leaves secure hardware where available) and writes it atomically to
 * `noBackupFilesDir`, so it is neither readable by other apps nor copied into backups.
 *
 * File layout: `[version: 1 byte][iv length: 1 byte][iv][ciphertext + tag]`.
 */
internal class KeystoreAuthStore(context: Context, private val json: Json) : AuthStore {

    private val file = AtomicFile(File(context.noBackupFilesDir, FILE_NAME))

    override fun load(): AuthRecord {
        val bytes = try {
            file.readFully()
        } catch (_: java.io.FileNotFoundException) {
            return AuthRecord()
        }
        val envelope = parseEnvelope(bytes) ?: return discard("not a version-$FORMAT_VERSION record")
        // Only exception types are logged: a JSON decoding message quotes the decrypted input, tokens included.
        val plain = try {
            // Never create the key here: the Keystore reports a key as missing on any lookup error
            // (AndroidKeyStoreSpi.engineContainsAlias), and a new key would replace the real one.
            val key = existingKey()
            if (key == null) {
                Log.w(TAG, "Auth record key not found, signed out for now")
                return AuthRecord()
            }
            decrypt(envelope, key)
        } catch (e: Exception) {
            when (decryptFailure(e)) {
                DecryptFailure.KEY_INVALIDATED -> {
                    deleteKey()
                    return discard(e.javaClass.name)
                }
                DecryptFailure.WRONG_KEY -> return discard(e.javaClass.name)
                DecryptFailure.MAY_PASS -> {
                    // Keep the record and the key, and try again next launch.
                    Log.w(TAG, "Could not read auth record, signed out for now (${e.javaClass.name})")
                    return AuthRecord()
                }
            }
        }
        return try {
            json.decodeFromString(AuthRecord.serializer(), plain.decodeToString())
        } catch (e: IllegalArgumentException) {
            // kotlinx.serialization's SerializationException: the decrypted bytes are not a record.
            discard(e.javaClass.name)
        }
    }

    override fun save(record: AuthRecord) {
        val payload = encrypt(json.encodeToString(AuthRecord.serializer(), record).encodeToByteArray())
        val out = file.startWrite()
        try {
            out.write(payload)
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    /** Deletes a record that can never be read, and starts signed out. */
    private fun discard(reason: String): AuthRecord {
        Log.w(TAG, "Discarding unreadable auth record ($reason)")
        file.delete()
        return AuthRecord()
    }

    private fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, existingKey() ?: newKey())
            updateAAD(AAD)
        }
        val iv = cipher.iv
        // Never write a record that parseEnvelope would reject.
        check(iv.size == GCM_IV_BYTES) { "Unexpected GCM IV length ${iv.size}" }
        val sealed = cipher.doFinal(plain)
        return ByteBuffer.allocate(2 + iv.size + sealed.size)
            .put(FORMAT_VERSION)
            .put(iv.size.toByte())
            .put(iv)
            .put(sealed)
            .array()
    }

    private fun decrypt(envelope: SealedRecord, key: SecretKey): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BYTES * 8, envelope.iv))
            updateAAD(AAD)
        }
        return cipher.doFinal(envelope.sealed)
    }

    private fun existingKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        return (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
    }

    private fun newKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    /** Removes a key the Keystore reported permanently invalidated, so the next save creates a new one. */
    private fun deleteKey() {
        try {
            KeyStore.getInstance(KEYSTORE).apply { load(null) }.deleteEntry(KEY_ALIAS)
        } catch (e: Exception) {
            Log.w(TAG, "Could not delete the invalidated auth key (${e.javaClass.name})")
        }
    }

    private companion object {
        const val TAG = "KeystoreAuthStore"
        const val FILE_NAME = "auth.bin"
        const val KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "com.searchapk.app.auth.v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        val AAD = "searchapk-auth-record".encodeToByteArray()
    }
}

private const val FORMAT_VERSION: Byte = 1
private const val GCM_IV_BYTES = 12
private const val GCM_TAG_BYTES = 16

/** A stored record split per the file layout: its GCM IV, and the ciphertext with the tag at its end. */
internal class SealedRecord(val iv: ByteArray, val sealed: ByteArray)

/**
 * Splits [bytes] per the file layout, or returns null when they cannot be a version-1 record: another
 * version, an IV other than the 12 bytes GCM uses here, or too short to hold the 16-byte tag. Checked
 * before the Keystore sees the bytes, so a damaged file is discarded instead of failing in the provider.
 */
internal fun parseEnvelope(bytes: ByteArray): SealedRecord? {
    val ivEnd = 2 + GCM_IV_BYTES
    if (bytes.size < ivEnd + GCM_TAG_BYTES || bytes[0] != FORMAT_VERSION || bytes[1].toInt() != GCM_IV_BYTES) return null
    return SealedRecord(bytes.copyOfRange(2, ivEnd), bytes.copyOfRange(ivEnd, bytes.size))
}

/** What a failure to decrypt a well-formed record means for the record and its key. */
internal enum class DecryptFailure {
    /** The Keystore reported the key permanently invalidated: drop the record and the key. */
    KEY_INVALIDATED,

    /** The key under the alias did not seal this record (GCM tag mismatch): drop the record, keep the key. */
    WRONG_KEY,

    /**
     * Anything else may pass: a Keystore that is busy, locked or failing for the moment, including
     * [java.security.UnrecoverableKeyException], which it also uses for passing errors. Keep both.
     */
    MAY_PASS,
}

internal fun decryptFailure(error: Throwable): DecryptFailure = when (error) {
    is KeyPermanentlyInvalidatedException -> DecryptFailure.KEY_INVALIDATED
    is AEADBadTagException -> DecryptFailure.WRONG_KEY
    else -> DecryptFailure.MAY_PASS
}
