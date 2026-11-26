package com.searchapk.app.data

/** Language instructions shared by the answer providers. English prompt scaffolding and sources can otherwise pull an answer away from the question. */
internal object AnswerLanguage {
    /** "Latest question" matters in a follow-up, where the prompt also carries earlier turns. */
    const val RULE =
        "Language: write the entire answer in the language the user's latest question is written in, " +
            "even when the sources, the earlier conversation or these instructions are in another language. " +
            "Use a different language only when the user explicitly asks for it."

    /** For prompts that generate follow-up questions about [RULE]'s "latest question". */
    const val RELATED_RULE = "Write the follow-up questions in the same language as the user's latest question."
}
