package com.searchapk.app.data.auth

import android.security.keystore.KeyPermanentlyInvalidatedException
import java.io.IOException
import java.nio.ByteBuffer
import java.security.InvalidKeyException
import java.security.KeyStoreException
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import kotlinx.serialization.json.Json
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeystoreAuthStoreTest {

    private fun thrownBy(block: () -> Unit): Throwable = runCatching(block).exceptionOrNull()!!

    @Test
    fun aRecordThatCanNeverBeReadIsPermanentlyUnreadable() {
        val permanent = listOf(
            KeyPermanentlyInvalidatedException(),
            AEADBadTagException("Tag mismatch"),
            // Empty or truncated file.
            thrownBy { ByteBuffer.wrap(ByteArray(0)).get() },
            thrownBy { ByteBuffer.wrap(ByteArray(2)).get(ByteArray(12)) },
            // Negative IV length byte.
            thrownBy { ByteArray((-3).toByte().toInt()) },
            // Unknown format version.
            thrownBy { require(false) { "Unknown auth record format" } },
            // Decrypted bytes that are not a record.
            thrownBy { Json.decodeFromString(AuthRecord.serializer(), "{\"apiKey\":") },
        )
        permanent.forEach { assertTrue(it.javaClass.name, isPermanentlyUnreadable(it)) }
    }

    @Test
    fun aKeystoreFailureThatMayPassKeepsTheRecord() {
        val passing = listOf(
            KeyStoreException("Keystore not initialized"),
            UnrecoverableKeyException("Failed to obtain information about key"),
            InvalidKeyException("Keystore operation failed"),
            ProviderException("Keystore busy"),
            IllegalStateException("Keystore locked"),
            IOException("read failed"),
        )
        passing.forEach { assertFalse(it.javaClass.name, isPermanentlyUnreadable(it)) }
    }
}
