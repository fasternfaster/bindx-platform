package org.bindx.chat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveContextTokenThrottleTest {

    @Test
    fun firstConsiderAlwaysPublishes() {
        var now = 1_000L
        val throttle = LiveContextTokenThrottle(minIntervalMs = 150L, clockMs = { now })
        assertTrue(throttle.consider(40))
        assertEquals(40, throttle.published)
    }

    @Test
    fun considerThrottlesWithinInterval() {
        var now = 1_000L
        val throttle = LiveContextTokenThrottle(minIntervalMs = 150L, clockMs = { now })
        assertTrue(throttle.consider(10))
        now = 1_050L
        assertFalse(throttle.consider(20))
        assertEquals(10, throttle.published)
        now = 1_160L
        assertTrue(throttle.consider(30))
        assertEquals(30, throttle.published)
    }

    @Test
    fun snapBypassesThrottle() {
        var now = 1_000L
        val throttle = LiveContextTokenThrottle(minIntervalMs = 150L, clockMs = { now })
        assertTrue(throttle.consider(10))
        now = 1_020L
        assertTrue(throttle.snap(99))
        assertEquals(99, throttle.published)
    }

    @Test
    fun snapNoOpWhenUnchanged() {
        var now = 1_000L
        val throttle = LiveContextTokenThrottle(minIntervalMs = 150L, clockMs = { now })
        assertTrue(throttle.consider(50))
        now = 1_010L
        assertFalse(throttle.snap(50))
        assertEquals(50, throttle.published)
    }

    @Test
    fun calculateActiveTokensIncludesStreamingPartialText() {
        val tree = ConversationTree()
        val user = tree.addRootMessage("USER", "Hello world!!") // 13 chars -> est 3
        val ai = tree.appendChild(user.id, "AI", "")
        ai.isGenerating = true
        // No completionTokens yet: estimate from partial text length / 4
        ai.text = "x".repeat(400) // -> 100 tokens
        val live = tree.calculateActiveTokens()
        assertTrue(live >= 100)
        // After turn end, authoritative completionTokens snap can differ
        ai.completionTokens = 120
        ai.isGenerating = false
        assertEquals(120 + (user.text.length / 4).coerceAtLeast(1), tree.calculateActiveTokens())
    }
}
