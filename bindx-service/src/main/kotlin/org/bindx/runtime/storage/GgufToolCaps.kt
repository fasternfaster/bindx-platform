package org.bindx.runtime.storage

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import org.bindx.runtime.common.ui.ToolCallCapability
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.engine.LlamaEngine
import org.bindx.runtime.ui.models.detectModelFormat

/**
 * `supports_tools` from a GGUF chat template. The header is read and the template string is scored.
 * The weights are not loaded. A file that cannot be read stays unknown.
 */
internal object GgufToolCaps {
    private const val PREFS_NAME = "gguf_tool_caps"

    @Synchronized
    fun supportsTools(context: Context, uriString: String): Boolean? =
        GgufTemplateCapCache.getOrCompute(context, PREFS_NAME, uriString) { sources ->
            when (LlamaEngine.templateCapsSupportsTools(sources.defaultTemplate, sources.toolUseTemplate)) {
                1 -> true
                0 -> false
                else -> null
            }
        }
}

/**
 * Thinking/reasoning capability from a GGUF chat template. The header is read and the template string
 * is scored without loading weights. Returns false for templates that do not support thinking or
 * immediately close thinking when `enable_thinking=true` (e.g. LFM3-Omni).
 */
internal object GgufThinkingCaps {
    private const val PREFS_NAME = "gguf_thinking_caps"

    @Synchronized
    fun supportsThinking(context: Context, uriString: String): Boolean? =
        GgufTemplateCapCache.getOrCompute(context, PREFS_NAME, uriString) { sources ->
            when (LlamaEngine.templateCapsSupportsThinking(sources.defaultTemplate)) {
                1 -> true
                0 -> false
                else -> null
            }
        }
}

private object GgufTemplateCapCache {
    private data class Cached(val length: Long, val modified: Long, val value: Boolean)

    private val caches = ConcurrentHashMap<String, ConcurrentHashMap<String, Cached>>()

    fun getOrCompute(
        context: Context,
        prefsName: String,
        uriString: String,
        score: (WeightFileInspector.ChatTemplateSources) -> Boolean?,
    ): Boolean? {
        val cache = caches.getOrPut(prefsName) { ConcurrentHashMap() }
        val prefs = runCatching { context.getSharedPreferences(prefsName, Context.MODE_PRIVATE) }.getOrNull()
        val file = plainFile(uriString)
        if (file != null) {
            val len = file.length()
            val mod = file.lastModified()
            val hit = cache[uriString]
            if (hit != null && hit.length == len && hit.modified == mod) return hit.value
            val persisted = decodePlainPrefs(prefs?.getString(plainPrefsKey(uriString), null), len, mod)
            if (persisted != null) {
                cache[uriString] = Cached(len, mod, persisted)
                return persisted
            }
            val value = read(context, uriString, score) ?: return null
            cache[uriString] = Cached(len, mod, value)
            prefs?.edit()?.putString(plainPrefsKey(uriString), "$len|$mod|$value")?.apply()
            return value
        }
        cache[uriString]?.let { return it.value }
        if (prefs != null && prefs.contains(uriString)) {
            val persisted = prefs.getBoolean(uriString, false)
            cache[uriString] = Cached(-1L, -1L, persisted)
            return persisted
        }
        val value = read(context, uriString, score) ?: return null
        cache[uriString] = Cached(-1L, -1L, value)
        prefs?.edit()?.putBoolean(uriString, value)?.apply()
        return value
    }

    private fun plainPrefsKey(uriString: String): String = "file:$uriString"

    private fun decodePlainPrefs(raw: String?, expectedLen: Long, expectedMod: Long): Boolean? {
        if (raw.isNullOrBlank()) return null
        val parts = raw.split('|')
        if (parts.size != 3) return null
        val len = parts[0].toLongOrNull() ?: return null
        val mod = parts[1].toLongOrNull() ?: return null
        if (len != expectedLen || mod != expectedMod) return null
        return parts[2].toBooleanStrictOrNull()
    }

    private fun read(
        context: Context,
        uriString: String,
        score: (WeightFileInspector.ChatTemplateSources) -> Boolean?,
    ): Boolean? {
        val opened = open(context, uriString) ?: return null
        val sources = opened.first.use {
            WeightFileInspector.chatTemplateSources(it, opened.second)
        } ?: return null
        return score(sources)
    }

    private fun plainFile(uriString: String): File? = when {
        uriString.startsWith("content://") -> null
        uriString.startsWith("file://") -> runCatching { Uri.parse(uriString)?.path }.getOrNull()?.let { File(it) }?.takeIf { it.isFile }
        else -> File(uriString).takeIf { it.isFile }
    }

    private fun open(context: Context, uriString: String): Pair<InputStream, String>? {
        val name = uriString.substringBefore('?').substringBefore('#').substringAfterLast('/').substringAfterLast('\\')
        if (!name.endsWith(".gguf", ignoreCase = true)) return null
        return try {
            val stream = when {
                uriString.startsWith("content://") || uriString.startsWith("file://") ->
                    context.contentResolver.openInputStream(Uri.parse(uriString))
                else -> File(uriString).takeIf { it.isFile }?.inputStream()
            } ?: return null
            stream to name
        } catch (_: Exception) {
            null
        }
    }
}

/** Detected tool-call capability for one installed row, ignoring user overrides. */
internal fun detectedLocalModelCanCallTools(context: Context, model: LocalModelEntity): Boolean? {
    val webApi = model.isCloud || model.fileUriString.startsWith("webapi://")
    val format = detectModelFormat(model.fileUriString, model.modality)
    val gguf = if (
        !webApi &&
        (format.equals("GGUF", ignoreCase = true) || model.fileUriString.endsWith(".gguf", ignoreCase = true))
    ) {
        GgufToolCaps.supportsTools(context, model.fileUriString)
    } else {
        null
    }
    return ToolCallCapability.asNullable(
        ToolCallCapability.fact(format, model.fileUriString, webApi, model.apiProtocol, gguf),
    )
}

/** Tool-call capability for one installed row, applying any Hub ModelTuningPrefs override first. */
internal fun localModelCanCallTools(context: Context, model: LocalModelEntity): Boolean? {
    val override = runCatching {
        val prefs = org.bindx.runtime.ui.models.ModelTuningPrefs.prefs(context)
        org.bindx.runtime.ui.models.ModelTuningPrefs.canCallToolsOverride(prefs, model.modelId)
    }.getOrNull()
    if (override != null) return override
    return detectedLocalModelCanCallTools(context, model)
}

/** Thinking capability for one installed row. Null when unknown. */
internal fun localModelCanThink(context: Context, model: LocalModelEntity): Boolean? {
    val webApi = model.isCloud || model.fileUriString.startsWith("webapi://")
    if (webApi) return model.canThink
    val format = detectModelFormat(model.fileUriString, model.modality)
    return when {
        format.equals("GGUF", ignoreCase = true) || model.fileUriString.endsWith(".gguf", ignoreCase = true) ->
            GgufThinkingCaps.supportsThinking(context, model.fileUriString)
        format.equals("TensorFold", ignoreCase = true) -> true
        else -> null
    }
}
