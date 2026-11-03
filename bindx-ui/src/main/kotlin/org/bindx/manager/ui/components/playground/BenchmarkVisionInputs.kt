package org.bindx.manager.ui.components.playground

import org.bindx.core.Modality
import org.bindx.runtime.common.attachment.ImageAttachmentHelper
import org.json.JSONArray
import org.json.JSONObject

/**
 * One shared benchmark attachment, copied into app storage when it is a file.
 * A document keeps its text here: a content URI does not survive a later launch.
 * Missing [kind] in an older save means an image.
 */
data class BenchmarkImage(
    val name: String,
    val uri: String,
    val kind: String = KIND_IMAGE,
    val text: String = "",
) {
    val isVideo: Boolean get() = kind == KIND_VIDEO
    val isDocument: Boolean get() = kind == KIND_DOCUMENT
    val isImage: Boolean get() = !isVideo && !isDocument

    companion object {
        const val KIND_IMAGE = "image"
        const val KIND_DOCUMENT = "document"
        const val KIND_VIDEO = "video"
    }
}

/** Which media the Add Attachment menu can offer for the models currently in the benchmark. */
data class BenchmarkMediaOffer(val images: Boolean, val video: Boolean, val note: String?)

/**
 * Shared attachments for a text benchmark. Every candidate gets the same ones on every turn.
 * Documents are text in the prompt. Images and a video ride as frames, and a turn carries one or the other.
 */
object BenchmarkVisionInputs {
    /** Most bytes of a text attachment that go into the prompt (about 16k tokens). Same cap as Spoke. */
    const val MAX_DOCUMENT_BYTES: Int = 64 * 1024

    const val MAX_ATTACHMENTS: Int = ImageAttachmentHelper.MAX_ATTACHMENTS

    /** Request modality for a turn: VISION when image or video frames ride along, else the model's own. */
    fun requestModality(primary: String, hasImages: Boolean): String =
        if (hasImages) Modality.VISION else primary.ifBlank { Modality.TEXT_LLM }

    /**
     * Image and video items are on only when every model in the benchmark supports that input.
     * An empty selection offers neither. A video and images cannot share the benchmark.
     */
    fun mediaOffer(selectedTags: List<List<String>>, imageCount: Int, videoCount: Int): BenchmarkMediaOffer {
        if (selectedTags.isEmpty()) {
            return BenchmarkMediaOffer(images = false, video = false, note = "Add models before an image or a video.")
        }
        val everyVision = selectedTags.all { tags -> tags.any { it.equals("VISION", ignoreCase = true) } }
        val everyVideo = selectedTags.all { tags -> tags.any { it.equals("VIDEO", ignoreCase = true) } }
        val images = everyVision && videoCount == 0
        val video = everyVideo && imageCount == 0 && videoCount == 0
        val notes = buildList {
            if (!images) {
                when {
                    videoCount > 0 -> add("Remove the video before adding images.")
                    !everyVision -> add("Image is available when every model in the benchmark supports vision.")
                }
            }
            if (!video) {
                when {
                    videoCount > 0 -> add("A benchmark carries one video.")
                    imageCount > 0 -> add("Remove the images before adding a video.")
                    !everyVideo -> add("Video is available when every model in the benchmark supports video.")
                }
            }
        }
        return BenchmarkMediaOffer(images, video, notes.distinct().joinToString(" ").ifBlank { null })
    }

    /** Spoke's document prefix, then the prompt. Images and video are not written into the text. */
    fun withDocuments(prompt: String, attachments: List<BenchmarkImage>): String {
        val docs = attachments.filter { it.isDocument && it.text.isNotEmpty() }
        if (docs.isEmpty()) return prompt
        val prefix = docs.joinToString("\n\n") { "[Attached Document: ${it.name}]\n${it.text}" }
        return if (prompt.isBlank()) prefix else "$prefix\n\n$prompt"
    }

    /** The bytes already capped at [MAX_DOCUMENT_BYTES]. A NUL byte means the file is not text. */
    fun documentFromBytes(name: String, bytes: ByteArray): BenchmarkImage {
        val label = name.ifBlank { "document.txt" }
        require(bytes.isNotEmpty()) { "$label is empty." }
        require(bytes.none { it == 0.toByte() }) { "$label is not a text file and cannot be attached." }
        return BenchmarkImage(label, uri = "", kind = BenchmarkImage.KIND_DOCUMENT, text = String(bytes, Charsets.UTF_8))
    }

    fun toJson(images: List<BenchmarkImage>): JSONArray = JSONArray().apply {
        images.forEach { img ->
            val o = JSONObject().put("name", img.name).put("uri", img.uri).put("kind", img.kind)
            if (img.isDocument) o.put("text", img.text)
            put(o)
        }
    }

    fun fromJson(arr: JSONArray?): List<BenchmarkImage> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val kind = o.optString("kind", BenchmarkImage.KIND_IMAGE).ifBlank { BenchmarkImage.KIND_IMAGE }
            val uri = o.optString("uri", "")
            val text = o.optString("text", "")
            val name = o.optString("name", uri.substringAfterLast('/')).ifBlank { "attachment" }
            when {
                kind == BenchmarkImage.KIND_DOCUMENT && text.isNotEmpty() ->
                    BenchmarkImage(name, uri, BenchmarkImage.KIND_DOCUMENT, text)
                uri.isBlank() -> null
                kind == BenchmarkImage.KIND_VIDEO -> BenchmarkImage(name, uri, BenchmarkImage.KIND_VIDEO)
                else -> BenchmarkImage(name, uri, BenchmarkImage.KIND_IMAGE)
            }
        }
    }
}
