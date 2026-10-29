package org.bindx.manager.ui.components.playground

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt
import org.bindx.core.FrameMemoryHelper
import org.bindx.manager.ui.model.PlaygroundModel

/**
 * Video clips in the Vision Playground (Sprint 23, LFM3-VL / LFM3-Omni). A clip is sampled at
 * [FrameMemoryHelper.VIDEO_FPS] frames per second from its start, at most [FrameMemoryHelper.MAX_VIDEO_FRAMES]
 * frames (the first 16 s), all at one size, JPEG-compressed, and sent with
 * [FrameMemoryHelper.attachVideoFrames]. Only a model whose modalities carry VIDEO offers it. A clip cannot
 * share a turn with images. The soundtrack is not sent.
 */
object PlaygroundVideo {
    const val FPS = FrameMemoryHelper.VIDEO_FPS
    const val MAX_FRAMES = FrameMemoryHelper.MAX_VIDEO_FRAMES

    /** Longest frame edge: keeps 32 frames near 4k prompt tokens. */
    const val MAX_FRAME_EDGE = 512
    const val JPEG_QUALITY = 85
    const val MIME = "video/*"
    const val DEFAULT_PROMPT = "Describe what happens in this video clip, in order."

    class StagedVideo(
        val uri: Uri,
        val name: String,
        val durationMs: Long,
        val width: Int,
        val height: Int,
    ) {
        val frameCount: Int get() = sampleTimesUs(durationMs).size
    }

    fun seesVideo(model: PlaygroundModel): Boolean =
        model.modalitiesCsv.split(',').any { it.trim().equals("VIDEO", ignoreCase = true) }

    /** Sample times from the clip start: one every 1/[FPS] s, at most [MAX_FRAMES], at least one. */
    fun sampleTimesUs(durationMs: Long): List<Long> {
        val stepUs = 1_000_000L / FPS
        val durationUs = max(durationMs, 0L) * 1000L
        val count = if (durationUs <= 0L) 1 else ((durationUs + stepUs - 1) / stepUs).toInt().coerceIn(1, MAX_FRAMES)
        return List(count) { it * stepUs }
    }

    /** Frame size: the clip's display size scaled so its longest edge is at most [maxEdge], both edges even. */
    fun frameSize(width: Int, height: Int, maxEdge: Int): Pair<Int, Int> {
        require(width > 0 && height > 0) { "Video size unknown" }
        val scale = minOf(1.0, maxEdge.toDouble() / max(width, height))
        fun even(v: Double) = max(2, ((v / 2).roundToInt()) * 2)
        return even(width * scale) to even(height * scale)
    }

    fun summary(video: StagedVideo): String = summary(video.name, video.durationMs)

    fun summary(name: String, durationMs: Long): String {
        val seconds = durationMs / 1000.0
        val capped = durationMs > MAX_FRAMES * 1000L / FPS
        val tail = if (capped) " (first ${MAX_FRAMES / FPS} s)" else ""
        return "$name • ${String.format(java.util.Locale.US, "%.1f", seconds)} s • ${sampleTimesUs(durationMs).size} frames$tail"
    }

    fun bubbleText(text: String, videoLabel: String?): String {
        if (videoLabel.isNullOrBlank()) return text
        val note = "[Video: $videoLabel]"
        return if (text.isBlank()) note else "$note\n$text"
    }

    /** Reads the clip's name, length and display size. Throws [IllegalArgumentException] for a clip it cannot read. */
    fun probe(context: Context, uri: Uri): StagedVideo {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            require(w > 0 && h > 0) { "The clip has no video track." }
            val turned = rotation == 90 || rotation == 270
            return StagedVideo(uri, displayName(context, uri), duration, if (turned) h else w, if (turned) w else h)
        } catch (e: RuntimeException) {
            if (e is IllegalArgumentException) throw e
            throw IllegalArgumentException("Could not read the clip: ${e.message}", e)
        } finally {
            retriever.release()
        }
    }

    /** Decodes the sampled frames, all at one size, as JPEG. Fails on the first frame it cannot decode. */
    fun decodeFrames(context: Context, video: StagedVideo, maxEdge: Int): List<FrameMemoryHelper.FrameInput> {
        val (fw, fh) = frameSize(video.width, video.height, maxEdge.coerceAtMost(MAX_FRAME_EDGE))
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, video.uri)
            return sampleTimesUs(video.durationMs).mapIndexed { index, us ->
                val raw = retriever.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST, fw, fh)
                    ?: throw IllegalArgumentException("Could not decode frame ${index + 1} at ${us / 1000} ms")
                val sized = if (raw.width == fw && raw.height == fh) raw else Bitmap.createScaledBitmap(raw, fw, fh, true)
                val out = ByteArrayOutputStream()
                sized.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                if (sized !== raw) sized.recycle()
                raw.recycle()
                FrameMemoryHelper.FrameInput(out.toByteArray(), fw, fh, FrameMemoryHelper.FORMAT_JPEG)
            }
        } finally {
            retriever.release()
        }
    }

    private fun displayName(context: Context, uri: Uri): String = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: uri.lastPathSegment ?: "video"
    } catch (_: Exception) {
        uri.lastPathSegment ?: "video"
    }
}
