package com.searchapk.app.data.language

import com.searchapk.app.core.AnswerLanguage

/** The answer language of a question clearly written in [code]. */
internal fun answerIn(code: String) = AnswerLanguage(code, fromQuestion = true, accepted = setOf(code), namesLanguage = false)

/** What the request tests ask in: not English, so a prompt that names the language is told apart from the English around it. */
internal val PORTUGUESE = answerIn("pt")

internal const val PORTUGUESE_RULE =
    "Language: write the entire answer in Portuguese (português, pt), " +
        "even when the sources, the earlier conversation or these instructions are in another language. " +
        "Use a different language only when the user's latest question explicitly asks for it."

internal const val PORTUGUESE_RELATED_RULE = "Write the follow-up questions in Portuguese (português, pt)."

/** Opens the prompt of a second attempt. */
internal const val PORTUGUESE_LEAD =
    "Important: write the entire answer in Portuguese (português, pt) unless the user's latest question explicitly asks for another language."
