package org.bindx.runtime.engine

import org.bindx.runtime.engine.worker.SpeechInTurn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionImageMemoryTest {
    @Test
    fun decideWithAllowMediaReuseHitsOnTextOnlyFollowUp() {
        val slots = SessionSlotMemory()
        slots.bindModel("gemma-4-e2b")
        slots.switchTo("s1", capture = null, permissibleBytes = 1_000_000L)
        slots.commit("How many shapes?", "Three.", mediaKey = "img_hash_1")

        val followUp = "User: How many shapes?\nAssistant: Three.\n\nUser: What color is the right one?"
        val hit = slots.decide(followUp, mediaKey = "", allowMediaReuse = true)
        assertEquals(SlotDecision.WarmSuffix("What color is the right one?"), hit)

        val missWhenDisallowed = slots.decide(followUp, mediaKey = "", allowMediaReuse = false)
        assertEquals(SlotDecision.FullPrefill, missWhenDisallowed)
    }

    @Test
    fun decideWithAllowMediaReuseHitsOnIncrementalImageAppend() {
        val slots = SessionSlotMemory()
        slots.bindModel("lfm3-vl")
        slots.switchTo("s1", capture = null, permissibleBytes = 1_000_000L)
        slots.commit("First image?", "Red circle.", mediaKey = "img_hash_1")

        val followUp = "User: First image?\nAssistant: Red circle.\n\nUser: Compare with this second image."
        val hit = slots.decide(followUp, mediaKey = "img_hash_2", allowMediaReuse = true)
        assertEquals(SlotDecision.WarmSuffix("Compare with this second image."), hit)

        val combined = SessionCache.combineMediaKeys(slots.activeMediaKey(), "img_hash_2")
        assertTrue(combined.isNotEmpty())
        assertFalse(combined == "img_hash_1")
        assertFalse(combined == "img_hash_2")
    }

    @Test
    fun decideWithAllowMediaReuseMissesOnEditedHistoryOrMissingMedia() {
        val slots = SessionSlotMemory()
        slots.switchTo("s1", capture = null, permissibleBytes = 1_000_000L)
        slots.commit("Text only", "Reply", mediaKey = "")

        val followUp = "User: Text only\nAssistant: Reply\n\nUser: Next?"
        // Still hits text-only warm suffix when no media was stored, but activeMediaKey is empty.
        assertEquals("", slots.activeMediaKey())
        assertEquals(SlotDecision.WarmSuffix("Next?"), slots.decide(followUp, allowMediaReuse = true))

        slots.commit("With image", "Red", mediaKey = "img_hash_1")
        val edited = "User: Different question\nAssistant: Red\n\nUser: Next?"
        assertEquals(SlotDecision.FullPrefill, slots.decide(edited, allowMediaReuse = true))
    }

    @Test
    fun decideWithAllowMediaReuseIgnoresSystemTimestampRollover() {
        val slots = SessionSlotMemory()
        slots.bindModel("gemma-4-e4b")
        slots.switchTo("s1", capture = null, permissibleBytes = 1_000_000L)
        val firstPrompt = "System: Current time is 19:33.\n\nUser: How many shapes?"
        slots.commit(firstPrompt, "Three.", mediaKey = "img_hash_1")

        val nextMinutePrompt = "System: Current time is 19:34.\n\nUser: How many shapes?\nAssistant: Three.\n\nUser: Color of right shape?"
        val hit = slots.decide(nextMinutePrompt, mediaKey = "", allowMediaReuse = true)
        assertEquals(SlotDecision.WarmSuffix("Color of right shape?"), hit)
    }

    @Test
    fun speechInTurnCommitsLiteRtImageTurns() {
        assertTrue(SpeechInTurn.commits(silent = false, audioCount = 0, imageCount = 1, llama = false, oneShot = false))
        assertTrue(SpeechInTurn.commits(silent = false, audioCount = 0, imageCount = 2, llama = true, oneShot = false))
        assertFalse(SpeechInTurn.commits(silent = true, audioCount = 0, imageCount = 1, llama = false, oneShot = false))
        assertFalse(SpeechInTurn.commits(silent = false, audioCount = 1, imageCount = 0, llama = false, oneShot = false))
        assertFalse(SpeechInTurn.commits(silent = false, audioCount = 0, imageCount = 1, llama = false, oneShot = true))
    }
}
