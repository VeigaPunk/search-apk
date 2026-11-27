package com.searchapk.app.ui.settings

import com.searchapk.app.core.Provider
import com.searchapk.app.core.Session
import com.searchapk.app.ui.components.apiHost

/** Account card heading: who is signed in ([title]) and with which provider ([subtitle]). */
internal data class SessionHeadline(val title: String, val subtitle: String)

/**
 * Names the provider in every case. An account shows its profile when the provider sent one; a
 * Parallel account never has one (its sign-in only hands the app an API key), so the card says so.
 */
internal fun sessionHeadline(session: Session): SessionHeadline {
    val label = session.provider.label
    return when (session) {
        is Session.ApiKey -> SessionHeadline("$label API key", session.provider.apiHost)
        is Session.Account -> {
            val name = session.displayName?.takeIf { it.isNotBlank() }
            val email = session.email?.takeIf { it.isNotBlank() }
            when {
                name != null && email != null -> SessionHeadline(name, "$label · $email")
                name != null -> SessionHeadline(name, "$label account")
                email != null -> SessionHeadline(email, "$label account")
                session.provider == Provider.PARALLEL ->
                    SessionHeadline("$label account", "Uses the API key you picked at sign-in")
                else -> SessionHeadline("$label account", "Signed in with your $label account")
            }
        }
    }
}

/** Body of the sign-out confirmation: what leaves the device, and what stays. */
internal fun signOutText(session: Session?): String = when {
    session is Session.ApiKey ->
        "Your ${session.provider.label} API key will be removed from this device. Your history stays here."
    // Parallel has no revocation endpoint: the key its sign-in issued outlives the sign-out.
    session is Session.Account && session.provider == Provider.PARALLEL ->
        "The API key your Parallel account gave this app will be removed from this device. It stays active at " +
            "platform.parallel.ai until you delete it there. Your history stays here."
    session != null ->
        "You'll need to sign in with your ${session.provider.label} account again to ask questions. " +
            "Your history stays on this device."
    else -> "Your history stays on this device."
}

/** Bundled runtime libraries under the Apache License 2.0; DataStore's Protocol Buffers runtime is BSD 3-Clause and listed separately. */
internal val ApacheLibraries = listOf(
    "Kotlin standard library",
    "kotlinx.coroutines",
    "kotlinx.serialization",
    "AndroidX and Jetpack Compose",
    "OkHttp and Okio",
    "Coil",
    "multiplatform-markdown-renderer and JetBrains Markdown",
)

/**
 * Licence files are hard-wrapped at about 72 columns. Joins each paragraph into one line so the
 * sheet can wrap it to the screen; drops dashed rules and keeps an all-caps heading on its own line.
 */
internal fun reflowLicenseText(text: String): String =
    text.replace("\r\n", "\n").replace('\r', '\n')
        .split(Regex("\\n[ \\t]*\\n"))
        .mapNotNull { paragraph ->
            val lines = paragraph.lines().map { it.trim() }.filter { line -> line.isNotEmpty() && !line.all { it == '-' } }
            if (lines.isEmpty()) return@mapNotNull null
            buildString {
                lines.forEachIndexed { index, line ->
                    if (index > 0) append(if (lines[index - 1].none { it.isLowerCase() }) '\n' else ' ')
                    append(line)
                }
            }
        }
        .joinToString("\n\n")
