package org.bindx.chat.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import org.bindx.audio.duplex.VoipSessionManager
import org.bindx.audio.duplex.decodeWavPcm16Mono
import org.bindx.audio.duplex.resamplePcm16Mono
import org.bindx.client.vad.SileroVad
import org.bindx.client.vad.SileroVadGate

/** Scripted Step 2.5 exit check: silence gate, speech forwarding, and TTS barge flush. */
class VadBargeInReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent?,
    ) {
        if (intent?.action != ACTION) return
        val pending = goAsync()
        Thread({
            try {
                runCheck(context.applicationContext)
            } catch (t: Throwable) {
                Log.e(TAG, "TEST_VAD_BARGE_IN failed: ${t.message}", t)
            } finally {
                pending.finish()
            }
        }, "vad-barge-check").start()
    }

    private fun runCheck(context: Context) {
        Log.i(TAG, "TEST_VAD_BARGE_IN: start")
        val silence = ShortArray(SileroVad.FRAME_SAMPLES)
        val speech = loadSpeechFrames(context)

        val silenceVad = SileroVad.create(context)
        val silenceGate = SileroVadGate(silenceVad)
        repeat(16) { silenceGate.acceptPcm16(silence) }
        val silenceFwd = silenceGate.stats.chunksForwarded
        val silenceProb = silenceVad.lastProbability
        silenceVad.close()
        Log.i(TAG, "TEST_VAD_BARGE_IN: silenceDone fwd=$silenceFwd prob=$silenceProb")

        val speechVad = SileroVad.create(context)
        val speechGate = SileroVadGate(speechVad)
        for (chunk in speech) {
            speechGate.acceptPcm16(chunk)
            if (speechGate.stats.chunksForwarded > 0) break
        }
        val speechFwd = speechGate.stats.chunksForwarded
        val firstFwdMs = speechGate.stats.firstForwardLatencyMs
        val speechProb = speechVad.lastProbability
        speechVad.close()
        Log.i(TAG, "TEST_VAD_BARGE_IN: speechDone fwd=$speechFwd firstFwdMs=$firstFwdMs prob=$speechProb")

        val session = VoipSessionManager(context)
        val status = session.open(enableAec = true)
        Log.i(TAG, "TEST_VAD_BARGE_IN: voipOpen aecOn=${status.aecEnabled}")
        val bargeVad = SileroVad.create(context)
        val bargeGate = SileroVadGate(bargeVad)
        bargeGate.markTtsPlaying(true)
        Thread.sleep(220)
        for (chunk in speech) {
            bargeGate.acceptPcm16(chunk)
            if (bargeGate.stats.bargeTriggered) break
        }
        val flushStart = System.nanoTime()
        session.flushPlayback()
        val flushMs = (System.nanoTime() - flushStart) / 1_000_000L
        val bargeMs = bargeGate.stats.bargeLatencyMs
        val triggered = bargeGate.stats.bargeTriggered
        val pass =
            silenceFwd == 0L &&
                speechFwd > 0L &&
                firstFwdMs in 0..199 &&
                triggered &&
                bargeMs in 0..249
        Log.i(
            TAG,
            "TEST_VAD_BARGE_IN: silenceFwd=$silenceFwd speechFwd=$speechFwd " +
                "firstFwdMs=$firstFwdMs bargeMs=$bargeMs flushMs=$flushMs " +
                "bargeTriggered=$triggered aecOn=${status.aecEnabled} pass=$pass",
        )
        bargeVad.close()
        session.close()
    }

    private fun loadSpeechFrames(context: Context): List<ShortArray> {
        val bytes = context.assets.open("org/bindx/chat/vad/speech_fixture.wav").use { it.readBytes() }
        val decoded =
            decodeWavPcm16Mono(bytes)
                ?: error("bundled speech_fixture.wav is not PCM16 mono WAV")
        val (pcmBytes, rate) = decoded
        val pcm16 =
            if (rate == SileroVad.SAMPLE_RATE) {
                bytesToShorts(pcmBytes)
            } else {
                bytesToShorts(resamplePcm16Mono(pcmBytes, rate))
            }
        Log.i(TAG, "TEST_VAD_BARGE_IN: using bundled speech fixture samples=${pcm16.size}")
        return pcm16
            .toList()
            .chunked(SileroVad.FRAME_SAMPLES)
            .filter { it.size == SileroVad.FRAME_SAMPLES }
            .map { it.toShortArray() }
            .take(80)
    }

    private fun bytesToShorts(pcm: ByteArray): ShortArray {
        val n = pcm.size / 2
        val out = ShortArray(n)
        var i = 0
        while (i < n) {
            val lo = pcm[i * 2].toInt() and 0xff
            val hi = pcm[i * 2 + 1].toInt()
            out[i] = ((hi shl 8) or lo).toShort()
            i++
        }
        return out
    }

    private fun syntheticSpeech(frameCount: Int): List<ShortArray> {
        val random = Random(0xB1D5)
        var sampleIndex = 0
        return List(frameCount) {
            ShortArray(SileroVad.FRAME_SAMPLES) { i ->
                val t = (sampleIndex + i).toDouble() / SileroVad.SAMPLE_RATE
                val envelope = (0.72 + 0.28 * sin(2.0 * PI * 3.7 * t)).coerceAtLeast(0.0)
                val voiced =
                    0.55 * sin(2.0 * PI * 125.0 * t) +
                        0.24 * sin(2.0 * PI * 250.0 * t) +
                        0.14 * sin(2.0 * PI * 690.0 * t) +
                        0.09 * sin(2.0 * PI * 1120.0 * t) +
                        0.05 * sin(2.0 * PI * 2440.0 * t)
                val noise = (random.nextDouble() - 0.5) * 0.04
                ((voiced * envelope + noise) * 18_000.0).toInt().coerceIn(-32768, 32767).toShort()
            }.also { sampleIndex += it.size }
        }
    }

    companion object {
        const val ACTION = "org.bindx.chat.TEST_VAD_BARGE_IN"
        private const val TAG = "VadBargeIn"
    }
}
