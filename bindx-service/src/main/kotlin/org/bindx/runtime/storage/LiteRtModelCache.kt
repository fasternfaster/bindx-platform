package org.bindx.runtime.storage

import android.content.Context
import java.io.File
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.engine.AccelerationPreference
import org.bindx.runtime.engine.LoadAccelerator

/** Which on-disk LiteRT caches count toward a load's RAM peak. [ALL] is the storage total. */
enum class LiteRtPeakCache { ALL, CPU, GPU, NPU }

internal object LiteRtModelCache {
    fun toPeakCache(accelerator: LoadAccelerator): LiteRtPeakCache = when (accelerator) {
        LoadAccelerator.CPU -> LiteRtPeakCache.CPU
        LoadAccelerator.NPU -> LiteRtPeakCache.NPU
        LoadAccelerator.GPU -> LiteRtPeakCache.GPU
    }

    fun toPeakCache(preference: AccelerationPreference): LiteRtPeakCache = when (preference) {
        AccelerationPreference.CPU_ONLY -> LiteRtPeakCache.CPU
        AccelerationPreference.PREFER_NPU -> LiteRtPeakCache.NPU
        AccelerationPreference.PREFER_GPU -> LiteRtPeakCache.GPU
        AccelerationPreference.AUTO -> LiteRtPeakCache.GPU
    }

    internal fun getCacheDirectories(context: Context): List<File> =
        listOfNotNull(
            context.cacheDir?.let { File(it, "litert_cache") }?.takeIf { it.exists() && it.isDirectory },
            context.cacheDir?.takeIf { it.exists() && it.isDirectory },
            context.filesDir?.let { File(it, "litert_cache") }?.takeIf { it.exists() && it.isDirectory },
            context.filesDir?.takeIf { it.exists() && it.isDirectory },
        ).distinct()

    fun sizeBytes(
        context: Context,
        model: LocalModelEntity,
        cache: LiteRtPeakCache = LiteRtPeakCache.ALL,
    ): Long {
        val clean = model.fileUriString.lowercase()
        val isLiteRt = clean.endsWith(".litertlm") || clean.endsWith(".tflite")
        if (!isLiteRt) return 0L

        val dirsToCheck = getCacheDirectories(context)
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

    fun sizeBytes(
        context: Context,
        model: LocalModelEntity,
        accelerator: LoadAccelerator,
    ): Long = sizeBytes(context, model, toPeakCache(accelerator))

    /**
     * Finds cache files for this model that belong to dormant/inactive acceleration profiles.
     * Active profile cache files, unmarked files, other models' cache files, and non-LiteRT models
     * are never included.
     */
    internal fun unusedCacheFilesInDirs(
        dirs: List<File>,
        model: LocalModelEntity,
        activeCache: LiteRtPeakCache,
    ): List<File> {
        val clean = model.fileUriString.lowercase()
        val isLiteRt = clean.endsWith(".litertlm") || clean.endsWith(".tflite")
        if (!isLiteRt) return emptyList()
        if (activeCache == LiteRtPeakCache.ALL) return emptyList()

        val searchTokens = modelSearchTokens(model)
        val unusedFiles = mutableListOf<File>()
        val seenPaths = mutableSetOf<String>()

        for (dir in dirs) {
            val files = dir.listFiles() ?: continue
            for (file in files) {
                if (file.isDirectory) continue
                val fname = file.name.lowercase()
                if (fname.endsWith(".litertlm") || fname.endsWith(".tflite")) continue
                if (searchTokens.any { fname.contains(it) } && !countsTowardPeak(file.name, activeCache)) {
                    if (seenPaths.add(file.absolutePath)) {
                        unusedFiles.add(file)
                    }
                }
            }
        }
        return unusedFiles
    }

    fun unusedCacheFiles(
        context: Context,
        model: LocalModelEntity,
        activeCache: LiteRtPeakCache,
    ): List<File> = unusedCacheFilesInDirs(getCacheDirectories(context), model, activeCache)

    fun unusedCacheFiles(
        context: Context,
        model: LocalModelEntity,
        activeAccelerator: LoadAccelerator,
    ): List<File> = unusedCacheFiles(context, model, toPeakCache(activeAccelerator))

    fun unusedCacheSizeBytes(
        context: Context,
        model: LocalModelEntity,
        activeCache: LiteRtPeakCache,
    ): Long = unusedCacheFiles(context, model, activeCache).sumOf { it.length() }

    fun unusedCacheSizeBytes(
        context: Context,
        model: LocalModelEntity,
        activeAccelerator: LoadAccelerator,
    ): Long = unusedCacheSizeBytes(context, model, toPeakCache(activeAccelerator))

    fun unusedCacheSizeBytes(
        context: Context,
        model: LocalModelEntity,
        activePreference: AccelerationPreference,
    ): Long = unusedCacheSizeBytes(context, model, toPeakCache(activePreference))

    internal fun clearUnusedCachesInDirs(
        dirs: List<File>,
        model: LocalModelEntity,
        activeCache: LiteRtPeakCache,
    ): Long {
        val files = unusedCacheFilesInDirs(dirs, model, activeCache)
        var freedBytes = 0L
        for (file in files) {
            val len = file.length()
            if (runCatching { file.delete() }.getOrDefault(false)) {
                freedBytes += len
            }
        }
        if (freedBytes > 0L) {
            org.bindx.runtime.ui.models.notifyModelCacheChanged()
        }
        return freedBytes
    }

    fun clearUnusedCaches(
        context: Context,
        model: LocalModelEntity,
        activeCache: LiteRtPeakCache,
    ): Long = clearUnusedCachesInDirs(getCacheDirectories(context), model, activeCache)

    fun clearUnusedCaches(
        context: Context,
        model: LocalModelEntity,
        activeAccelerator: LoadAccelerator,
    ): Long = clearUnusedCaches(context, model, toPeakCache(activeAccelerator))

    fun clearUnusedCaches(
        context: Context,
        model: LocalModelEntity,
        activePreference: AccelerationPreference,
    ): Long = clearUnusedCaches(context, model, toPeakCache(activePreference))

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

    internal fun modelSearchTokens(model: LocalModelEntity): List<String> {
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
