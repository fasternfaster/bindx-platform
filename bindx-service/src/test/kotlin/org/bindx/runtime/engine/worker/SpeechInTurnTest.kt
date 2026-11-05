package org.bindx.runtime.engine.worker

import org.bindx.runtime.engine.SessionSlotMemory
import org.bindx.runtime.engine.SlotDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechInTurnTest {
    /** A fake chat KV: "chat" is the saved state; clear empties it; restore puts it back unless told to fail. */
    private class FakeKv(val failRestore: Boolean = false) : SpeechInTurn.ThrowawayKv {
        var kv = "chat"
        val calls = mutableListOf<String>()
        override fun save(): ByteArray? = kv.toByteArray().also { calls += "save" }
        override fun clear() {
            calls += "clear"
            kv = ""
        }
        override fun restore(saved: ByteArray): Boolean {
            calls += "restore"
            if (failRestore) return false
            kv = String(saved)
            return true
        }
    }

    private fun chatSlots(): SessionSlotMemory = SessionSlotMemory().apply {
        bindModel("m")
        switchTo("101:org.bindx.chat:chat-1", null, permissibleBytes = 0L)
        commit("Hello", "hi there")
    }

    @Test
    fun cancelledTranscriptionStillRestoresTheChatKv() {
        val kv = FakeKv()
        val slots = chatSlots()
        val turns = slots.activeTurns.toList()
        var threw = false
        try {
            SpeechInTurn.throwaway(kv, slots) {
                assertEquals("", kv.kv)
                throw kotlin.coroutines.cancellation.CancellationException("Generation stopped by user")
            }
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            threw = true
        }
        assertTrue(threw)
        assertEquals(listOf("save", "clear", "restore"), kv.calls)
        assertEquals("chat", kv.kv)
        assertEquals(turns, slots.activeTurns)
    }

    @Test
    fun listenerStoppedTranscriptionRestoresTheChatKv() {
        // The token listener returned false (client cancelled): generate returns false, the KV is put back.
        val kv = FakeKv()
        val slots = chatSlots()
        val turns = slots.activeTurns.toList()
        assertFalse(SpeechInTurn.throwaway(kv, slots) { false })
        assertEquals("chat", kv.kv)
        assertEquals(turns, slots.activeTurns)
    }

    @Test
    fun cancelWithAFailedRestoreClearsTheTurns() {
        val kv = FakeKv(failRestore = true)
        val slots = chatSlots()
        var reported = false
        try {
            SpeechInTurn.throwaway(kv, slots, onRestoreFailed = { reported = true }) {
                throw kotlin.coroutines.cancellation.CancellationException("stopped")
            }
        } catch (_: kotlin.coroutines.cancellation.CancellationException) {
        }
        assertTrue(reported)
        assertTrue(slots.activeTurns.isEmpty())
    }

    @Test
    fun failedSaveNeverTouchesTheChatKv() {
        val kv = object : SpeechInTurn.ThrowawayKv {
            var cleared = false
            override fun save(): ByteArray? = null
            override fun clear() {
                cleared = true
            }
            override fun restore(saved: ByteArray): Boolean = true
        }
        var ran = false
        try {
            SpeechInTurn.throwaway(kv, chatSlots()) { ran = true }
        } catch (_: IllegalStateException) {
        }
        assertFalse(ran)
        assertFalse(kv.cleared)
    }

    @Test
    fun noClipsIsNeverAProblem() {
        assertNull(SpeechInTurn.engineProblem(0, liteRt = false, liteRtHears = false, llama = false, llamaHasProjector = false))
    }

    @Test
    fun liteRtNeedsItsAudioEncoder() {
        assertNull(SpeechInTurn.engineProblem(1, liteRt = true, liteRtHears = true, llama = false, llamaHasProjector = false))
        assertEquals(
            "This LiteRT model has no audio encoder, so it cannot hear the attached audio clip.",
            SpeechInTurn.engineProblem(1, liteRt = true, liteRtHears = false, llama = false, llamaHasProjector = false),
        )
    }

    @Test
    fun llamaNeedsAPairedProjector() {
        assertNull(SpeechInTurn.engineProblem(2, liteRt = false, liteRtHears = false, llama = true, llamaHasProjector = true))
        assertEquals(
            "This model has no paired mmproj with an audio encoder, so it cannot hear the 2 attached audio clips.",
            SpeechInTurn.engineProblem(2, liteRt = false, liteRtHears = false, llama = true, llamaHasProjector = false),
        )
        assertEquals(
            "The loaded engine cannot take audio, so it cannot hear the attached audio clip.",
            SpeechInTurn.engineProblem(1, liteRt = false, liteRtHears = false, llama = false, llamaHasProjector = false),
        )
    }

    @Test
    fun speechInTurnsAreNeverCommittedAsWarmSlots() {
        assertTrue(SpeechInTurn.commits(silent = false, audioCount = 0, imageCount = 0, llama = true, oneShot = false))
        assertFalse(SpeechInTurn.commits(silent = false, audioCount = 1, imageCount = 0, llama = true, oneShot = false))
        assertFalse(SpeechInTurn.commits(silent = false, audioCount = 1, imageCount = 0, llama = false, oneShot = false))
        // Unchanged rules for turns without audio.
        assertFalse(SpeechInTurn.commits(silent = true, audioCount = 0, imageCount = 0, llama = true, oneShot = false))
        assertFalse(SpeechInTurn.commits(silent = false, audioCount = 0, imageCount = 1, llama = false, oneShot = false))
        assertTrue(SpeechInTurn.commits(silent = false, audioCount = 0, imageCount = 1, llama = true, oneShot = false))
        assertFalse(SpeechInTurn.commits(silent = false, audioCount = 0, imageCount = 0, llama = true, oneShot = true))
    }

    @Test
    fun silentTurnWithClipsIsATranscriptionWithThinkingOff() {
        assertTrue(SpeechInTurn.isTranscription(silent = true, audioCount = 1))
        assertFalse(SpeechInTurn.isTranscription(silent = false, audioCount = 1))
        assertFalse(SpeechInTurn.isTranscription(silent = true, audioCount = 0))
        assertNull(SpeechInTurn.transcriptionProblem(silent = true, audioCount = 1, imageCount = 0, maxThoughtTokens = 0))
        assertEquals(
            "An STT transcription runs with thinking off, not maxThoughtTokens=-1.",
            SpeechInTurn.transcriptionProblem(silent = true, audioCount = 1, imageCount = 0, maxThoughtTokens = -1),
        )
        assertEquals(
            "An STT transcription carries audio only, not images.",
            SpeechInTurn.transcriptionProblem(silent = true, audioCount = 1, imageCount = 1, maxThoughtTokens = 0),
        )
        // A chat speech-in turn (not silent) keeps the model's thinking setting.
        assertNull(SpeechInTurn.transcriptionProblem(silent = false, audioCount = 1, imageCount = 0, maxThoughtTokens = -1))
    }

    @Test
    fun transcriptionBetweenTwoChatTurnsLeavesTheWarmCacheKey() {
        val slots = SessionSlotMemory()
        slots.bindModel("gemma-4-E2B_q4_0-it")
        val chat = "101:org.bindx.chat:chat-1"
        slots.switchTo(chat, null, permissibleBytes = 0L)
        val media = "media-key-1"
        slots.commit("Hello", "hi there", media)
        val idBefore = slots.activeId
        val turnsBefore = slots.activeTurns.toList()
        // The transcription: never committed, never switched; its KV was restored.
        assertFalse(SpeechInTurn.commits(silent = true, audioCount = 1, imageCount = 0, llama = true, oneShot = false))
        assertFalse(SpeechInTurn.commits(silent = true, audioCount = 1, imageCount = 0, llama = false, oneShot = false))
        SpeechInTurn.afterTranscription(slots, restored = true)
        assertEquals(idBefore, slots.activeId)
        assertEquals(turnsBefore, slots.activeTurns)
        val next = slots.decide("User: Hello\nAssistant: hi there\n\nUser: And the river?", media)
        assertTrue(next is SlotDecision.WarmSuffix)
        assertEquals("And the river?", (next as SlotDecision.WarmSuffix).userText)
    }

    @Test
    fun failedRestoreMakesTheNextChatTurnReadEverything() {
        val slots = SessionSlotMemory()
        slots.bindModel("m")
        slots.switchTo("101:org.bindx.chat:chat-1", null, permissibleBytes = 0L)
        slots.commit("Hello", "hi there")
        SpeechInTurn.afterTranscription(slots, restored = false)
        assertEquals("101:org.bindx.chat:chat-1", slots.activeId)
        assertFalse(slots.decide("User: Hello\nAssistant: hi there\n\nUser: And the river?") is SlotDecision.WarmSuffix)
    }

    @Test
    fun emptyAudioTurnNamesTheEncoder() {
        assertEquals(
            "Could not hear the attached audio clip with the LiteRT audio encoder.",
            EmptyTurnMessage.of(0, "", liteRt = true, warm = false, audioCount = 1),
        )
        assertEquals(
            "Could not hear the 3 attached audio clips with the projector's audio encoder.",
            EmptyTurnMessage.of(1, "attached image", liteRt = false, warm = false, audioCount = 3),
        )
        assertEquals(
            "Could not read the attached image with the loaded vision projector.",
            EmptyTurnMessage.of(1, "attached image", liteRt = false, warm = false),
        )
    }

    private val appPrompt = "Transcribe the audio verbatim. Output only the transcript."

    @Test
    fun lfm3TranscriptionUsesTheModelsAsrPresetNotTheAppPrompt() {
        // LFM3-Audio/Omni described the clip with the app prompt (emulator 2026-10-28); their preset is
        // system "Perform ASR in English." with an empty user turn, which native fills with the audio marker.
        assertEquals(
            "System: Perform ASR in English.\n\n",
            SpeechInTurn.transcriptionPrompt(appPrompt, "Perform ASR in English." to ""),
        )
    }

    @Test
    fun modelWithoutAsrPresetKeepsTheAppPrompt() {
        assertEquals(appPrompt, SpeechInTurn.transcriptionPrompt(appPrompt, null))
        assertEquals(appPrompt, SpeechInTurn.transcriptionPrompt(appPrompt, "  " to "Transcribe audio to text"))
    }

    @Test
    fun asrPresetAsksForEnglish() {
        assertEquals("en", SpeechInTurn.ASR_LANGUAGE)
    }

    @Test
    fun asrGenerationIsAudioEncodePlusTranscriptDecode() {
        assertEquals(300L + 700L, SpeechInTurn.asrGenerationMs(true, audioEncodeMs = 300, durationMs = 1500, ttftMs = 800))
        assertEquals(0L, SpeechInTurn.asrGenerationMs(true, audioEncodeMs = 0, durationMs = 1500, ttftMs = 800))
        assertEquals(0L, SpeechInTurn.asrGenerationMs(false, audioEncodeMs = 300, durationMs = 1500, ttftMs = 800))
        assertEquals(0L, SpeechInTurn.asrGenerationMs(true, audioEncodeMs = 300, durationMs = 1500, ttftMs = -1))
    }

    @Test
    fun silentTurnWithoutClipsIsNeverATranscription() {
        assertFalse(SpeechInTurn.isTranscription(silent = true, audioCount = 0))
        assertNull(SpeechInTurn.transcriptionProblem(silent = true, audioCount = 0, imageCount = 0, maxThoughtTokens = 0))
    }
}
