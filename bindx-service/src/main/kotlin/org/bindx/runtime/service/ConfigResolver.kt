package org.bindx.runtime.service

import android.content.SharedPreferences
import java.io.File
import org.bindx.core.InferenceRequest
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.storage.LiveSpeechIn
import org.bindx.runtime.storage.ManifestPackGrouper
import org.bindx.runtime.ui.models.ModelTuningPrefs
import org.json.JSONArray
import org.json.JSONObject

internal data class ResolvedSystemPrompt(
    val value: String?,
    val asked: String?,
    val importantOverride: Boolean = false,
    val hubFinalSay: Boolean = false,
    val appliedMode: ModelTuningPrefs.SystemPromptOverrideMode? = null,
)

internal data class ResolvedPromptRequest(
    val request: InferenceRequest,
    val resolution: ResolvedSystemPrompt,
)

/**
 * AST-06.1 unified 4-tier configuration cascade:
 * `Engine Default -> Model Default -> App Request -> User Hub Override (Important! lock)`.
 */
internal object ConfigResolver {

    fun resolveSystemPrompt(
        engineDefault: String? = null,
        modelDefault: String? = null,
        appRequest: String? = null,
        hubPolicy: ModelTuningPrefs.GlobalSystemPromptPolicy = ModelTuningPrefs.GlobalSystemPromptPolicy(),
    ): ResolvedSystemPrompt {
        val engineNorm = normalize(engineDefault)
        val modelNorm = normalize(modelDefault)
        val appNorm = normalize(appRequest)
        val modelOrEngine = modelNorm ?: engineNorm
        val tier123 = appNorm ?: modelOrEngine
        val hubText = normalize(hubPolicy.prompt)
            ?: return ResolvedSystemPrompt(value = tier123, asked = appNorm)

        if (hubPolicy.important) {
            val merged = when (hubPolicy.mode) {
                ModelTuningPrefs.SystemPromptOverrideMode.PREPEND ->
                    if (tier123 != null) "$hubText\n\n$tier123" else hubText

                ModelTuningPrefs.SystemPromptOverrideMode.REPLACE -> hubText
            }
            val changedFromAsked = appNorm != null && merged != appNorm
            val injectedWithLock = appNorm == null
            return ResolvedSystemPrompt(
                value = merged,
                asked = appNorm,
                importantOverride = changedFromAsked,
                hubFinalSay = changedFromAsked || injectedWithLock,
                appliedMode = hubPolicy.mode,
            )
        }

        if (appNorm != null) {
            return ResolvedSystemPrompt(value = appNorm, asked = appNorm)
        }
        val merged = when (hubPolicy.mode) {
            ModelTuningPrefs.SystemPromptOverrideMode.PREPEND ->
                if (modelOrEngine != null) "$hubText\n\n$modelOrEngine" else hubText

            ModelTuningPrefs.SystemPromptOverrideMode.REPLACE -> hubText
        }
        return ResolvedSystemPrompt(
            value = merged,
            asked = null,
            importantOverride = false,
            hubFinalSay = false,
            appliedMode = hubPolicy.mode,
        )
    }

    fun readModelDefaultSystemPrompt(
        model: LocalModelEntity?,
        context: android.content.Context? = null,
    ): String? {
        if (model == null || model.isCloud || model.fileUriString.isBlank()) return null
        val filePrompt = runCatching {
            val rawPath = LiveSpeechIn.decodeUriToPath(model.fileUriString)
                ?: model.fileUriString.takeIf { !it.startsWith("content://", ignoreCase = true) }
                    ?.removePrefix("file://")
                ?: return@runCatching null
            val target = File(rawPath)
            val candidates = buildList {
                if (target.isDirectory) {
                    add(File(target, ManifestPackGrouper.MANIFEST_FILE))
                } else {
                    target.parentFile?.let { parent ->
                        add(File(parent, ManifestPackGrouper.MANIFEST_FILE))
                        add(File(parent, "${target.nameWithoutExtension}.json"))
                    }
                    add(File("${target.absolutePath}.json"))
                }
            }
            for (file in candidates) {
                if (!file.isFile) continue
                val parsed = runCatching { JSONObject(file.readText(Charsets.UTF_8)) }.getOrNull() ?: continue
                val value = normalize(parsed.optString("system_prompt"))
                if (value != null) return@runCatching value
            }
            null
        }.getOrNull()
        if (filePrompt != null) return filePrompt
        if (context == null || !model.fileUriString.startsWith("content://", ignoreCase = true)) return null
        return runCatching {
            val accessor = org.bindx.runtime.storage.SafPackAccessor.fromUri(
                context,
                android.net.Uri.parse(model.fileUriString),
            )
            val parsed = ManifestPackGrouper.readManifestJson(accessor) ?: return@runCatching null
            normalize(parsed.optString("system_prompt"))
        }.getOrNull()
    }

    fun extractSystemFromChatMessages(messagesJson: String): String? {
        val parsed = runCatching { JSONArray(messagesJson) }.getOrNull() ?: return null
        val parts = mutableListOf<String>()
        for (i in 0 until parsed.length()) {
            val obj = parsed.optJSONObject(i) ?: continue
            if (!obj.optString("role").equals("system", ignoreCase = true)) continue
            val content = normalize(obj.optString("content")) ?: continue
            parts += content
        }
        return parts.joinToString("\n\n").ifBlank { null }
    }

    fun rewriteChatMessagesSystem(messagesJson: String, resolvedSystem: String?): String {
        val parsed = runCatching { JSONArray(messagesJson) }.getOrNull() ?: return messagesJson
        val cleanSystem = normalize(resolvedSystem)
        val out = JSONArray()
        if (cleanSystem != null) {
            out.put(JSONObject().put("role", "system").put("content", cleanSystem))
        }
        for (i in 0 until parsed.length()) {
            val item = parsed.opt(i) ?: continue
            val obj = item as? JSONObject
            if (obj != null && obj.optString("role").equals("system", ignoreCase = true)) {
                continue
            }
            out.put(item)
        }
        return out.toString()
    }

    fun resolveForRequest(
        request: InferenceRequest,
        model: LocalModelEntity?,
        prefs: SharedPreferences,
        skipOverride: Boolean = false,
        engineDefault: String? = null,
        context: android.content.Context? = null,
    ): ResolvedPromptRequest {
        if (skipOverride) {
            return ResolvedPromptRequest(
                request = request,
                resolution = ResolvedSystemPrompt(value = request.systemPrompt, asked = request.systemPrompt),
            )
        }
        val inPrompt = request.chatMessagesJson == InferenceRequest.CHAT_MESSAGES_IN_PROMPT
        val rawMessages = when {
            inPrompt -> request.prompt
            !request.chatMessagesJson.isNullOrBlank() -> request.chatMessagesJson
            else -> null
        }
        val appAsked = normalize(request.systemPrompt) ?: rawMessages?.let { extractSystemFromChatMessages(it) }
        val resolution = resolveSystemPrompt(
            engineDefault = engineDefault,
            modelDefault = readModelDefaultSystemPrompt(model, context),
            appRequest = appAsked,
            hubPolicy = ModelTuningPrefs.loadGlobalSystemPromptPolicy(prefs),
        )
        val updated = if (
            rawMessages != null &&
            (
                resolution.importantOverride ||
                    resolution.hubFinalSay ||
                    (resolution.value != null && resolution.value != extractSystemFromChatMessages(rawMessages))
                )
        ) {
            val rewritten = rewriteChatMessagesSystem(rawMessages, resolution.value)
            if (inPrompt) {
                request.copy(prompt = rewritten, systemPrompt = resolution.value)
            } else {
                request.copy(chatMessagesJson = rewritten, systemPrompt = resolution.value)
            }
        } else if (resolution.value != request.systemPrompt) {
            request.copy(systemPrompt = resolution.value)
        } else {
            request
        }
        return ResolvedPromptRequest(request = updated, resolution = resolution)
    }

    private fun normalize(raw: String?): String? = raw?.trim()?.takeIf { it.isNotEmpty() }
}
