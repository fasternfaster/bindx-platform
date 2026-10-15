package org.bindx.runtime.storage

import android.content.Context
import org.bindx.runtime.data.db.LocalModelEntity

/** Which on-disk LiteRT caches count toward a load's RAM peak. [ALL] is the storage total. */
enum class LiteRtPeakCache { ALL, CPU, GPU, NPU }

internal object LiteRtModelCache {
    fun sizeBytes(
        context: Context,
        model: LocalModelEntity,
        cache: LiteRtPeakCache = LiteRtPeakCache.ALL,
    ): Long {
        val clean = model.fileUriString.lowercase()
        val isLiteRt = clean.endsWith(".litertlm") || clean.endsWith(".tflite")
        if (!isLiteRt) return 0L

        val dirsToCheck =
            listOfNotNull(
                context.cacheDir?.let { java.io.File(it, "litert_cache") }?.takeIf { it.exists() && it.isDirectory },
                context.cacheDir?.takeIf { it.exists() && it.isDirectory },
                context.filesDir?.let { java.io.File(it, "litert_cache") }?.takeIf { it.exists() && it.isDirectory },
                context.filesDir?.takeIf { it.exists() && it.isDirectory },
            ).distinct()

        val searchTokens = modelSearchTokens(model)

        var totalBytes = 0L
        val countedFiles = mutableSetOf<String>()

        for (dir in dirsToCheck) {
            val files = dir.listFiles() ?: continue
            for (file in files) {
                if (file.isDirectory) continue
                val fname = file.name.lowercase()
                if (fname.endsWith(".litertlm") || fname.endsWith(".tflite")) continue
                if (searchTokens.any { fname.contains(it) } && countsTowardPeak(file.name, cache)) {
                    if (countedFiles.add(file.absolutePath)) {
                        totalBytes += file.length()
                    }
                }
            }
        }
        return totalBytes
    }

    /**
     * True only when this model's GPU program cache is on disk (`*mldrift_program_cache*`),
     * or a sibling MLDrift artifact in the same name list names the model.
     * A CPU `.xnnpack_cache` alone is not a program cache.
     */
    fun hasProgramCache(
        context: Context,
        model: LocalModelEntity,
    ): Boolean {
        val clean = model.fileUriString.lowercase()
        val isLiteRt = clean.endsWith(".litertlm") || clean.endsWith(".tflite")
        if (!isLiteRt) return false
        val names = listOfNotNull(
            context.cacheDir?.let { java.io.File(it, "litert_cache") }?.takeIf { it.isDirectory },
            context.filesDir?.let { java.io.File(it, "litert_cache") }?.takeIf { it.isDirectory },
        ).flatMap { dir ->
            dir.listFiles()?.filter { it.isFile }?.map { it.name }.orEmpty()
        }
        return programCachePresent(names, modelSearchTokens(model))
    }

    /**
     * A GPU load maps MLDrift caches. A CPU XNNPACK cache stays on disk and is not part of that peak.
     * Files with no backend marker count for every accelerator.
     */
    internal fun countsTowardPeak(fileName: String, cache: LiteRtPeakCache): Boolean {
        if (cache == LiteRtPeakCache.ALL) return true
        val name = fileName.lowercase()
        val cpu = "xnnpack" in name
        val gpu = "mldrift" in name || "opencl" in name
        val npu = "qnn" in name || "_htp" in name || "npu" in name
        return when (cache) {
            LiteRtPeakCache.ALL -> true
            LiteRtPeakCache.CPU -> !gpu && !npu
            LiteRtPeakCache.GPU -> !cpu && !npu
            LiteRtPeakCache.NPU -> !cpu && !gpu
        }
    }

    internal fun programCachePresent(fileNames: List<String>, modelTokens: List<String>): Boolean {
        val tokens = modelTokens.map { it.lowercase() }.filter { it.length >= 3 }
        if (tokens.isEmpty()) return false
        val names = fileNames.map { it.replace('\\', '/').substringAfterLast('/').lowercase() }
        val programs = names.filter { PROGRAM_CACHE_MARKER in it }
        if (programs.isEmpty()) return false
        if (programs.any { prog -> tokens.any { prog.contains(it) } }) return true
        val gpuSiblings = names.filter { PROGRAM_CACHE_MARKER !in it && "mldrift" in it }
        return gpuSiblings.any { sibling -> tokens.any { sibling.contains(it) } }
    }

    private fun modelSearchTokens(model: LocalModelEntity): List<String> {
        val rawFileName = ModelFolderUris.decodeUri(model.fileUriString).substringAfterLast('/')
        val baseName = rawFileName.substringBeforeLast('.')
        return listOf(
            model.modelId,
            baseName,
            model.displayName,
            model.displayName.replace(" ", "_"),
            model.displayName.replace(" ", "-"),
            model.displayName.filter { it.isLetterOrDigit() },
        ).filter { it.isNotBlank() && it.length >= 3 }.map { it.lowercase() }.distinct()
    }

    private const val PROGRAM_CACHE_MARKER = "mldrift_program_cache"
}
