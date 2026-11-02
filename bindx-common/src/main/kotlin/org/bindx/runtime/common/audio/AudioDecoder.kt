package org.bindx.runtime.common.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Base64
import android.util.Log
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class AudioMetadata(
    val durationMs: Long,
    val durationSeconds: Double,
    val sampleRate: Int,
    val channels: Int,
    val sizeBytes: Long,
    val mimeType: String,
    val chunkCount: Int,
)

data class DecodedAudio(
    val pcmData: ByteArray,
    val sampleRate: Int,
    val channels: Int,
    val bitsPerSample: Int,
    val durationMs: Long,
    val wavBytes: ByteArray,
) {
    val durationSeconds: Double
        get() = durationMs / 1000.0

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as DecodedAudio
        return pcmData.contentEquals(other.pcmData) &&
            sampleRate == other.sampleRate &&
            channels == other.channels &&
            bitsPerSample == other.bitsPerSample &&
            durationMs == other.durationMs &&
            wavBytes.contentEquals(other.wavBytes)
    }

    override fun hashCode(): Int {
        var result = pcmData.contentHashCode()
        result = 31 * result + sampleRate
        result = 31 * result + channels
        result = 31 * result + bitsPerSample
        result = 31 * result + durationMs.hashCode()
        result = 31 * result + wavBytes.contentHashCode()
        return result
    }
}

object AudioDecoder {
    private const val TAG = "AudioDecoder"
    const val TARGET_SAMPLE_RATE = 16000
    const val TARGET_CHANNELS = 1
    const val TARGET_BITS_PER_SAMPLE = 16

    fun extractMetadata(context: Context, uri: Uri): AudioMetadata? {
        val sizeBytes = try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
        } catch (_: Throwable) {
            -1L
        }

        val mmr = android.media.MediaMetadataRetriever()
        return try {
            mmr.setDataSource(context, uri)
            val durStr = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)
            val durationMs = durStr?.toLongOrNull() ?: 0L
            val mime = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_MIMETYPE) ?: "audio/*"
            val sampleRate = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull() ?: 16000
            val channels = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_NUM_TRACKS)?.toIntOrNull() ?: 1
            val durationSec = durationMs / 1000.0
            val chunkCount = kotlin.math.max(1, kotlin.math.ceil(durationSec / 30.0).toInt())
            AudioMetadata(
                durationMs = durationMs,
                durationSeconds = durationSec,
                sampleRate = sampleRate,
                channels = channels,
                sizeBytes = sizeBytes,
                mimeType = mime,
                chunkCount = chunkCount,
            )
        } catch (t: Throwable) {
            Log.w(TAG, "extractMetadata failed: ${t.message}")
            null
        } finally {
            try {
                mmr.release()
            } catch (_: Throwable) {}
        }
    }

    /**
     * Decode an audio resource (Uri or file) into standard 16 kHz 16-bit Mono PCM and WAV.
     * For small RIFF WAV (<25MB), parses directly.
     * For large files or compressed formats (.mp3, .m4a, .aac), safely extracts using MediaCodec
     * capped at [maxDurationMs] to prevent heap exhaustion / OOM.
     */
    fun decodeAudioUri(context: Context, uri: Uri, maxDurationMs: Long = 30_000L): DecodedAudio? {
        val sizeBytes = try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
        } catch (_: Throwable) {
            -1L
        }

        // Fast-path: If it's a RIFF WAV under 25MB, parse directly
        if (sizeBytes in 1..25_000_000L) {
            val isWav = try {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    val header = ByteArray(12)
                    val read = stream.read(header)
                    read >= 12 && isRiffWav(header)
                } ?: false
            } catch (_: Throwable) {
                false
            }

            if (isWav) {
                val bytes = try {
                    context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                } catch (_: Throwable) {
                    null
                }

                if (bytes != null) {
                    val direct = decodeWav(bytes)
                    if (direct != null) {
                        val normalized = normalizeTo16kMono(direct)
                        return if (maxDurationMs > 0 && normalized.durationMs > maxDurationMs) {
                            slicePcm16Mono(normalized, 0L, maxDurationMs)
                        } else {
                            normalized
                        }
                    }
                }
            }
        }

        // Use streaming MediaCodec for compressed formats or large files
        return try {
            decodeWithMediaCodec(context, uri, startOffsetMs = 0L, maxDurationMs = maxDurationMs)
        } catch (t: Throwable) {
            Log.e(TAG, "MediaCodec decoding failed for uri: $uri", t)
            null
        }
    }

    /**
     * Decode a specific 30s chunk from an audio file at [startOffsetMs].
     */
    fun decodeAudioChunk(
        context: Context,
        uri: Uri,
        startOffsetMs: Long,
        chunkDurationMs: Long = 30_000L,
    ): DecodedAudio? = try {
        decodeWithMediaCodec(context, uri, startOffsetMs = startOffsetMs, maxDurationMs = chunkDurationMs)
    } catch (t: Throwable) {
        Log.e(TAG, "decodeAudioChunk failed at $startOffsetMs ms: ${t.message}", t)
        null
    }

    fun slicePcm16Mono(audio: DecodedAudio, startMs: Long, durationMs: Long): DecodedAudio {
        val bytesPerMs = (TARGET_SAMPLE_RATE * TARGET_CHANNELS * (TARGET_BITS_PER_SAMPLE / 8)) / 1000
        val startByte = (startMs * bytesPerMs).toInt().coerceIn(0, audio.pcmData.size)
        val byteLength = (durationMs * bytesPerMs).toInt().coerceIn(0, audio.pcmData.size - startByte)
        val slicedPcm = audio.pcmData.copyOfRange(startByte, startByte + byteLength)
        val newDurMs = calculateDurationMs(slicedPcm.size, TARGET_SAMPLE_RATE, TARGET_CHANNELS, TARGET_BITS_PER_SAMPLE)
        val wav = wrapPcm16MonoWav(slicedPcm, TARGET_SAMPLE_RATE)
        return DecodedAudio(
            pcmData = slicedPcm,
            sampleRate = TARGET_SAMPLE_RATE,
            channels = TARGET_CHANNELS,
            bitsPerSample = TARGET_BITS_PER_SAMPLE,
            durationMs = newDurMs,
            wavBytes = wav,
        )
    }

    fun isRiffWav(bytes: ByteArray): Boolean = bytes.size >= 12 &&
        bytes[0] == 'R'.code.toByte() &&
        bytes[1] == 'I'.code.toByte() &&
        bytes[2] == 'F'.code.toByte() &&
        bytes[3] == 'F'.code.toByte() &&
        bytes[8] == 'W'.code.toByte() &&
        bytes[9] == 'A'.code.toByte() &&
        bytes[10] == 'V'.code.toByte() &&
        bytes[11] == 'E'.code.toByte()

    fun decodeWav(wav: ByteArray): DecodedAudio? {
        if (!isRiffWav(wav)) return null

        var offset = 12
        var sampleRate = 16000
        var channels = 1
        var bitsPerSample = 16
        var dataOffset = -1
        var dataSize = 0

        while (offset + 8 <= wav.size) {
            val chunkId = String(wav, offset, 4, Charsets.US_ASCII)
            val chunkSize = (wav[offset + 4].toInt() and 0xFF) or
                ((wav[offset + 5].toInt() and 0xFF) shl 8) or
                ((wav[offset + 6].toInt() and 0xFF) shl 16) or
                ((wav[offset + 7].toInt() and 0xFF) shl 24)
            offset += 8

            when (chunkId) {
                "fmt " -> {
                    if (chunkSize >= 16 && offset + 16 <= wav.size) {
                        channels = (wav[offset + 2].toInt() and 0xFF) or
                            ((wav[offset + 3].toInt() and 0xFF) shl 8)
                        sampleRate = (wav[offset + 4].toInt() and 0xFF) or
                            ((wav[offset + 5].toInt() and 0xFF) shl 8) or
                            ((wav[offset + 6].toInt() and 0xFF) shl 16) or
                            ((wav[offset + 7].toInt() and 0xFF) shl 24)
                        bitsPerSample = (wav[offset + 14].toInt() and 0xFF) or
                            ((wav[offset + 15].toInt() and 0xFF) shl 8)
                    }
                }

                "data" -> {
                    dataOffset = offset
                    dataSize = chunkSize.coerceAtMost(wav.size - offset)
                    break
                }
            }
            offset += chunkSize
        }

        if (dataOffset < 0 || dataSize <= 0) {
            if (wav.size > 44) {
                val fallbackData = wav.copyOfRange(44, wav.size)
                val durationMs = calculateDurationMs(fallbackData.size, sampleRate, channels, bitsPerSample)
                return DecodedAudio(fallbackData, sampleRate, channels, bitsPerSample, durationMs, wav)
            }
            return null
        }

        val pcm = wav.copyOfRange(dataOffset, dataOffset + dataSize)
        val durationMs = calculateDurationMs(pcm.size, sampleRate, channels, bitsPerSample)
        return DecodedAudio(pcm, sampleRate, channels, bitsPerSample, durationMs, wav)
    }

    fun normalizeTo16kMono(decoded: DecodedAudio): DecodedAudio {
        var pcm = decoded.pcmData
        var sampleRate = decoded.sampleRate
        var channels = decoded.channels

        if (channels == 2 && decoded.bitsPerSample == 16) {
            pcm = convertStereoToMono16Bit(pcm)
            channels = 1
        }

        if (sampleRate != TARGET_SAMPLE_RATE && decoded.bitsPerSample == 16) {
            pcm = resamplePcm16Mono(pcm, sampleRate, TARGET_SAMPLE_RATE)
            sampleRate = TARGET_SAMPLE_RATE
        }

        val durationMs = calculateDurationMs(pcm.size, TARGET_SAMPLE_RATE, TARGET_CHANNELS, TARGET_BITS_PER_SAMPLE)
        val wav = wrapPcm16MonoWav(pcm, TARGET_SAMPLE_RATE)
        return DecodedAudio(
            pcmData = pcm,
            sampleRate = TARGET_SAMPLE_RATE,
            channels = TARGET_CHANNELS,
            bitsPerSample = TARGET_BITS_PER_SAMPLE,
            durationMs = durationMs,
            wavBytes = wav,
        )
    }

    fun decodeWithMediaCodec(
        context: Context,
        uri: Uri,
        startOffsetMs: Long = 0L,
        maxDurationMs: Long = 30_000L,
    ): DecodedAudio? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
        } catch (t: Throwable) {
            try {
                extractor.release()
            } catch (_: Throwable) {}
            return null
        }

        var audioTrackIndex = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val trackFormat = extractor.getTrackFormat(i)
            val mime = trackFormat.getString(MediaFormat.KEY_MIME) ?: ""
            if (mime.startsWith("audio/")) {
                audioTrackIndex = i
                format = trackFormat
                break
            }
        }

        if (audioTrackIndex < 0 || format == null) {
            extractor.release()
            return null
        }

        extractor.selectTrack(audioTrackIndex)
        if (startOffsetMs > 0L) {
            extractor.seekTo(startOffsetMs * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
        }

        val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
        val codec = try {
            MediaCodec.createDecoderByType(mime)
        } catch (t: Throwable) {
            extractor.release()
            return null
        }

        try {
            codec.configure(format, null, null, 0)
            codec.start()
        } catch (t: Throwable) {
            try {
                codec.release()
            } catch (_: Throwable) {}
            try {
                extractor.release()
            } catch (_: Throwable) {}
            return null
        }

        val outputBuffer = ByteArrayOutputStream()
        val info = MediaCodec.BufferInfo()
        var sawInputEOS = false
        var sawOutputEOS = false
        var outSampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
        var outChannels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2

        val timeoutUs = 5000L
        val maxExpectedBytes = if (maxDurationMs > 0L) {
            ((maxDurationMs / 1000.0) * outSampleRate * outChannels * 2 * 1.5).toLong().coerceAtLeast(4096L)
        } else {
            Long.MAX_VALUE
        }

        try {
            while (!sawOutputEOS) {
                if (!sawInputEOS) {
                    val inputBufIndex = codec.dequeueInputBuffer(timeoutUs)
                    if (inputBufIndex >= 0) {
                        val inputBuf = codec.getInputBuffer(inputBufIndex)
                        if (inputBuf != null) {
                            val sampleSize = extractor.readSampleData(inputBuf, 0)
                            if (sampleSize < 0) {
                                sawInputEOS = true
                                codec.queueInputBuffer(inputBufIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            } else {
                                codec.queueInputBuffer(inputBufIndex, 0, sampleSize, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                val res = codec.dequeueOutputBuffer(info, timeoutUs)
                if (res >= 0) {
                    val buf = codec.getOutputBuffer(res)
                    if (buf != null && info.size > 0) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        val chunk = ByteArray(info.size)
                        buf.get(chunk)
                        outputBuffer.write(chunk)
                    }
                    codec.releaseOutputBuffer(res, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0 || outputBuffer.size() >= maxExpectedBytes) {
                        sawOutputEOS = true
                    }
                } else if (res == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val newFormat = codec.outputFormat
                    if (newFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        outSampleRate = newFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    }
                    if (newFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        outChannels = newFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "MediaCodec decode iteration failed: ${t.message}", t)
        } finally {
            try {
                codec.stop()
            } catch (_: Throwable) {}
            try {
                codec.release()
            } catch (_: Throwable) {}
            try {
                extractor.release()
            } catch (_: Throwable) {}
        }

        val rawPcm = try {
            outputBuffer.toByteArray()
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to allocate PCM buffer: ${t.message}")
            return null
        }
        if (rawPcm.isEmpty()) return null

        val initialDecoded = DecodedAudio(
            pcmData = rawPcm,
            sampleRate = outSampleRate,
            channels = outChannels,
            bitsPerSample = 16,
            durationMs = calculateDurationMs(rawPcm.size, outSampleRate, outChannels, 16),
            wavBytes = ByteArray(0),
        )
        val normalized = normalizeTo16kMono(initialDecoded)
        return if (maxDurationMs > 0L && normalized.durationMs > maxDurationMs) {
            slicePcm16Mono(normalized, 0L, maxDurationMs)
        } else {
            normalized
        }
    }

    fun convertStereoToMono16Bit(stereo: ByteArray): ByteArray {
        val samples = stereo.size / 4
        val mono = ByteArray(samples * 2)
        val inBuffer = ByteBuffer.wrap(stereo).order(ByteOrder.LITTLE_ENDIAN)
        val outBuffer = ByteBuffer.wrap(mono).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until samples) {
            val left = inBuffer.short.toInt()
            val right = inBuffer.short.toInt()
            val mixed = ((left + right) / 2).coerceIn(-32768, 32767).toShort()
            outBuffer.putShort(mixed)
        }
        return mono
    }

    fun resamplePcm16Mono(
        pcm: ByteArray,
        fromRate: Int,
        toRate: Int = TARGET_SAMPLE_RATE,
    ): ByteArray = WavCodec.resamplePcm16Mono(pcm, fromRate, toRate)

    fun wrapPcm16MonoWav(pcm: ByteArray, sampleRate: Int = TARGET_SAMPLE_RATE): ByteArray {
        val header = createWavHeader(pcm.size, sampleRate, TARGET_CHANNELS, TARGET_BITS_PER_SAMPLE)
        val out = ByteArray(header.size + pcm.size)
        System.arraycopy(header, 0, out, 0, header.size)
        System.arraycopy(pcm, 0, out, header.size, pcm.size)
        return out
    }

    fun createWavHeader(pcmSize: Int, sampleRate: Int = 16000, channels: Int = 1, bitsPerSample: Int = 16): ByteArray =
        WavCodec.createWavHeader(pcmSize, sampleRate, channels, bitsPerSample)

    fun pcmRms(buf: ShortArray, n: Int = buf.size): Double = WavCodec.pcmRms(buf, n)

    fun shortsToLeBytes(src: ShortArray): ByteArray = WavCodec.shortsToLeBytes(src)

    fun leBytesToShorts(src: ByteArray): ShortArray = WavCodec.leBytesToShorts(src)

    fun encodeWavToDataUri(wavBytes: ByteArray): String {
        val b64 = try {
            java.util.Base64.getEncoder().encodeToString(wavBytes)
        } catch (_: Throwable) {
            try {
                android.util.Base64.encodeToString(wavBytes, android.util.Base64.NO_WRAP)
            } catch (_: Throwable) {
                ""
            }
        }
        return "data:audio/wav;base64,$b64"
    }

    fun calculateDurationMs(pcmSize: Int, sampleRate: Int, channels: Int, bitsPerSample: Int): Long {
        if (sampleRate <= 0 || channels <= 0 || bitsPerSample <= 0) return 0L
        val bytesPerSecond = sampleRate * channels * (bitsPerSample / 8)
        return if (bytesPerSecond > 0) ((pcmSize.toDouble() / bytesPerSecond) * 1000).toLong() else 0L
    }
}
