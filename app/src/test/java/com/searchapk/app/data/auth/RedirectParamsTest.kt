package com.searchapk.app.data.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RedirectParamsTest {

    @Test
    fun theRedirectParses() {
        assertEquals(
            RedirectParams(code = "c 1", state = "s-1", error = null, errorDescription = null),
            RedirectParams.parse("com.searchapk.app:/oauth2redirect?code=c%201&state=s-1"),
        )
        assertEquals(
            RedirectParams(null, "s", "access_denied", "No thanks"),
            RedirectParams.parse("com.searchapk.app:/oauth2redirect?error=access_denied&error_description=No+thanks&state=s"),
        )
        assertEquals(RedirectParams(null, null, null, null), RedirectParams.parse("com.searchapk.app:/oauth2redirect"))
    }

    @Test
    fun foreignUrisAreIgnored() {
        listOf(
            null,
            "",
            "not a uri",
            "https://oauth2redirect?code=c&state=s",
            "com.example.app:/oauth2redirect?code=c&state=s",
            "com.searchapk.app:/other?code=c&state=s",
            "com.searchapk.app:/oauth2redirect/extra?code=c&state=s",
            "com.searchapk.app:oauth2redirect?code=c&state=s",
            // The authority form is no redirect of this app.
            "com.searchapk.app://oauth2redirect?code=c&state=s",
            "com.searchapk.app://evil?code=c&state=s",
            "com.searchapk.app://evil/oauth2redirect?code=c&state=s",
            "com.searchapk.app://user@oauth2redirect?code=c&state=s",
            "com.searchapk.app:/oauth2redirect?code=%zz&state=s",
        ).forEach { assertNull(it, RedirectParams.parse(it)) }
    }
}
