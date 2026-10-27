package org.bindx.runtime.common.audio

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class MicAudioRecorder(
    val sampleRate: Int = AudioDecoder.TARGET_SAMPLE_RATE,
    val maxRecordingDurationMs: Long = 30_000L,
) {
    private val TAG = "MicAudioRecorder"

    private val recording = AtomicBoolean(false)
    private var recordJob: Job? = null
    private var audioRecord: AudioRecord? = null
    private val pcmOutputStream = ByteArrayOutputStream()
    private val bufferLock = Any()

    val isRecording: Boolean
        get() = recording.get()

    /**
     * Start capturing microphone audio on [scope] in 16-bit mono PCM.
     * @param onRms Optional callback emitting RMS levels (0.0 to 10.0 scale) for UI visualizers.
     * @param onChunk Optional callback delivering PCM byte chunks (useful for streaming STT).
     */
    fun startRecording(
        scope: CoroutineScope,
        onRms: ((Float) -> Unit)? = null,
        onChunk: ((ByteArray) -> Unit)? = null,
        onAutoStop: (() -> Unit)? = null,
    ): Boolean {
        if (recording.get()) return false

        val channelConfig = AudioFormat.CHANNEL_IN_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelConfig, encoding)
        if (minBuf <= 0) {
            Log.e(TAG, "AudioRecord minBufferSize invalid: $minBuf")
            return false
        }

        val bufBytes = (minBuf * 2).coerceAtLeast(sampleRate / 5 * 2) // >= 100ms
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                channelConfig,
                encoding,
                bufBytes,
            )
        } catch (e: SecurityException) {
            Log.e(TAG, "AudioRecord permission denied: ${e.message}")
            return false
        } catch (e: Exception) {
            Log.e(TAG, "AudioRecord initialization error: ${e.message}")
            return false
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "AudioRecord failed to initialize")
            try {
                record.release()
            } catch (_: Exception) {}
            return false
        }

        synchronized(bufferLock) {
            pcmOutputStream.reset()
        }
        audioRecord = record
        recording.set(true)

        recordJob = scope.launch(Dispatchers.IO) {
            val shortBuf = ShortArray((bufBytes / 2).coerceAtLeast(320))
            val startTime = System.currentTimeMillis()
            var hitLimit = false

            try {
                record.startRecording()
                Log.i(TAG, "Microphone recording started at $sampleRate Hz")

                while (recording.get() && isActive) {
                    val readSamples = record.read(shortBuf, 0, shortBuf.size)
                    if (readSamples <= 0) {
                        continue
                    }

                    val pcmBytes = AudioDecoder.shortsToLeBytes(shortBuf.copyOf(readSamples))
                    synchronized(bufferLock) {
                        pcmOutputStream.write(pcmBytes)
                    }

                    onChunk?.invoke(pcmBytes)

                    val rms = AudioDecoder.pcmRms(shortBuf, readSamples)
                    // Scale RMS (typical speech 500-2500) to 0.0 .. 10.0 range for UI
                    val rmsUi = ((rms / 1200.0).toFloat() * 8f).coerceIn(0f, 10f)
                    onRms?.invoke(rmsUi)

                    val elapsed = System.currentTimeMillis() - startTime
                    if (elapsed >= maxRecordingDurationMs) {
                        Log.i(TAG, "Reached max recording duration ${maxRecordingDurationMs}ms")
                        hitLimit = true
                        break
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Exception during mic recording: ${e.message}", e)
            } finally {
                stopInternal()
                if (hitLimit) {
                    onAutoStop?.invoke()
                }
            }
        }

        return true
    }

    /**
     * Stop microphone capture and return complete 16 kHz 16-bit Mono WAV bytes.
     */
    fun stopRecording(): ByteArray {
        recording.set(false)
        recordJob?.cancel()
        recordJob = null
        stopInternal()

        val rawPcm = synchronized(bufferLock) {
            pcmOutputStream.toByteArray()
        }
        return AudioDecoder.wrapPcm16MonoWav(rawPcm, sampleRate)
    }

    fun cancel() {
        recording.set(false)
        recordJob?.cancel()
        recordJob = null
        stopInternal()
        synchronized(bufferLock) {
            pcmOutputStream.reset()
        }
    }

    private fun stopInternal() {
        try {
            audioRecord?.let {
                if (it.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    it.stop()
                }
                it.release()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping AudioRecord: ${e.message}")
        } finally {
            audioRecord = null
            recording.set(false)
        }
    }
}
