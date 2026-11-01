package org.bindx.manager.ui.components.playground

import org.bindx.core.Modality
import org.json.JSONArray
import org.json.JSONObject

/** One shared benchmark test image, copied into app storage (file:// uri). */
data class BenchmarkImage(val name: String, val uri: String)

/**
 * Sprint 25 Task 8 (Vision slice): shared test images for benchmark runs.
 * Every candidate gets the same images on every turn (turns are independent requests).
 */
object BenchmarkVisionInputs {
    /** Request modality for a turn: VISION when images ride along, else the model's own. */
    fun requestModality(primary: String, hasImages: Boolean): String =
        if (hasImages) Modality.VISION else primary.ifBlank { Modality.TEXT_LLM }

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
