package com.searchapk.app.ui.settings

import com.searchapk.app.core.Provider
import com.searchapk.app.core.Session

/**
 * The line under a signed-in provider's name: the account's name or e-mail, or the masked key.
 * A Parallel account never has a profile (its sign-in only hands the app an API key), so it says so.
 */
internal fun sessionLine(session: Session): String = when (session) {
    is Session.ApiKey -> "API key ${session.keyPreview}"
    is Session.Account ->
        session.displayName?.takeIf { it.isNotBlank() }
            ?: session.email?.takeIf { it.isNotBlank() }
            ?: if (session.provider == Provider.PARALLEL) {
                "Uses the API key you picked at sign-in"
            } else {
                "Signed in with your ${session.provider.label} account"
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

/** Bundled runtime libraries under the Apache License 2.0; other bundled licences have their own entries. */
internal val ApacheLibraries = listOf(
    "Kotlin standard library",
    "kotlinx.coroutines",
    "kotlinx.serialization",
    "kotlinx-collections-immutable",
    "AndroidX and Jetpack Compose",
    "OkHttp and Okio",
    "Coil",
    "Accompanist Drawable Painter",
    "multiplatform-markdown-renderer and JetBrains Markdown",
    "Firebase Components and Encoders",
    "Google DataTransport",
)

/** Bundled for on-device language detection; Google SDKs under their own terms, not open source. */
internal const val LanguageDetectionLibraries =
    "Google ML Kit language identification · ML Kit Terms of Service · " +
        "Google Play services base libraries · Android Software Development Kit License"

/** One licence in the sheet: its heading, what it covers and its bundled text under `assets/`. */
internal data class LicenseEntry(val title: String, val summary: String, val asset: String)

/** Every licence text the APK bundles, in the order the sheet lists them. */
internal val LicenseEntries = listOf(
    LicenseEntry("Search", "This app · MIT License", "licenses/search-apk-MIT.txt"),
    LicenseEntry("JetBrains Mono", "Patched by Nerd Fonts · SIL Open Font License 1.1", "licenses/JetBrainsMono-OFL.txt"),
    LicenseEntry("Libraries", ApacheLibraries.joinToString(" · ") + " · Apache License 2.0", "licenses/Apache-2.0.txt"),
    LicenseEntry("Apache NOTICE files", "Kotlin · kotlinx.coroutines · kotlinx.serialization", "licenses/Apache-2.0-NOTICE.txt"),
    LicenseEntry("Language detection", LanguageDetectionLibraries, "licenses/MLKit-NOTICE.txt"),
    LicenseEntry("Protocol Buffers", "Bundled in AndroidX DataStore · BSD 3-Clause License", "licenses/protobuf-BSD-3-Clause.txt"),
    LicenseEntry("ThreeTen", "kotlin.time in the Kotlin standard library · BSD 3-Clause License", "licenses/ThreeTen-BSD-3-Clause.txt"),
    LicenseEntry("Public Suffix List", "Bundled in OkHttp · Mozilla Public License 2.0", "licenses/PublicSuffixList-MPL-2.0.txt"),
    LicenseEntry("Unicode IDNA Mapping Table", "Compiled into OkHttp · Unicode License v3", "licenses/IDNA-Unicode-3.0.txt"),
)

/**
 * Licence files are hard-wrapped at about 72 columns. Joins each paragraph into one line so the
 * sheet can wrap it to the screen; drops `-` and `=` rules and keeps an all-caps heading on its own line.
 */
internal fun reflowLicenseText(text: String): String =
    text.replace("\r\n", "\n").replace('\r', '\n')
        .split(Regex("\\n[ \\t]*\\n"))
        .mapNotNull { paragraph ->
            val lines = paragraph.lines().map { it.trim() }.filter { line -> line.isNotEmpty() && !line.isRule() }
            if (lines.isEmpty()) return@mapNotNull null
            buildString {
                lines.forEachIndexed { index, line ->
                    if (index > 0) append(if (lines[index - 1].none { it.isLowerCase() }) '\n' else ' ')
                    append(line)
                }
            }
        }
        .joinToString("\n\n")

private fun String.isRule(): Boolean = all { it == '-' } || all { it == '=' }
