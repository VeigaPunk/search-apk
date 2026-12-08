package com.searchapk.app.data.language

import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.languageid.LanguageIdentificationOptions
import com.google.mlkit.nl.languageid.LanguageIdentifier
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * ML Kit's language identification with the model bundled in the APK: it needs neither the
 * network nor Google Play Services. The client lives as long as the process.
 */
internal class MlKitLanguageDetector : LanguageDetector {
    private val client: LanguageIdentifier by lazy {
        LanguageIdentification.getClient(
            LanguageIdentificationOptions.Builder().setConfidenceThreshold(MIN_CONFIDENCE).build(),
        )
    }

    override suspend fun detect(text: String): List<LanguageCandidate> = suspendCancellableCoroutine { continuation ->
        client.identifyPossibleLanguages(text)
            .addOnSuccessListener(DIRECT) { found ->
                continuation.resume(
                    found.filter { it.languageTag != LanguageIdentifier.UNDETERMINED_LANGUAGE_TAG }
                        .sortedByDescending { it.confidence }
                        .map { LanguageCandidate(it.languageTag, it.confidence) },
                )
            }
            .addOnFailureListener(DIRECT) { continuation.resumeWithException(it) }
    }

    private companion object {
        /** Low enough to report every candidate worth weighing; the app applies its own thresholds. */
        const val MIN_CONFIDENCE = 0.01f

        /** Results are handed over on ML Kit's worker thread instead of the main thread. */
        val DIRECT = Executor { it.run() }
    }
}
