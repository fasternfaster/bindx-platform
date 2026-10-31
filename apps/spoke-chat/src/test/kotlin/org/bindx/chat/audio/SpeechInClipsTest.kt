package org.bindx.chat.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.bindx.chat.data.AttachmentItem
import org.bindx.core.AudioMemoryHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechInClipsTest {
    private fun wav(samples: Int, rate: Int = 16_000, channels: Int = 1, bits: Int = 16, format: Int = 1, fill: Short = 0): ByteArray {
        val data = samples * channels * (bits / 8)
        val b = ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + data).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(format.toShort()).putShort(channels.toShort())
        b.putInt(rate).putInt(rate * channels * bits / 8).putShort((channels * bits / 8).toShort()).putShort(bits.toShort())
        b.put("data".toByteArray()).putInt(data)
        repeat(data / 2) { b.putShort(fill) }
        return b.array()
    }

    private fun att(name: String, kind: String = "dictation", mime: String = "audio/wav") =
        AttachmentItem(name = name, mimeType = mime, uriString = "file:/x/$name", sourceKind = kind)

    @Test
    fun readsSixteenKhzMonoPcm16() {
        val pcm = SpeechInClips.pcm16FromWav(wav(3, fill = 16384))
        assertEquals(3, pcm.size)
        assertEquals(16384, pcm[0].toInt())
    }

    @Test
    fun refusesOtherFormats() {
        val rate = assertThrows(IllegalArgumentException::class.java) { SpeechInClips.pcm16FromWav(wav(4, rate = 44_100)) }
        assertTrue(rate.message!!.contains("44100 Hz"))
        assertThrows(IllegalArgumentException::class.java) { SpeechInClips.pcm16FromWav(wav(4, channels = 2)) }
        assertThrows(IllegalArgumentException::class.java) { SpeechInClips.pcm16FromWav(wav(4, bits = 32)) }
        assertThrows(IllegalArgumentException::class.java) { SpeechInClips.pcm16FromWav(wav(4, format = 3)) }
        assertThrows(IllegalArgumentException::class.java) { SpeechInClips.pcm16FromWav(ByteArray(64)) }
        val cut = wav(100).copyOf(60)
        assertThrows(IllegalArgumentException::class.java) { SpeechInClips.pcm16FromWav(cut) }
    }

    @Test
    fun splitsLongRecordingsIntoThirtySecondClips() {
        val pieces = SpeechInClips.split(ShortArray(AudioMemoryHelper.MAX_CLIP_SAMPLES * 2 + 5) { 16384 })
        assertEquals(listOf(AudioMemoryHelper.MAX_CLIP_SAMPLES, AudioMemoryHelper.MAX_CLIP_SAMPLES, 5), pieces.map { it.size })
        assertEquals(0.5f, pieces[2][0], 0f)
    }

    @Test
    fun clipsFollowAttachmentOrderAndSkipNonDictation() {
        val files = mapOf("dictation_a.wav" to wav(10), "clip_1_of_2.wav" to wav(20), "clip_2_of_2.wav" to wav(30))
        val list = listOf(
            att("photo.jpg", kind = "camera", mime = "image/jpeg"),
            att("dictation_a.wav"),
            att("song.mp3", kind = "file", mime = "audio/mpeg"),
            att("clip_1_of_2.wav", kind = "dictation-clip"),
            att("clip_2_of_2.wav", kind = "dictation-clip"),
        )
        val clips = SpeechInClips.clipsFor(list) { files.getValue(it.name) }
        assertEquals(listOf(10, 20, 30), clips.map { it.samples.size })
        assertFalse(SpeechInClips.isDictationAudio(list[2]))
    }

    @Test
    fun badRecordingNamesTheFile() {
        val e = assertThrows(IllegalArgumentException::class.java) {
            SpeechInClips.clipsFor(listOf(att("dictation_b.wav"))) { wav(4, channels = 2) }
        }
        assertTrue(e.message!!.startsWith("dictation_b.wav: "))
    }

    @Test
    fun attachToggleOnlyDecidesTheRawRecording() {
        val rec = att("dictation_1.wav")
        val photo = att("photo.jpg", kind = "camera", mime = "image/jpeg")
        // Off: the raw recording stays off the chat turn (the transcript is already in the composer).
        assertTrue(SpeechInClips.strippedOnSend(rec, attachRecording = false))
        assertTrue(SpeechInClips.clipsFor(listOf(rec).filterNot { SpeechInClips.strippedOnSend(it, false) }) { ByteArray(0) }.isEmpty())
        // On: it rides on the turn as speech-in clips.
        assertEquals(false, SpeechInClips.strippedOnSend(rec, attachRecording = true))
        // Never touches anything else.
        assertEquals(false, SpeechInClips.strippedOnSend(photo, attachRecording = false))
        // A picked audio file is not a dictation recording: it stays.
        assertEquals(false, SpeechInClips.strippedOnSend(att("song.mp3", kind = "file", mime = "audio/mpeg"), attachRecording = false))
    }
}
