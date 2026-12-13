package org.bindx.runtime.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoopGuardTest {
    @Test
    fun `detects 8-token reasoning cycle after 3 repeats while ignoring short stutters`() {
        val guard = LoopGuard(LoopGuardMode.BALANCED)
        val prefix = List(48) { "word$it " }
        prefix.forEach { assertNull(guard.onToken(it)) }

        // 3-token markdown/stutter repeat should not trigger (minPeriod = 8)
        repeat(4) {
            assertNull(guard.onToken("---"))
            assertNull(guard.onToken("\n"))
            assertNull(guard.onToken("  "))
        }

        val cycle = List(8) { "loop$it " }
        var detected: LoopDetection? = null
        repeat(5) {
            for (tok in cycle) {
                detected = guard.onToken(tok) ?: detected
            }
        }
        assertNotNull(detected)
        assertEquals(LoopKind.EXACT_PERIOD, detected!!.kind)
        assertEquals(8, detected!!.periodTokens)
    }

    @Test
    fun `resets window across end-think so drafted answers do not false-positive`() {
        val guard = LoopGuard(LoopGuardMode.BALANCED)
        assertNull(guard.onToken("<think>"))
        assertTrue(guard.inThinking)

        val draft = List(40) { "answer$it " }
        draft.forEach { assertNull(guard.onToken(it)) }
        assertNull(guard.onToken("</think>"))
        assertFalse(guard.inThinking)

        // Repeating the exact 40-token draft right after </think> must NOT trigger LoopGuard.
        draft.forEach { assertNull(guard.onToken(it)) }
    }

    @Test
    fun `detects 45-token exact cycle after 2 repeats inside thinking block`() {
        val guard = LoopGuard(LoopGuardMode.BALANCED)
        assertNull(guard.onToken("<think>"))
        assertTrue(guard.inThinking)

        val thoughtStart = List(10) { "Thinking$it " }
        thoughtStart.forEach { assertNull(guard.onToken(it)) }

        val block = List(45) { "item$it " }
        var detected: LoopDetection? = null
        repeat(3) {
            for (tok in block) {
                detected = guard.onToken(tok) ?: detected
            }
        }
        assertNotNull(detected)
        assertEquals(LoopKind.EXACT_PERIOD, detected!!.kind)
        assertEquals(45, detected!!.periodTokens)
        assertTrue(detected!!.inThinking)

        val cleaned = guard.cleanThoughtPrefix()
        assertTrue(cleaned.contains("Thinking0"))
        assertFalse(cleaned.endsWith("item44 "))
    }

    @Test
    fun `detects fuzzy permutation loop via compression or 4-gram check`() {
        val guard = LoopGuard(LoopGuardMode.BALANCED)
        var detected: LoopDetection? = null
        repeat(24) { idx ->
            val tokens = listOf(
                "Step ",
                "$idx: ",
                "Also ",
                "a ",
                "hammer, ",
                "a ",
                "bolt, ",
                "and ",
                "a ",
                "saw? ",
            )
            for (tok in tokens) {
                detected = guard.onToken(tok) ?: detected
            }
        }
        assertNotNull(detected)
        assertTrue(detected!!.kind == LoopKind.FUZZY_COMPRESSION || detected!!.kind == LoopKind.FUZZY_NGRAM)
    }

    @Test
    fun `normal varied prose does not trigger false positive`() {
        val guard = LoopGuard(LoopGuardMode.BALANCED)
        val prose = (
            "Mars appears red because its surface is rich in iron oxide, commonly called rust. " +
                "Over billions of years, iron-bearing minerals reacted with trace oxygen and sunlight. " +
                "Fine dust whipped up by seasonal winds suspends in the thin carbon dioxide atmosphere, " +
                "scattering light and giving the planet its iconic orange-red glow across craters and plains."
            ).split(" ").map { "$it " }
        for (tok in prose) {
            assertNull("Unexpected loop detection on normal prose at '$tok'", guard.onToken(tok))
        }
    }
}
