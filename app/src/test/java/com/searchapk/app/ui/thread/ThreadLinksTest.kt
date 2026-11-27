package com.searchapk.app.ui.thread

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThreadLinksTest {

    @Test
    fun `web links open`() {
        assertTrue(isWebLink("http://example.com/a"))
        assertTrue(isWebLink("https://example.com/a?b=c#d"))
        assertTrue(isWebLink("HTTPS://Example.com/"))
        assertTrue(isWebLink("  https://example.com/  "))
    }

    @Test
    fun `every other link is refused`() {
        listOf(
            "file:///sdcard/Download/report.pdf",
            "intent://report#Intent;scheme=https;package=com.example.reports;end",
            "content://com.example.provider/item/1",
            "javascript:alert('https://example.com')",
            "someapp://action?x=1",
            "sms:+15550100?body=hi",
            "/relative/path",
            "example.com/no-scheme",
            "",
            "   ",
        ).forEach { assertFalse(it, isWebLink(it)) }
    }
}
