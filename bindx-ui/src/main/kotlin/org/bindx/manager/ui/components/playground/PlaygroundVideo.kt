package org.bindx.manager.ui.components.playground

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.bindx.core.FrameMemoryHelper
import org.bindx.runtime.common.attachment.VideoClipFrames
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
    const val MIME = "video/*"
    const val DEFAULT_PROMPT = "Describe what happens in this video clip, in order."

    class StagedVideo(
        val uri: Uri,
        val name: String,
        val durationMs: Long,
        val width: Int,
        val height: Int,
    ) {
        val frameCount: Int get() = VideoClipFrames.sampleTimesUs(durationMs).size
    }

    fun seesVideo(model: PlaygroundModel): Boolean =
        model.modalitiesCsv.split(',').any { it.trim().equals("VIDEO", ignoreCase = true) }

    fun summary(video: StagedVideo): String = summary(video.name, video.durationMs)

    fun summary(name: String, durationMs: Long): String {
        val seconds = durationMs / 1000.0
        val capped = durationMs > MAX_FRAMES * 1000L / FPS
        val tail = if (capped) " (first ${MAX_FRAMES / FPS} s)" else ""
        return "$name • ${String.format(java.util.Locale.US, "%.1f", seconds)} s • ${VideoClipFrames.sampleTimesUs(durationMs).size} frames$tail"
    }

    fun bubbleText(text: String, videoLabel: String?): String {
        if (videoLabel.isNullOrBlank()) return text
        val note = "[Video: $videoLabel]"
        return if (text.isBlank()) note else "$note\n$text"
    }

    /** Reads the clip's name, length and display size. Throws [IllegalArgumentException] for a clip it cannot read. */
    fun probe(context: Context, uri: Uri): StagedVideo {
        val clip = VideoClipFrames.probe(context, uri)
        return StagedVideo(uri, displayName(context, uri), clip.durationMs, clip.width, clip.height)
    }

    /** Decodes the sampled frames, all at one size, as JPEG. Fails on the first frame it cannot decode. */
    fun decodeFrames(
        context: Context,
        video: StagedVideo,
        maxEdge: Int,
        config: org.bindx.runtime.common.attachment.VideoSamplingConfig? = null,
        onProgress: ((extractedCount: Int, totalFrames: Int) -> Unit)? = null,
    ): List<FrameMemoryHelper.FrameInput> =
        VideoClipFrames.decode(
            context,
            video.uri,
            VideoClipFrames.Clip(video.durationMs, video.width, video.height),
            maxEdge,
            config,
            onProgress,
        )
    private fun displayName(context: Context, uri: Uri): String = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: uri.lastPathSegment ?: "video"
    } catch (_: Exception) {
        uri.lastPathSegment ?: "video"
    }
}
