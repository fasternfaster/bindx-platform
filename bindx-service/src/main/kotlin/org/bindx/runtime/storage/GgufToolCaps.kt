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
    private data class Cached(val length: Long, val modified: Long, val value: Boolean)

    private val cache = ConcurrentHashMap<String, Cached>()

    @Synchronized
    fun supportsTools(context: Context, uriString: String): Boolean? {
        val file = plainFile(uriString)
        if (file != null) {
            val hit = cache[uriString]
            if (hit != null && hit.length == file.length() && hit.modified == file.lastModified()) return hit.value
            val value = read(context, uriString) ?: return null
            cache[uriString] = Cached(file.length(), file.lastModified(), value)
            return value
        }
        cache[uriString]?.let { return it.value }
        val prefs = runCatching { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }.getOrNull()
        if (prefs != null && prefs.contains(uriString)) {
            val persisted = prefs.getBoolean(uriString, false)
            cache[uriString] = Cached(-1L, -1L, persisted)
            return persisted
        }
        val value = read(context, uriString) ?: return null
        cache[uriString] = Cached(-1L, -1L, value)
        prefs?.edit()?.putBoolean(uriString, value)?.apply()
        return value
    }

    private fun read(context: Context, uriString: String): Boolean? {
        val opened = open(context, uriString) ?: return null
        val sources = opened.first.use {
            WeightFileInspector.chatTemplateSources(it, opened.second)
        } ?: return null
        return when (LlamaEngine.templateCapsSupportsTools(sources.defaultTemplate, sources.toolUseTemplate)) {
            1 -> true
            0 -> false
            else -> null
        }
    }

    private fun plainFile(uriString: String): File? = when {
        uriString.startsWith("content://") -> null
        uriString.startsWith("file://") -> Uri.parse(uriString).path?.let { File(it) }?.takeIf { it.isFile }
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

/** Tool-call capability for one installed row. Null until a GGUF template can be read, or the format is unknown. */
internal fun localModelCanCallTools(context: Context, model: LocalModelEntity): Boolean? {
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
