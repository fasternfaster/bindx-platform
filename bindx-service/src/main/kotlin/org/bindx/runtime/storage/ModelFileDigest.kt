package org.bindx.runtime.storage

import android.content.Context
import android.net.Uri
import android.os.Process
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import org.bindx.runtime.common.ModelFileIdentity
import org.bindx.runtime.data.db.LocalModelEntity
import org.json.JSONArray
import org.json.JSONObject

/**
 * SHA-256 of a model's weight files, cached against the file length.
 * A finished model is settled even when a file could not be read, so the catalog stops waiting.
 */
internal class ModelDigestStore(private val file: File) {
    data class FileDigest(val bytes: Long, val sha256: String, val failed: Boolean)
    data class ModelDigest(val fileUris: List<String>, val settled: Boolean)

    private val lock = Any()
    private val files = mutableMapOf<String, FileDigest>()
    private val models = mutableMapOf<String, ModelDigest>()

    init {
        load()
    }

    fun reusable(uri: String, bytes: Long): FileDigest? = synchronized(lock) {
        files[uri]?.takeIf { it.bytes == bytes }
    }

    fun modelDigests(modelUri: String): List<String> = synchronized(lock) {
        val record = models[modelUri] ?: return emptyList()
        record.fileUris.mapNotNull { uri ->
            files[uri]?.sha256?.takeIf { it.isNotBlank() }
        }
    }

    fun isSettled(modelUri: String): Boolean = synchronized(lock) {
        models[modelUri]?.settled == true
    }

    fun putFile(uri: String, bytes: Long, sha256: String, failed: Boolean) {
        synchronized(lock) {
            files[uri] = FileDigest(bytes, sha256, failed)
        }
    }

    fun putModel(modelUri: String, fileUris: List<String>, settled: Boolean) {
        synchronized(lock) {
            models[modelUri] = ModelDigest(fileUris, settled)
        }
    }

    fun save() {
        val snapshot = synchronized(lock) {
            files.toMap() to models.toMap()
        }
        val filesArr = JSONArray()
        snapshot.first.forEach { (uri, digest) ->
            filesArr.put(
                JSONObject()
                    .put("uri", uri)
                    .put("bytes", digest.bytes)
                    .put("sha256", digest.sha256)
                    .put("failed", digest.failed),
            )
        }
        val modelsArr = JSONArray()
        snapshot.second.forEach { (uri, digest) ->
            modelsArr.put(
                JSONObject()
                    .put("uri", uri)
                    .put("settled", digest.settled)
                    .put("files", JSONArray(digest.fileUris)),
            )
        }
        val text = JSONObject().put("files", filesArr).put("models", modelsArr).toString()
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            file.writeText(text)
            tmp.delete()
        }
    }

    private fun load() {
        if (!file.isFile) return
        val root = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return
        val filesArr = root.optJSONArray("files") ?: JSONArray()
        for (i in 0 until filesArr.length()) {
            val o = filesArr.optJSONObject(i) ?: continue
            val uri = o.optString("uri")
            if (uri.isBlank()) continue
            files[uri] = FileDigest(o.optLong("bytes"), o.optString("sha256"), o.optBoolean("failed"))
        }
        val modelsArr = root.optJSONArray("models") ?: JSONArray()
        for (i in 0 until modelsArr.length()) {
            val o = modelsArr.optJSONObject(i) ?: continue
            val uri = o.optString("uri")
            if (uri.isBlank()) continue
            val listed = o.optJSONArray("files") ?: JSONArray()
            val uris = List(listed.length()) { listed.optString(it) }.filter { it.isNotBlank() }
            models[uri] = ModelDigest(uris, o.optBoolean("settled"))
        }
    }
}

/**
 * Hashes weight files on a background thread. The cache key is the document URI plus its length.
 */
object ModelFileDigest {
    private val stores = ConcurrentHashMap<String, ModelDigestStore>()
    private val queue = ConcurrentLinkedQueue<LocalModelEntity>()
    private val running = AtomicBoolean(false)

    fun digestsFor(context: Context, model: LocalModelEntity): List<String> = store(context).modelDigests(model.fileUriString)

    fun isSettled(context: Context, model: LocalModelEntity): Boolean = store(context).isSettled(model.fileUriString)

    fun schedule(context: Context, models: List<LocalModelEntity>) {
        if (models.isEmpty()) return
        val app = context.applicationContext
        models.forEach { queue.add(it) }
        if (!running.compareAndSet(false, true)) return
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            while (true) {
                val model = queue.poll()
                if (model == null) {
                    running.set(false)
                    if (queue.isEmpty() || !running.compareAndSet(false, true)) return@Thread
                    continue
                }
                runCatching { hashModel(app, model) }
            }
        }, "model-digest").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
            start()
        }
    }

    internal fun store(context: Context): ModelDigestStore {
        val dir = context.applicationContext.filesDir
        return stores.getOrPut(dir.absolutePath) { ModelDigestStore(File(dir, "model-file-digests.json")) }
    }

    private fun hashModel(context: Context, model: LocalModelEntity) {
        val cache = store(context)
        val uris = targetUris(context, model)
        for (uri in uris) {
            val length = fileLength(context, uri)
            if (length < 0L) {
                cache.putFile(uri, 0L, "", failed = true)
                continue
            }
            val existing = cache.reusable(uri, length)
            if (existing != null) continue
            val sha = runCatching { hashUri(context, uri) }.getOrNull()
            if (sha == null) {
                cache.putFile(uri, length, "", failed = true)
            } else {
                cache.putFile(uri, length, sha, failed = false)
            }
        }
        cache.putModel(model.fileUriString, uris, settled = true)
        cache.save()
    }

    private fun targetUris(context: Context, model: LocalModelEntity): List<String> {
        val found = linkedSetOf<String>()
        collect(context, model.fileUriString, found)
        model.pairedProjectorUriString?.let { collect(context, it, found) }
        model.pairedDraftModelUriString?.let { collect(context, it, found) }
        return found.toList()
    }

    private fun collect(context: Context, uriString: String, out: MutableSet<String>) {
        if (uriString.isBlank()) return
        val uri = Uri.parse(uriString)
        val doc = runCatching { DocumentFile.fromSingleUri(context, uri) }.getOrNull()
            ?: runCatching { DocumentFile.fromTreeUri(context, uri) }.getOrNull()
        if (doc == null || !doc.isDirectory) {
            out.add(uriString)
            return
        }
        walk(doc, 0, out)
    }

    private fun walk(dir: DocumentFile, depth: Int, out: MutableSet<String>) {
        if (depth > 4) return
        val children = runCatching { dir.listFiles() }.getOrNull() ?: return
        for (child in children) {
            if (child.isDirectory) {
                walk(child, depth + 1, out)
            } else if (ModelFileIdentity.isWeightName(child.name.orEmpty())) {
                out.add(child.uri.toString())
            }
        }
    }

    private fun fileLength(context: Context, uriString: String): Long {
        val descriptor = runCatching {
            context.contentResolver.openFileDescriptor(Uri.parse(uriString), "r")
        }.getOrNull() ?: return -1L
        descriptor.use { return it.statSize }
    }

    private fun hashUri(context: Context, uriString: String): String? {
        val input = context.contentResolver.openInputStream(Uri.parse(uriString)) ?: return null
        input.use { return ModelFileIdentity.sha256Hex(it) }
    }
}
