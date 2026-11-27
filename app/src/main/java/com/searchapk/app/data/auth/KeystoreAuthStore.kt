package com.searchapk.app.data.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Log
import java.io.File
import java.nio.BufferUnderflowException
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
        // Only exception types are logged: a JSON decoding message quotes the decrypted input, tokens included.
        val error = try {
            // Never create the key here: the Keystore reports a key as missing on any lookup error
            // (AndroidKeyStoreSpi.engineContainsAlias), and a new key would replace the real one.
            val key = existingKey()
            if (key == null) {
                Log.w(TAG, "Auth record key not found, signed out for now")
                return AuthRecord()
            }
            return json.decodeFromString(AuthRecord.serializer(), decrypt(bytes, key).decodeToString())
        } catch (e: Exception) {
            e
        }
        if (isPermanentlyUnreadable(error)) {
            // The key was invalidated or replaced, or the record is damaged: unreadable for good.
            Log.w(TAG, "Discarding unreadable auth record (${error.javaClass.name})")
            file.delete()
        } else {
            // Possibly a passing Keystore failure: keep the record and try again next launch.
            Log.w(TAG, "Could not read auth record, signed out for now (${error.javaClass.name})")
        }
        return AuthRecord()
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

    private fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, existingKey() ?: newKey())
            updateAAD(AAD)
        }
        val iv = cipher.iv
        val sealed = cipher.doFinal(plain)
        return ByteBuffer.allocate(2 + iv.size + sealed.size)
            .put(FORMAT_VERSION)
            .put(iv.size.toByte())
            .put(iv)
            .put(sealed)
            .array()
    }

    private fun decrypt(bytes: ByteArray, key: SecretKey): ByteArray {
        val buffer = ByteBuffer.wrap(bytes)
        require(buffer.get() == FORMAT_VERSION) { "Unknown auth record format" }
        val iv = ByteArray(buffer.get().toInt()).also { buffer.get(it) }
        val sealed = ByteArray(buffer.remaining()).also { buffer.get(it) }
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            updateAAD(AAD)
        }
        return cipher.doFinal(sealed)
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

    private companion object {
        const val TAG = "KeystoreAuthStore"
        const val FILE_NAME = "auth.bin"
        const val KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "com.searchapk.app.auth.v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
        const val FORMAT_VERSION: Byte = 1
        val AAD = "searchapk-auth-record".encodeToByteArray()
    }
}

/**
 * Whether [error], thrown while decrypting or decoding the stored record, means it can never be
 * read: the key was invalidated, the key under the alias is not the one that sealed the record (it
 * fails the GCM tag check), or the bytes are not a record (unknown format, truncated, undecodable
 * JSON). Anything else, such as a Keystore that is busy, locked or failing for the moment
 * (including [java.security.UnrecoverableKeyException], which it also uses for passing errors), may pass.
 */
internal fun isPermanentlyUnreadable(error: Throwable): Boolean = when (error) {
    is KeyPermanentlyInvalidatedException, is AEADBadTagException -> true
    // IllegalArgumentException covers the format check and kotlinx.serialization's SerializationException.
    is BufferUnderflowException, is NegativeArraySizeException, is IllegalArgumentException -> true
    else -> false
}
