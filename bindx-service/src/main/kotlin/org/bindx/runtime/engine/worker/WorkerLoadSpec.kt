package org.bindx.runtime.engine.worker

import org.json.JSONObject

/** Load and sampling parameters the daemon sends with one text turn. */
internal data class WorkerLoadSpec(
    val modelUri: String,
    val sizeBytes: Long,
    val format: String,
    val nCtx: Int,
    val nThreads: Int,
    val temperature: Float,
    val topP: Float,
    val topK: Int,
    val maxTokens: Int,
    val projectorUri: String?,
    val acceleration: String,
    val applyChatTemplate: Boolean,
    val expectShaderCompile: Boolean,
    val modelId: String,
    val modality: String,
    val displayName: String,
    val swapFrom: String,
    val swapTo: String,
) {
    fun toJson(): String = JSONObject()
        .put("modelUri", modelUri)
        .put("sizeBytes", sizeBytes)
        .put("format", format)
        .put("nCtx", nCtx)
        .put("nThreads", nThreads)
        .put("temperature", temperature.toDouble())
        .put("topP", topP.toDouble())
        .put("topK", topK)
        .put("maxTokens", maxTokens)
        .put("projectorUri", projectorUri ?: JSONObject.NULL)
        .put("acceleration", acceleration)
        .put("applyChatTemplate", applyChatTemplate)
        .put("expectShaderCompile", expectShaderCompile)
        .put("modelId", modelId)
        .put("modality", modality)
        .put("displayName", displayName)
        .put("swapFrom", swapFrom)
        .put("swapTo", swapTo)
        .toString()

    companion object {
        fun fromJson(raw: String): WorkerLoadSpec {
            val o = JSONObject(raw)
            val projector = if (o.isNull("projectorUri")) null else o.optString("projectorUri").ifBlank { null }
            return WorkerLoadSpec(
                modelUri = o.getString("modelUri"),
                sizeBytes = o.getLong("sizeBytes"),
                format = o.getString("format"),
                nCtx = o.getInt("nCtx"),
                nThreads = o.getInt("nThreads"),
                temperature = o.getDouble("temperature").toFloat(),
                topP = o.getDouble("topP").toFloat(),
                topK = o.getInt("topK"),
                maxTokens = o.getInt("maxTokens"),
                projectorUri = projector,
                acceleration = o.getString("acceleration"),
                applyChatTemplate = o.optBoolean("applyChatTemplate", true),
                expectShaderCompile = o.optBoolean("expectShaderCompile", false),
                modelId = o.optString("modelId"),
                modality = o.optString("modality"),
                displayName = o.optString("displayName"),
                swapFrom = o.optString("swapFrom"),
                swapTo = o.optString("swapTo"),
            )
        }
    }
}
