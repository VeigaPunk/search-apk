package com.searchapk.app.core

import kotlinx.serialization.Serializable

/**
 * A search and answer provider the user can sign in to. Several can be signed in at once, each
 * with one session; one of them is active: the one new questions go to.
 */
@Serializable
enum class Provider(
    val label: String,
    /** Whether the provider offers account sign-in through OAuth. */
    val supportsAccountSignIn: Boolean,
    /** Page where the user creates or copies an API key. */
    val apiKeysUrl: String,
) {
    /** OAuth token → https://mcp.exa.ai/mcp; API key → https://api.exa.ai. */
    EXA("Exa", true, "https://dashboard.exa.ai/api-keys"),
    /** OAuth returns the user's API key as the access token; both routes → https://api.parallel.ai. */
    PARALLEL("Parallel", true, "https://platform.parallel.ai"),
    /** API key only (Brave has no OAuth); → https://api.search.brave.com. */
    BRAVE("Brave Search", false, "https://api-dashboard.search.brave.com/app/keys"),
}

/** Who is using the app. Raw secrets never appear here. */
sealed interface Session {
    val provider: Provider

    /** Bring-your-own API key of [provider]. */
    data class ApiKey(override val provider: Provider, val keyPreview: String) : Session

    /** Signed in to a [provider] account through its OAuth flow. Profile fields are null when the provider sends none. */
    data class Account(
        override val provider: Provider,
        val displayName: String?,
        val email: String?,
        val avatarUrl: String?,
    ) : Session
}

sealed interface AuthState {
    data object Loading : AuthState
    data object SignedOut : AuthState

    /**
     * [sessions] has one session per signed-in provider, in [Provider] order. [session] is the
     * active provider's and is always one of them.
     */
    data class SignedIn(val session: Session, val sessions: List<Session> = listOf(session)) : AuthState
}

/** What a backend attaches to a request. [provider] says whose credential it is. */
sealed interface Credential {
    val provider: Provider

    /** A key the user pasted. */
    data class ApiKey(override val provider: Provider, val key: String) : Credential

    /** An OAuth access token. For [Provider.PARALLEL] it is itself an API key. */
    data class Bearer(override val provider: Provider, val accessToken: String) : Credential
}

@Serializable
enum class SearchMode(val label: String, val description: String) {
    FAST("Fast", "Quick answers"),
    SEARCH("Search", "Balanced answers with sources"),
    PRO("Pro", "More sources, more reasoning"),
    RESEARCH("Research", "In-depth multi-step report"),
}

@Serializable
enum class Focus(val label: String) {
    WEB("Web"), ACADEMIC("Academic"), NEWS("News"), SOCIAL("Social"), CODE("Code"),
}

@Serializable
data class Source(
    val url: String,
    val title: String,
    val favicon: String? = null,
    val image: String? = null,
    val publishedDate: String? = null,
    val author: String? = null,
    val snippet: String? = null,
) {
    /** Host without a leading "www."; the raw url when it has no host. */
    val domain: String
        get() = runCatching { java.net.URI(url).host }.getOrNull()?.removePrefix("www.") ?: url
}

@Serializable
enum class TurnStatus { STREAMING, COMPLETE, FAILED, STOPPED }

@Serializable
data class Turn(
    val id: String,
    val query: String,
    val mode: SearchMode,
    val focus: Focus,
    val createdAt: Long,
    val answer: String = "",
    val sources: List<Source> = emptyList(),
    val related: List<String> = emptyList(),
    val status: TurnStatus = TurnStatus.STREAMING,
    /** Progress line shown while STREAMING, e.g. "Searching the web". */
    val statusMessage: String? = null,
    /** User-facing message when status is FAILED. */
    val error: String? = null,
    /**
     * The provider this turn was sent to. Null for a turn stored before this was recorded: such a
     * turn counts as answered by an unknown provider, never as the active one's.
     */
    val provider: Provider? = null,
)

@Serializable
data class SearchThread(
    val id: String,
    val title: String,
    val turns: List<Turn>,
    val createdAt: Long,
    val updatedAt: Long,
)

/**
 * The language an answer should be written in. The app works it out on the device before a
 * backend is called, so a provider is told the language by name instead of having to infer it.
 */
data class AnswerLanguage(
    /** Primary language subtag, e.g. "pt". */
    val code: String,
    /**
     * True when the latest question is clearly written in [code]. False when the question is too
     * short or ambiguous to tell (keywords, a name) and [code] comes from an earlier question of
     * the thread or from the device language.
     */
    val fromQuestion: Boolean,
    /** Languages an answer may arrive in without being asked for again; always includes [code]. */
    val accepted: Set<String>,
    /**
     * The latest question names a language, so the user may be asking for an answer or a
     * translation in it: the language of what comes back is not checked.
     */
    val namesLanguage: Boolean,
)

data class AskRequest(
    val query: String,
    /**
     * Earlier turns of the same thread, oldest first; empty for a new thread. A backend sends only
     * the questions of turns another provider answered (or whose provider is unknown).
     */
    val history: List<Turn>,
    val mode: SearchMode,
    val focus: Focus,
    /**
     * The provider the question goes to, fixed when its turn was created (the active one then), so
     * the turn's tag and the route cannot disagree. Null when no provider was signed in.
     */
    val provider: Provider?,
    val language: AnswerLanguage,
    /** Second attempt after an answer in the wrong language was discarded: backends state the language rule first as well as last. */
    val languageRetry: Boolean = false,
)

sealed interface AnswerEvent {
    /** Progress line, e.g. "Searching the web", "Reading 8 sources". */
    data class Status(val message: String) : AnswerEvent
    /** Complete source list so far; replaces any earlier list. Index + 1 is the citation number. */
    data class Sources(val sources: List<Source>) : AnswerEvent
    /**
     * Markdown to append to the answer. [appWritten] marks text the app composed itself (not the
     * provider's model), which asking again would not change: its language is never checked.
     */
    data class TextDelta(val text: String, val appWritten: Boolean = false) : AnswerEvent
    /** Suggested follow-up questions (0 to 5). */
    data class Related(val questions: List<String>) : AnswerEvent
}

@Serializable
enum class DiscoverTopic(val label: String) {
    TOP("Top"), TECH("Tech & Science"), BUSINESS("Finance"), CULTURE("Arts & Culture"), SPORTS("Sports"),
}

@Serializable
data class DiscoverItem(
    val title: String,
    val url: String,
    val summary: String? = null,
    val image: String? = null,
    val favicon: String? = null,
    val publishedDate: String? = null,
) {
    val domain: String
        get() = runCatching { java.net.URI(url).host }.getOrNull()?.removePrefix("www.") ?: url
}

@Serializable
enum class ThemeMode { SYSTEM, LIGHT, DARK }

@Serializable
data class AppSettings(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val defaultMode: SearchMode = SearchMode.SEARCH,
    /**
     * Providers whose answers are shown but not kept: their turns are never written to the thread
     * store and are left out of exports. Brave Search by default: its API terms allow only
     * transient storage of results unless the key's plan grants storage rights.
     */
    val unsavedProviders: Set<Provider> = setOf(Provider.BRAVE),
)

/**
 * Whether a turn sent to [provider] is written to the thread store and included in exports. A
 * turn with no recorded provider predates the setting and is kept.
 */
fun AppSettings.savesHistory(provider: Provider?): Boolean = provider == null || provider !in unsavedProviders

/** The only exception type that crosses the data layer boundary. `message` is user-presentable. */
class SearchException(
    val kind: Kind,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    enum class Kind { UNAUTHORIZED, OUT_OF_CREDITS, RATE_LIMITED, NETWORK, SERVER, CANCELLED, UNKNOWN }
}
