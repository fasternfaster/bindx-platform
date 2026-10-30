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

/**
 * Plays PCM16 mono as it arrives. The caller strips the WAV header.
 * [release] stops the track. [awaitDrained] waits until the queued samples have played.
 * The writer is a child of [scope], not of the utterance job, so cancelling synthesis
 * does not cut the buffer until [release].
 */
internal class StreamingWavPlayer(
    private val scope: CoroutineScope,
    private val onStarted: () -> Boolean,
) {
    private val incoming = Channel<ByteArray>(Channel.UNLIMITED)
    private var track: AudioTrack? = null
    private var writer: Job? = null
    private var odd: ByteArray = ByteArray(0)
    private var sampleRate: Int = 0
    private var bufferBytes: Int = 0
    private val framesWritten = AtomicInteger(0)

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
                    for (block in incoming) writeAll(opened, block)
                } catch (_: Exception) {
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
            current?.pause()
            current?.flush()
            current?.release()
        } catch (_: Exception) {
        }
    }

    private fun endOfStream() {
        if (released) return
        if (odd.size == 1) {
            incoming.trySend(byteArrayOf(odd[0], 0))
            odd = ByteArray(0)
        }
        incoming.close()
    }

    private fun enqueue(pcm: ByteArray) {
        if (released) return
        if (pcm.isEmpty() && odd.isEmpty()) return
        val merged = if (odd.isEmpty()) pcm else odd + pcm
        val even = merged.size - merged.size % 2
        if (even > 0) incoming.trySend(merged.copyOfRange(0, even))
        odd = if (even == merged.size) ByteArray(0) else byteArrayOf(merged[merged.size - 1])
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
