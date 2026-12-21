package com.searchapk.app.ui.home

import com.searchapk.app.ui.thread.isWebLink

/** Longest text taken from another app: Brave and Parallel get no more of a question, and it has to stay small enough to be saved with the screen. */
private const val MAX_SHARED_CHARS = 4_000

/**
 * Question for text shared from another app, or null when there is none. Browsers share a page as a
 * bare link with its title in [subject]; the title goes above the link so the question names the page.
 */
internal fun sharedQuestion(subject: CharSequence?, text: CharSequence?): String? {
    val title = subject?.trim()?.toString().orEmpty()
    val body = text?.trim()?.toString().orEmpty()
    val bareLink = isWebLink(body) && body.none { it.isWhitespace() }
    val question = when {
        body.isEmpty() -> title
        bareLink && title.isNotEmpty() -> "$title\n$body"
        else -> body
    }
    return question.take(MAX_SHARED_CHARS).ifEmpty { null }
}
