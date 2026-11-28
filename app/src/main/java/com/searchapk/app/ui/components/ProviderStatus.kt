package com.searchapk.app.ui.components

import com.searchapk.app.core.AuthState
import com.searchapk.app.core.Provider
import com.searchapk.app.core.Session

/** One entry of a provider list: [session] is null when [provider] is not signed in; [active] gets new questions. */
internal data class ProviderStatus(val provider: Provider, val session: Session?, val active: Boolean)

/** Every [Provider], in order, with its session from [state] when it is signed in. */
internal fun providerStatuses(state: AuthState): List<ProviderStatus> {
    val signedIn = state as? AuthState.SignedIn
    return Provider.entries.map { provider ->
        val session = signedIn?.sessions?.firstOrNull { it.provider == provider }
        ProviderStatus(provider, session, active = session != null && signedIn.session.provider == provider)
    }
}
