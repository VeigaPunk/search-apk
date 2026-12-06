package com.searchapk.app.data.language

import com.searchapk.app.core.AnswerLanguage
import com.searchapk.app.core.Turn

/**
 * Works out, once per ask, which language the answer should be written in: the language of the
 * question when that is clear, otherwise the language of the most recent earlier question that
 * is, otherwise a device language.
 */
internal class AnswerLanguageResolver(
    private val reader: LanguageReader,
    /** BCP-47 tags of the user's device languages, most preferred first. */
    private val deviceLanguages: () -> List<String>,
) {
    suspend fun resolve(query: String, history: List<Turn>): AnswerLanguage {
        val device = deviceLanguages().mapNotNull(Languages::primary).distinct()
        val question = reader.question(query)
        val namesLanguage = Languages.namesLanguage(query, inLanguages = question.plausible + device)

        question.language?.let { detected ->
            // A detector mixes up relatives (Norwegian and Danish, Croatian and Serbian): the user's own one is the better name.
            val code = device.firstOrNull { Languages.same(it, detected) } ?: detected
            return AnswerLanguage(code, fromQuestion = true, accepted = setOf(code), namesLanguage = namesLanguage)
        }
        val earlier = history.asReversed().firstNotNullOfOrNull { reader.question(it.query).language }
        val code = earlier
            // Of the device languages, one the question may be written in beats the first.
            ?: device.firstOrNull { it in question.plausible }
            ?: device.firstOrNull()
            ?: DEFAULT
        return AnswerLanguage(
            code,
            fromQuestion = false,
            // The target is a guess here, so anything the user reads or may have written passes.
            accepted = buildSet {
                add(code)
                addAll(device)
                addAll(question.plausible)
            },
            namesLanguage = namesLanguage,
        )
    }

    private companion object {
        /** Only for a device that reports no usable language. */
        const val DEFAULT = "en"
    }
}
