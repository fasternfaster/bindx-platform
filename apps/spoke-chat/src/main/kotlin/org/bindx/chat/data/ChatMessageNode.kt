package org.bindx.chat.data

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

data class AttachmentItem(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val mimeType: String,
    val uriString: String? = null,
    val extractedText: String? = null,
    val sizeBytes: Long = 0,
    val sourceKind: String = "unknown",
    val sourceLabel: String? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("mimeType", mimeType)
        put("uriString", uriString ?: JSONObject.NULL)
        put("extractedText", extractedText ?: JSONObject.NULL)
        put("sizeBytes", sizeBytes)
        put("sourceKind", sourceKind)
        put("sourceLabel", sourceLabel ?: JSONObject.NULL)
    }

    companion object {
        fun fromJson(obj: JSONObject): AttachmentItem = AttachmentItem(
            id = obj.optString("id", UUID.randomUUID().toString()),
            name = obj.optString("name", "file"),
            mimeType = obj.optString("mimeType", "text/plain"),
            uriString = if (obj.isNull("uriString")) null else obj.optString("uriString"),
            extractedText = if (obj.isNull("extractedText")) null else obj.optString("extractedText"),
            sizeBytes = obj.optLong("sizeBytes", 0L),
            sourceKind = obj.optString("sourceKind", "unknown").ifBlank { "unknown" },
            sourceLabel = if (obj.isNull("sourceLabel")) null else obj.optString("sourceLabel").ifBlank { null },
        )
    }
}

data class MessageNode(
    val id: String = UUID.randomUUID().toString(),
    val parentId: String? = null,
    val sender: String, // "USER" or "AI"
    var text: String,
    var thinkingText: String? = null,
    val attachments: List<AttachmentItem> = emptyList(),
    var route: String? = null,
    var generatedImageUri: String? = null,
    /**
     * Applied diffusion settings JSON for a generated image, from typed
     * `GeneratedImage.appliedParams` (rendered by `ImagePanelDetails`).
     */
    var imageSettingsJson: String? = null,
    var isGenerating: Boolean = false,
    var isError: Boolean = false,
    val timestamp: Long = System.currentTimeMillis(),
    val childrenIds: MutableList<String> = mutableListOf(),
    var activeChildIndex: Int = 0,
    var latencyMs: Long = 0L,
    /** In-bubble load clock: weights, shaders, or warmup until generation starts. 0 when that phase was not shown. */
    var loadDurationMs: Long = 0L,
    var tokensPerSec: Float = 0f,
    var promptTokens: Int = 0,
    var completionTokens: Int = 0,
    /** Time spent evaluating [promptTokens]. 0 when the engine did not publish it. */
    var prefillMs: Long = 0L,
    /** In-bubble load-timer start. Zero when this turn is not waiting. Not persisted. */
    var bubbleWaitStartedAtMs: Long = 0L,
    /** When the load time froze and generation started. Zero while still loading. Not persisted. */
    var bubbleGenerateStartedAtMs: Long = 0L,
    /** This attempt saw a load phase. Not persisted. */
    var bubbleHadLoad: Boolean = false,
    /** Tokens streamed on this attempt. The live line samples this. Not persisted. */
    var bubbleTokensSent: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("parentId", parentId ?: JSONObject.NULL)
        put("sender", sender)
        put("text", text)
        put("thinkingText", thinkingText ?: JSONObject.NULL)
        put("route", route ?: JSONObject.NULL)
        put("generatedImageUri", generatedImageUri ?: JSONObject.NULL)
        put("imageSettingsJson", imageSettingsJson ?: JSONObject.NULL)
        put("isGenerating", isGenerating)
        put("isError", isError)
        put("timestamp", timestamp)
        put("activeChildIndex", activeChildIndex)
        put("latencyMs", latencyMs)
        put("loadDurationMs", loadDurationMs)
        put("tokensPerSec", tokensPerSec.toDouble())
        put("promptTokens", promptTokens)
        put("completionTokens", completionTokens)
        put("prefillMs", prefillMs)

        val childrenArr = JSONArray()
        for (c in childrenIds) childrenArr.put(c)
        put("childrenIds", childrenArr)

        val attachArr = JSONArray()
        for (a in attachments) attachArr.put(a.toJson())
        put("attachments", attachArr)
    }

    companion object {
        fun fromJson(obj: JSONObject): MessageNode {
            val childrenList = mutableListOf<String>()
            val childrenArr = obj.optJSONArray("childrenIds")
            if (childrenArr != null) {
                for (i in 0 until childrenArr.length()) {
                    childrenList.add(childrenArr.getString(i))
                }
            }

            val attachList = mutableListOf<AttachmentItem>()
            val attachArr = obj.optJSONArray("attachments")
            if (attachArr != null) {
                for (i in 0 until attachArr.length()) {
                    attachList.add(AttachmentItem.fromJson(attachArr.getJSONObject(i)))
                }
            }

            return MessageNode(
                id = obj.optString("id", UUID.randomUUID().toString()),
                parentId = if (obj.isNull("parentId")) null else obj.optString("parentId"),
                sender = obj.optString("sender", "AI"),
                text = obj.optString("text", ""),
                thinkingText = if (obj.isNull("thinkingText")) null else obj.optString("thinkingText"),
                attachments = attachList,
                route = if (obj.isNull("route")) null else obj.optString("route"),
                generatedImageUri = if (obj.isNull("generatedImageUri")) null else obj.optString("generatedImageUri"),
                imageSettingsJson = if (obj.isNull("imageSettingsJson")) null else obj.optString("imageSettingsJson").ifBlank { null },
                isGenerating = obj.optBoolean("isGenerating", false),
                isError = obj.optBoolean("isError", false),
                timestamp = obj.optLong("timestamp", System.currentTimeMillis()),
                childrenIds = childrenList,
                activeChildIndex = obj.optInt("activeChildIndex", 0),
                latencyMs = obj.optLong("latencyMs", 0L),
                loadDurationMs = obj.optLong("loadDurationMs", 0L),
                tokensPerSec = obj.optDouble("tokensPerSec", 0.0).toFloat(),
                promptTokens = obj.optInt("promptTokens", 0),
                completionTokens = obj.optInt("completionTokens", 0),
                prefillMs = obj.optLong("prefillMs", 0L),
            )
        }
    }
}
