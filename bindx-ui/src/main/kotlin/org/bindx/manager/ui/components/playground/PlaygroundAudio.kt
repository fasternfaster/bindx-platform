package org.bindx.manager.ui.components.playground

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import org.bindx.core.AudioMemoryHelper
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.manager.ui.model.PlaygroundModel

/**
 * Playground mic (Sprint 22 Task 15): clips recorded in the TEXT_LLM and VISION Playground go to a model
 * that hears as [InferenceRequest.audioMemories], with the typed prompt (which may be empty). Same limits
 * as Spoke: 16 kHz mono, at most [AudioMemoryHelper.MAX_CLIP_SECONDS] s per clip and
 * [AudioMemoryHelper.MAX_CLIPS] clips per turn. Anything outside them throws; nothing is trimmed or resampled.
 */
object PlaygroundAudio {
    const val MAX_CLIPS = AudioMemoryHelper.MAX_CLIPS

    /**
     * The recorder stops on wall time after a read of up to a few hundred ms, so it stops short of the
     * 30 s clip limit; a clip that still runs over is refused by [clipFromWav].
     */
    const val RECORDER_CAP_MS = AudioMemoryHelper.MAX_CLIP_SECONDS * 1000L - 500L

    /** Rough audio token rate for the context estimate (phone 2026-10-27: 60 tokens for 2.4 s). */
    private const val AUDIO_TOKENS_PER_SECOND = 25

    class Clip(val samples: FloatArray, val id: String = UUID.randomUUID().toString()) {
        val durationMs: Long get() = samples.size * 1000L / AudioMemoryHelper.SAMPLE_RATE
    }

    /**
     * The mic shows only for a text, vision, or video Playground entry whose model the runtime tagged STT
     * (it has an audio encoder). No name guessing: an untagged model gets no mic.
     */
    fun hears(model: PlaygroundModel): Boolean =
        (model.modality == Modality.TEXT_LLM || model.modality == Modality.VISION || model.modality.equals("VIDEO", ignoreCase = true)) &&
            tags(model.modalitiesCsv).contains(Modality.STT)

    /** Why one more clip cannot be recorded, or null. */
    fun addProblem(clipCount: Int): String? =
        if (clipCount >= MAX_CLIPS) "Up to $MAX_CLIPS audio clips per turn. Remove one to record another." else null

    /** A turn needs a prompt, an image or a clip; an audio-only turn sends an empty prompt. */
    fun canSend(prompt: String, imageCount: Int, clipCount: Int): Boolean =
        prompt.isNotBlank() || imageCount > 0 || clipCount > 0

    /**
     * [request] carrying [clips] in order. No clips leaves it as it is. Throws [IllegalArgumentException]
     * when the clips break a limit. [attach] is [AudioMemoryHelper.attachAudio], replaced in tests.
     */
    fun withAudio(
        request: InferenceRequest,
        clips: List<Clip>,
        attach: (InferenceRequest, List<AudioMemoryHelper.AudioInput>) -> InferenceRequest = AudioMemoryHelper::attachAudio,
    ): InferenceRequest {
        if (clips.isEmpty()) return request
        val inputs = clips.map { AudioMemoryHelper.AudioInput(it.samples) }
        AudioMemoryHelper.requireInputsWithinBudget(inputs)
        return attach(request, inputs)
    }

    fun totalMs(clips: List<Clip>): Long = clips.sumOf { it.durationMs }

    /** "1 clip, 2.4 s" / "3 clips, 12.0 s". */
    fun summary(count: Int, totalMs: Long): String {
        val clips = if (count == 1) "1 clip" else "$count clips"
        return "$clips, ${String.format(Locale.US, "%.1f", totalMs / 1000.0)} s"
    }

    /** What the user bubble shows: the audio note, then the prompt when there is one. */
    fun bubbleText(text: String, audioClips: Int, audioMs: Long): String {
        if (audioClips <= 0) return text
        val note = "[Audio: ${summary(audioClips, audioMs)}]"
        return if (text.isBlank()) note else "$note\n$text"
    }

    /** The note a later turn's history carries for an earlier user turn's audio (the audio is not re-sent). */
    fun historyNote(audioClips: Int): String =
        if (audioClips <= 0) "" else "[Attached $audioClips audio clip(s)] "

    fun estimateTokens(audioMs: Long): Int = (audioMs * AUDIO_TOKENS_PER_SECOND / 1000L).toInt()

    /**
     * The samples of a 16 kHz, mono, 16-bit PCM WAV as one clip in -1..1. Throws [IllegalArgumentException]
     * for any other format, no samples, or more than [AudioMemoryHelper.MAX_CLIP_SAMPLES] samples.
     */
    fun clipFromWav(bytes: ByteArray): Clip {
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
                require(format == 1) { "audio format $format is not PCM" }
                require(channels == AudioMemoryHelper.CHANNELS) { "$channels channels, the mic clip must be mono" }
                require(rate == AudioMemoryHelper.SAMPLE_RATE) { "$rate Hz, the mic clip must be ${AudioMemoryHelper.SAMPLE_RATE} Hz" }
                require(bits == 16) { "$bits-bit samples, the mic clip must be 16-bit" }
                val count = size / 2
                require(count > 0) { "no audio was recorded" }
                require(count <= AudioMemoryHelper.MAX_CLIP_SAMPLES) {
                    "the clip is $count samples, over the ${AudioMemoryHelper.MAX_CLIP_SECONDS} s limit"
                }
                val pcm = ShortArray(count)
                ByteBuffer.wrap(bytes, body, count * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm)
                return Clip(FloatArray(count) { pcm[it] / 32768f })
            }
            i = body + size + (size and 1)
        }
        throw IllegalArgumentException("no data chunk")
    }

    private fun tags(csv: String): Set<String> =
        csv.split(',', ';', '|').map { it.trim().uppercase() }.filter { it.isNotEmpty() }.toSet()

    private fun ascii(bytes: ByteArray, at: Int): String = String(bytes, at, 4, Charsets.US_ASCII)
}
