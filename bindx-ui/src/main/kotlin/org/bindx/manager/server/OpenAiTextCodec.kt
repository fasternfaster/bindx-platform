package org.bindx.manager.server

import org.json.JSONArray
import org.json.JSONObject

data class ParsedChatCompletionRequest(
    val model: String?,
    val stream: Boolean,
    val prompt: String,
    val systemPrompt: String?,
    val chatMessagesJson: String,
    val toolsJson: String?,
    val temperature: Float?,
    val topP: Float?,
    val topK: Int?,
    val maxTokens: Int?,
    val maxThoughtTokens: Int?,
    val thoughtTier: String?,
    val applyChatTemplate: Boolean?,
    val hasImages: Boolean,
    val imageDataUris: List<String>,
)

data class ParsedResponsesRequest(
    val model: String?,
    val stream: Boolean,
    val prompt: String,
    val instructions: String?,
    val chatMessagesJson: String?,
    val toolsJson: String?,
    val temperature: Float?,
    val topP: Float?,
    val topK: Int?,
    val maxOutputTokens: Int?,
    val maxThoughtTokens: Int?,
    val thoughtTier: String?,
    val hasImages: Boolean,
    val imageDataUris: List<String>,
)

/**
 * OpenAI JSON & SSE request/response codec for `/v1/models`, `/v1/chat/completions`,
 * and `/v1/responses` (SEC-08.4).
 */
object OpenAiTextCodec {

    fun encodeModelsList(models: List<LocalApiModelEntry>): String {
        val data = JSONArray()
        for (m in models) {
            data.put(
                JSONObject().apply {
                    put("id", m.id)
                    put("object", "model")
                    put("created", m.createdEpochSec)
                    put("owned_by", m.ownedBy)
                    put("context_length", m.contextWindow)
                },
            )
        }
        return JSONObject().apply {
            put("object", "list")
            put("data", data)
        }.toString()
    }

    fun encodeLlamaRouterProps(
        modelId: String?,
        contextWindow: Int,
        hasVisionGrant: Boolean,
        hasAudioGrant: Boolean,
    ): String = JSONObject().apply {
        put(
            "default_generation_settings",
            JSONObject().apply {
                put("n_ctx", contextWindow)
                put(
                    "params",
                    JSONObject().apply {
                        put("n_predict", 1024)
                        put("temperature", 0.7)
                        put("top_p", 0.9)
                    },
                )
            },
        )
        put("total_slots", 1)
        if (!modelId.isNullOrBlank()) {
            put("model_alias", modelId)
        }
        put(
            "modalities",
            JSONObject().apply {
                put("vision", hasVisionGrant)
                put("audio", hasAudioGrant)
            },
        )
        put("server", "bindx-llama-router")
    }.toString()

    fun parseChatCompletionRequest(bodyText: String): ParsedChatCompletionRequest {
        val obj = JSONObject(bodyText)
        val model = obj.optString("model").takeIf { it.isNotBlank() }
        val stream = obj.optBoolean("stream", false)
        val temperature = if (obj.has("temperature") && !obj.isNull("temperature")) {
            obj.optDouble("temperature").toFloat()
        } else {
            null
        }
        val topP = if (obj.has("top_p") && !obj.isNull("top_p")) {
            obj.optDouble("top_p").toFloat()
        } else {
            null
        }
        val topK = if (obj.has("top_k") && !obj.isNull("top_k")) {
            obj.optInt("top_k").takeIf { it > 0 }
        } else {
            null
        }
        val maxTokens = when {
            obj.has("max_completion_tokens") && !obj.isNull("max_completion_tokens") -> obj.optInt("max_completion_tokens").takeIf { it > 0 }
            obj.has("max_tokens") && !obj.isNull("max_tokens") -> obj.optInt("max_tokens").takeIf { it > 0 }
            else -> null
        }
        val reasoningEffort = obj.optString("reasoning_effort").takeIf { it.isNotBlank() }
        val explicitThinkingBudget = when {
            obj.has("thinking_budget") && !obj.isNull("thinking_budget") -> obj.optInt("thinking_budget")
            obj.has("max_thought_tokens") && !obj.isNull("max_thought_tokens") -> obj.optInt("max_thought_tokens")
            else -> null
        }
        val maxThoughtTokens = explicitThinkingBudget ?: reasoningEffortToBudget(reasoningEffort)
        val thoughtTier = reasoningEffortToTier(reasoningEffort)
        val applyChatTemplate = if (obj.has("apply_chat_template") && !obj.isNull("apply_chat_template")) {
            obj.optBoolean("apply_chat_template")
        } else {
            null
        }

        val messages = obj.optJSONArray("messages")
            ?: throw IllegalArgumentException("Missing required field: messages")

        var systemPrompt: String? = null
        val flattened = StringBuilder()
        val imageDataUris = mutableListOf<String>()
        val normalizedMessages = JSONArray()

        for (i in 0 until messages.length()) {
            val msg = messages.getJSONObject(i)
            val rawRole = msg.optString("role", "user")
            val role = if (rawRole == "developer") "system" else rawRole
            val textPart = extractContentTextAndImages(msg.opt("content"), imageDataUris)
            if (role == "system") {
                systemPrompt = if (systemPrompt == null) textPart else "$systemPrompt\n$textPart"
            } else if (textPart.isNotEmpty()) {
                if (flattened.isNotEmpty()) flattened.append('\n')
                flattened.append(textPart)
            }
            // Build normalized message with string content so GGUF Jinja chat templates don't choke on
            // array-part content or `developer` roles or `content: null`.
            val normMsg = JSONObject().apply {
                put("role", role)
                put("content", textPart)
                msg.optJSONArray("tool_calls")?.let { put("tool_calls", it) }
                msg.optString("tool_call_id").takeIf { it.isNotBlank() }?.let { put("tool_call_id", it) }
                msg.optString("name").takeIf { it.isNotBlank() }?.let { put("name", it) }
            }
            normalizedMessages.put(normMsg)
        }

        val toolsJson = obj.optJSONArray("tools")?.takeIf { it.length() > 0 }?.toString()

        return ParsedChatCompletionRequest(
            model = model,
            stream = stream,
            prompt = flattened.toString().ifBlank { " " },
            systemPrompt = systemPrompt,
            chatMessagesJson = normalizedMessages.toString(),
            toolsJson = toolsJson,
            temperature = temperature,
            topP = topP,
            topK = topK,
            maxTokens = maxTokens,
            maxThoughtTokens = maxThoughtTokens,
            thoughtTier = thoughtTier,
            applyChatTemplate = applyChatTemplate,
            hasImages = imageDataUris.isNotEmpty(),
            imageDataUris = imageDataUris,
        )
    }

    fun parseResponsesRequest(bodyText: String): ParsedResponsesRequest {
        val obj = JSONObject(bodyText)
        val model = obj.optString("model").takeIf { it.isNotBlank() }
        val stream = obj.optBoolean("stream", false)
        val instructions = obj.optString("instructions").takeIf { it.isNotBlank() }
        val temperature = if (obj.has("temperature") && !obj.isNull("temperature")) {
            obj.optDouble("temperature").toFloat()
        } else {
            null
        }
        val topP = if (obj.has("top_p") && !obj.isNull("top_p")) {
            obj.optDouble("top_p").toFloat()
        } else {
            null
        }
        val topK = if (obj.has("top_k") && !obj.isNull("top_k")) {
            obj.optInt("top_k").takeIf { it > 0 }
        } else {
            null
        }
        val maxOutputTokens = if (obj.has("max_output_tokens") && !obj.isNull("max_output_tokens")) {
            obj.optInt("max_output_tokens").takeIf { it > 0 }
        } else {
            null
        }
        val reasoningEffort = obj.optJSONObject("reasoning")?.optString("effort")?.takeIf { it.isNotBlank() }
        val maxThoughtTokens = reasoningEffortToBudget(reasoningEffort)
        val thoughtTier = reasoningEffortToTier(reasoningEffort)
        val toolsJson = obj.optJSONArray("tools")?.toString()

        val imageDataUris = mutableListOf<String>()
        val inputVal = obj.opt("input")
            ?: throw IllegalArgumentException("Missing required field: input")

        val messagesArray = JSONArray()
        if (!instructions.isNullOrBlank()) {
            messagesArray.put(JSONObject().put("role", "system").put("content", instructions))
        }

        val promptText = when (inputVal) {
            is String -> {
                messagesArray.put(JSONObject().put("role", "user").put("content", inputVal))
                inputVal
            }

            is JSONArray -> {
                val sb = StringBuilder()
                for (i in 0 until inputVal.length()) {
                    val item = inputVal.opt(i)
                    when (item) {
                        is String -> {
                            if (sb.isNotEmpty()) sb.append('\n')
                            sb.append(item)
                            messagesArray.put(JSONObject().put("role", "user").put("content", item))
                        }

                        is JSONObject -> {
                            val role = item.optString("role", "user")
                            val contentText = extractContentTextAndImages(item.opt("content"), imageDataUris)
                            if (sb.isNotEmpty()) sb.append('\n')
                            sb.append(contentText)
                            messagesArray.put(JSONObject().put("role", role).put("content", contentText))
                        }
                    }
                }
                sb.toString()
            }

            else -> inputVal.toString()
        }

        return ParsedResponsesRequest(
            model = model,
            stream = stream,
            prompt = promptText.ifBlank { " " },
            instructions = instructions,
            chatMessagesJson = messagesArray.toString(),
            toolsJson = toolsJson,
            temperature = temperature,
            topP = topP,
            topK = topK,
            maxOutputTokens = maxOutputTokens,
            maxThoughtTokens = maxThoughtTokens,
            thoughtTier = thoughtTier,
            hasImages = imageDataUris.isNotEmpty(),
            imageDataUris = imageDataUris,
        )
    }

    /**
     * Splits `<think>...</think>` reasoning blocks from final assistant content.
     */
    fun splitThinkingAndContent(raw: String): Pair<String?, String> {
        val startIdx = raw.indexOf("<think>")
        if (startIdx < 0) return null to raw
        val endIdx = raw.indexOf("</think>", startIdx + 7)
        return if (endIdx >= 0) {
            val reasoning = raw.substring(startIdx + 7, endIdx).trim()
            val content = (raw.substring(0, startIdx) + raw.substring(endIdx + 8)).trimStart('\n')
            reasoning.takeIf { it.isNotEmpty() } to content
        } else {
            val reasoning = raw.substring(startIdx + 7).trim()
            reasoning.takeIf { it.isNotEmpty() } to raw.substring(0, startIdx)
        }
    }

    fun encodeChatCompletionJson(
        id: String,
        createdEpochSec: Long,
        model: String,
        content: String,
        reasoningContent: String?,
        finishReason: String,
        promptTokens: Int,
        completionTokens: Int,
    ): String {
        val message = JSONObject().apply {
            put("role", "assistant")
            put("content", content)
            if (!reasoningContent.isNullOrEmpty()) {
                put("reasoning_content", reasoningContent)
            }
        }
        val choice = JSONObject().apply {
            put("index", 0)
            put("message", message)
            put("finish_reason", finishReason)
        }
        return JSONObject().apply {
            put("id", id)
            put("object", "chat.completion")
            put("created", createdEpochSec)
            put("model", model)
            put("choices", JSONArray().put(choice))
            put(
                "usage",
                JSONObject().apply {
                    put("prompt_tokens", promptTokens)
                    put("completion_tokens", completionTokens)
                    put("total_tokens", promptTokens + completionTokens)
                },
            )
        }.toString()
    }

    fun encodeChatCompletionChunkJson(
        id: String,
        createdEpochSec: Long,
        model: String,
        contentDelta: String? = null,
        reasoningDelta: String? = null,
        role: String? = null,
        finishReason: String? = null,
    ): String {
        val delta = JSONObject().apply {
            if (role != null) put("role", role)
            if (contentDelta != null) put("content", contentDelta)
            if (reasoningDelta != null) put("reasoning_content", reasoningDelta)
        }
        val choice = JSONObject().apply {
            put("index", 0)
            put("delta", delta)
            put("finish_reason", finishReason ?: JSONObject.NULL)
        }
        return JSONObject().apply {
            put("id", id)
            put("object", "chat.completion.chunk")
            put("created", createdEpochSec)
            put("model", model)
            put("choices", JSONArray().put(choice))
        }.toString()
    }

    fun encodeResponsesJson(
        id: String,
        createdEpochSec: Long,
        model: String,
        outputText: String,
        reasoningText: String?,
        promptTokens: Int,
        completionTokens: Int,
    ): String {
        val output = JSONArray()
        if (!reasoningText.isNullOrEmpty()) {
            output.put(
                JSONObject().apply {
                    put("type", "reasoning")
                    put(
                        "summary",
                        JSONArray().put(
                            JSONObject().put("type", "summary_text").put("text", reasoningText),
                        ),
                    )
                },
            )
        }
        output.put(
            JSONObject().apply {
                put("type", "message")
                put("role", "assistant")
                put("status", "completed")
                put(
                    "content",
                    JSONArray().put(
                        JSONObject().apply {
                            put("type", "output_text")
                            put("text", outputText)
                        },
                    ),
                )
            },
        )
        return JSONObject().apply {
            put("id", id)
            put("object", "response")
            put("created_at", createdEpochSec)
            put("status", "completed")
            put("model", model)
            put("output", output)
            put("output_text", outputText)
            put(
                "usage",
                JSONObject().apply {
                    put("input_tokens", promptTokens)
                    put("output_tokens", completionTokens)
                    put("total_tokens", promptTokens + completionTokens)
                },
            )
        }.toString()
    }

    fun encodeResponsesDeltaEvent(responseId: String, delta: String): String = JSONObject().apply {
        put("type", "response.output_text.delta")
        put("response_id", responseId)
        put("delta", delta)
    }.toString()

    fun encodeResponsesCompletedEvent(responseJson: String): String = JSONObject().apply {
        put("type", "response.completed")
        put("response", JSONObject(responseJson))
    }.toString()

    private fun reasoningEffortToBudget(effort: String?): Int? = when (effort?.lowercase()) {
        "none", "off" -> 0
        "low" -> 256
        "medium", "med" -> 1024
        "high" -> 4096
        else -> null
    }

    private fun reasoningEffortToTier(effort: String?): String? = when (effort?.lowercase()) {
        "none", "off" -> "off"
        "low" -> "low"
        "medium", "med" -> "med"
        "high" -> "high"
        else -> null
    }

    private fun extractContentTextAndImages(
        content: Any?,
        imageOut: MutableList<String>,
    ): String = when (content) {
        is String -> content
        is JSONArray -> {
            val sb = StringBuilder()
            for (i in 0 until content.length()) {
                val part = content.optJSONObject(i) ?: continue
                when (part.optString("type")) {
                    "text", "input_text" -> {
                        val t = part.optString("text")
                        if (t.isNotEmpty()) {
                            if (sb.isNotEmpty()) sb.append('\n')
                            sb.append(t)
                        }
                    }

                    "image_url" -> {
                        val url = when (val img = part.opt("image_url")) {
                            is JSONObject -> img.optString("url")
                            is String -> img
                            else -> ""
                        }
                        if (url.isNotBlank()) imageOut.add(url)
                    }

                    "input_image" -> {
                        val url = part.optString("image_url").ifBlank { part.optString("url") }
                        if (url.isNotBlank()) imageOut.add(url)
                    }
                }
            }
            sb.toString()
        }

        null, JSONObject.NULL -> ""
        else -> content.toString()
    }
}
