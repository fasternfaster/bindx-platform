package org.bindx.manager.cloud

import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import org.json.JSONObject

/** OpenAI-compatible URLs for a silent clip and for live speech-in. */
internal object WebApiSpeechUrls {
    fun openAiBase(baseUrl: String): String {
        val trimmed = baseUrl.trim().removeSuffix("/")
        val clean = if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            if (
                trimmed.startsWith("localhost") ||
                trimmed.startsWith("127.0.0.1") ||
                trimmed.startsWith("192.168.") ||
                trimmed.startsWith("10.")
            ) {
                "http://$trimmed"
            } else {
                "https://$trimmed"
            }
        } else {
            trimmed
        }
        return if (clean.endsWith("/v1")) clean.removeSuffix("/v1") else clean
    }

    fun transcription(baseUrl: String): String = openAiBase(baseUrl) + "/v1/audio/transcriptions"

    fun realtime(baseUrl: String, modelId: String): String {
        val http = openAiBase(baseUrl)
        val ws = when {
            http.startsWith("https://") -> "wss://" + http.removePrefix("https://")
            http.startsWith("http://") -> "ws://" + http.removePrefix("http://")
            else -> "ws://$http"
        }
        val model = URLEncoder.encode(modelId, StandardCharsets.UTF_8.name()).replace("+", "%20")
        return "$ws/v1/realtime?intent=transcription&model=$model"
    }
}

internal data class WebApiTranscript(
    val text: String,
    val inputTokens: Int,
    val outputTokens: Int,
)

/**
 * A silent clip is one WAV file on `/v1/audio/transcriptions`.
 * llama-server answers `transcript.text.done`; a stock OpenAI server answers `{text}`.
 */
internal object WebApiTranscription {
    const val SAMPLE_RATE = 16000

    fun parse(body: String): WebApiTranscript? {
        val json = try {
            JSONObject(body)
        } catch (_: Exception) {
            return null
        }
        if (!json.has("text")) return null
        val usage = json.optJSONObject("usage")
        return WebApiTranscript(
            text = json.optString("text"),
            inputTokens = usage?.optInt("input_tokens", 0) ?: 0,
            outputTokens = usage?.optInt("output_tokens", 0) ?: 0,
        )
    }

    fun concatWav(wavs: List<ByteArray>): ByteArray {
        require(wavs.isNotEmpty())
        if (wavs.size == 1) return wavs[0]
        var total = 0
        val pieces = ArrayList<ByteArray>(wavs.size)
        for (wav in wavs) {
            val pcm = pcm16(wav)
            pieces.add(pcm)
            total += pcm.size
        }
        val pcm = ByteArray(total)
        var at = 0
        for (piece in pieces) {
            piece.copyInto(pcm, at)
            at += piece.size
        }
        return wavFromPcm16(pcm)
    }

    fun pcm16(wav: ByteArray): ByteArray {
        if (wav.size >= 12 && wav.copyOfRange(0, 4).decodeToString() == "RIFF") {
            var i = 12
            while (i + 8 <= wav.size) {
                val id = wav.copyOfRange(i, i + 4).decodeToString()
                val size = ByteBuffer.wrap(wav, i + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
                if (size < 0) break
                if (id == "data") {
                    val start = i + 8
                    val end = (start + size).coerceAtMost(wav.size)
                    if (end > start) return wav.copyOfRange(start, end)
                    break
                }
                val step = 8 + size + (size and 1)
                if (step <= 0) break
                i += step
            }
        }
        return wav
    }

    fun wavFromPcm16(pcm: ByteArray): ByteArray {
        val dataSize = pcm.size
        val totalSize = 36 + dataSize
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray())
        header.putInt(totalSize)
        header.put("WAVE".toByteArray())
        header.put("fmt ".toByteArray())
        header.putInt(16)
        header.putShort(1)
        header.putShort(1)
        header.putInt(SAMPLE_RATE)
        header.putInt(SAMPLE_RATE * 2)
        header.putShort(2)
        header.putShort(16)
        header.put("data".toByteArray())
        header.putInt(dataSize)
        return header.array() + pcm
    }
}

/**
 * Realtime transcription events. Deltas are incremental; the composer replaces the
 * partial with the full utterance, so each result is the text so far.
 * Completed items are joined with a space. A newline the server already put in an item stays.
 */
internal class WebApiRealtimeEvents {
    private val committed = StringBuilder()
    private val current = StringBuilder()

    fun transcript(): String {
        val open = current.toString()
        if (open.isEmpty()) return committed.toString()
        if (committed.isEmpty()) return open
        return committed.toString() + " " + open
    }

    fun apply(raw: String): Effect {
        val json = try {
            JSONObject(raw)
        } catch (_: Exception) {
            return Effect.Failed("Web API live speech-in sent invalid JSON.")
        }
        return when (json.optString("type")) {
            "session.created" -> {
                val rate = json.optJSONObject("session")
                    ?.optJSONObject("audio")
                    ?.optJSONObject("input")
                    ?.optJSONObject("format")
                    ?.optInt("rate", -1)
                    ?: -1
                if (rate <= 0) {
                    Effect.Failed("Web API live speech-in did not announce a sample rate.")
                } else {
                    Effect.Session(rate)
                }
            }

            "conversation.item.input_audio_transcription.delta" -> {
                current.append(json.optString("delta"))
                Effect.Transcript(transcript())
            }

            "conversation.item.input_audio_transcription.completed" -> {
                val piece = json.optString("transcript").ifBlank { current.toString() }.trim()
                current.clear()
                if (piece.isNotEmpty()) {
                    if (committed.isNotEmpty()) committed.append(' ')
                    committed.append(piece)
                }
                Effect.Transcript(transcript())
            }

            "error" -> {
                val message = json.optJSONObject("error")?.optString("message").orEmpty()
                    .ifBlank { "Web API live speech-in failed." }
                Effect.Failed(message)
            }

            else -> Effect.Ignore
        }
    }

    sealed class Effect {
        data class Transcript(val text: String) : Effect()
        data class Session(val sampleRate: Int) : Effect()
        data class Failed(val message: String) : Effect()
        data object Ignore : Effect()
    }
}
