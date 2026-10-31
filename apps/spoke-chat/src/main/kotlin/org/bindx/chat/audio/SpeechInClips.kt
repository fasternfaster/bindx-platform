package org.bindx.chat.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.bindx.chat.data.AttachmentItem
import org.bindx.core.AudioMemoryHelper

/**
 * Speech-in (Task 15): turns this turn's dictation recordings into the clips a model that hears gets on
 * [org.bindx.core.InferenceRequest.audioMemories]. Each recording must be a PCM WAV of 16 kHz, mono, 16-bit.
 * Anything else throws [IllegalArgumentException] with the reason; nothing is resampled or guessed.
 */
object SpeechInClips {
    /** A dictation recording, or one of the <= 30 s pieces the orchestrator split it into. */
    fun isDictationAudio(att: AttachmentItem): Boolean =
        att.mimeType.startsWith("audio/") &&
            (
                att.sourceKind == "dictation" || att.sourceKind == "dictation-clip" ||
                    att.name.contains("dictation", ignoreCase = true) || att.name.startsWith("clip_")
                )

    /**
     * True when Send leaves [att] off the chat turn. "Attach the recording" ([attachRecording]) only decides
     * whether the raw audio rides on the chat turn; the speech itself reached the composer as text, from a
     * separate STT model or, with integrated speech-in, from [SpeechInTranscription] on the linked model.
     * An audio file the user picked is never stripped (Sprint 24 Task 5).
     */
    fun strippedOnSend(att: AttachmentItem, attachRecording: Boolean): Boolean =
        !attachRecording && att.mimeType.startsWith("audio/") &&
            (att.sourceKind == "dictation" || att.sourceKind == "dictation-clip")

    /**
     * The clips of [attachments], in the order they were attached, each recording split into pieces of at
     * most [AudioMemoryHelper.MAX_CLIP_SAMPLES]. [read] returns the bytes of one attachment's file.
     */
    fun clipsFor(attachments: List<AttachmentItem>, read: (AttachmentItem) -> ByteArray): List<AudioMemoryHelper.AudioInput> {
        val out = mutableListOf<AudioMemoryHelper.AudioInput>()
        for (att in attachments.filter(::isDictationAudio)) {
            val pcm = try {
                pcm16FromWav(read(att))
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("${att.name}: ${e.message}", e)
            }
            for (piece in split(pcm)) out += AudioMemoryHelper.AudioInput(piece)
        }
        return out
    }

    /** Float32 pieces in -1..1 of at most [AudioMemoryHelper.MAX_CLIP_SAMPLES] samples each. */
    fun split(pcm: ShortArray): List<FloatArray> {
        val max = AudioMemoryHelper.MAX_CLIP_SAMPLES
        val out = mutableListOf<FloatArray>()
        var offset = 0
        while (offset < pcm.size) {
            val end = minOf(offset + max, pcm.size)
            out += FloatArray(end - offset) { pcm[offset + it] / 32768f }
            offset = end
        }
        return out
    }

    /** The samples of a PCM WAV of 16 kHz, mono, 16-bit. Throws [IllegalArgumentException] for anything else. */
    fun pcm16FromWav(bytes: ByteArray): ShortArray {
        require(bytes.size >= 12 && ascii(bytes, 0) == "RIFF" && ascii(bytes, 8) == "WAVE") { "not a RIFF/WAVE file" }
        var format = -1
        var channels = -1
        var rate = -1
        var bits = -1
        var i = 12
        while (i + 8 <= bytes.size) {
            val id = ascii(bytes, i)
            val size = ByteBuffer.wrap(bytes, i + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            require(size >= 0 && i + 8L + size <= bytes.size) { "chunk '$id' runs past the end of the file" }
            val body = i + 8
            if (id == "fmt ") {
                require(size >= 16) { "fmt chunk is $size bytes" }
                val fmt = ByteBuffer.wrap(bytes, body, 16).order(ByteOrder.LITTLE_ENDIAN)
                format = fmt.short.toInt() and 0xFFFF
                channels = fmt.short.toInt() and 0xFFFF
                rate = fmt.int
                fmt.int
                fmt.short
                bits = fmt.short.toInt() and 0xFFFF
            } else if (id == "data") {
                require(format >= 0) { "data chunk comes before the fmt chunk" }
                require(format == 1) { "audio format $format is not PCM" }
                require(channels == AudioMemoryHelper.CHANNELS) { "$channels channels, speech-in needs mono" }
                require(rate == AudioMemoryHelper.SAMPLE_RATE) { "$rate Hz, speech-in needs ${AudioMemoryHelper.SAMPLE_RATE} Hz" }
                require(bits == 16) { "$bits-bit samples, speech-in needs 16-bit" }
                require(size >= 2) { "no samples" }
                val samples = ShortArray(size / 2)
                ByteBuffer.wrap(bytes, body, samples.size * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
                return samples
            }
            i = body + size + (size and 1)
        }
        throw IllegalArgumentException("no data chunk")
    }

    private fun ascii(bytes: ByteArray, at: Int): String = String(bytes, at, 4, Charsets.US_ASCII)
}