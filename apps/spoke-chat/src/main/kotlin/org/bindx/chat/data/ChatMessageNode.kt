package org.bindx.chat.data

import java.util.UUID
import org.bindx.chat.tools.ToolRound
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
    val videoSamplingStartMs: Long? = null,
    val videoSamplingEndMs: Long? = null,
    val videoSamplingFps: Float? = null,
    /** Cache folder under `attachments/docs/` when this file is a cached document. */
    val docId: String? = null,
    val lineCount: Int = 0,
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
        if (videoSamplingStartMs != null) put("videoSamplingStartMs", videoSamplingStartMs)
        if (videoSamplingEndMs != null) put("videoSamplingEndMs", videoSamplingEndMs)
        if (videoSamplingFps != null) put("videoSamplingFps", videoSamplingFps.toDouble())
        if (docId != null) {
            put("docId", docId)
            put("lineCount", lineCount)
        }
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
            videoSamplingStartMs = if (obj.has("videoSamplingStartMs")) obj.getLong("videoSamplingStartMs") else null,
            videoSamplingEndMs = if (obj.has("videoSamplingEndMs")) obj.getLong("videoSamplingEndMs") else null,
            videoSamplingFps = if (obj.has("videoSamplingFps")) obj.getDouble("videoSamplingFps").toFloat() else null,
            docId = if (obj.isNull("docId")) null else obj.optString("docId").ifBlank { null },
            lineCount = obj.optInt("lineCount", 0),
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
    /**
     * Tokens held in the engine session after this reply, as the engine published them. 0 when the
     * engine published none. The gauge restores it on a branch switch or reload.
     */
    var contextTokens: Int = 0,
    /**
     * Why the engine ended this reply: "STOP" (it finished) or "LENGTH" (it hit the max-token cap and the
     * text is cut off). Null when the engine did not say, such as a reply saved before this field existed.
     */
    var finishReason: String? = null,
    /** True when thinking was enabled for this turn (used to track consecutive no-thinking turns on a branch). Not persisted. */
    var thinkingExpected: Boolean = false,
    /** True when thinking was enabled for this turn, yet the completed model output had no reasoning. Not persisted. */
    var thinkingExpectedButEmpty: Boolean = false,
    /** In-bubble load-timer start. Zero when this turn is not waiting. Not persisted. */
    var bubbleWaitStartedAtMs: Long = 0L,
    /** Concrete engine phase label shown on the empty generating bubble (`SPOKE-02.11`). Not persisted. */
    var bubbleStatusLabel: String? = null,
    /** When a real load ended and the prompt read began. Zero when nothing loaded or still loading. Not persisted. */
    var bubbleReadStartedAtMs: Long = 0L,
    /** When the read ended and generation started. Zero while still loading or reading. Not persisted. */
    var bubbleGenerateStartedAtMs: Long = 0L,
    /** This attempt saw a load phase. Not persisted. */
    var bubbleHadLoad: Boolean = false,
    /** When the engine said it had read the prompt. Zero while reading or when the runtime sends no such event. Not persisted. */
    var bubbleReadEndedAtMs: Long = 0L,
    /** The runtime has sent something for this attempt, so Load or Read may show. Not persisted. */
    var bubbleAnswered: Boolean = false,
    /** Tokens streamed on this attempt. The live line samples this. Not persisted. */
    var bubbleTokensSent: Int = 0,
    /**
     * Set only on the user row of the display thread: the reply under it is still running, so the live Read
     * clock may tick. Not persisted.
     */
    var bubbleTurnLive: Boolean = false,
    /**
     * Progress (extractedCount, totalFrames) if video frames for this message are decoding. Not persisted.
     */
    var videoProgress: Pair<Int, Int>? = null,
    /** Tool calls this reply made, in order. Empty on older saved messages. */
    var toolRounds: List<ToolRound> = emptyList(),
    /**
     * Wall clock of a reply that called tools, from this reply's start until it finishes.
     * An ask ends that reply when the card is shown. 0 when this reply made no tool call.
     * [workStartedAtMs] is the same origin while the job runs.
     */
    var workDurationMs: Long = 0L,
    /** Not persisted. 0 until the first tool call of this reply. */
    var workStartedAtMs: Long = 0L,
    /**
     * True when [loadDurationMs] is time to the first token and the pill says TTFT.
     * False on a weight load, where that same field is Load.
     */
    var apiTimings: Boolean = false,
    /** True when this reply was routed to a remote Web API endpoint rather than a local model. */
    var isCloudTurn: Boolean = false,
    /**
     * How long the thought on this bubble ran before the answer started.
     * A tool pass keeps its own time on [ToolRound.genMs]. 0 when this pass has no separate clock.
     */
    var thinkingMs: Long = 0L,
    /** Tool call that has started and is not on [toolRounds] yet. Not saved. */
    var liveToolName: String? = null,
    /** Arguments for [liveToolName]. Not saved. */
    var liveToolArguments: String? = null,
    /** Optional user-assigned label for this branch node (`SPOKE-01.5`). */
    var branchName: String? = null,
    /** Whether this branch node is pinned to the history drawer (`SPOKE-01.5`). */
    var pinned: Boolean = false,
    /** Inline quoted passages attached to this user message (`SPOKE-01.2.3`). */
    val quotes: List<InlineQuote> = emptyList(),
) {
    /** Set while a web tool is running. Saved tool rounds keep the chip after the call. Not persisted. */
    var usedWeb: Boolean = false
    /** Canvas version numbers (`v1`, `v2`, …) committed during this assistant turn (`SPOKE-28.1`). */
    var canvasVersions: List<Int> = emptyList()
    /** True when the latest canvas smoke check on this turn passed with zero errors (`SPOKE-28.3`). */
    var canvasSmokeClean: Boolean = true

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
        put("apiTimings", apiTimings)
        if (isCloudTurn) put("isCloudTurn", true)
        put("tokensPerSec", tokensPerSec.toDouble())
        put("promptTokens", promptTokens)
        put("completionTokens", completionTokens)
        put("prefillMs", prefillMs)
        put("contextTokens", contextTokens)
        put("finishReason", finishReason ?: JSONObject.NULL)
        put("workDurationMs", workDurationMs)
        put("thinkingMs", thinkingMs)
        if (!branchName.isNullOrBlank()) put("branchName", branchName)
        if (pinned) put("pinned", true)
        val rounds = JSONArray()
        for (round in toolRounds) rounds.put(round.toJson())
        put("toolRounds", rounds)

        val childrenArr = JSONArray()
        for (c in childrenIds) childrenArr.put(c)
        put("childrenIds", childrenArr)

        val attachArr = JSONArray()
        for (a in attachments) attachArr.put(a.toJson())
        put("attachments", attachArr)

        if (quotes.isNotEmpty()) {
            val quoteArr = JSONArray()
            for (q in quotes) quoteArr.put(q.toJson())
            put("quotes", quoteArr)
        }
        if (canvasVersions.isNotEmpty()) {
            val canvasArr = JSONArray()
            for (v in canvasVersions) canvasArr.put(v)
            put("canvasVersions", canvasArr)
            put("canvasSmokeClean", canvasSmokeClean)
        }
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
                apiTimings = obj.optBoolean("apiTimings", false),
                isCloudTurn = obj.optBoolean("isCloudTurn", false),
                tokensPerSec = obj.optDouble("tokensPerSec", 0.0).toFloat(),
                promptTokens = obj.optInt("promptTokens", 0),
                completionTokens = obj.optInt("completionTokens", 0),
                prefillMs = obj.optLong("prefillMs", 0L),
                contextTokens = obj.optInt("contextTokens", 0),
                finishReason = if (obj.isNull("finishReason")) null else obj.optString("finishReason").ifBlank { null },
                toolRounds = readToolRounds(obj),
                workDurationMs = obj.optLong("workDurationMs", 0L),
                thinkingMs = obj.optLong("thinkingMs", 0L),
                branchName = if (obj.isNull("branchName")) null else obj.optString("branchName").ifBlank { null },
                pinned = obj.optBoolean("pinned", false),
                quotes = readQuotes(obj),
            ).apply {
                canvasVersions = readCanvasVersions(obj)
                canvasSmokeClean = obj.optBoolean("canvasSmokeClean", true)
            }
        }

        private fun readCanvasVersions(obj: JSONObject): List<Int> {
            val arr = obj.optJSONArray("canvasVersions") ?: return emptyList()
            val out = ArrayList<Int>(arr.length())
            for (i in 0 until arr.length()) {
                val v = arr.optInt(i, 0)
                if (v > 0) out.add(v)
            }
            return out
        }

        private fun readQuotes(obj: JSONObject): List<InlineQuote> {
            val arr = obj.optJSONArray("quotes") ?: return emptyList()
            val quotes = ArrayList<InlineQuote>(arr.length())
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                quotes.add(InlineQuote.fromJson(item))
            }
            return quotes
        }

        private fun readToolRounds(obj: JSONObject): List<ToolRound> {
            val arr = obj.optJSONArray("toolRounds") ?: return emptyList()
            val rounds = ArrayList<ToolRound>(arr.length())
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                rounds.add(ToolRound.fromJson(item))
            }
            return rounds
        }
    }
}
