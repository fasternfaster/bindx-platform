package org.bindx.runtime.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionCacheTest {
    @Test
    fun firstTurnUserRewriteIsAWarmHit() {
        val slots = SessionSlotMemory()
        slots.bindModel("m")
        slots.switchTo("101:org.bindx.chat:chat-1", null, permissibleBytes = 0L)
        slots.commit("Hello", "hi there")
        val next = "User: Hello\nAssistant: hi there\n\nUser: And the river?"
        val decision = slots.decide(next)
        assertTrue(decision is SlotDecision.WarmSuffix)
        assertEquals("And the river?", (decision as SlotDecision.WarmSuffix).userText)
    }

    @Test
    fun editedAssistantTextIsAFullPrefill() {
        val stored = SessionCache.committedTurns("Hello", "hi there")
        val edited = "User: Hello\nAssistant: a different reply\n\nUser: Next"
        assertTrue(SessionCache.decide(stored, edited) is SlotDecision.FullPrefill)
    }

    @Test
    fun ephemeralSessionIsOneShot() {
        assertTrue(SessionCache.isOneShot("10218:org.bindx.chat:ephemeral-abc"))
        assertTrue(SessionCache.isOneShot(""))
        assertFalse(SessionCache.isOneShot("10218:org.bindx.chat:chat-file"))
    }

    @Test
    fun thoughtTagsAreStrippedFromTheStoredAssistantTurn() {
        val stored = SessionCache.committedTurns("Hello", "<think>secret</think> hi")
        val next = "User: Hello\nAssistant: hi\n\nUser: Next"
        assertTrue(SessionCache.decide(stored, next) is SlotDecision.WarmSuffix)
    }

    @Test
    fun fullClientTranscriptIsNotDoubled() {
        val previous = "User: Hello\nAssistant: hi\n\nUser: Next"
        val client = "$previous\nAssistant: sure\n\nUser: More"
        val rows = listOf(AuditReplayRow(previous, "sure"))
        assertEquals(client, SessionCache.promptForWorker(client, rows))
    }

    @Test
    fun nullTextColumnStartsEmpty() {
        val rows = listOf(
            AuditReplayRow("Hello", "hi"),
            AuditReplayRow(null, null),
        )
        assertEquals("only new", SessionCache.promptForWorker("only new", rows))
    }

    @Test
    fun silentRowIsNotAReplaySource() {
        val rows = listOf(AuditReplayRow("secret", "title", silent = true))
        assertEquals("only new", SessionCache.promptForWorker("only new", rows))
    }

    @Test
    fun deltaClientIsRebuiltFromAudit() {
        val rows = listOf(AuditReplayRow("Hello", "hi"))
        val built = SessionCache.promptForWorker("Next", rows)
        assertEquals("User: Hello\nAssistant: hi\n\nUser: Next", built)
    }

    @Test
    fun secondDeltaExtendsTheStoredTurns() {
        val first = listOf(AuditReplayRow("Hello", "hi"))
        val sent = SessionCache.promptForWorker("Next", first)
        val stored = SessionCache.committedTurns(sent, "ok")
        val rows = listOf(
            AuditReplayRow("Hello", "hi"),
            AuditReplayRow("Next", "ok"),
        )
        val built = SessionCache.promptForWorker("Again", rows)
        assertEquals(
            "User: Hello\nAssistant: hi\n\nUser: Next\nAssistant: ok\n\nUser: Again",
            built,
        )
        val decision = SessionCache.decide(stored, built)
        assertTrue(decision is SlotDecision.WarmSuffix)
        assertEquals("Again", (decision as SlotDecision.WarmSuffix).userText)
    }

    @Test
    fun parkedCopyIsDroppedWhenItDoesNotFit() {
        assertFalse(SessionCache.keepParkedCopy(stateBytes = 800, permissibleBytes = 100))
        assertTrue(SessionCache.keepParkedCopy(stateBytes = 80, permissibleBytes = 100))
        val slots = SessionSlotMemory()
        slots.bindModel("m")
        slots.switchTo("a", null, permissibleBytes = 100)
        slots.commit("Hello", "hi")
        val tooBig = ByteArray(800)
        val switched = slots.switchTo("b", tooBig, permissibleBytes = 100)
        assertTrue(switched is SessionSlotMemory.Switch.Fresh)
        assertEquals(0, slots.parkedCount())
        val back = slots.switchTo("a", ByteArray(10), permissibleBytes = 100)
        assertTrue(back is SessionSlotMemory.Switch.Fresh)
    }

    @Test
    fun litertKeepsOneParkedTurnListWithoutBytes() {
        val slots = SessionSlotMemory()
        slots.bindModel("m")
        slots.switchTo("a", null, permissibleBytes = 0L, retainPrevious = true)
        slots.commit("Hello", "hi")
        val switched = slots.switchTo("b", null, permissibleBytes = 0L, retainPrevious = true)
        assertTrue(switched is SessionSlotMemory.Switch.Fresh)
        assertEquals(1, slots.parkedCount())
        val back = slots.switchTo("a", null, permissibleBytes = 0L, retainPrevious = true)
        assertTrue(back is SessionSlotMemory.Switch.Restore)
        assertEquals(0, (back as SessionSlotMemory.Switch.Restore).state.size)
        assertEquals("hi", slots.activeTurns.last().text)
    }

    @Test
    fun adoptPutsTheResidentSlotBack() {
        val slots = SessionSlotMemory()
        slots.bindModel("m")
        slots.switchTo("a", null, permissibleBytes = 100L)
        slots.commit("Hello", "hi")
        slots.switchTo("b", ByteArray(8), permissibleBytes = 100L)
        slots.commit("Next", "ok")
        slots.reparkActive(ByteArray(8), permissibleBytes = 100L)
        slots.adopt("a", listOf(SessionTurn(SessionRole.USER, "Hello"), SessionTurn(SessionRole.ASSISTANT, "hi")))
        assertEquals("a", slots.activeId)
        assertEquals("hi", slots.activeTurns.last().text)
        assertEquals(1, slots.parkedCount())
    }

    @Test
    fun differentModelDropsSlots() {
        val slots = SessionSlotMemory()
        slots.bindModel("m1")
        slots.switchTo("a", null, permissibleBytes = 0)
        slots.commit("Hello", "hi")
        slots.bindModel("m2")
        assertEquals(null, slots.activeId)
        assertTrue(slots.activeTurns.isEmpty())
    }

    private fun images(vararg fill: Int): List<java.nio.ByteBuffer> = fill.map { value -> java.nio.ByteBuffer.wrap(ByteArray(16) { value.toByte() }) }

    private fun key(vararg fill: Int, width: Int = 2, height: Int = 2): String = SessionCache.mediaKey(images(*fill), fill.map { width }, fill.map { height })

    @Test
    fun noImagesIsAnEmptyMediaKey() {
        assertEquals("", SessionCache.mediaKey(emptyList(), emptyList(), emptyList()))
    }

    @Test
    fun mediaKeyFollowsBytesCountAndSize() {
        assertEquals(key(1, 2, 3), key(1, 2, 3))
        assertTrue(key(1, 2, 3) != key(1, 2, 4))
        assertTrue(key(1, 2, 3) != key(1, 2))
        assertTrue(key(1, 2, 3) != key(3, 2, 1))
        assertTrue(key(1, width = 2, height = 8) != key(1, width = 4, height = 4))
    }

    @Test
    fun followUpWithTheSameImagesIsAWarmHit() {
        val photos = key(1, 2, 3)
        val stored = SessionCache.committedTurns("Describe these", "three photos", photos)
        val next = "User: Describe these\nAssistant: three photos\n\nUser: What colour is the car?"
        val decision = SessionCache.decide(stored, next, photos)
        assertTrue(decision is SlotDecision.WarmSuffix)
        assertEquals("What colour is the car?", (decision as SlotDecision.WarmSuffix).userText)
    }

    @Test
    fun followUpWithDifferentOrMissingImagesIsAFullPrefill() {
        val stored = SessionCache.committedTurns("Describe these", "three photos", key(1, 2, 3))
        val next = "User: Describe these\nAssistant: three photos\n\nUser: And now?"
        assertTrue(SessionCache.decide(stored, next, key(1, 2, 3, 4)) is SlotDecision.FullPrefill)
        assertTrue(SessionCache.decide(stored, next, key(1, 2, 9)) is SlotDecision.FullPrefill)
        // A text-only follow-up that lost the images must re-read them, never answer from a slot that has none.
        assertTrue(SessionCache.decide(stored, next, "") is SlotDecision.FullPrefill)
    }

    @Test
    fun textSlotDoesNotWarmAnImageTurn() {
        val stored = SessionCache.committedTurns("Hello", "hi")
        val next = "User: Hello\nAssistant: hi\n\nUser: And this picture?"
        assertTrue(SessionCache.decide(stored, next, key(5)) is SlotDecision.FullPrefill)
    }

    @Test
    fun coldReloadHasNoStoredTurnsSoItIsAFullPrefill() {
        val next = "User: Describe these\nAssistant: three photos\n\nUser: What colour is the car?"
        assertTrue(SessionCache.decide(emptyList(), next, key(1, 2, 3)) is SlotDecision.FullPrefill)
    }

    @Test
    fun regenerateOfACommittedImageTurnIsAFullPrefill() {
        val photos = key(1, 2, 3)
        val stored = SessionCache.committedTurns("Describe these", "three photos", photos)
        // Regenerating turn 1 sends the same prompt again; the stored turn count does not advance by one.
        assertTrue(SessionCache.decide(stored, "Describe these", photos) is SlotDecision.FullPrefill)
    }

    @Test
    fun mediaKeySurvivesAParkAndRestore() {
        val photos = key(1, 2, 3)
        val slots = SessionSlotMemory()
        slots.bindModel("m")
        slots.switchTo("a", null, permissibleBytes = 100L)
        slots.commit("Describe these", "three photos", photos)
        slots.switchTo("b", ByteArray(8), permissibleBytes = 100L)
        slots.commit("Other chat", "ok")
        val back = slots.switchTo("a", ByteArray(8), permissibleBytes = 100L)
        assertTrue(back is SessionSlotMemory.Switch.Restore)
        val next = "User: Describe these\nAssistant: three photos\n\nUser: Which one had the dog?"
        assertTrue(slots.decide(next, photos) is SlotDecision.WarmSuffix)
        assertTrue(slots.decide(next, key(1, 2)) is SlotDecision.FullPrefill)
    }

    @Test
    fun parseTemplateTurnsSplitsMultiTurnAndMergesSameRole() {
        val prompt =
            "System: Be brief.\n\n" +
                "[Context Memory Anchor: prior summary]\n\n" +
                "User: Hi\n" +
                "Assistant: Hello!\n\n" +
                "Assistant: Anything else?\n\n" +
                "User: Yes"
        val turns = SessionCache.parseTemplateTurns(prompt)
        assertEquals(
            listOf(
                SessionTurn(SessionRole.SYSTEM, "Be brief."),
                SessionTurn(SessionRole.USER, "[Context Memory Anchor: prior summary]\n\nHi"),
                SessionTurn(SessionRole.ASSISTANT, "Hello!\n\nAnything else?"),
                SessionTurn(SessionRole.USER, "Yes"),
            ),
            turns,
        )
    }

    @Test
    fun parseTemplateTurnsGuardsTurnOneWithoutUserMarker() {
        val prompt = "Please parse this log:\nAssistant: hello"
        val turns = SessionCache.parseTemplateTurns(prompt)
        assertEquals(listOf(SessionTurn(SessionRole.USER, prompt)), turns)
    }
}
