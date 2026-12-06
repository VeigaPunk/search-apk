package com.searchapk.app.data.language

import com.searchapk.app.core.AskRequest

/**
 * The language instructions every answer provider gets. They name the language the app resolved
 * for the ask: English prompt scaffolding and foreign-language sources otherwise pull an answer
 * away from the question, and a provider asked to infer the language does not do so reliably.
 */
internal object LanguageDirective {

    /** The answer language as a provider is told it, e.g. "Portuguese (português, pt)". */
    fun language(request: AskRequest): String = Languages.describe(request.language.code)

    /** The rule for the answer. Goes last in a prompt, after the instructions and sources it has to outweigh. */
    fun answer(request: AskRequest): String {
        val exception = if (request.language.fromQuestion) {
            "Use a different language only when the user's latest question explicitly asks for it."
        } else {
            // The language is a guess from earlier questions or the device, so a clear sentence overrides it.
            "Use a different language only when the user's latest question explicitly asks for it, " +
                "or is itself a full sentence clearly written in that other language."
        }
        return "Language: write the entire answer in ${language(request)}, " +
            "even when the sources, the earlier conversation or these instructions are in another language. " +
            exception
    }

    /**
     * Opens the prompt of a second attempt, after an answer in another language was discarded;
     * null on a first attempt. [answer] still closes the prompt.
     */
    fun lead(request: AskRequest): String? = if (request.languageRetry) {
        // Keeps the exception: a request the app did not recognise as one must still win on this attempt.
        "Important: write the entire answer in ${language(request)} unless the user's latest question explicitly asks for another language."
    } else {
        null
    }

    /**
     * One line that restates the language directly after the question, where a long prompt or a
     * replayed conversation would otherwise be the last thing the provider reads.
     */
    fun reminder(request: AskRequest): String =
        "Answer language: ${language(request)}, unless the question above explicitly asks for another."

    /** For prompts that generate follow-up questions. */
    fun related(request: AskRequest): String = "Write the follow-up questions in ${language(request)}."
}
