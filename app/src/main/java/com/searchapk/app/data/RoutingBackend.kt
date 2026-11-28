package com.searchapk.app.data

import com.searchapk.app.core.AnswerEvent
import com.searchapk.app.core.AskRequest
import com.searchapk.app.core.AuthRepository
import com.searchapk.app.core.Credential
import com.searchapk.app.core.DiscoverItem
import com.searchapk.app.core.DiscoverTopic
import com.searchapk.app.core.Provider
import com.searchapk.app.core.SearchBackend
import com.searchapk.app.core.SearchException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/**
 * Sends each call to its provider's backend: a question to [AskRequest.provider], the one its turn
 * was tagged with, and Discover to the active provider. Exa has two routes: [exaApi] (api.exa.ai)
 * for an API key and [exaMcp] (mcp.exa.ai) for an account token. Parallel's account token is itself
 * an API key, so [parallel] serves both; Brave has API keys only. The choice is made when a call
 * starts, so switching provider takes effect with the next call while the calls already running
 * keep theirs.
 */
class RoutingBackend(
    private val auth: AuthRepository,
    private val exaApi: SearchBackend,
    private val exaMcp: SearchBackend,
    private val parallel: SearchBackend,
    private val brave: SearchBackend,
) : SearchBackend {

    override fun ask(request: AskRequest): Flow<AnswerEvent> = flow {
        val provider = request.provider
            ?: throw SearchException(SearchException.Kind.UNAUTHORIZED, "You're signed out. Sign in to continue.")
        emitAll(backendFor(auth.credential(provider)).ask(request))
    }

    /** Throws SearchException(UNAUTHORIZED) from [AuthRepository.credential] when signed out. */
    override suspend fun discover(topic: DiscoverTopic): List<DiscoverItem> = backendFor(auth.credential()).discover(topic)

    private fun backendFor(credential: Credential): SearchBackend = when (credential.provider) {
        Provider.EXA -> when (credential) {
            is Credential.ApiKey -> exaApi
            is Credential.Bearer -> exaMcp
        }
        Provider.PARALLEL -> parallel
        Provider.BRAVE -> brave
    }
}
