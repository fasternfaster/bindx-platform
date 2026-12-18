package org.bindx.chat.viewmodel

import android.net.Uri
import android.util.Log
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bindx.chat.data.AttachmentItem
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.data.InlineQuote
import org.bindx.chat.data.InlineQuoteCodec
import org.bindx.chat.engine.ConversationEngine
import org.bindx.chat.engine.TextModelPick
import org.bindx.chat.tools.PictureTools
import org.bindx.chat.ui.components.ModelOption
import org.bindx.chat.ui.statuschrome.HubParkingStatus
import org.bindx.chat.ui.statuschrome.reduceHubParkingStatus
import org.bindx.client.BindXClient
import org.bindx.client.InferenceEvent
import org.bindx.core.FrameMemoryHelper
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams
import org.bindx.chat.frame.ImageFrameLoader
import org.json.JSONObject

/**
 * Generates a short session title from the user's opening message in a dedicated one-shot turn
 * before the main conversation prompt runs (`SPOKE-01.11`).
 *
 * Uses `sessionId = null` (one-shot, no KV cache displacement) and `silent = false` so the
 * helper turn is always recorded in BindX Inspector audit logs.
 */
internal object SessionTitleGenerator {

    private const val TAG = "SessionTitleGenerator"
    internal const val MAX_INPUT_CHARS = 600
    internal const val MAX_EXTRACTED_CHARS = 300
    internal const val MAX_TITLE_CHARS = 80
    internal const val MAX_OUTPUT_TOKENS = 48
    internal const val TEMPERATURE = 0.2f
    internal const val FAST_VISION_MAX_EDGE = 512

    internal const val SYSTEM_PROMPT = """Name this chat session from the user's opening message so they can find it in a list.

Rules:
- 3 to 7 words, sentence case (capitalize first word and proper nouns only).
- Name the task or topic, not that the user asked a question.
- Preserve technical terms, filenames, numbers, and error codes verbatim.
- Drop filler words (the, this, my, a, an).
- No trailing punctuation, quotes, tool names, or "Title:" prefix.
- Never answer the message — only name it.
- Always produce a title, even for a bare greeting or image.
- Match the user's language.

Good: {"title": "Fix login button on mobile"}
Good: {"title": "Postgres connection pool exhaustion"}
Good: {"title": "Friendly greeting"}

Reply with JSON only: {"title": "..."}"""

    private val THINK_BLOCK_REGEX = Regex("(?is)<think>.*?(</think>|$)")
    private val CODE_FENCE_REGEX = Regex("(?is)```(?:json)?\\s*(.*?)\\s*```")
    private val JSON_TITLE_REGEX = Regex("""(?is)"title"\s*:\s*"((?:\\.|[^"\\])*)"""")
    private val TITLE_PREFIX_REGEX = Regex("(?i)^title\\s*:\\s*")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val TRAILING_PUNCT_REGEX = Regex("[.!?:;]+$")

    internal data class NamingInput(
        val prompt: String,
        val imageUri: String? = null,
    )

    internal fun buildNamingInput(
        rawPrompt: String,
        attachments: List<AttachmentItem>,
        quotes: List<InlineQuote>,
    ): NamingInput? {
        val expanded = if (quotes.isNotEmpty()) {
            InlineQuoteCodec.expandForModel(rawPrompt, quotes).replace("> ", "").trim()
        } else {
            rawPrompt.trim()
        }

        val imageAttachments = attachments.filter {
            it.mimeType.startsWith("image/") && !it.uriString.isNullOrBlank()
        }
        val otherAttachments = attachments.filterNot { it.mimeType.startsWith("image/") }

        if (expanded.isNotBlank()) {
            val clipped = expanded.take(MAX_INPUT_CHARS)
            val attNames = attachments.map { it.name.trim() }.filter { it.isNotBlank() }.take(3)
            val prompt = if (attNames.isNotEmpty() && clipped.length < 160) {
                "$clipped\n[Attached: ${attNames.joinToString(", ")}]"
            } else {
                clipped
            }
            return NamingInput(prompt = prompt, imageUri = null)
        }

        if (imageAttachments.isNotEmpty()) {
            val names = imageAttachments.map { it.name.trim() }.filter { it.isNotBlank() }.take(3)
            val suffix = if (names.isNotEmpty()) " (${names.joinToString(", ")})" else ""
            return NamingInput(
                prompt = "Name this conversation from the attached image$suffix.",
                imageUri = imageAttachments.first().uriString,
            )
        }

        if (otherAttachments.isNotEmpty()) {
            val summary = buildString {
                val names = otherAttachments.map { it.name.trim() }.filter { it.isNotBlank() }.take(3)
                if (names.isNotEmpty()) {
                    append("[Attached: ").append(names.joinToString(", ")).append("]")
                }
                val snippet = otherAttachments.firstNotNullOfOrNull { it.extractedText?.trim()?.takeIf { t -> t.isNotBlank() } }
                if (!snippet.isNullOrBlank()) {
                    if (isNotEmpty()) append('\n')
                    append(snippet.take(MAX_EXTRACTED_CHARS))
                }
            }.trim()
            if (summary.isNotBlank()) {
                return NamingInput(prompt = summary, imageUri = null)
            }
        }

        return null
    }

    internal fun selectModel(
        wantsVision: Boolean,
        currentModelName: String,
        availableModels: List<ModelOption>,
        selectedVisionModelId: String?,
    ): Pair<ModelOption, Boolean>? {
        val textModel = TextModelPick.resolve(availableModels, currentModelName)
        if (wantsVision) {
            if (textModel != null && ConversationEngine.isVisionCapable(textModel)) {
                return textModel to true
            }
            val visionModel = PictureTools.visionModel(availableModels, selectedVisionModelId)
            if (visionModel != null) {
                return visionModel to true
            }
        }
        return textModel?.let { it to false }
    }

    internal fun buildRequest(
        prompt: String,
        model: ModelOption,
        withVisionFrame: Boolean,
    ): InferenceRequest = InferenceRequest(
        requestId = UUID.randomUUID().toString(),
        prompt = prompt,
        systemPrompt = SYSTEM_PROMPT,
        modality = if (withVisionFrame) Modality.VISION else Modality.TEXT_LLM,
        preferredModelId = model.id,
        allowWebApi = model.isCloud,
        sessionId = null,
        silent = false,
        maxThoughtTokens = 0,
        textParams = TextGenerationParams(
            temperature = TEMPERATURE,
            maxTokens = MAX_OUTPUT_TOKENS,
            applyChatTemplate = true,
            maxThoughtTokens = 0,
            thoughtTier = "off",
        ),
    )

    internal fun parseTitle(raw: String): String? {
        if (raw.isBlank()) return null
        val withoutThink = THINK_BLOCK_REGEX.replace(raw, "").trim()
        if (withoutThink.isBlank()) return null
        val unwrapped = CODE_FENCE_REGEX.find(withoutThink)?.groupValues?.getOrNull(1)?.trim()
            ?: withoutThink

        val extracted = extractJsonTitle(unwrapped)
            ?: extractRegexTitle(unwrapped)
            ?: return null

        return sanitizeTitle(extracted)
    }

    private fun extractJsonTitle(text: String): String? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val slice = text.substring(start, end + 1)
        return runCatching {
            val obj = JSONObject(slice)
            if (obj.has("title")) obj.optString("title", "").takeIf { it.isNotBlank() } else null
        }.getOrNull()
    }

    private fun extractRegexTitle(text: String): String? {
        val match = JSON_TITLE_REGEX.find(text) ?: return null
        val raw = match.groupValues.getOrNull(1) ?: return null
        return raw.replace("\\\"", "\"").replace("\\n", " ").replace("\\\\", "\\")
    }

    private fun sanitizeTitle(candidate: String): String? {
        var cleaned = candidate
            .replace(WHITESPACE_REGEX, " ")
            .trim()
        cleaned = TITLE_PREFIX_REGEX.replace(cleaned, "").trim()
        while (cleaned.length >= 2 &&
            ((cleaned.startsWith('"') && cleaned.endsWith('"')) ||
                (cleaned.startsWith('\'') && cleaned.endsWith('\'')))
        ) {
            cleaned = cleaned.substring(1, cleaned.length - 1).trim()
        }
        cleaned = TRAILING_PUNCT_REGEX.replace(cleaned, "").trim()
        if (cleaned.isBlank()) return null
        if (cleaned == "..." || cleaned.equals("New Chat", ignoreCase = true)) return null
        return cleaned.take(MAX_TITLE_CHARS).trim().ifBlank { null }
    }
}

internal suspend fun InferenceCoordinator.runAutoNameSession(
    client: BindXClient,
    conversationTree: ConversationTree,
    aiNodeId: String,
    currentModelName: String,
    availableModels: List<ModelOption>,
    selectedVisionModelId: String?,
    provisionalTitle: String,
    onHubParkingStatus: ((HubParkingStatus?) -> Unit)? = null,
    onSessionTitleUpdated: () -> Unit,
) {
    val userNode = conversationTree.nodes[aiNodeId]?.parentId?.let { conversationTree.nodes[it] } ?: return
    val namingInput = SessionTitleGenerator.buildNamingInput(
        rawPrompt = userNode.text,
        attachments = userNode.attachments,
        quotes = userNode.quotes,
    ) ?: return

    val (model, useVision) = SessionTitleGenerator.selectModel(
        wantsVision = namingInput.imageUri != null,
        currentModelName = currentModelName,
        availableModels = availableModels,
        selectedVisionModelId = selectedVisionModelId,
    ) ?: return

    var request = SessionTitleGenerator.buildRequest(
        prompt = namingInput.prompt,
        model = model,
        withVisionFrame = false,
    )

    if (useVision && !namingInput.imageUri.isNullOrBlank()) {
        val frame = runCatching {
            withContext(Dispatchers.IO) {
                val maxEdge = minOf(model.maxImageEdge.takeIf { it > 0 } ?: SessionTitleGenerator.FAST_VISION_MAX_EDGE, SessionTitleGenerator.FAST_VISION_MAX_EDGE)
                ImageFrameLoader.load(context, Uri.parse(namingInput.imageUri), maxEdge)
            }
        }.getOrNull()
        if (frame != null) {
            request = FrameMemoryHelper.attachFrames(
                SessionTitleGenerator.buildRequest(
                    prompt = namingInput.prompt,
                    model = model,
                    withVisionFrame = true,
                ),
                listOf(frame.toFrameInput()),
            )
        }
    }

    val rawBuilder = StringBuilder()
    var failed = false
    try {
        val idleTimeoutMs = SpokeTurnWatch.idleTimeoutMs(request.modality)
        openStream(client, request).timeoutAfterIdle(idleTimeoutMs).collect { event ->
            when (event) {
                is InferenceEvent.Token -> rawBuilder.append(event.text)
                is InferenceEvent.Error -> {
                    failed = true
                    Log.w("SessionTitleGenerator", "Auto-title error: ${event.message}")
                }
                is InferenceEvent.StatusUpdate -> {
                    if (event.statusCode != InferenceStatus.WORKER_ALIVE) {
                        val detail = InferenceStatusDetail.decode(event.detailMessage)
                        onHubParkingStatus?.invoke(reduceHubParkingStatus(null, event.statusCode, detail))
                    }
                }
                else -> Unit
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("SessionTitleGenerator", "Auto-title failed (falling back): ${e.message}")
        return
    } finally {
        request.frameMemories.forEach { runCatching { it.close() } }
    }

    if (failed) return
    val parsed = SessionTitleGenerator.parseTitle(rawBuilder.toString()) ?: return
    if (conversationTree.title == provisionalTitle) {
        conversationTree.title = parsed
        onSessionTitleUpdated()
    }
}
