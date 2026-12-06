package com.searchapk.app.data.language

/** One language a text may be written in: a BCP-47 code and the detector's confidence, 0 to 1. */
data class LanguageCandidate(val code: String, val confidence: Float)

/** Tells which language a text is written in, on the device and without the network. */
fun interface LanguageDetector {
    /**
     * Languages [text] may be written in, most likely first; empty when the detector cannot
     * tell. May throw: callers treat a failure as "cannot tell".
     */
    suspend fun detect(text: String): List<LanguageCandidate>
}
