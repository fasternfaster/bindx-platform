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
    val visionAcceleration: String = "",
    val applyChatTemplate: Boolean,
    val expectShaderCompile: Boolean,
    val modelId: String,
    val modality: String,
    val displayName: String,
    val swapFrom: String,
    val swapTo: String,
    val steps: Int = 0,
    val cfgScale: Float = 0f,
    val seed: Long = 0L,
    val negativePrompt: String? = null,
    val inspectAllSteps: Boolean = false,
    val maxThoughtTokens: Int = -1,
    /** Answer reserve plus headroom. The llama loop subtracts this and the prompt from n_ctx. */
    val thoughtContextReserve: Int = 0,
    /** GPU / NPU / CPU when the request named that profile: the worker refuses the turn on any other tier. "" = any. */
    val requiredTier: String = "",
    val mixedAudio: Boolean = false,
    val mixedVoice: String? = null,
    /** Paired Gemma 4 MTP draft GGUF. Null leaves the text load unchanged. */
    val draftUri: String? = null,
    val moeCacheMib: Int = 0,
    val tfFastMode: Boolean = true,
    val tfExpBits: Int = 4,
    val tfMtpEnabled: Boolean = true,
    val tfPrefillChunk: Int = 0,
    val tfIoThreads: Int = 12,
    val tfIoMode: String = "",
    val tfIoChunks: Int = 1,
    val tfQ2Pack: Boolean = false,
    val loopGuardMode: String = "BALANCED",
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
        .put("visionAcceleration", visionAcceleration)
        .put("applyChatTemplate", applyChatTemplate)
        .put("expectShaderCompile", expectShaderCompile)
        .put("modelId", modelId)
        .put("modality", modality)
        .put("displayName", displayName)
        .put("swapFrom", swapFrom)
        .put("swapTo", swapTo)
        .put("steps", steps)
        .put("cfgScale", cfgScale.toDouble())
        .put("seed", seed)
        .put("negativePrompt", negativePrompt ?: JSONObject.NULL)
        .put("inspectAllSteps", inspectAllSteps)
        .put("maxThoughtTokens", maxThoughtTokens)
        .put("thoughtContextReserve", thoughtContextReserve)
        .put("requiredTier", requiredTier)
        .put("mixedAudio", mixedAudio)
        .put("mixedVoice", mixedVoice ?: JSONObject.NULL)
        .put("draftUri", draftUri ?: JSONObject.NULL)
        .put("moeCacheMib", moeCacheMib)
        .put("tfFastMode", tfFastMode)
        .put("tfExpBits", tfExpBits)
        .put("tfMtpEnabled", tfMtpEnabled)
        .put("tfPrefillChunk", tfPrefillChunk)
        .put("tfIoThreads", tfIoThreads)
        .put("tfIoMode", tfIoMode)
        .put("tfIoChunks", tfIoChunks)
        .put("tfQ2Pack", tfQ2Pack)
        .put("loopGuardMode", loopGuardMode)
        .toString()

    companion object {
        fun fromJson(raw: String): WorkerLoadSpec {
            val o = JSONObject(raw)
            val projector = if (o.isNull("projectorUri")) null else o.optString("projectorUri").ifBlank { null }
            val negative = if (!o.has("negativePrompt") || o.isNull("negativePrompt")) {
                null
            } else {
                o.optString("negativePrompt").ifBlank { null }
            }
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
                visionAcceleration = o.optString("visionAcceleration", ""),
                applyChatTemplate = o.optBoolean("applyChatTemplate", true),
                expectShaderCompile = o.optBoolean("expectShaderCompile", false),
                modelId = o.optString("modelId"),
                modality = o.optString("modality"),
                displayName = o.optString("displayName"),
                swapFrom = o.optString("swapFrom"),
                swapTo = o.optString("swapTo"),
                steps = o.optInt("steps", 0),
                cfgScale = o.optDouble("cfgScale", 0.0).toFloat(),
                seed = o.optLong("seed", 0L),
                negativePrompt = negative,
                inspectAllSteps = o.optBoolean("inspectAllSteps", false),
                maxThoughtTokens = o.optInt("maxThoughtTokens", -1),
                thoughtContextReserve = o.optInt("thoughtContextReserve", 0),
                requiredTier = o.optString("requiredTier", ""),
                mixedAudio = o.optBoolean("mixedAudio", false),
                mixedVoice = if (o.isNull("mixedVoice")) null else o.optString("mixedVoice").ifBlank { null },
                draftUri = if (o.isNull("draftUri")) null else o.optString("draftUri").ifBlank { null },
                moeCacheMib = o.optInt("moeCacheMib", 0),
                tfFastMode = o.optBoolean("tfFastMode", true),
                tfExpBits = o.optInt("tfExpBits", 4),
                tfMtpEnabled = o.optBoolean("tfMtpEnabled", true),
                tfPrefillChunk = o.optInt("tfPrefillChunk", 0),
                tfIoThreads = o.optInt("tfIoThreads", 12),
                tfIoMode = o.optString("tfIoMode", ""),
                tfIoChunks = o.optInt("tfIoChunks", 1),
                tfQ2Pack = o.optBoolean("tfQ2Pack", false),
                loopGuardMode = o.optString("loopGuardMode", "BALANCED"),
            )
        }
    }
}
