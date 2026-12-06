package com.searchapk.app.data.language

import kotlinx.coroutines.CancellationException

/** What the app makes of a text after applying its own confidence rules to a detector's candidates. */
internal data class Reading(
    /** Primary subtag of the language the text is clearly written in; null when it is too short or ambiguous to say. */
    val language: String?,
    /** Primary subtags of the languages the text may be written in, most likely first; also filled when [language] is null. */
    val plausible: List<String>,
)

/**
 * Decides when a [LanguageDetector]'s answer is sure enough to act on. A detector that throws,
 * or has nothing to say, reads as "cannot tell": it never fails the caller.
 */
internal class LanguageReader(private val detector: LanguageDetector) {

    /**
     * The language of a user's question, when it reads as a sentence (see [Languages.outline]).
     * A bare name or a string of keywords never has one, however sure the detector sounds: it
     * scores "giorgia meloni" 0.97 Italian and "machu picchu peru" 0.93 Corsican.
     *
     * A sentence is read twice when it holds names or borrowed terms: whole, and without them.
     * Names pull the whole reading towards their own language ("Quem é Taylor Swift?" is 0.87
     * English), so the reading without them decides when the two disagree.
     */
    suspend fun question(text: String): Reading {
        val prose = Languages.prose(text)
        val outline = Languages.outline(prose)
        val whole = score(prose)
        if (!outline.sentence) return Reading(language = null, plausible = whole.plausible)
        if (outline.skeleton == prose) {
            return Reading(whole.language.takeIf { whole.confidence >= QUESTION_CONFIDENCE }, whole.plausible)
        }
        val skeleton = score(outline.skeleton)
        val agreed = whole.language != null && skeleton.language != null && Languages.same(whole.language, skeleton.language)
        val language = when {
            skeleton.confidence >= SKELETON_CONFIDENCE -> skeleton.language
            agreed && (whole.confidence + skeleton.confidence) / 2 >= AGREED_CONFIDENCE -> whole.language
            else -> null
        }
        return Reading(language, (skeleton.plausible + whole.plausible).distinct())
    }

    /**
     * The language [prose] (see [Languages.prose]) is clearly written in when that is none of
     * [accepted]; null when it is one of them, a relative of one, or cannot be told.
     */
    suspend fun outside(prose: String, accepted: Set<String>): String? {
        if (prose.count(Char::isLetter) < ANSWER_MIN_LETTERS) return null
        val scores = score(prose)
        val found = scores.top?.takeIf { scores.relatives >= ANSWER_CONFIDENCE } ?: return null
        return found.takeUnless { accepted.any { language -> Languages.same(language, found) } }
    }

    private suspend fun score(prose: String): Scores {
        if (prose.none(Char::isLetter)) return NOTHING
        val detected = try {
            detector.detect(prose)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return NOTHING
        } catch (_: LinkageError) {
            // The detector's native library is missing or does not load on this device.
            return NOTHING
        }
        val romanised = detected.firstOrNull()?.code?.endsWith(ROMANISED, ignoreCase = true) == true
        return Scores(detected.mapNotNull { candidate -> Languages.primary(candidate.code)?.let { it to candidate.confidence } }, romanised)
    }

    /** A detector's candidates for one text, as primary subtags, most likely first. */
    private class Scores(private val candidates: List<Pair<String, Float>>, romanised: Boolean) {
        val top: String? = candidates.firstOrNull()?.first

        /** Relatives share one vote: Danish 0.58 with Norwegian 0.41 is a sure "Danish or Norwegian". */
        val relatives: Double get() = candidates.filter { top != null && Languages.same(it.first, top) }.sumOf { it.second.toDouble() }

        /**
         * What a question may be named as: not a language read off Latin letters that has its
         * own script ("tokyo osaka kyoto" is 0.96 romanised Japanese), which says neither that
         * the user reads that script nor that the words are more than names.
         */
        val language: String? = top.takeUnless { romanised }

        /** For a question, look-alikes vote with the top language too: Portuguese 0.74 with Galician 0.13 is Portuguese. */
        val confidence: Double get() = candidates.filter { top != null && Languages.supports(it.first, top) }.sumOf { it.second.toDouble() }

        val plausible: List<String> = candidates.filter { it.second >= PLAUSIBLE_CONFIDENCE }.map { it.first }.distinct().take(PLAUSIBLE_MAX)
    }

    internal companion object {
        /**
         * Question thresholds come from ML Kit's scores on 210 real questions in 18 languages and
         * 139 keyword and name queries (2026-12-05).
         *
         * A sentence read once: right readings scored 0.82 and up with look-alikes added; between
         * 0.65 and 0.80 a reading was as often a lower-case name or English term pulling a
         * sentence its way ("como instalar o docker no ubuntu": Spanish 0.76) as it was right.
         */
        const val QUESTION_CONFIDENCE = 0.80

        /** The skeleton on its own: right from 0.87 up, whatever the whole text said; the one wrong skeleton scored 0.77. */
        const val SKELETON_CONFIDENCE = 0.85

        /** A weaker skeleton that names the same language as the whole text: their mean was 0.69 and up when right, 0.54 for the one wrong pair. */
        const val AGREED_CONFIDENCE = 0.65

        /**
         * On prose of 40 letters and more the right language, relatives summed, scored 0.96 to
         * 1.00 in most samples and never lost to a wrong one; mixed-language prose stayed below 0.86.
         */
        const val ANSWER_MIN_LETTERS = 40
        const val ANSWER_CONFIDENCE = 0.90

        const val PLAUSIBLE_CONFIDENCE = 0.10f
        const val PLAUSIBLE_MAX = 3

        private const val ROMANISED = "-Latn"

        private val NOTHING = Scores(emptyList(), romanised = false)
    }
}
