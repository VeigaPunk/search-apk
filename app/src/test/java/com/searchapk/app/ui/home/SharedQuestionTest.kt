package com.searchapk.app.ui.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SharedQuestionTest {
    @Test
    fun aSharedPageKeepsItsTitleAboveTheLink() {
        assertEquals("Tides explained\nhttps://a.test/tides", sharedQuestion(" Tides explained ", "https://a.test/tides\n"))
        assertEquals("https://a.test/tides", sharedQuestion(null, "https://a.test/tides"))
    }

    @Test
    fun otherTextIsTakenAsItIs() {
        assertEquals("Why is the sea salty?", sharedQuestion(null, "  Why is the sea salty? "))
        assertEquals("Read https://a.test/tides", sharedQuestion("Fwd", "Read https://a.test/tides"))
        assertEquals("Only a subject", sharedQuestion("Only a subject", "  "))
    }

    @Test
    fun nothingToAskIsNoQuestionAndLongTextIsCut() {
        assertNull(sharedQuestion(null, null))
        assertNull(sharedQuestion("", " \n "))
        assertEquals(4_000, sharedQuestion(null, "x".repeat(50_000))!!.length)
    }
}
