package org.bindx.chat.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.bindx.audio.duplex.SonicTimeStretcher
import org.bindx.runtime.common.audio.Pcm16OddTail

/**
 * Plays PCM16 mono as it arrives. The caller strips the WAV header.
 * [release] stops the track. [awaitDrained] waits until the queued samples have played.
 * The writer is a child of [scope], not of the utterance job, so cancelling synthesis
 * does not cut the buffer until [release].
 */
internal class StreamingWavPlayer(
    private val scope: CoroutineScope,
    initialSpeed: Float = 1.0f,
    private val onStarted: () -> Boolean,
) {
    private val incoming = Channel<ByteArray>(Channel.UNLIMITED)
    private var track: AudioTrack? = null
    private var writer: Job? = null
    private val oddTail = Pcm16OddTail()
    private var sampleRate: Int = 0
    private var bufferBytes: Int = 0
    private val framesWritten = AtomicInteger(0)
    private val framesAccepted = AtomicInteger(0)
    private val framesPopped = AtomicInteger(0)

    @Volatile private var playbackSpeed: Float = SonicTimeStretcher.clampSpeed(initialSpeed)
    @Volatile private var sonic: SonicTimeStretcher? = null

    @Volatile var started: Boolean = false
        private set

    @Volatile var paused: Boolean = false
        private set

    @Volatile private var released = false

    /** Returns false when this PCM was not accepted (track failed to open, or the rate changed). */
    fun pushPcm(rate: Int, pcm: ByteArray): Boolean {
        if (released || rate <= 0) return false
        if (!started) {
            val opened = openTrack(rate) ?: return false
            track = opened
            sampleRate = rate
            started = true
            val accept = try {
                onStarted()
            } catch (_: Exception) {
                false
            }
            if (!accept || released) {
                release()
                return false
            }
            writer = scope.launch(Dispatchers.IO) {
                try {
                    for (block in incoming) {
                        val currentSpeed = playbackSpeed
                        val stretcher = sonic ?: if (!SonicTimeStretcher.isBypassed(currentSpeed)) {
                            SonicTimeStretcher(rate, 1, currentSpeed).also { sonic = it }
                        } else {
                            null
                        }
                        val out = if (stretcher != null) {
                            stretcher.setSpeed(currentSpeed)
                            stretcher.writePcm16(block)
                        } else {
                            block
                        }
                        framesPopped.addAndGet(block.size / 2)
                        if (out.isNotEmpty()) writeAll(opened, out)
                    }
                    val tail = sonic?.flushPcm16()
                    if (tail != null && tail.isNotEmpty()) {
                        writeAll(opened, tail)
                    }
                } catch (_: Exception) {
                } finally {
                    try {
                        sonic?.close()
                    } catch (_: Exception) {
                    }
                    sonic = null
                }
            }
            if (!paused) {
                try {
                    opened.play()
                } catch (_: Exception) {
                    release()
                    return false
                }
            }
        } else if (rate != sampleRate) {
            return false
        }
        enqueue(pcm)
        return true
    }

    fun currentPlaybackSpeed(): Float = playbackSpeed

    fun setPlaybackSpeed(speed: Float) {
        val clamped = SonicTimeStretcher.clampSpeed(speed)
        playbackSpeed = clamped
        sonic?.setSpeed(clamped)
    }

    /**
     * Milliseconds of PCM accepted but not yet played, including samples still waiting to be written,
     * scaled by the active playback speed. 0 before the track is open.
     */
    fun queuedAudioMs(): Int {
        val rate = sampleRate
        if (!started || rate <= 0) return 0
        val head = try {
            track?.playbackHeadPosition?.toLong()?.and(0xffffffffL) ?: 0L
        } catch (_: Exception) {
            0L
        }
        return computeQueuedAudioMs(
            sampleRate = rate,
            playbackHeadFrames = head,
            framesAccepted = framesAccepted.get().toLong(),
            framesPopped = framesPopped.get().toLong(),
            framesWritten = framesWritten.get().toLong(),
            playbackSpeed = playbackSpeed,
            usingSonic = sonic != null,
        )
    }

    internal companion object {
        fun computeQueuedAudioMs(
            sampleRate: Int,
            playbackHeadFrames: Long,
            framesAccepted: Long,
            framesPopped: Long,
            framesWritten: Long,
            playbackSpeed: Float,
            usingSonic: Boolean,
        ): Int {
            if (sampleRate <= 0) return 0
            val speed = SonicTimeStretcher.clampSpeed(playbackSpeed)
            val totalOutputFrames = if (usingSonic || !SonicTimeStretcher.isBypassed(speed)) {
                val inTrack = (framesWritten - playbackHeadFrames).coerceAtLeast(0L)
                val unstretched = (framesAccepted - framesPopped).coerceAtLeast(0L)
                inTrack + (unstretched / speed).toLong()
            } else {
                (framesAccepted - playbackHeadFrames).coerceAtLeast(0L)
            }
            return (totalOutputFrames * 1000L / sampleRate).toInt()
        }
    }

    fun pause() {
        paused = true
        try {
            track?.pause()
        } catch (_: Exception) {
        }
    }

    fun resume() {
        paused = false
        try {
            track?.play()
        } catch (_: Exception) {
        }
    }

    /**
     * Waits until the mixer has consumed every written frame, then a little longer for the speaker.
     * A wall-clock wait ends early when the track underruns between sentences, and pause() then
     * drops the last word still sitting in the track buffer. The track is left playing.
     */
    suspend fun awaitDrained() {
        if (released || !started) return
        endOfStream()
        writer?.join()
        if (released) return
        val opened = track ?: return
        val rate = sampleRate
        val need = framesWritten.get()
        if (rate <= 0 || need <= 0) return
        // The writer has finished, so the unplayed tail fits in the track buffer.
        val bufferMs = bufferBytes.coerceAtLeast(1) * 1000L / (rate * 2)
        val speakerMs = 400L
        val deadline = SystemClock.elapsedRealtime() + bufferMs + speakerMs
        while (currentCoroutineContext().isActive && !released) {
            if (paused) {
                delay(20)
                continue
            }
            val head = try {
                opened.playbackHeadPosition.toLong() and 0xffffffffL
            } catch (_: Exception) {
                return
            }
            if (head >= need) {
                delay(speakerMs)
                return
            }
            if (SystemClock.elapsedRealtime() >= deadline) return
            delay(20)
        }
    }

    fun release() {
        if (released) return
        released = true
        val job = writer
        writer = null
        job?.cancel()
        incoming.close()
        val current = track
        track = null
        started = false
        try {
            sonic?.close()
        } catch (_: Exception) {
        }
        sonic = null
        try {
            current?.pause()
            current?.flush()
            current?.release()
        } catch (_: Exception) {
        }
    }

    private fun endOfStream() {
        if (released) return
        oddTail.finish()?.let { incoming.trySend(it) }
        incoming.close()
    }

    private fun enqueue(pcm: ByteArray) {
        if (released) return
        oddTail.push(pcm)?.let { block ->
            if (block.size >= 2) framesAccepted.addAndGet(block.size / 2)
            incoming.trySend(block)
        }
    }

    private fun openTrack(rate: Int): AudioTrack? {
        val min = AudioTrack.getMinBufferSize(
            rate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (min <= 0) return null
        val bytes = max(min, rate * 2)
        bufferBytes = bytes
        return try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(rate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(bytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun writeAll(opened: AudioTrack, pcm: ByteArray) {
        var off = 0
        while (off < pcm.size && !released) {
            currentCoroutineContext().ensureActive()
            val wrote = try {
                opened.write(pcm, off, pcm.size - off, AudioTrack.WRITE_NON_BLOCKING)
            } catch (_: Exception) {
                return
            }
            if (wrote < 0) return
            if (wrote == 0) {
                delay(20)
                continue
            }
            framesWritten.addAndGet(wrote / 2)
            off += wrote
        }
    }
}
