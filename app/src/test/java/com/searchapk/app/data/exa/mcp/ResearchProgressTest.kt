package com.searchapk.app.data.exa.mcp

import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ResearchProgressTest {
    @Test
    fun statusLineMovesWhileTheAgentWorks() {
        val time = TestTimeSource()
        val progress = ResearchProgress("Reading 8 sources", time.markNow())

        assertNull(progress.next())
        time += 9.seconds
        assertEquals("Researching…", progress.next())
        assertNull(progress.next())
        assertEquals("Researching · 1 source found", progress.update("working · 0 tool calls · 1 source · latest: 1 sources found"))
        assertNull(progress.update("run agent_run_01 started"))
        time += 16.seconds
        assertEquals("Still working — 25 s · 1 source", progress.next())
        assertEquals(
            "Still working — 25 s · 12 sources",
            progress.update("still working (elapsed 25s, 12 sources) — last: searching battery studies"),
        )
        time += 60.seconds
        assertEquals("Still working — 1 min 25 s · 12 sources", progress.next())
    }
}
