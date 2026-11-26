package com.searchapk.app.ui.settings

import com.searchapk.app.core.Provider
import com.searchapk.app.core.Session
import com.searchapk.app.ui.components.apiKeysHost
import com.searchapk.app.ui.components.withArticle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionCopyTest {
    @Test
    fun `an account with a full profile shows the name, the provider and the e-mail`() {
        val headline = sessionHeadline(Session.Account(Provider.EXA, "Ada Lovelace", "ada@example.com", null))
        assertEquals(SessionHeadline("Ada Lovelace", "Exa · ada@example.com"), headline)
    }

    @Test
    fun `a partial profile falls back to whichever field exists`() {
        assertEquals(
            SessionHeadline("grace@example.com", "Exa account"),
            sessionHeadline(Session.Account(Provider.EXA, null, "grace@example.com", null)),
        )
        assertEquals(
            SessionHeadline("Grace", "Exa account"),
            sessionHeadline(Session.Account(Provider.EXA, "Grace", " ", null)),
        )
    }

    @Test
    fun `a Parallel account has no profile and says where its key came from`() {
        val headline = sessionHeadline(Session.Account(Provider.PARALLEL, null, null, null))
        assertEquals("Parallel account", headline.title)
        assertTrue(headline.subtitle, "API key" in headline.subtitle)
    }

    @Test
    fun `an API key names its provider and the host it calls`() {
        assertEquals(SessionHeadline("Exa API key", "api.exa.ai"), sessionHeadline(Session.ApiKey(Provider.EXA, "••••1234")))
        assertEquals(SessionHeadline("Parallel API key", "api.parallel.ai"), sessionHeadline(Session.ApiKey(Provider.PARALLEL, "••••1234")))
        assertEquals(
            SessionHeadline("Brave Search API key", "api.search.brave.com"),
            sessionHeadline(Session.ApiKey(Provider.BRAVE, "••••1234")),
        )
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
}
