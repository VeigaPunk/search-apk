package com.searchapk.app

import com.searchapk.app.data.language.LanguageDetector
import com.searchapk.app.data.language.MlKitLanguageDetector
import com.searchapk.app.ui.settings.LicenseEntry

/** The GitHub release and Google Play build: language detection by Google's ML Kit. */
internal object Flavor {
    fun languageDetector(): LanguageDetector = MlKitLanguageDetector()

    /** Apache-licensed libraries that only this flavor bundles: ML Kit needs them. */
    val apacheLibraries = listOf("Firebase Components and Encoders", "Google DataTransport")

    /** Licence entries that only this flavor bundles, listed after the Apache NOTICE files. */
    val licenseEntries = listOf(
        LicenseEntry(
            "Language detection",
            "Google ML Kit language identification · ML Kit Terms of Service · " +
                "Google Play services base libraries · Android Software Development Kit License",
            "licenses/MLKit-NOTICE.txt",
        ),
    )
}
