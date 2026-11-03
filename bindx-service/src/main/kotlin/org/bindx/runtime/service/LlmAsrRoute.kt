package org.bindx.runtime.service

import org.bindx.core.AudioMemoryHelper
import org.bindx.core.InferenceRequest
import org.bindx.core.SpeechInTranscription
import org.bindx.runtime.common.audio.AudioDecoder

/**
 * STT request (a `data:audio/wav;base64,` prompt) for a text model that hears audio, turned into the shared
 * speech-in transcription ([SpeechInTranscription], the same orchestration Spoke's integrated speech-in uses):
 * a silent TEXT_LLM turn, thinking off, the worker's template ASR prompt (or the generic default), the audio as
 * clips of at most [AudioMemoryHelper.MAX_CLIP_SECONDS] s cut near silence. Audio longer than
 * [SpeechInTranscription.MAX_REQUEST_SECONDS] fails naming the limit; nothing is truncated.
 */
internal object LlmAsrRoute {
    /** 16 kHz mono PCM16 of the WAV in [prompt]; other rates and stereo are converted. Throws with the reason. */
    fun pcm16kMono(prompt: String): ShortArray {
        require(prompt.startsWith("data:audio", ignoreCase = true) && prompt.contains("base64,")) {
            "STT prompt must be a data:audio/wav;base64, payload."
        }
        val wav = try {
            java.util.Base64.getMimeDecoder().decode(prompt.substringAfter("base64,").trim())
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("STT audio is not valid base64: ${e.message}", e)
        }
        val decoded = requireNotNull(AudioDecoder.decodeWav(wav)) { "STT audio is not a RIFF/WAVE file." }
        require(decoded.bitsPerSample == 16) { "STT audio is ${decoded.bitsPerSample}-bit; speech-in needs 16-bit PCM." }
        require(decoded.channels == 1 || decoded.channels == 2) { "STT audio has ${decoded.channels} channels." }
        val mono16k = AudioDecoder.normalizeTo16kMono(decoded)
        require(mono16k.pcmData.size >= 2) { "STT audio has no samples." }
        return AudioDecoder.leBytesToShorts(mono16k.pcmData)
    }

    /**
     * The speech-in transcription request (with its clips attached) for STT [request] on [modelId].
     * Thinking stays off: a speech-in transcript rejects a thinking block, so thought fields are not copied.
     * A positive max-tokens replaces the 512-token default. A positive top-k and a set top-p are copied.
     */
    fun request(request: InferenceRequest, modelId: String): InferenceRequest {
        val clips = SpeechInTranscription.clipsNearSilence(pcm16kMono(request.prompt))
        val base = SpeechInTranscription.request(request.requestId, modelId).copy(executionMode = request.executionMode)
        val incoming = request.textParams
        val baseParams = base.textParams
        val tuned = if (incoming == null || baseParams == null) {
            base
        } else {
            val maxTokens = incoming.maxTokens?.takeIf { it > 0 } ?: baseParams.maxTokens
            val topK = incoming.topK?.takeIf { it > 0 } ?: baseParams.topK
            val topP = incoming.topP ?: baseParams.topP
            if (maxTokens == baseParams.maxTokens && topK == baseParams.topK && topP == baseParams.topP) {
                base
            } else {
                base.copy(textParams = baseParams.copy(maxTokens = maxTokens, topK = topK, topP = topP))
            }
        }
        return AudioMemoryHelper.attachAudio(tuned, clips)
    }
}
