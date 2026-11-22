package org.bindx.chat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationSearchTest {
    @Test
    fun searchFindsSessionTitlesAndInactiveBranchMessages() {
        val tree = ConversationTree(sessionId = "s1", title = "Vulkan Notes")
        val u1 = tree.addRootMessage("USER", "How do shaders compile?")
        val a1 = tree.appendChild(u1.id, "AI", "SPIR-V pipeline cache warms up.")
        tree.branchMessage(a1.id, "Alternative branch without match")

        val sessions = listOf(
            SessionSummary("s1", "Vulkan Notes", 100L),
            SessionSummary("s2", "Grocery List", 90L),
        )
        val hits = ConversationSearch.search("SPIR-V", sessions) { id -> if (id == "s1") tree else null }
        assertEquals(1, hits.size)
        assertEquals("s1", hits.first().sessionId)
        assertEquals(a1.id, hits.first().nodeId)
        assertTrue(hits.first().snippet.contains("SPIR-V"))

        val titleHits = ConversationSearch.search("Grocery", sessions) { null }
        assertEquals(1, titleHits.size)
        assertEquals("s2", titleHits.first().sessionId)
        assertEquals(null, titleHits.first().nodeId)
    }
}
