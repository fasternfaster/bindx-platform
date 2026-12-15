package org.bindx.chat.tools

import org.json.JSONArray
import org.json.JSONObject

/**
 * One tool call on an assistant bubble. [preface] is text the model wrote before the call.
 * [thinking] is that pass's reasoning, kept so a later pass does not replace it.
 * The clock fields are that pass only: reading the tool result is the next pass.
 */
data class ToolRound(
    val id: String,
    val name: String,
    val arguments: String,
    val result: String,
    val error: Boolean,
    val preface: String,
    val thinking: String = "",
    val genMs: Long = 0L,
    val tokensPerSec: Float = 0f,
    val completionTokens: Int = 0,
    val prefillMs: Long = 0L,
    val promptTokens: Int = 0,
    val loadMs: Long = 0L,
    /** True when [loadMs] is time to the first token and the row says TTFT. */
    val apiTimings: Boolean = false,
    val imageUri: String = "",
    val imageUris: List<String> = emptyList(),
    /** True when this round's [imageUri] / [imageUris] should be attached as vision frame(s) on the next pass. */
    val attachImageToModel: Boolean = false,
    /** Snapshot for a Remember or Forget undo chip. Empty when this call has nothing to undo. */
    val memoryUndo: String = "",
    /** Optional UI-only inspection image (e.g. click target marked with a red X). */
    val debugImageUri: String = "",
    /** Opaque Gemini thought signature associated with this tool call, if any. */
    val thoughtSignature: String = "",
    /** Shared identifier for parallel tool calls emitted in the same assistant turn. */
    val batchId: String = "",
    /** Wall-clock execution time of the tool itself in milliseconds. */
    val toolDurationMs: Long = 0L,
) {
    fun totalDurationMs(): Long = loadMs + prefillMs + genMs + toolDurationMs

    fun effectiveImageUris(): List<String> =
        imageUris.ifEmpty { listOfNotNull(imageUri.takeIf { it.isNotBlank() }) }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("arguments", arguments)
        .put("result", result)
        .put("error", error)
        .put("preface", preface)
        .put("thinking", thinking)
        .put("genMs", genMs)
        .put("tokensPerSec", tokensPerSec.toDouble())
        .put("completionTokens", completionTokens)
        .put("prefillMs", prefillMs)
        .put("promptTokens", promptTokens)
        .put("loadMs", loadMs)
        .put("apiTimings", apiTimings)
        .put("imageUri", imageUri)
        .apply {
            if (imageUris.isNotEmpty()) put("imageUris", JSONArray(imageUris))
        }
        .put("memoryUndo", memoryUndo)
        .put("debugImageUri", debugImageUri)
        .apply {
            if (thoughtSignature.isNotBlank()) put("thoughtSignature", thoughtSignature)
            if (batchId.isNotBlank()) put("batchId", batchId)
            if (toolDurationMs > 0L) put("toolDurationMs", toolDurationMs)
        }

    companion object {
        fun fromJson(obj: JSONObject): ToolRound = ToolRound(
            id = obj.optString("id"),
            name = obj.optString("name"),
            arguments = obj.optString("arguments"),
            result = obj.optString("result"),
            error = obj.optBoolean("error", false),
            preface = obj.optString("preface"),
            thinking = obj.optString("thinking"),
            genMs = obj.optLong("genMs", 0L),
            tokensPerSec = obj.optDouble("tokensPerSec", 0.0).toFloat(),
            completionTokens = obj.optInt("completionTokens", 0),
            prefillMs = obj.optLong("prefillMs", 0L),
            promptTokens = obj.optInt("promptTokens", 0),
            loadMs = obj.optLong("loadMs", 0L),
            apiTimings = obj.optBoolean("apiTimings", false),
            imageUri = obj.optString("imageUri"),
            imageUris = obj.optJSONArray("imageUris")?.let { arr ->
                List(arr.length()) { i -> arr.optString(i) }.filter { it.isNotBlank() }
            } ?: emptyList(),
            memoryUndo = obj.optString("memoryUndo"),
            debugImageUri = obj.optString("debugImageUri"),
            thoughtSignature = obj.optString("thoughtSignature"),
            batchId = obj.optString("batchId"),
            toolDurationMs = obj.optLong("toolDurationMs", 0L),
        )
    }
}
