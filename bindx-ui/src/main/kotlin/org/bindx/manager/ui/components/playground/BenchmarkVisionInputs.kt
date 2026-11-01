package org.bindx.manager.ui.components.playground

import org.bindx.core.Modality
import org.bindx.runtime.common.ui.ModalityTags
import org.json.JSONArray
import org.json.JSONObject

/** One shared benchmark test image, copied into app storage (file:// uri). */
data class BenchmarkImage(val name: String, val uri: String)

/**
 * Sprint 25 Task 8 (Vision slice): shared test images for benchmark runs.
 * Every candidate gets the same images on every turn (turns are independent requests).
 */
object BenchmarkVisionInputs {
    const val VISION_TAG = "VISION"

    fun supportsVision(primary: String, modalitiesCsv: String): Boolean =
        ModalityTags.of(primary, modalitiesCsv).contains(VISION_TAG)

    /** Request modality for a turn: VISION when images ride along, else the model's own. */
    fun requestModality(primary: String, hasImages: Boolean): String =
        if (hasImages) Modality.VISION else primary.ifBlank { Modality.TEXT_LLM }

    /** Fail-fast reason when images are attached but the model has no vision input; null when OK. */
    fun incompatibility(displayName: String, primary: String, modalitiesCsv: String, imageCount: Int): String? =
        if (imageCount > 0 && !supportsVision(primary, modalitiesCsv)) {
            "$displayName has no vision input; remove the test images or this model."
        } else {
            null
        }

    /** Show the image row when a selected model can see, or images are already attached. */
    fun showImagePicker(candidateTags: List<List<String>>, imageCount: Int): Boolean =
        imageCount > 0 || candidateTags.any { it.contains(VISION_TAG) }

    fun toJson(images: List<BenchmarkImage>): JSONArray = JSONArray().apply {
        images.forEach { put(JSONObject().put("name", it.name).put("uri", it.uri)) }
    }

    fun fromJson(arr: JSONArray?): List<BenchmarkImage> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val uri = o.optString("uri", "")
            if (uri.isBlank()) null else BenchmarkImage(o.optString("name", uri.substringAfterLast('/')), uri)
        }
    }
}
