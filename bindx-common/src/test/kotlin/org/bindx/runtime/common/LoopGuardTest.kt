package org.bindx.runtime.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoopGuardTest {
    @Test
    fun `detects short exact cycle after 3 repeats`() {
        val guard = LoopGuard(LoopGuardMode.BALANCED)
        val prefix = List(24) { "word$it " }
        prefix.forEach { assertNull(guard.onToken(it)) }

        val cycle = listOf("a ", "bolt ", "saw ")
        var detected: LoopDetection? = null
        repeat(4) {
            for (tok in cycle) {
                detected = guard.onToken(tok) ?: detected
            }
        }
        assertNotNull(detected)
        assertEquals(LoopKind.EXACT_PERIOD, detected!!.kind)
        assertEquals(3, detected!!.periodTokens)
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
