package org.bindx.chat.audio

import android.content.Context
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.bindx.audio.duplex.decodeWavPcm16Mono
import org.bindx.audio.duplex.pcmRms
import org.bindx.audio.duplex.resamplePcm16Mono
import org.bindx.audio.duplex.shortsToLeBytes
import org.bindx.client.BindXClient
import org.bindx.core.Modality

/**
 * Broadcast-driven voice checks. They are not interchangeable:
 * [injectStreamingSpeechFixture] feeds a WAV into the live Sherpa PCM path.
 * [simulateVoiceTurn] delivers a transcript as if the device recognizer heard it.
 * [testHubSttFromText] speaks a phrase with Hub TTS, then sends that WAV to Hub STT.
 * Log tag stays SpokeAudioAssistant so existing logcat filters keep matching.
 */
internal class VoiceTestHarness(
    private val context: Context,
    private val scope: CoroutineScope,
    private val hubClientProvider: (() -> BindXClient?)?,
    private val stream: HubStreamingStt,
    private val voip: VoipSessionHolder,
    private val hubBatch: HubBatchStt,
    private val platform: PlatformSpeechRecognizer,
    private val tts: TtsPlayback,
    private val host: Host,
) {
    interface Host {
        var continuous: Boolean
        var recording: Boolean
        val auditSessionId: String?
        fun stopSpeaking()
        fun stopListening()
        fun onPartial(text: String)
        fun onResult(text: String)
        fun onRms(db: Float)
    }

    private val TAG = "SpokeAudioAssistant"

    /**
     * Step 2.6 harness: feed PCM into the live VoIP onPcmCaptured callback (Silero stream)
     * without relying on the emulator microphone. Uses bundled speech_fixture.wav by default,
     * or an absolute path via [wavPath].
     */
    fun injectStreamingSpeechFixture(wavPath: String? = null) {
        scope.launch(Dispatchers.IO) {
            try {
                val bytes = if (!wavPath.isNullOrBlank()) {
                    File(wavPath).readBytes()
                } else {
                    context.assets.open("org/bindx/chat/vad/speech_fixture.wav").use { it.readBytes() }
                }
                val decoded = decodeWavPcm16Mono(bytes)
                    ?: error("fixture is not PCM16 mono WAV")
                val (pcmBytes, rate) = decoded
                val pcm16 = if (rate == 16_000) {
                    shortsFromLe(pcmBytes)
                } else {
                    shortsFromLe(resamplePcm16Mono(pcmBytes, rate))
                }
                val channel = stream.pcmChannel
                val cb = voip.current?.onPcmCaptured
                if (channel == null && cb == null) {
                    Log.e(TAG, "TEST_STREAM_FIXTURE_FAILED: streaming listen not active (no PCM channel)")
                    return@launch
                }
                // Keep hangover from closing mid-inject when feeding via VoIP callback.
                host.recording = true
                Log.i(TAG, "TEST_STREAM_FIXTURE: injecting samples=${pcm16.size} directChannel=${channel != null}")
                val frame = 1600 // 100ms @ 16 kHz
                var offset = 0
                var frames = 0
                while (offset < pcm16.size) {
                    val n = minOf(frame, pcm16.size - offset)
                    val chunk = pcm16.copyOfRange(offset, offset + n)
                    val bytesOut = shortsToLeBytes(chunk)
                    if (channel != null) {
                        val rms = pcmRms(chunk, n)
                        host.onRms(((rms / 1200.0).toFloat() * 8f).coerceIn(0f, 10f) - 2f)
                        if (!channel.trySend(bytesOut).isSuccess) {
                            Log.w(TAG, "TEST_STREAM_FIXTURE: channel full/closed at frame=$frames")
                            break
                        }
                    } else {
                        cb!!.invoke(chunk, n)
                    }
                    frames++
                    offset += n
                    delay(50L)
                }
                // Close channel so Sherpa finalizes after fixture.
                try {
                    channel?.close()
                } catch (_: Exception) {}
                host.recording = false
                Log.i(TAG, "TEST_STREAM_FIXTURE_DONE: frames=$frames samples=${pcm16.size}")
            } catch (e: Exception) {
                Log.e(TAG, "TEST_STREAM_FIXTURE_FAILED: ${e.message}", e)
            }
        }
    }

    /** Deliver [text] as a finished device-recognizer turn. Does not open the microphone. */
    fun simulateVoiceTurn(text: String) {
        Log.i(TAG, "Simulating voice prompt turn: \"$text\"")
        host.stopSpeaking()
        host.continuous = false
        host.stopListening()
        platform.submitAudit(text, 0L, null)
        host.onPartial(text)
        host.onResult(text)
        Log.i(TAG, "TEST_PLATFORM_STT_SUCCESS: session=${host.auditSessionId} transcript='${text.take(80)}'")
    }

    /**
     * Sprint 1 harness: Chat → Hub TTS fixture WAV → Hub `prompt(STT)`.
     * Does not use platform SpeechRecognizer. Logs TEST_CHAT_STT_SUCCESS / FAILED.
     */
    fun testHubSttFromText(text: String, preferredVoice: String? = null) {
        val phrase = text.ifBlank { "Hello from BindX." }
        Log.i(TAG, "TEST_HUB_STT fixture phrase='$phrase'")
        host.stopSpeaking()
        host.continuous = false
        scope.launch(Dispatchers.IO) {
            val client = hubClientProvider?.invoke()
            if (client == null) {
                Log.e(TAG, "TEST_CHAT_STT_FAILED: BindXClient not bound")
                return@launch
            }
            if (!client.hasCapability(Modality.STT)) {
                Log.e(TAG, "TEST_CHAT_STT_FAILED: Hub has no STT capability")
                return@launch
            }
            val audioBuffer = StringBuilder()
            try {
                client.prompt(
                    phrase,
                    modality = Modality.TTS,
                    preferredModelId = preferredVoice ?: tts.lastPreferredVoice,
                    sessionId = host.auditSessionId,
                ).collect { token -> audioBuffer.append(token) }
            } catch (e: Exception) {
                Log.e(TAG, "TEST_CHAT_STT_FAILED: TTS fixture ${e.message}")
                return@launch
            }
            val payload = audioBuffer.toString()
            if (!payload.startsWith("data:audio")) {
                Log.e(TAG, "TEST_CHAT_STT_FAILED: TTS did not return a WAV payload (${payload.length} chars)")
                return@launch
            }
            Log.i(TAG, "TEST_CHAT_STT: fixture WAV ready chars=${payload.length}; sending Hub prompt(STT)")
            hubBatch.transcribe(payload, fromTest = true)
        }
    }

    private fun shortsFromLe(pcm: ByteArray): ShortArray {
        val n = pcm.size / 2
        val out = ShortArray(n)
        val buf = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until n) out[i] = buf.short
        return out
    }
}
