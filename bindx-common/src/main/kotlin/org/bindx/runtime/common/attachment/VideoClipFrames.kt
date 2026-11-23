package org.bindx.runtime.common.attachment

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt
import org.bindx.core.AudioMemoryHelper
import org.bindx.core.FrameMemoryHelper

/**
 * Turns a video file into the JPEG frames of one LFM3 video turn: [FrameMemoryHelper.VIDEO_FPS] frames per
 * second from the start, at most [FrameMemoryHelper.MAX_VIDEO_FRAMES], all one size, longest edge at most
 * [MAX_FRAME_EDGE]. Send them with [FrameMemoryHelper.attachVideoFrames]. [decodeAudio] returns the same span of\n * the soundtrack as a 16 kHz mono clip for a model that hears (send with [AudioMemoryHelper.attachAudio]).
 */
object VideoClipFrames {
    const val MAX_FRAME_EDGE = 512
    const val JPEG_QUALITY = 85

    class Clip(val durationMs: Long, val width: Int, val height: Int)

    fun isVideo(mime: String?, name: String?): Boolean = mime.orEmpty().startsWith("video/") ||
        name.orEmpty().substringAfterLast('.', "").lowercase() in VIDEO_EXTENSIONS

    /** Sample times from the clip start: one every 1/fps s, at most the frame cap, at least one. */
    fun sampleTimesUs(durationMs: Long): List<Long> {
        val stepUs = 1_000_000L / FrameMemoryHelper.VIDEO_FPS
        val durationUs = max(durationMs, 0L) * 1000L
        val count = if (durationUs <= 0L) 1 else ((durationUs + stepUs - 1) / stepUs).toInt().coerceIn(1, FrameMemoryHelper.MAX_VIDEO_FRAMES)
        return List(count) { it * stepUs }
    }

    /**
     * Adaptive sample times honoring [config]:
     * - Constrained to [config.startMs] .. [config.endMs] (defaulting to full duration).
     * - Sampled at [config.fps] frames per second.
     * - Capped at [config.maxFrames].
     * - Ensures an even number of frames (factor of 2, minimum 4 if possible) for LFM3 temporal stride pairing.
     */
    fun sampleTimesUs(durationMs: Long, config: VideoSamplingConfig): List<Long> {
        val totalDurationMs = max(durationMs, 0L)
        val startMs = config.startMs.coerceIn(0L, totalDurationMs)
        val endMs = (config.endMs ?: totalDurationMs).coerceIn(startMs, totalDurationMs)
        val spanMs = endMs - startMs
        if (spanMs <= 0L) return listOf(startMs * 1000L)

        val stepUs = (1_000_000.0 / config.fps).toLong().coerceAtLeast(10_000L)
        val spanUs = spanMs * 1000L
        var count = ((spanUs + stepUs - 1) / stepUs).toInt().coerceIn(1, config.maxFrames)
        // Ensure even count for temporal factor 2 if count > 1
        if (count > 1 && count % 2 != 0) {
            count = if (count + 1 <= config.maxFrames) count + 1 else count - 1
        }
        val actualStepUs = if (count > 1) spanUs / (count - 1) else stepUs
        return List(count) { index -> (startMs * 1000L) + (index * actualStepUs) }
    }

    /** The clip's display size scaled so its longest edge is at most [maxEdge], both edges even. */
    fun frameSize(width: Int, height: Int, maxEdge: Int): Pair<Int, Int> {
        require(width > 0 && height > 0) { "Video size unknown" }
        val scale = minOf(1.0, maxEdge.toDouble() / max(width, height))
        fun even(v: Double) = max(2, ((v / 2).roundToInt()) * 2)
        return even(width * scale) to even(height * scale)
    }

    /** Reads the clip's length and display size. Throws [IllegalArgumentException] for a file it cannot read. */
    fun probe(context: Context, uri: Uri): Clip {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            require(w > 0 && h > 0) { "The clip has no video track." }
            val turned = rotation == 90 || rotation == 270
            return Clip(duration, if (turned) h else w, if (turned) w else h)
        } catch (e: RuntimeException) {
            if (e is IllegalArgumentException) throw e
            throw IllegalArgumentException("Could not read the clip: ${e.message}", e)
        } finally {
            retriever.release()
        }
    }

    /** Decodes the sampled frames as JPEG at one size. Fails on the first frame it cannot decode. */
    fun decode(
        context: Context,
        uri: Uri,
        clip: Clip,
        maxEdge: Int,
        config: VideoSamplingConfig? = null,
        onProgress: ((extractedCount: Int, totalFrames: Int) -> Unit)? = null,
        visionTokenBudget: org.bindx.runtime.common.frame.RgbaFrame.VisionTokenBudget? = null,
    ): List<FrameMemoryHelper.FrameInput> {
        val (fw, fh) = if (visionTokenBudget != null) {
            org.bindx.runtime.common.frame.RgbaFrame.fittedSizeForTokens(
                clip.width,
                clip.height,
                visionTokenBudget.tokenBudget,
                visionTokenBudget.patchPx,
                visionTokenBudget.minTokens,
                visionTokenBudget.maxTokens,
            )
        } else {
            frameSize(clip.width, clip.height, maxEdge.coerceIn(1, MAX_FRAME_EDGE))
        }
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val times = if (config != null) sampleTimesUs(clip.durationMs, config) else sampleTimesUs(clip.durationMs)
            val total = times.size
            return times.mapIndexed { index, us ->
                val raw = frameAt(retriever, us, fw, fh)
                    ?: throw IllegalArgumentException("Could not decode frame ${index + 1} at ${us / 1000} ms")
                val sized = if (raw.width == fw && raw.height == fh) raw else Bitmap.createScaledBitmap(raw, fw, fh, true)
                val out = ByteArrayOutputStream()
                sized.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                if (sized !== raw) sized.recycle()
                raw.recycle()
                onProgress?.invoke(index + 1, total)
                FrameMemoryHelper.FrameInput(out.toByteArray(), fw, fh, FrameMemoryHelper.FORMAT_JPEG)
            }
        } finally {
            retriever.release()
        }
    }

    /** Alias for [decode] reporting (extractedCount, totalFrames) as frames are extracted. */
    fun extractFrames(
        context: Context,
        uri: Uri,
        clip: Clip,
        maxEdge: Int,
        config: VideoSamplingConfig? = null,
        onProgress: ((extractedCount: Int, totalFrames: Int) -> Unit)? = null,
    ): List<FrameMemoryHelper.FrameInput> = decode(context, uri, clip, maxEdge, config, onProgress)

    /** Seconds of the clip the frames cover; the soundtrack is cut to the same span. */
    const val MAX_SECONDS = FrameMemoryHelper.MAX_VIDEO_FRAMES / FrameMemoryHelper.VIDEO_FPS

    /**
     * The first [MAX_SECONDS] of the clip's soundtrack as float32 mono at [AudioMemoryHelper.SAMPLE_RATE], or
     * null when the file has no audio track. Throws [IllegalArgumentException] when the track cannot be decoded.
     */
    fun decodeAudio(context: Context, uri: Uri): FloatArray? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()
            val mono = ArrayList<Float>()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val size = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val out = codec.outputFormat
                    rate = out.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = out.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                } else if (o >= 0) {
                    val shorts = codec.getOutputBuffer(o)!!.order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                    val frames = shorts.remaining() / channels
                    for (f in 0 until frames) {
                        var sum = 0f
                        for (c in 0 until channels) sum += shorts.get(f * channels + c) / 32768f
                        mono += sum / channels
                    }
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0 || mono.size >= rate * MAX_SECONDS) outputDone = true
                }
            }
            if (mono.isEmpty()) return null
            val source = mono.take(rate * MAX_SECONDS).toFloatArray()
            return resample(source, rate, AudioMemoryHelper.SAMPLE_RATE)
        } catch (e: RuntimeException) {
            throw IllegalArgumentException("Could not read the clip's audio: ${e.message}", e)
        } finally {
            try {
                codec?.stop()
            } catch (_: RuntimeException) {}
            codec?.release()
            extractor.release()
        }
    }

    /** Linear resample of mono [samples] from [from] Hz to [to] Hz. */
    fun resample(samples: FloatArray, from: Int, to: Int): FloatArray {
        if (from == to || samples.isEmpty()) return samples
        val n = (samples.size.toLong() * to / from).toInt().coerceAtLeast(1)
        return FloatArray(n) { i ->
            val pos = i.toDouble() * from / to
            val a = pos.toInt().coerceAtMost(samples.size - 1)
            val b = (a + 1).coerceAtMost(samples.size - 1)
            val frac = (pos - a).toFloat()
            samples[a] * (1 - frac) + samples[b] * frac
        }
    }

    /** A poster frame of the clip, longest edge at most [maxEdge], or null when it cannot be read. */
    fun thumbnail(context: Context, uri: Uri, maxEdge: Int): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val clip = probe(context, uri)
            val (w, h) = frameSize(clip.width, clip.height, maxEdge)
            frameAt(retriever, 0L, w, h)
        } catch (_: RuntimeException) {
            null
        } finally {
            retriever.release()
        }
    }

    /**
     * One frame near [us]. The exact-time seek is slow and can return null on a long-GOP or hardware-decoded
     * clip, so it falls back to the nearest sync frame, scaled, then unscaled.
     */
    private fun frameAt(retriever: MediaMetadataRetriever, us: Long, w: Int, h: Int): Bitmap? = retriever.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST, w, h)
        ?: retriever.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, w, h)
        ?: retriever.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
    private val VIDEO_EXTENSIONS = setOf("mp4", "m4v", "mov", "mkv", "webm", "3gp", "avi")
}
