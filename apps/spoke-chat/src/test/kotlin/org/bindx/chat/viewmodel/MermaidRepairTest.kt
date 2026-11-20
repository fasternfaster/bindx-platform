package org.bindx.chat.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MermaidRepairTest {
    private val auto = MermaidRepair.prompt("Parse error on line 3")

    @Test
    fun countsOnlyTrailingAutoTurns() {
        assertEquals(0, MermaidRepair.attemptsSoFar(listOf("draw a graph")))
        assertEquals(2, MermaidRepair.attemptsSoFar(listOf("draw a graph", auto, auto)))
        assertEquals(0, MermaidRepair.attemptsSoFar(listOf(auto, auto, "thanks")))
    }

    @Test
    fun stopsAfterThreeAttempts() {
        assertTrue(MermaidRepair.canRetry(listOf("q", auto, auto)))
        assertFalse(MermaidRepair.canRetry(listOf("q", auto, auto, auto)))
    }

    @Test
    fun promptIncludesErrorAndInstruction() {
        assertTrue(auto.contains("Parse error on line 3"))
        assertTrue(auto.contains("```mermaid"))
    }
}
