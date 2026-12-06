package com.searchapk.app.data.language

import com.searchapk.app.core.AnswerEvent
import com.searchapk.app.core.AskRequest
import com.searchapk.app.core.DiscoverItem
import com.searchapk.app.core.DiscoverTopic
import com.searchapk.app.core.SearchBackend
import com.searchapk.app.core.SearchException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformWhile

/**
 * Checks that an answer arrives in a language the ask accepts ([AskRequest.language]) and asks
 * [backend] once more when it clearly does not.
 *
 * Answer text is held back until its first [WINDOW_LETTERS] letters of prose have arrived (or
 * the answer has ended), so nothing of a discarded answer is ever shown; after that verdict
 * everything streams straight through. Progress lines and sources are never held. The second
 * attempt is not checked again. Follow-up questions in a language outside the accepted ones are
 * dropped on either attempt.
 *
 * Nothing is checked when the question names a language, and text the app wrote itself
 * ([AnswerEvent.TextDelta.appWritten]) ends the check: asking again would return the same text.
 */
internal class LanguageGuardBackend(
    private val backend: SearchBackend,
    private val reader: LanguageReader,
) : SearchBackend {

    override suspend fun discover(topic: DiscoverTopic): List<DiscoverItem> = backend.discover(topic)

    override fun ask(request: AskRequest): Flow<AnswerEvent> {
        val language = request.language
        if (language.namesLanguage) return backend.ask(request)
        return flow {
            val found = firstAttempt(request) ?: return@flow
            // Sources replace by contract: the discarded answer's list must not outlive it.
            emit(AnswerEvent.Sources(emptyList()))
            emit(AnswerEvent.Status(restartMessage(found, language.code)))
            // The provider's own progress lines would hide why the answer started over.
            val again = "Asking again in ${Languages.englishName(language.code)}"
            backend.ask(request.copy(languageRetry = true)).collect { event ->
                pass(if (event is AnswerEvent.Status) AnswerEvent.Status("$again · ${event.message}") else event, language.accepted)
            }
        }
    }

    /**
     * Streams the first attempt. Returns the language of an answer that was discarded, after
     * cancelling its stream, or null when the answer went through.
     */
    private suspend fun FlowCollector<AnswerEvent>.firstAttempt(request: AskRequest): String? {
        val accepted = request.language.accepted
        val held = StringBuilder()
        var heldRelated: AnswerEvent.Related? = null
        var letters = 0
        var judgeAt = WINDOW_LETTERS
        var open = false
        var wrong: String? = null

        suspend fun FlowCollector<AnswerEvent>.release() {
            open = true
            if (held.isNotEmpty()) emit(AnswerEvent.TextDelta(held.toString()))
            heldRelated?.let { pass(it, accepted) }
        }

        try {
            emitAll(
                backend.ask(request).transformWhile { event ->
                    when {
                        open -> pass(event, accepted)
                        event is AnswerEvent.TextDelta && event.appWritten -> {
                            release()
                            emit(event)
                        }
                        event is AnswerEvent.TextDelta -> {
                            held.append(event.text)
                            letters += event.text.count(Char::isLetter)
                            val full = held.length >= MAX_HELD_CHARS
                            if (letters >= judgeAt || full) {
                                val prose = Languages.prose(held)
                                val proseLetters = prose.count(Char::isLetter)
                                if (proseLetters >= WINDOW_LETTERS || full) {
                                    wrong = reader.outside(prose, accepted)
                                    if (wrong == null) release()
                                } else {
                                    // Code, links and markup so far: look again once the missing prose can have arrived.
                                    judgeAt = letters + WINDOW_LETTERS - proseLetters
                                }
                            }
                        }
                        // Held with the text: follow-up questions of a discarded answer must not stay on the turn.
                        event is AnswerEvent.Related -> heldRelated = event
                        else -> emit(event)
                    }
                    wrong == null
                },
            )
        } catch (failure: SearchException) {
            // A failed answer keeps the text that had arrived, as it does without the check.
            if (!open && held.isNotEmpty()) emit(AnswerEvent.TextDelta(held.toString()))
            throw failure
        }
        if (!open && wrong == null) {
            // The answer ended inside the window: judge what there is.
            wrong = reader.outside(Languages.prose(held), accepted)
            if (wrong == null) release()
        }
        return wrong
    }

    private suspend fun FlowCollector<AnswerEvent>.pass(event: AnswerEvent, accepted: Set<String>) {
        if (event is AnswerEvent.Related && reader.outside(Languages.prose(event.questions.joinToString(" ")), accepted) != null) return
        emit(event)
    }

    internal companion object {
        /** Letters of prose (code, URLs and markup excluded) that must arrive before the answer's language is judged. */
        const val WINDOW_LETTERS = 120

        /** An answer that opens with this much code or markup is judged on the prose it has, so it is not held to the end. */
        const val MAX_HELD_CHARS = 4_000

        /** Shown while the second attempt runs; some providers take minutes, so it says the work starts over. */
        fun restartMessage(found: String, wanted: String): String =
            "The answer came back in ${Languages.englishName(found)}, not ${Languages.englishName(wanted)}. " +
                "Asking again from the start"
    }
}
