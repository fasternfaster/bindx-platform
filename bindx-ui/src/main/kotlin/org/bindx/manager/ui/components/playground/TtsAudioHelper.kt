package org.bindx.manager.ui.components.playground

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class DecodedWav(
    val pcmData: ByteArray,
    val sampleRate: Int,
    val channels: Int,
    val bitsPerSample: Int,
) {
    val durationMs: Long
        get() = if (sampleRate > 0 && channels > 0 && bitsPerSample > 0) {
            ((pcmData.size.toDouble() / (sampleRate * channels * (bitsPerSample / 8))) * 1000).toLong()
        } else 0L

    val durationSeconds: Double
        get() = durationMs / 1000.0

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as DecodedWav
        return pcmData.contentEquals(other.pcmData) &&
            sampleRate == other.sampleRate &&
            channels == other.channels &&
            bitsPerSample == other.bitsPerSample
    }

    override fun hashCode(): Int {
        var result = pcmData.contentHashCode()
        result = 31 * result + sampleRate
        result = 31 * result + channels
        result = 31 * result + bitsPerSample
        return result
    }
}

object TtsAudioHelper {

    fun parseTtsPayload(rawPayload: String): ByteArray? {
        if (rawPayload.isBlank()) return null
        val clean = if (rawPayload.contains("base64,")) {
            rawPayload.substringAfter("base64,").trim()
        } else {
            rawPayload.trim()
        }
        return try {
            Base64.getDecoder().decode(clean)
        } catch (_: Throwable) {
            try {
                android.util.Base64.decode(clean, android.util.Base64.DEFAULT)
            } catch (_: Throwable) {
                null
            }
        }
    }

    fun decodeWav(wav: ByteArray): DecodedWav? {
        if (wav.size < 44) return null
        // RIFF header
        if (wav[0] != 'R'.code.toByte() ||
            wav[1] != 'I'.code.toByte() ||
            wav[2] != 'F'.code.toByte() ||
            wav[3] != 'F'.code.toByte()
        ) {
            return null
        }
        // WAVE identifier
        if (wav[8] != 'W'.code.toByte() ||
            wav[9] != 'A'.code.toByte() ||
            wav[10] != 'V'.code.toByte() ||
            wav[11] != 'E'.code.toByte()
        ) {
            return null
        }

        var offset = 12
        var sampleRate = 22050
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
            // Fallback: strip standard 44-byte WAV header if data chunk wasn't tagged
            if (wav.size > 44) {
                val fallbackData = wav.copyOfRange(44, wav.size)
                return DecodedWav(fallbackData, sampleRate, channels, bitsPerSample)
            }
            return null
        }

        val pcm = wav.copyOfRange(dataOffset, dataOffset + dataSize)
        return DecodedWav(pcm, sampleRate, channels, bitsPerSample)
    }

    fun createWavHeader(pcmSize: Int, sampleRate: Int = 22050, channels: Int = 1, bitsPerSample: Int = 16): ByteArray {
        val header = ByteArray(44)
        val totalDataLen = pcmSize + 36
        val byteRate = sampleRate * channels * (bitsPerSample / 8)

        // RIFF chunk descriptor
        header[0] = 'R'.code.toByte()
        header[1] = 'I'.code.toByte()
        header[2] = 'F'.code.toByte()
        header[3] = 'F'.code.toByte()
        header[4] = (totalDataLen and 0xFF).toByte()
        header[5] = ((totalDataLen shr 8) and 0xFF).toByte()
        header[6] = ((totalDataLen shr 16) and 0xFF).toByte()
        header[7] = ((totalDataLen shr 24) and 0xFF).toByte()
        header[8] = 'W'.code.toByte()
        header[9] = 'A'.code.toByte()
        header[10] = 'V'.code.toByte()
        header[11] = 'E'.code.toByte()

        // "fmt " sub-chunk
        header[12] = 'f'.code.toByte()
        header[13] = 'm'.code.toByte()
        header[14] = 't'.code.toByte()
        header[15] = ' '.code.toByte()
        header[16] = 16 // Subchunk1Size for PCM
        header[17] = 0
        header[18] = 0
        header[19] = 0
        header[20] = 1 // AudioFormat: 1 = PCM
        header[21] = 0
        header[22] = channels.toByte()
        header[23] = 0
        header[24] = (sampleRate and 0xFF).toByte()
        header[25] = ((sampleRate shr 8) and 0xFF).toByte()
        header[26] = ((sampleRate shr 16) and 0xFF).toByte()
        header[27] = ((sampleRate shr 24) and 0xFF).toByte()
        header[28] = (byteRate and 0xFF).toByte()
        header[29] = ((byteRate shr 8) and 0xFF).toByte()
        header[30] = ((byteRate shr 16) and 0xFF).toByte()
        header[31] = ((byteRate shr 24) and 0xFF).toByte()
        header[32] = (channels * (bitsPerSample / 8)).toByte() // BlockAlign
        header[33] = 0
        header[34] = bitsPerSample.toByte()
        header[35] = 0

        // "data" sub-chunk
        header[36] = 'd'.code.toByte()
        header[37] = 'a'.code.toByte()
        header[38] = 't'.code.toByte()
        header[39] = 'a'.code.toByte()
        header[40] = (pcmSize and 0xFF).toByte()
        header[41] = ((pcmSize shr 8) and 0xFF).toByte()
        header[42] = ((pcmSize shr 16) and 0xFF).toByte()
        header[43] = ((pcmSize shr 24) and 0xFF).toByte()

        return header
    }
}

class AudioTrackPlayer {
    private var audioTrack: AudioTrack? = null
    private var playbackJob: Job? = null
    @Volatile private var isPlayingState = false

    fun isPlaying(): Boolean = isPlayingState

    fun play(
        decoded: DecodedWav,
        scope: CoroutineScope,
        onStateChanged: (isPlaying: Boolean) -> Unit,
        onFinished: () -> Unit = {},
    ) {
        stop()
        isPlayingState = true
        onStateChanged(true)

        playbackJob = scope.launch(Dispatchers.IO) {
            var track: AudioTrack? = null
            try {
                val channelConfig = if (decoded.channels == 1) {
                    AudioFormat.CHANNEL_OUT_MONO
                } else {
                    AudioFormat.CHANNEL_OUT_STEREO
                }
                val encoding = if (decoded.bitsPerSample == 8) {
                    AudioFormat.ENCODING_PCM_8BIT
                } else {
                    AudioFormat.ENCODING_PCM_16BIT
                }
                val minBufferSize = AudioTrack.getMinBufferSize(
                    decoded.sampleRate,
                    channelConfig,
                    encoding,
                )
                val bufferSize = maxOf(minBufferSize, decoded.pcmData.size)

                val attributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val format = AudioFormat.Builder()
                    .setSampleRate(decoded.sampleRate)
                    .setChannelMask(channelConfig)
                    .setEncoding(encoding)
                    .build()

                track = AudioTrack.Builder()
                    .setAudioAttributes(attributes)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufferSize)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()

                audioTrack = track

                if (track.state == AudioTrack.STATE_INITIALIZED) {
                    track.play()
                    val pcm = decoded.pcmData
                    var offset = 0
                    val chunkSize = 4096
                    while (offset < pcm.size && isPlayingState) {
                        val toWrite = minOf(chunkSize, pcm.size - offset)
                        val written = track.write(pcm, offset, toWrite)
                        if (written <= 0) break
                        offset += written
                    }
                    val drainDelayMs = (minBufferSize.toDouble() / (decoded.sampleRate * decoded.channels * 2) * 1000)
                        .toLong().coerceIn(100L, 500L)
                    delay(drainDelayMs)
                }
            } catch (_: Exception) {
            } finally {
                try {
                    track?.stop()
                    track?.release()
                } catch (_: Exception) {}
                if (audioTrack === track) {
                    audioTrack = null
                }
                isPlayingState = false
                withContext(Dispatchers.Main) {
                    onStateChanged(false)
                    onFinished()
                }
            }
        }
    }

    fun stop() {
        isPlayingState = false
        playbackJob?.cancel()
        playbackJob = null
        try {
            audioTrack?.pause()
            audioTrack?.flush()
            audioTrack?.stop()
            audioTrack?.release()
        } catch (_: Exception) {}
        audioTrack = null
    }
}
