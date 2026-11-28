package com.searchapk.app.data

import com.searchapk.app.core.AskRequest
import com.searchapk.app.core.Provider
import com.searchapk.app.core.Turn

/**
 * [AskRequest.history] as [provider] may receive it. Its own turns go whole. Every other turn
 * (another provider's, or one stored before turns recorded their provider) goes as the user's
 * question only: one provider's answer, sources and follow-up questions never reach another.
 */
internal fun AskRequest.historyFor(provider: Provider): List<Turn> = history.map { turn ->
    if (turn.provider == provider) {
        turn
    } else {
        turn.copy(answer = "", sources = emptyList(), related = emptyList(), statusMessage = null, error = null)
    }
}
