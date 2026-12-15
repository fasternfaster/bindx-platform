package org.bindx.runtime.storage

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import org.bindx.runtime.common.ModelFileIdentity
import org.json.JSONObject

/**
 * Hugging Face repo saved next to a downloaded weight.
 * Older sidecars omit it. The filename is then enough to search.
 */
internal object ModelOrigin {
    data class Origin(val hfRepo: String, val downloadUrl: String, val fileName: String)

    fun parse(json: String): Origin {
        val o = JSONObject(json)
        val url = o.optString("download_url").trim()
        val repo = o.optString("hf_repo").trim().trim('/').ifBlank { ModelFileIdentity.repoFromDownloadUrl(url) }
        val named = o.optJSONObject("entry_points")?.optString("model").orEmpty().substringAfterLast('/')
        val fileName = named.takeIf { ModelFileIdentity.isWeightName(it) }.orEmpty()
        return Origin(repo, url, fileName)
    }

    fun leafName(uri: String): String {
        val decoded = Uri.decode(uri)
        val leaf = decoded.substringAfterLast('/').substringAfterLast('\\').substringAfterLast(':')
        return leaf.takeIf { ModelFileIdentity.isWeightName(it) }.orEmpty()
    }

    fun read(context: Context, fileUriString: String): Origin {
        val leaf = leafName(fileUriString)
        val uri = Uri.parse(fileUriString)
        val accessor = runCatching { SafPackAccessor.fromUri(context, uri) }.getOrNull()
        val doc = if (android.provider.DocumentsContract.isTreeUri(uri)) {
            runCatching { DocumentFile.fromTreeUri(context, uri) }.getOrNull()
                ?: runCatching { DocumentFile.fromSingleUri(context, uri) }.getOrNull()
        } else {
            runCatching { DocumentFile.fromSingleUri(context, uri) }.getOrNull()
                ?: runCatching { DocumentFile.fromTreeUri(context, uri) }.getOrNull()
        }
        val parent = if (doc?.isDirectory == true) doc else doc?.parentFile
        val names = buildList {
            add("bindx.json")
            val stem = (doc?.name ?: leaf).substringBeforeLast('.')
            if (stem.isNotBlank()) add("$stem.json")
        }
        var named = leaf
        for (name in names.distinct()) {
            val text = accessor?.readText(name) ?: run {
                val file = runCatching { parent?.findFile(name) }.getOrNull() ?: return@run null
                runCatching {
                    context.contentResolver.openInputStream(file.uri)?.use { it.bufferedReader().readText() }
                }.getOrNull()
            } ?: continue
            val origin = runCatching { parse(text) }.getOrNull() ?: continue
            if (origin.fileName.isNotBlank()) named = origin.fileName
            if (origin.hfRepo.isNotBlank() || origin.downloadUrl.isNotBlank()) {
                return origin.copy(fileName = origin.fileName.ifBlank { named })
            }
        }
        return Origin("", "", named)
    }
}
