package com.searchapk.app.data.exa.mcp

import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class AgentRunTest {
    @Test
    fun duplicateAndInvalidStructuredSourcesLeaveLaterMarkersUnshifted() {
        val sources = buildJsonArray {
            addSource("https://a.example", "A")
            addSource("https://a.example", "A again")
            addSource("not a url", "Broken")
            addSource("https://b.example", "B")
            addSource("https://c.example", "C")
        }
        val result = ToolResult(
            text = "",
            structured = buildJsonObject {
                put("status", "completed")
                putJsonObject("output") {
                    putJsonObject("structured") {
                        put("answer", "One [1], repeat [2], bad [3], two [4] and three [5].")
                        put("sources", sources)
                    }
                }
            },
            isError = false,
            meta = null,
        )

        val completed = AgentOutcome.parse(testJson, result) as AgentOutcome.Completed
        assertEquals(listOf("https://a.example", "https://b.example", "https://c.example"), completed.sources.map { it.url })
        assertEquals("One [1], repeat [1], bad, two [2] and three [3].", completed.answer)
    }

    private fun kotlinx.serialization.json.JsonArrayBuilder.addSource(url: String, title: String) {
        addJsonObject {
            put("url", url)
            put("title", title)
        }
    }
}
