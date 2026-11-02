package org.bindx.chat.audio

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

    /** Float32 pieces of at most [AudioMemoryHelper.MAX_CLIP_SAMPLES] samples each (shared [org.bindx.core.SpeechInTranscription.split]). */
    fun split(pcm: ShortArray): List<FloatArray> = org.bindx.core.SpeechInTranscription.split(pcm)

    /** The samples of a PCM WAV of 16 kHz, mono, 16-bit (shared [org.bindx.core.SpeechInTranscription.pcm16FromWav]). */
    fun pcm16FromWav(bytes: ByteArray): ShortArray = org.bindx.core.SpeechInTranscription.pcm16FromWav(bytes)
}
