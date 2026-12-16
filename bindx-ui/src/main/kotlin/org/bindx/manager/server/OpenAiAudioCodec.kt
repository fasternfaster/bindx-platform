package org.bindx.manager.server

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

data class MultipartPart(
    val name: String,
    val filename: String?,
    val contentType: String?,
    val bytes: ByteArray,
) {
    fun textUtf8(): String = bytes.toString(Charsets.UTF_8)
}

data class NormalizedAudio16k(
    val pcm16Mono: ByteArray,
    val wav16kMono: ByteArray,
    val durationSec: Double,
)

/**
 * Multipart form-data parser and audio decoder/normalizer (16 kHz 16-bit mono PCM/WAV)
 * for `/v1/audio/transcriptions` and `/v1/audio/speech` (SEC-08.5, SEC-08.6).
 */
object OpenAiAudioCodec {

    fun parseMultipartFormData(contentType: String?, body: ByteArray): Map<String, MultipartPart> {
        if (contentType.isNullOrBlank()) {
            throw IllegalArgumentException("Missing Content-Type header for multipart/form-data")
        }
        val boundaryMatch = Regex("""boundary=(?:"([^"]+)"|([^\s;]+))""", RegexOption.IGNORE_CASE)
            .find(contentType)
            ?: throw IllegalArgumentException("Missing multipart boundary in Content-Type")
        val boundary = (boundaryMatch.groupValues[1].ifEmpty { boundaryMatch.groupValues[2] })
        val delimiter = "--$boundary".toByteArray(Charsets.ISO_8859_1)

        val parts = linkedMapOf<String, MultipartPart>()
        var pos = indexOfBytes(body, delimiter, 0)
        if (pos < 0) throw IllegalArgumentException("Multipart boundary not found in body")

        while (pos >= 0) {
            pos += delimiter.size
            // Closing boundary "--"
            if (pos + 1 < body.size && body[pos] == '-'.code.toByte() && body[pos + 1] == '-'.code.toByte()) {
                break
            }
            // Skip CRLF after boundary
            if (pos + 1 < body.size && body[pos] == '\r'.code.toByte() && body[pos + 1] == '\n'.code.toByte()) {
                pos += 2
            } else if (pos < body.size && body[pos] == '\n'.code.toByte()) {
                pos += 1
            }

            val nextBoundary = indexOfBytes(body, delimiter, pos)
            val partEnd = if (nextBoundary >= 0) nextBoundary else body.size

            // Split headers from part body at \r\n\r\n
            val headerSep = indexOfBytes(body, CRLF_CRLF, pos, partEnd)
            val (headersRaw, contentStart) = if (headerSep >= 0) {
                String(body, pos, headerSep - pos, Charsets.ISO_8859_1) to (headerSep + 4)
            } else {
                val lfSep = indexOfBytes(body, LF_LF, pos, partEnd)
                if (lfSep >= 0) {
                    String(body, pos, lfSep - pos, Charsets.ISO_8859_1) to (lfSep + 2)
                } else {
                    "" to pos
                }
            }

            // Trim trailing CRLF before next boundary
            var contentEnd = partEnd
            if (contentEnd >= contentStart + 2 &&
                body[contentEnd - 2] == '\r'.code.toByte() &&
                body[contentEnd - 1] == '\n'.code.toByte()
            ) {
                contentEnd -= 2
            } else if (contentEnd >= contentStart + 1 && body[contentEnd - 1] == '\n'.code.toByte()) {
                contentEnd -= 1
            }

            var name: String? = null
            var filename: String? = null
            var partContentType: String? = null

            for (line in headersRaw.split("\r\n", "\n")) {
                val lower = line.lowercase()
                if (lower.startsWith("content-disposition:")) {
                    Regex("""name="([^"]+)"""").find(line)?.let { name = it.groupValues[1] }
                    Regex("""filename="([^"]*)"""").find(line)?.let { filename = it.groupValues[1] }
                } else if (lower.startsWith("content-type:")) {
                    partContentType = line.substringAfter(':').trim()
                }
            }

            if (name != null) {
                val data = if (contentEnd > contentStart) {
                    body.copyOfRange(contentStart, contentEnd)
                } else {
                    ByteArray(0)
                }
                parts[name!!] = MultipartPart(
                    name = name!!,
                    filename = filename,
                    contentType = partContentType,
                    bytes = data,
                )
            }

            pos = nextBoundary
        }
        return parts
    }

    /**
     * Decodes WAV (pure Kotlin) or compressed audio (Android MediaCodec fallback) into
     * 16 kHz 16-bit mono PCM + WAV container bytes.
     */
    fun normalizeTo16kMonoWav(audioBytes: ByteArray, tempDir: File? = null): NormalizedAudio16k {
        if (audioBytes.isEmpty()) throw IllegalArgumentException("Audio file is empty")

        val parsedWav = parseWav(audioBytes)
        val (rawPcm16, sampleRate, channels) = if (parsedWav != null) {
            parsedWav
        } else {
            decodeViaMediaCodec(audioBytes, tempDir)
                ?: throw IllegalArgumentException("Unsupported audio format; send WAV or standard audio (mp3/m4a/ogg/flac)")
        }

        val mono16 = downmixToMono16(rawPcm16, channels)
        val resampled16k = if (sampleRate == 16_000) {
            mono16
        } else {
            resamplePcm16Linear(mono16, sampleRate, 16_000)
        }
        val wav16k = encodeWavFromPcm(resampled16k, sampleRate = 16_000, channels = 1)
        val durationSec = (resampled16k.size / 2.0) / 16_000.0
        return NormalizedAudio16k(
            pcm16Mono = resampled16k,
            wav16kMono = wav16k,
            durationSec = durationSec,
        )
    }

    fun encodeWavFromPcm(pcm16Le: ByteArray, sampleRate: Int, channels: Int = 1): ByteArray {
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val blockAlign = channels * (bitsPerSample / 8)
        val dataSize = pcm16Le.size
        val chunkSize = 36 + dataSize

        val buf = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray(Charsets.US_ASCII))
        buf.putInt(chunkSize)
        buf.put("WAVE".toByteArray(Charsets.US_ASCII))
        buf.put("fmt ".toByteArray(Charsets.US_ASCII))
        buf.putInt(16) // PCM fmt chunk size
        buf.putShort(1) // AudioFormat = PCM
        buf.putShort(channels.toShort())
        buf.putInt(sampleRate)
        buf.putInt(byteRate)
        buf.putShort(blockAlign.toShort())
        buf.putShort(bitsPerSample.toShort())
        buf.put("data".toByteArray(Charsets.US_ASCII))
        buf.putInt(dataSize)
        buf.put(pcm16Le)
        return buf.array()
    }

    internal fun parseWav(bytes: ByteArray): Triple<ByteArray, Int, Int>? {
        if (bytes.size < 44) return null
        if (String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF") return null
        if (String(bytes, 8, 4, Charsets.US_ASCII) != "WAVE") return null

        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        var channels = 1
        var sampleRate = 16_000
        var bitsPerSample = 16
        var pcmData: ByteArray? = null

        while (pos + 8 <= bytes.size) {
            val chunkId = String(bytes, pos, 4, Charsets.US_ASCII)
            val chunkSize = bb.getInt(pos + 4).coerceAtLeast(0)
            val dataStart = pos + 8
            val dataEnd = (dataStart + chunkSize).coerceAtMost(bytes.size)
            when (chunkId) {
                "fmt " -> {
                    if (dataEnd - dataStart >= 16) {
                        val audioFormat = bb.getShort(dataStart).toInt() and 0xFFFF
                        if (audioFormat != 1) return null // non-PCM WAV -> fallback to MediaCodec
                        channels = bb.getShort(dataStart + 2).toInt() and 0xFFFF
                        sampleRate = bb.getInt(dataStart + 4)
                        bitsPerSample = bb.getShort(dataStart + 14).toInt() and 0xFFFF
                    }
                }

                "data" -> {
                    pcmData = bytes.copyOfRange(dataStart, dataEnd)
                }
            }
            pos = dataStart + chunkSize + (chunkSize and 1)
        }

        if (pcmData == null || bitsPerSample != 16 || sampleRate <= 0 || channels <= 0) return null
        return Triple(pcmData, sampleRate, channels)
    }

    internal fun downmixToMono16(pcm16Le: ByteArray, channels: Int): ByteArray {
        if (channels <= 1) return pcm16Le
        val frameBytes = channels * 2
        val frameCount = pcm16Le.size / frameBytes
        val inBuf = ByteBuffer.wrap(pcm16Le).order(ByteOrder.LITTLE_ENDIAN)
        val outBuf = ByteBuffer.allocate(frameCount * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frameCount) {
            var sum = 0
            for (ch in 0 until channels) {
                sum += inBuf.getShort((i * channels + ch) * 2).toInt()
            }
            outBuf.putShort((sum / channels).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
        }
        return outBuf.array()
    }

    internal fun resamplePcm16Linear(pcm16Mono: ByteArray, srcRate: Int, dstRate: Int): ByteArray {
        val srcSamples = pcm16Mono.size / 2
        if (srcSamples <= 1 || srcRate <= 0 || dstRate <= 0) return pcm16Mono
        val dstSamples = ((srcSamples.toLong() * dstRate) / srcRate).toInt().coerceAtLeast(1)
        val inBuf = ByteBuffer.wrap(pcm16Mono).order(ByteOrder.LITTLE_ENDIAN)
        val outBuf = ByteBuffer.allocate(dstSamples * 2).order(ByteOrder.LITTLE_ENDIAN)
        val ratio = srcRate.toDouble() / dstRate.toDouble()
        for (i in 0 until dstSamples) {
            val srcPos = i * ratio
            val idx0 = srcPos.toInt().coerceIn(0, srcSamples - 1)
            val idx1 = (idx0 + 1).coerceIn(0, srcSamples - 1)
            val frac = srcPos - idx0
            val s0 = inBuf.getShort(idx0 * 2).toInt()
            val s1 = inBuf.getShort(idx1 * 2).toInt()
            val interp = (s0 + (s1 - s0) * frac).roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            outBuf.putShort(interp.toShort())
        }
        return outBuf.array()
    }

    private fun decodeViaMediaCodec(audioBytes: ByteArray, tempDir: File?): Triple<ByteArray, Int, Int>? {
        val tmpFile = runCatching {
            File.createTempFile("bindx_stt_", ".bin", tempDir).apply { writeBytes(audioBytes) }
        }.getOrNull() ?: return null

        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            extractor.setDataSource(tmpFile.absolutePath)
            var audioTrack = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrack = i
                    format = f
                    break
                }
            }
            if (audioTrack < 0 || format == null) return null
            extractor.selectTrack(audioTrack)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

            codec = MediaCodec.createDecoderByType(mime).apply {
                configure(format, null, null, 0)
                start()
            }

            val pcmOut = ByteArrayOutputStream()
            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                when {
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size > 0) {
                            val chunk = ByteArray(bufferInfo.size)
                            outBuf.position(bufferInfo.offset)
                            outBuf.get(chunk)
                            pcmOut.write(chunk)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }

                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val newFmt = codec.outputFormat
                        if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                    }
                }
            }
            Triple(pcmOut.toByteArray(), sampleRate, channels)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
            runCatching { tmpFile.delete() }
        }
    }

    private fun indexOfBytes(haystack: ByteArray, needle: ByteArray, start: Int, end: Int = haystack.size): Int {
        if (needle.isEmpty() || end - start < needle.size) return -1
        outer@ for (i in start..(end - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private val CRLF_CRLF = "\r\n\r\n".toByteArray(Charsets.ISO_8859_1)
    private val LF_LF = "\n\n".toByteArray(Charsets.ISO_8859_1)
}
