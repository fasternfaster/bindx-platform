package org.bindx.chat.audio

import org.bindx.core.AudioMemoryHelper
import org.bindx.core.ExecutionMode
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams

/**
 * Integrated speech-in transcription (Sprint 22 Task 15). With speech-in linked, dictation only records; the
 * recording then goes by itself to the selected text model with a transcribe-only prompt and thinking off, as a
 * silent turn. The daemon runs it in a throwaway session on the loaded weights (llama.cpp: the Sprint 18 in-RAM
 * save/restore of the chat KV; LiteRT: a second conversation) that leaves the chat's warm session alone and adds
 * nothing to the chat's history. The transcript goes into the composer like a separate STT model's.
 * Whether the recording also rides on the chat turn as raw audio is the separate "attach recording" setting.
 */
object SpeechInTranscription {
    const val PROMPT = "Transcribe the audio verbatim. Output only the transcript."

    /** About 100 words for 30 s of speech; 512 covers the 10-clip budget with room. */
    const val MAX_TOKENS = 512

    const val ROUTE = "STT transcription \u00b7 integrated speech-in"

    /**
     * The request without its clips; attach them with [clips] and [AudioMemoryHelper.attachAudio].
     * No session id: the transcription belongs to no chat session, so no session state is read or written.
     * [InferenceRequest.historyInPrompt] is true so the daemon never adds chat history to the prompt.
     */
    fun request(requestId: String, modelId: String): InferenceRequest {
        require(modelId.isNotBlank()) { "Integrated speech-in has no text model to transcribe with." }
        return InferenceRequest(
            requestId = requestId,
            prompt = PROMPT,
            systemPrompt = null,
            modality = Modality.TEXT_LLM,
            preferredModelId = modelId,
            executionMode = ExecutionMode.INTERACTIVE,
            allowCloudFallback = false,
            sessionId = null,
            textParams = TextGenerationParams(maxTokens = MAX_TOKENS, maxThoughtTokens = 0),
            maxThoughtTokens = 0,
            silent = true,
            historyInPrompt = true,
        )
    }

    /** The recording (16 kHz mono PCM16 WAV) as clips of at most [AudioMemoryHelper.MAX_CLIP_SAMPLES]. */
    fun clips(wav: ByteArray): List<AudioMemoryHelper.AudioInput> =
        SpeechInClips.split(SpeechInClips.pcm16FromWav(wav)).map { AudioMemoryHelper.AudioInput(it) }

    private val thought = Regex("(?s)<think>(.*?)</think>")

    /**
     * The transcript in [raw]. Thinking was asked off, so any thought text, or an unclosed `<think>`, means it
     * was not, and that throws [IllegalStateException] rather than passing the thought on. A blank transcript
     * throws [IllegalArgumentException].
     */
    fun transcript(raw: String): String {
        val thoughts = thought.findAll(raw).joinToString("") { it.groupValues[1] }.trim()
        check(thoughts.isEmpty()) { "The model thought (${thoughts.length} chars) although thinking was asked off." }
        val text = thought.replace(raw, "")
        check(!text.contains("<think>")) { "The model opened a thought although thinking was asked off." }
        check(!text.contains("</think>")) { "The transcript carries a thought marker; the daemon strips them with thinking off." }
        val out = text.trim()
        require(out.isNotEmpty()) { "No speech recognized." }
        return out
    }
}
