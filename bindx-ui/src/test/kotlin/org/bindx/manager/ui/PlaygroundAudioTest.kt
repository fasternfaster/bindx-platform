package org.bindx.manager.ui

import org.bindx.core.AudioMemoryHelper
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.manager.ui.components.playground.ChatRole
import org.bindx.manager.ui.components.playground.PlaygroundAudio
import org.bindx.manager.ui.components.playground.PlaygroundChatMessage
import org.bindx.manager.ui.components.playground.VisionPlaygroundDefaults
import org.bindx.manager.ui.components.playground.buildMultiTurnPrompt
import org.bindx.manager.ui.model.PlaygroundModel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PlaygroundAudioTest {
    private fun model(modality: String, csv: String, id: String = "gemma-4-E2B-it") = PlaygroundModel(id = id, displayName = id, modality = modality, modalitiesCsv = csv)

    private fun request(prompt: String = "") = InferenceRequest(requestId = "r1", prompt = prompt, modality = Modality.TEXT_LLM, preferredModelId = "gemma-4-E2B-it")

    private fun clipOf(seconds: Double, rate: Int = AudioMemoryHelper.SAMPLE_RATE): ByteArray {
        val wav = AudioMemoryHelper.toWavPcm16(FloatArray((seconds * AudioMemoryHelper.SAMPLE_RATE).toInt()) { 0.25f })
        if (rate != AudioMemoryHelper.SAMPLE_RATE) {
            java.nio.ByteBuffer.wrap(wav, 24, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(rate)
        }
        return wav
    }

    @Test
    fun micShowsOnlyForATextOrVisionEntryWhoseModelIsTaggedStt() {
        assertTrue(PlaygroundAudio.hears(model(Modality.TEXT_LLM, "TEXT_LLM,VISION,STT")))
        assertTrue(PlaygroundAudio.hears(model(Modality.VISION, "TEXT_LLM; vision; stt")))
        assertTrue(PlaygroundAudio.hears(model("VIDEO", "TEXT_LLM,VISION,VIDEO,STT,TTS")))
        assertFalse("no audio encoder, no mic", PlaygroundAudio.hears(model(Modality.TEXT_LLM, "TEXT_LLM,VISION", id = "gemma-4-E4B-it")))
        assertFalse("the name is never enough", PlaygroundAudio.hears(model(Modality.TEXT_LLM, "", id = "gemma-4-E2B-it-audio")))
        assertFalse("the STT Playground has its own recorder", PlaygroundAudio.hears(model(Modality.STT, "STT")))
        assertFalse(PlaygroundAudio.hears(model(Modality.TEXT_LLM, "SSTT,STTX")))
    }

    @Test
    fun aRecordingBecomesOneClipOfItsLength() {
        val clip = PlaygroundAudio.clipFromWav(clipOf(2.4))
        assertEquals(38_400, clip.samples.size)
        assertEquals(2_400L, clip.durationMs)
        assertEquals(0.25f, clip.samples[0], 0.001f)
    }

    @Test
    fun aRecordingOutsideTheSpokeLimitsIsRefusedNotTrimmed() {
        for ((wav, why) in listOf(
            clipOf(30.5) to "over 30 s",
            clipOf(1.0, rate = 44_100) to "not 16 kHz",
            AudioMemoryHelper.toWavPcm16(FloatArray(0)) to "no samples",
            ByteArray(8) to "not a WAV",
        )) {
            try {
                PlaygroundAudio.clipFromWav(wav)
                fail("accepted a recording that is $why")
            } catch (_: IllegalArgumentException) {
            }
        }
        assertEquals(30_000L, PlaygroundAudio.clipFromWav(clipOf(30.0)).durationMs)
        assertTrue(PlaygroundAudio.RECORDER_CAP_MS < AudioMemoryHelper.MAX_CLIP_SECONDS * 1000L)
    }

    @Test
    fun tenClipsIsTheMostPerTurn() {
        assertNull(PlaygroundAudio.addProblem(9))
        assertTrue(PlaygroundAudio.addProblem(10)!!.contains("10"))
    }

    @Test
    fun anAudioOnlyTurnCanBeSentWithAnEmptyPrompt() {
        assertFalse(PlaygroundAudio.canSend("  ", 0, 0))
        assertTrue(PlaygroundAudio.canSend("", 0, 1))
        assertTrue(PlaygroundAudio.canSend("", 1, 0))
        assertTrue(PlaygroundAudio.canSend("hi", 0, 0))
        assertEquals("audio alone stays an empty prompt", "", VisionPlaygroundDefaults.effectivePrompt("", 0, 2))
        assertEquals(VisionPlaygroundDefaults.DEFAULT_VISION_PROMPT, VisionPlaygroundDefaults.effectivePrompt("", 1, 2))
        assertEquals("What did I say?", VisionPlaygroundDefaults.effectivePrompt(" What did I say? ", 0, 1))
    }

    @Test
    fun clipsGoOnAudioMemoriesInOrderWithThePrompt() {
        val a = PlaygroundAudio.clipFromWav(clipOf(1.0))
        val b = PlaygroundAudio.clipFromWav(clipOf(2.0))
        var seen: List<AudioMemoryHelper.AudioInput>? = null
        val base = request("Summarize what I said")
        val sent = PlaygroundAudio.withAudio(base, listOf(a, b)) { req, inputs ->
            seen = inputs
            req.copy(prompt = req.prompt + " [attached]")
        }
        assertEquals("Summarize what I said [attached]", sent.prompt)
        assertEquals(2, seen!!.size)
        assertArrayEquals(a.samples, seen!![0].samples, 0f)
        assertArrayEquals(b.samples, seen!![1].samples, 0f)
        assertEquals(AudioMemoryHelper.SAMPLE_RATE, seen!![0].sampleRate)
        assertEquals(1, seen!![0].channels)
    }

    @Test
    fun noClipsLeavesTheRequestAsItIs() {
        val base = request("hi")
        assertSame(
            base,
            PlaygroundAudio.withAudio(base, emptyList()) { _, _ ->
                fail("attached nothing")
                base
            },
        )
    }

    @Test
    fun elevenClipsFailBeforeAnyRegionIsMade() {
        val clips = List(11) { PlaygroundAudio.clipFromWav(clipOf(0.5)) }
        try {
            PlaygroundAudio.withAudio(request(), clips) { _, _ ->
                fail("attach ran")
                request()
            }
            fail("11 clips accepted")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!, e.message!!.contains("Too many audio clips"))
        }
    }

    @Test
    fun theBubbleAndLaterHistoryNoteTheAudio() {
        assertEquals("[Audio: 1 clip, 2.4 s]", PlaygroundAudio.bubbleText("", 1, 2_400L))
        assertEquals("[Audio: 2 clips, 5.0 s]\nWhat language?", PlaygroundAudio.bubbleText("What language?", 2, 5_000L))
        assertEquals("plain", PlaygroundAudio.bubbleText("plain", 0, 0L))
        val history = listOf(
            PlaygroundChatMessage(role = ChatRole.USER, text = "", audioClips = 1, audioMs = 2_400L),
            PlaygroundChatMessage(role = ChatRole.ASSISTANT, text = "You said hello."),
        )
        val prompt = buildMultiTurnPrompt(history, "And then?")
        assertEquals("User: [Attached 1 audio clip(s)] \nAssistant: You said hello.\nUser: And then?", prompt)
        val vision = VisionPlaygroundDefaults.buildVisionTurnPrompt(history, "And then?", attachmentCount = 0, audioCount = 0)
        assertTrue(vision, vision.startsWith("User: [Attached 1 audio clip(s)] \n"))
    }
}
