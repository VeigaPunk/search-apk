package com.searchapk.app.ui.settings

import com.searchapk.app.BuildConfig
import com.searchapk.app.core.Provider
import com.searchapk.app.core.Session
import com.searchapk.app.ui.components.apiKeysHost
import com.searchapk.app.ui.components.withArticle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionCopyTest {
    @Test
    fun `an account shows its name, else its e-mail`() {
        assertEquals("Ada Lovelace", sessionLine(Session.Account(Provider.EXA, "Ada Lovelace", "ada@example.com", null)))
        assertEquals("grace@example.com", sessionLine(Session.Account(Provider.EXA, " ", "grace@example.com", null)))
    }

    @Test
    fun `an account without a profile says how it signed in`() {
        assertEquals("Signed in with your Exa account", sessionLine(Session.Account(Provider.EXA, null, null, null)))
        assertTrue("API key" in sessionLine(Session.Account(Provider.PARALLEL, null, null, null)))
    }

    @Test
    fun `an API key shows only its masked preview`() {
        assertEquals("API key ••••1234", sessionLine(Session.ApiKey(Provider.BRAVE, "••••1234")))
    }

    @Test
    fun `sign-out copy names the provider`() {
        assertTrue("Brave Search API key" in signOutText(Session.ApiKey(Provider.BRAVE, "••••1234")))
        assertTrue("Exa account" in signOutText(Session.Account(Provider.EXA, "Ada", null, null)))
        // Parallel cannot revoke the key its sign-in issued; the copy must not promise that it does.
        assertTrue("stays active" in signOutText(Session.Account(Provider.PARALLEL, null, null, null)))
    }

    @Test
    fun `provider labels take the right article and key-page host`() {
        assertEquals("an Exa", Provider.EXA.withArticle)
        assertEquals("a Parallel", Provider.PARALLEL.withArticle)
        assertEquals("a Brave Search", Provider.BRAVE.withArticle)
        assertEquals("dashboard.exa.ai", Provider.EXA.apiKeysHost)
        assertEquals("platform.parallel.ai", Provider.PARALLEL.apiKeysHost)
        assertEquals("api-dashboard.search.brave.com", Provider.BRAVE.apiKeysHost)
    }

    @Test
    fun `every licence entry has a bundled non-empty asset`() {
        // Gradle runs unit tests from the module directory; fall back to the repository root.
        val src = listOf(java.io.File("src"), java.io.File("app/src")).first { java.io.File(it, "main/assets").isDirectory }
        val assets = listOf("main", BuildConfig.FLAVOR).map { java.io.File(src, "$it/assets") }
        assertEquals(if (BuildConfig.FLAVOR == "fdroid") 8 else 9, LicenseEntries.size)
        LicenseEntries.forEach { entry ->
            val file = assets.map { java.io.File(it, entry.asset) }.firstOrNull { it.isFile }
            assertTrue("${entry.asset} is missing", file != null)
            assertTrue("${entry.asset} is empty", file!!.readText().isNotBlank())
        }
    }

    @Test
    fun `the licence sheet names Google's SDKs only where they are bundled`() {
        val sheet = LicenseEntries.joinToString("\n") { "${it.title} ${it.summary} ${it.asset}" }
        val google = listOf("ML Kit", "MLKit", "Firebase", "DataTransport", "Play services")
        if (BuildConfig.FLAVOR == "fdroid") {
            google.forEach { assertFalse("the fdroid build bundles no $it", it in sheet) }
        } else {
            google.forEach { assertTrue("$it is bundled and must be listed", it in sheet) }
        }
    }

    @Test
    fun `reflow drops dashed and double-ruled lines`() {
        assertEquals(
            "MOZILLA PUBLIC LICENSE\nVersion 2.0\n\nOne paragraph joined.",
            reflowLicenseText("MOZILLA PUBLIC LICENSE\nVersion 2.0\n======================\n\nOne paragraph\njoined.\n---"),
        )
    }
}
