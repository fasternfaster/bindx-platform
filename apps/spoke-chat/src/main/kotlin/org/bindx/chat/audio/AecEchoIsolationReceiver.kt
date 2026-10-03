package org.bindx.chat.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlin.math.PI
import kotlin.math.sin
import org.bindx.audio.duplex.VoipSessionManager
import org.bindx.audio.duplex.rmsDb

/**
 * Physical-device AEC check (SPOKE-04.2 / Sprint 2 Step 2.4).
 *
 * ```
 * adb shell am broadcast -a org.bindx.chat.TEST_AEC_ECHO_ISOLATION -n org.bindx.chat/.audio.AecEchoIsolationReceiver
 * ```
 */
class AecEchoIsolationReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent?,
    ) {
        if (intent?.action != ACTION) return
        val pending = goAsync()
        Thread({
            try {
                runIsolation(context.applicationContext)
            } catch (e: Exception) {
                Log.e(TAG, "TEST_AEC_ECHO_ISOLATION failed: ${e.message}", e)
            } finally {
                pending.finish()
            }
        }, "aec-echo-isolation").start()
    }

    private fun runIsolation(context: Context) {
        val session = VoipSessionManager(context)
        val st = session.open(enableAec = true)
        Log.i(
            TAG,
            "TEST_VOIP_SESSION_OPEN: sessionId=${st.audioSessionId} aecAvail=${st.aecAvailable} " +
                "aecOn=${st.aecEnabled} nsOn=${st.nsEnabled} modeComm=${st.modeInCommunication}",
        )
        if (!st.aecAvailable) {
            Log.w(TAG, "TEST_AEC_ECHO_ISOLATION: SKIP aecAvailable=false (emulator or unsupported SoC)")
            session.close()
            return
        }
        if (!st.aecEnabled) {
            Log.e(
                TAG,
                "TEST_AEC_ECHO_ISOLATION: FAIL aecAttach=false (available but not enabled). " +
                    "Reinstall Spoke Chat after MODIFY_AUDIO_SETTINGS / AEC attach fix.",
            )
            session.close()
            return
        }
        if (!st.modeInCommunication) {
            Log.w(TAG, "TEST_AEC_ECHO_ISOLATION: WARN modeComm=false — echo cancel may be weak")
        }

        // Longer, louder tone; capture while playback is mid-stream.
        val tone = tonePcm16(durationMs = 1500, freqHz = 1000.0, amplitude = 0.85)

        fun measure(aecOn: Boolean): Double {
            session.flushPlayback()
            val ok = session.setAecEnabled(aecOn)
            Log.i(TAG, "measure aecOn=$aecOn setOk=$ok actual=${session.status().aecEnabled}")
            val writer = Thread({ session.writePcm16(tone) }, "aec-tone")
            writer.start()
            Thread.sleep(200) // let speaker output settle
            val samples = session.capturePcmMs(1000)
            writer.join(2000)
            return rmsDb(samples)
        }

        val dbOn = measure(aecOn = true)
        val dbOff = measure(aecOn = false)
        val delta = dbOff - dbOn
        val pass = delta >= 15.0
        Log.i(
            TAG,
            "TEST_AEC_ECHO_ISOLATION: dbOn=%.1f dbOff=%.1f deltaDb=%.1f pass=%s sessionId=%d".format(
                dbOn,
                dbOff,
                delta,
                pass,
                st.audioSessionId,
            ),
        )
        session.close()
    }

    private fun tonePcm16(
        durationMs: Int,
        freqHz: Double,
        amplitude: Double,
    ): ByteArray {
        val n = VoipSessionManager.SAMPLE_RATE * durationMs / 1000
        val out = ByteArray(n * 2)
        val amp = (amplitude * 32767.0).coerceIn(0.0, 32767.0)
        for (i in 0 until n) {
            val sample = (sin(2.0 * PI * freqHz * i / VoipSessionManager.SAMPLE_RATE) * amp).toInt()
            out[i * 2] = (sample and 0xff).toByte()
            out[i * 2 + 1] = ((sample shr 8) and 0xff).toByte()
        }
        return out
    }

    companion object {
        const val ACTION = "org.bindx.chat.TEST_AEC_ECHO_ISOLATION"
        private const val TAG = "AecEchoIsolation"
    }
}
