package org.bindx.chat.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Paired VoIP capture/playback under [AudioManager.MODE_IN_COMMUNICATION] (SPOKE-04.1 / 04.2).
 *
 * Shares one [audioSessionId] across [AudioRecord] + [AudioTrack] so system
 * [AcousticEchoCanceler] / [NoiseSuppressor] can attach. Live neural TTS must play
 * through [AudioTrack]; transcript speaker-icon replay stays outside this session.
 */
class VoipAudioSession(
    private val context: Context,
) {
    data class Status(
        val modeInCommunication: Boolean,
        val audioSessionId: Int,
        val aecAvailable: Boolean,
        val aecEnabled: Boolean,
        val nsAvailable: Boolean,
        val nsEnabled: Boolean,
        val sampleRate: Int = SAMPLE_RATE,
    )

    private val audioManager =
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    @Volatile private var audioRecord: AudioRecord? = null

    @Volatile private var audioTrack: AudioTrack? = null

    @Volatile private var aec: AcousticEchoCanceler? = null

    @Volatile private var ns: NoiseSuppressor? = null

    @Volatile private var previousMode: Int = AudioManager.MODE_NORMAL

    @Volatile private var previousSpeakerphone: Boolean = false

    @Volatile private var sessionId: Int = AudioManager.AUDIO_SESSION_ID_GENERATE
    private val drainRunning = AtomicBoolean(false)

    /** Post-AEC mic frames (shorts, length). Called on drain thread. */
    @Volatile var onPcmCaptured: ((ShortArray, Int) -> Unit)? = null

    @Volatile private var drainThread: Thread? = null

    val isOpen: Boolean get() = audioTrack != null && audioRecord != null

    fun audioSessionId(): Int = sessionId

    @Synchronized
    fun open(enableAec: Boolean = true): Status {
        if (isOpen) return status(enableAec)

        previousMode = audioManager.mode
        previousSpeakerphone = audioManager.isSpeakerphoneOn
        // Requires MODIFY_AUDIO_SETTINGS; without it mode stays NORMAL and AEC is weak.
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        try {
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = true
        } catch (_: Exception) {
        }
        requestVoipAudioFocus()
        val modeAfter = audioManager.mode
        if (modeAfter != AudioManager.MODE_IN_COMMUNICATION) {
            Log.w(
                TAG,
                "MODE_IN_COMMUNICATION not applied (mode=$modeAfter). " +
                    "Check MODIFY_AUDIO_SETTINGS permission.",
            )
        }

        val minRec =
            AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
        val minPlay =
            AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
        require(minRec > 0 && minPlay > 0) {
            "Invalid AudioRecord/AudioTrack min buffer (rec=$minRec play=$minPlay)"
        }
        val recBuf = minRec * 2
        val playBuf = minPlay * 2

        // Record first — AEC binds to the capture session; Track must share that id (SPOKE-04.1).
        val record =
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                recBuf,
            )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            restoreAudioMode()
            error("AudioRecord failed to initialize (permission or device)")
        }
        sessionId = record.audioSessionId
        audioRecord = record

        // Attach AEC/NS on the capture session BEFORE creating AudioTrack.
        // Some OEMs return null from create() if a Track already owns the session.
        var aecOn = false
        var nsOn = false
        val aecAvail = AcousticEchoCanceler.isAvailable()
        if (enableAec && aecAvail) {
            aecOn = attachAec(record.audioSessionId)
        }
        val nsAvail = NoiseSuppressor.isAvailable()
        if (nsAvail) {
            nsOn = attachNs(record.audioSessionId)
        }

        val pairedTrack =
            AudioTrack
                .Builder()
                .setAudioAttributes(
                    AudioAttributes
                        .Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                ).setAudioFormat(
                    AudioFormat
                        .Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                ).setBufferSizeInBytes(playBuf)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setSessionId(sessionId)
                .build()
        if (pairedTrack.state != AudioTrack.STATE_INITIALIZED) {
            pairedTrack.release()
            releaseEffects()
            record.release()
            audioRecord = null
            restoreAudioMode()
            error("AudioTrack failed to initialize")
        }
        audioTrack = pairedTrack

        record.startRecording()
        // Retry AEC after recording starts — some SoCs only allow enable then.
        if (enableAec && aecAvail && !aecOn) {
            aecOn = attachAec(record.audioSessionId)
            Log.i(TAG, "AEC post-startRecording retry enabled=$aecOn")
        }
        if (nsAvail && !nsOn) {
            nsOn = attachNs(record.audioSessionId)
        }
        pairedTrack.play()
        startDrain()

        val st =
            Status(
                modeInCommunication = audioManager.mode == AudioManager.MODE_IN_COMMUNICATION,
                audioSessionId = sessionId,
                aecAvailable = aecAvail,
                aecEnabled = aecOn,
                nsAvailable = nsAvail,
                nsEnabled = nsOn,
            )
        Log.i(
            TAG,
            "TEST_VOIP_SESSION_OPEN: sessionId=${st.audioSessionId} aecAvail=${st.aecAvailable} " +
                "aecOn=${st.aecEnabled} nsOn=${st.nsEnabled} modeComm=${st.modeInCommunication}",
        )
        return st
    }

    /** 0f..1f playback gain on the VoIP AudioTrack (barge nominate duck). */
    fun setPlaybackVolume(gain: Float) {
        try {
            audioTrack?.setVolume(gain.coerceIn(0f, 1f))
        } catch (_: Exception) {
        }
    }

    /** Write 16-bit mono PCM at [SAMPLE_RATE]. Blocks until written or session closed. */
    fun writePcm16(
        pcm: ByteArray,
        offset: Int = 0,
        length: Int = pcm.size - offset,
    ): Int {
        val track = audioTrack ?: return -1
        var off = offset
        var left = length
        var writtenTotal = 0
        while (left > 0) {
            val n = track.write(pcm, off, left)
            if (n <= 0) break
            writtenTotal += n
            off += n
            left -= n
        }
        return writtenTotal
    }

    fun flushPlayback() {
        try {
            audioTrack?.pause()
        } catch (_: Exception) {
        }
        try {
            audioTrack?.flush()
        } catch (_: Exception) {
        }
        try {
            audioTrack?.play()
        } catch (_: Exception) {
        }
    }

    /**
     * Capture [durationMs] of mic PCM with current AEC enable state.
     * Temporarily stops the background drain so samples are not discarded.
     */
    fun capturePcmMs(durationMs: Int): ShortArray {
        val record = audioRecord ?: return ShortArray(0)
        stopDrain()
        val samples = (SAMPLE_RATE * durationMs / 1000).coerceAtLeast(1)
        val buf = ShortArray(samples)
        var filled = 0
        val deadline = System.currentTimeMillis() + durationMs + 200L
        while (filled < samples && System.currentTimeMillis() < deadline) {
            val n = record.read(buf, filled, samples - filled)
            if (n > 0) {
                filled += n
            } else if (n < 0) {
                break
            }
        }
        startDrain()
        return if (filled == samples) buf else buf.copyOf(filled)
    }

    fun setAecEnabled(enabled: Boolean): Boolean {
        val effect = aec
        if (effect == null) return false
        return try {
            effect.enabled = enabled
            effect.enabled
        } catch (e: Exception) {
            Log.w(TAG, "setAecEnabled failed: ${e.message}")
            false
        }
    }

    fun status(enableAecHint: Boolean = true): Status {
        val aecEffect = aec
        return Status(
            modeInCommunication = audioManager.mode == AudioManager.MODE_IN_COMMUNICATION,
            audioSessionId = sessionId,
            aecAvailable = AcousticEchoCanceler.isAvailable(),
            aecEnabled =
                try {
                    aecEffect?.enabled == true
                } catch (_: Exception) {
                    false
                },
            nsAvailable = NoiseSuppressor.isAvailable(),
            nsEnabled =
                try {
                    ns?.enabled == true
                } catch (_: Exception) {
                    false
                },
        )
    }

    @Synchronized
    fun close() {
        stopDrain()
        releaseEffects()
        try {
            audioTrack?.stop()
        } catch (_: Exception) {
        }
        try {
            audioTrack?.release()
        } catch (_: Exception) {
        }
        try {
            audioRecord?.stop()
        } catch (_: Exception) {
        }
        try {
            audioRecord?.release()
        } catch (_: Exception) {
        }
        audioTrack = null
        audioRecord = null
        // Drop VoIP focus and leave communication/"mic mode" so other apps play at full volume.
        abandonVoipAudioFocus()
        restoreAudioMode()
        try {
            if (audioManager.mode == AudioManager.MODE_IN_COMMUNICATION) {
                audioManager.mode = AudioManager.MODE_NORMAL
            }
        } catch (_: Exception) {
        }
        try {
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = false
        } catch (_: Exception) {
        }
        Log.i(TAG, "TEST_VOIP_SESSION_CLOSE mode=${audioManager.mode}")
    }

    private fun attachAec(session: Int): Boolean = try {
        // Release prior instance if retrying
        try {
            aec?.release()
        } catch (_: Exception) {
        }
        aec = null
        val created = AcousticEchoCanceler.create(session)
        if (created == null) {
            Log.e(TAG, "AcousticEchoCanceler.create($session) returned null")
            false
        } else {
            created.enabled = true
            aec = created
            val on = created.enabled
            Log.i(TAG, "AEC attached sessionId=$session enabled=$on")
            on
        }
    } catch (e: Exception) {
        Log.e(TAG, "AEC create/enable failed: ${e.message}", e)
        false
    }

    private fun attachNs(session: Int): Boolean = try {
        try {
            ns?.release()
        } catch (_: Exception) {
        }
        ns = null
        val created = NoiseSuppressor.create(session)
        if (created == null) {
            Log.w(TAG, "NoiseSuppressor.create($session) returned null")
            false
        } else {
            created.enabled = true
            ns = created
            created.enabled
        }
    } catch (e: Exception) {
        Log.w(TAG, "NS create failed: ${e.message}")
        false
    }

    private fun releaseEffects() {
        try {
            aec?.release()
        } catch (_: Exception) {
        }
        try {
            ns?.release()
        } catch (_: Exception) {
        }
        aec = null
        ns = null
    }

    private var voipFocusRequest: AudioFocusRequest? = null

    private fun requestVoipAudioFocus() {
        try {
            val req =
                AudioFocusRequest
                    .Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                    .setAudioAttributes(
                        AudioAttributes
                            .Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build(),
                    ).setOnAudioFocusChangeListener { }
                    .build()
            voipFocusRequest = req
            val r = audioManager.requestAudioFocus(req)
            Log.i(TAG, "VoIP audio focus result=$r")
        } catch (e: Exception) {
            Log.w(TAG, "VoIP audio focus failed: ${e.message}")
        }
    }

    private fun abandonVoipAudioFocus() {
        try {
            voipFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        } catch (_: Exception) {
        }
        voipFocusRequest = null
    }

    private fun restoreAudioMode() {
        try {
            audioManager.mode = previousMode
        } catch (_: Exception) {
        }
        try {
            audioManager.isSpeakerphoneOn = previousSpeakerphone
        } catch (_: Exception) {
        }
    }

    private fun startDrain() {
        if (!drainRunning.compareAndSet(false, true)) return
        val record =
            audioRecord ?: run {
                drainRunning.set(false)
                return
            }
        drainThread =
            Thread({
                val buf = ShortArray(1024)
                while (drainRunning.get()) {
                    try {
                        val n = record.read(buf, 0, buf.size)
                        if (n < 0) break
                        if (n >
                            0
                        ) {
                            try {
                                onPcmCaptured?.invoke(buf, n)
                            } catch (e: Exception) {
                                Log.w(TAG, "onPcmCaptured error: ${e.message}")
                            }
                        }
                    } catch (_: Exception) {
                        break
                    }
                }
            }, "voip-aec-drain").also {
                it.isDaemon = true
                it.start()
            }
    }

    private fun stopDrain() {
        drainRunning.set(false)
        try {
            drainThread?.join(300)
        } catch (_: Exception) {
        }
        drainThread = null
    }

    companion object {
        private const val TAG = "VoipAudioSession"
        const val SAMPLE_RATE = 16_000

        /** Decode a standard 16-bit mono WAV; returns PCM bytes + sample rate. */
        fun decodeWavPcm16Mono(wav: ByteArray): Pair<ByteArray, Int>? {
            if (wav.size < 44) return null
            if (wav[0] != 'R'.code.toByte() || wav[1] != 'I'.code.toByte()) return null
            var offset = 12
            var sampleRate = SAMPLE_RATE
            var dataOffset = -1
            var dataSize = 0
            while (offset + 8 <= wav.size) {
                val id = String(wav, offset, 4, Charsets.US_ASCII)
                val size =
                    (wav[offset + 4].toInt() and 0xff) or
                        ((wav[offset + 5].toInt() and 0xff) shl 8) or
                        ((wav[offset + 6].toInt() and 0xff) shl 16) or
                        ((wav[offset + 7].toInt() and 0xff) shl 24)
                offset += 8
                when (id) {
                    "fmt " -> {
                        if (size >= 16 && offset + 16 <= wav.size) {
                            sampleRate = (wav[offset + 4].toInt() and 0xff) or
                                ((wav[offset + 5].toInt() and 0xff) shl 8) or
                                ((wav[offset + 6].toInt() and 0xff) shl 16) or
                                ((wav[offset + 7].toInt() and 0xff) shl 24)
                        }
                    }

                    "data" -> {
                        dataOffset = offset
                        dataSize = size.coerceAtMost(wav.size - offset)
                        break
                    }
                }
                offset += size
            }
            if (dataOffset < 0 || dataSize <= 0) return null
            return wav.copyOfRange(dataOffset, dataOffset + dataSize) to sampleRate
        }

        /** Linear resample 16-bit mono PCM to [SAMPLE_RATE]. */
        fun resamplePcm16Mono(
            pcm: ByteArray,
            fromRate: Int,
        ): ByteArray {
            if (fromRate == SAMPLE_RATE || pcm.isEmpty()) return pcm
            if (fromRate <= 0) return pcm
            val inSamples = pcm.size / 2
            val outSamples = (inSamples.toLong() * SAMPLE_RATE / fromRate).toInt().coerceAtLeast(1)
            val out = ByteArray(outSamples * 2)
            for (i in 0 until outSamples) {
                val src = i.toDouble() * fromRate / SAMPLE_RATE
                val i0 = src.toInt().coerceIn(0, inSamples - 1)
                val i1 = (i0 + 1).coerceAtMost(inSamples - 1)
                val frac = src - i0
                val s0 = (pcm[i0 * 2].toInt() and 0xff) or (pcm[i0 * 2 + 1].toInt() shl 8)
                val s1 = (pcm[i1 * 2].toInt() and 0xff) or (pcm[i1 * 2 + 1].toInt() shl 8)
                val s0s = s0.toShort().toInt()
                val s1s = s1.toShort().toInt()
                val mixed = (s0s + ((s1s - s0s) * frac)).toInt().coerceIn(-32768, 32767)
                out[i * 2] = (mixed and 0xff).toByte()
                out[i * 2 + 1] = ((mixed shr 8) and 0xff).toByte()
            }
            return out
        }

        fun rmsDb(samples: ShortArray): Double {
            if (samples.isEmpty()) return -120.0
            var acc = 0.0
            for (s in samples) {
                val v = s.toDouble()
                acc += v * v
            }
            val rms = kotlin.math.sqrt(acc / samples.size)
            if (rms < 1e-6) return -120.0
            return 20.0 * kotlin.math.log10(rms / 32768.0)
        }
    }
}
