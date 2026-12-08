package com.searchapk.app

import com.searchapk.app.data.language.LanguageDetector
import com.searchapk.app.ui.settings.LicenseEntry

/**
 * The F-Droid build: free software only, so no language detector. Every question reads as
 * "cannot tell", which answers in the thread's or the device's language and never re-asks.
 */
internal object Flavor {
    fun languageDetector(): LanguageDetector = LanguageDetector { emptyList() }

    val apacheLibraries = emptyList<String>()

    val licenseEntries = emptyList<LicenseEntry>()
}
