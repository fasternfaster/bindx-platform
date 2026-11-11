package org.bindx.runtime.storage

import org.bindx.core.Modality
import org.bindx.core.ModelTier
import org.json.JSONObject

/**
 * Self-describing directory model packs with canonical bindx.json (GAP-AST-02 / AST-01.5).
 * One catalog model per folder. Subgraphs declared in entry_points or located inside the pack
 * directory are suppressed as orphan models.
 *
 * A `LLAMA_CPP` pack is the exception that keeps its row: [weightFileName] stays the GGUF
 * catalog model (mmap), and every other file in the folder is a companion.
 */
internal data class ManifestPackInfo(
    val dirKey: String,
    val folderName: String,
    val modelId: String,
    val displayName: String,
    val modality: String,
    val tier: String,
    val engine: String,
    val sampleRate: Int,
    val directoryUri: String,
    val totalSize: Long,
    val complete: Boolean,
    val missing: List<String>,
    val componentUris: Set<String>,
    val entryPoints: Map<String, String>,
    val voicesDir: String?,
    /** File name of `entry_points.weights` for a llama pack. Null when the manifest names none. */
    val weightFileName: String?,
    /** True when [weightFileName] is present in this folder, so the scanner emits that GGUF. */
    val keepsWeightRow: Boolean,
)

internal object ManifestPackGrouper {
    const val MANIFEST_FILE = "bindx.json"

    val discoveredVoicesByModelId = java.util.concurrent.ConcurrentHashMap<String, List<String>>()

    fun getOrResolveVoices(modelId: String, fileUriString: String?): List<String> {
        val fresh = voiceDirectory(fileUriString)?.let { voiceNamesIn(it) }.orEmpty()
        if (fresh.isNotEmpty()) {
            discoveredVoicesByModelId[modelId] = fresh
            return fresh
        }
        return discoveredVoicesByModelId[modelId].orEmpty()
    }

    /** Voice names in a `voices` directory. Empty when the directory is missing or has no voice files. */
    internal fun voiceNamesIn(dir: java.io.File): List<String> {
        if (!dir.isDirectory) return emptyList()
        val found = dir.listFiles()?.filter {
            (it.name.endsWith(".safetensors", ignoreCase = true) || it.name.endsWith(".bin", ignoreCase = true)) &&
                !it.name.startsWith(".")
        }?.map { it.name.substringBeforeLast('.') } ?: emptyList()
        if (found.isEmpty()) return emptyList()
        return org.bindx.runtime.common.ui.VoiceNames.normalizeAndGroup(found)
    }

    private fun voiceDirectory(fileUriString: String?): java.io.File? {
        if (fileUriString.isNullOrBlank()) return null

        try {
            val rawPath = if (fileUriString.startsWith("file://")) {
                android.net.Uri.parse(fileUriString).path ?: fileUriString.removePrefix("file://")
            } else {
                fileUriString
            }
            val decodedPath = try {
                java.net.URLDecoder.decode(rawPath, "UTF-8")
            } catch (_: Exception) {
                rawPath
            }
            var dir = java.io.File(decodedPath).let { if (it.isDirectory) it else it.parentFile }
            if (dir == null || !dir.exists()) {
                val canon = ModelFolderUris.getCanonicalPath(fileUriString)
                if (canon.isNotBlank()) {
                    for (prefix in listOf("/sdcard", "/storage/emulated/0")) {
                        val candidate = java.io.File("$prefix/$canon").let { if (it.isDirectory) it else it.parentFile }
                        if (candidate != null && candidate.exists()) {
                            dir = candidate
                            break
                        }
                    }
                }
            }
            if (dir != null && dir.exists()) {
                val manifestFile = java.io.File(dir, MANIFEST_FILE)
                val voicesSubdir = if (manifestFile.exists()) {
                    try {
                        val json = org.json.JSONObject(manifestFile.readText())
                        json.optString("voices_dir").takeIf { it.isNotBlank() } ?: "voices"
                    } catch (_: Exception) {
                        "voices"
                    }
                } else {
                    "voices"
                }
                val voicesDir = java.io.File(dir, voicesSubdir)
                if (voicesDir.isDirectory) return voicesDir
            }
        } catch (e: Exception) {
            android.util.Log.w("ManifestPackGrouper", "Failed resolving voices: ${e.message}")
        }
        return null
    }

    fun group(scannedFiles: List<ScannedFile>): Map<String, ManifestPackInfo> {
        val out = mutableMapOf<String, ManifestPackInfo>()
        for (manifestFile in scannedFiles.filter { it.name.equals(MANIFEST_FILE, ignoreCase = true) && it.dirKey.isNotBlank() }) {
            val jsonText = try {
                manifestFile.openStream()?.use { it.readBytes().decodeToString() }
            } catch (_: Exception) {
                null
            } ?: continue

            val json = try {
                JSONObject(jsonText)
            } catch (_: Exception) {
                continue
            }

            // Validate schema: must have manifest_version >= 1
            val version = json.optInt("manifest_version", 0)
            if (version < 1) continue

            val rawId = json.optString("id").ifBlank {
                manifestFile.parentDirName ?: manifestFile.dirKey.substringAfterLast('/').substringAfterLast('\\')
            }
            val rawName = json.optString("display_name").ifBlank {
                rawId.replace('-', ' ').replace('_', ' ')
            }
            val rawModality = json.optString("modality").ifBlank {
                val arr = json.optJSONArray("modalities")
                if (arr != null && arr.length() > 0) arr.optString(0) else ""
            }
            val modality = ModelModalityClassifier.normalizeKnownModality(rawModality)
                ?: ModelModalityClassifier.classifyFromSidecar(json)
                ?: Modality.TTS
            val tier = json.optString("tier").ifBlank { ModelTier.NANO }
            val sampleRate = json.optInt("sample_rate", 24000)
            val voicesDir = json.optString("voices_dir").takeIf { it.isNotBlank() }

            val entryPointsObj = json.optJSONObject("entry_points")
            val entryPoints = mutableMapOf<String, String>()
            if (entryPointsObj != null) {
                for (k in entryPointsObj.keys()) {
                    val path = entryPointsObj.optString(k)
                    if (path.isNotBlank()) {
                        entryPoints[k] = path
                    }
                }
            }

            val weightsRel = entryPoints[Lfm3DepthManifest.ENTRY_WEIGHTS]
            val weightFileName = weightsRel
                ?.substringAfterLast('/')
                ?.substringAfterLast('\\')
                ?.takeIf { it.isNotBlank() }
            val declaredEngine = json.optString("engine")
            val engine = when {
                declaredEngine.isNotBlank() -> declaredEngine
                weightFileName?.endsWith(".gguf", ignoreCase = true) == true -> Lfm3DepthManifest.ENGINE_LLAMA
                else -> "PHONON_ONNX"
            }

            val root = manifestFile.dirKey
            val rootNormalized = root.replace('\\', '/').trimEnd('/')
            val inside = scannedFiles.filter { file ->
                val fDir = file.dirKey.replace('\\', '/').trimEnd('/')
                fDir == rootNormalized || fDir.startsWith("$rootNormalized/")
            }

            // Verify entry point presence
            val missing = mutableListOf<String>()
            for ((_, relPath) in entryPoints) {
                val cleanRel = relPath.replace('\\', '/').trimStart('/')
                val targetFileName = cleanRel.substringAfterLast('/')
                val targetSubdir = if (cleanRel.contains('/')) cleanRel.substringBeforeLast('/') else ""

                val found = inside.any { file ->
                    val fileDir = file.dirKey.replace('\\', '/').trimEnd('/')
                    val decodedDir = try {
                        java.net.URLDecoder.decode(fileDir, "UTF-8").replace('\\', '/').trimEnd('/')
                    } catch (_: Exception) {
                        fileDir
                    }
                    val matchesName = file.name.equals(targetFileName, ignoreCase = true)
                    if (!matchesName) return@any false
                    if (targetSubdir.isEmpty()) {
                        fileDir == rootNormalized || decodedDir == (
                            try {
                                java.net.URLDecoder.decode(rootNormalized, "UTF-8")
                            } catch (_: Exception) {
                                rootNormalized
                            }
                            )
                    } else {
                        fileDir.endsWith("/$targetSubdir") || decodedDir.endsWith("/$targetSubdir") ||
                            file.uriString.contains("/$targetSubdir/", ignoreCase = true) ||
                            file.uriString.contains("%2F$targetSubdir%2F", ignoreCase = true)
                    }
                }
                if (!found) {
                    missing.add(relPath)
                }
            }

            val weightUris = if (
                engine.equals(Lfm3DepthManifest.ENGINE_LLAMA, ignoreCase = true) && weightFileName != null
            ) {
                inside.filter { it.name.equals(weightFileName, ignoreCase = true) }.map { it.uriString }.toSet()
            } else {
                emptySet()
            }
            val keepsWeightRow = weightUris.isNotEmpty()
            if (engine.equals(Lfm3DepthManifest.ENGINE_LLAMA, ignoreCase = true) && !keepsWeightRow) {
                android.util.Log.w(
                    "SafModelLoader",
                    "LLAMA manifest in ${manifestFile.parentDirName} names weights '$weightFileName' but that file is not in the folder",
                )
            }

            val complete = missing.isEmpty()
            val directoryUri = when {
                manifestFile.uriString.contains("://") && manifestFile.uriString.contains("/") -> {
                    manifestFile.uriString.substringBeforeLast('/')
                }

                else -> {
                    manifestFile.uriString.substringBeforeLast('\\').substringBeforeLast('/')
                }
            }
            val totalSize = inside.sumOf { it.length }

            val info = ManifestPackInfo(
                dirKey = root,
                folderName = root.substringAfterLast('/').substringAfterLast('\\'),
                modelId = rawId,
                displayName = rawName,
                modality = modality,
                tier = tier,
                engine = engine,
                sampleRate = sampleRate,
                directoryUri = directoryUri,
                totalSize = totalSize,
                complete = complete,
                missing = missing,
                componentUris = inside.map { it.uriString }.toSet() - weightUris,
                entryPoints = entryPoints,
                voicesDir = voicesDir,
                weightFileName = weightFileName,
                keepsWeightRow = keepsWeightRow,
            )
            val packVoices = mutableListOf<String>()
            val targetVoicesSubdir = (voicesDir ?: "voices").replace('\\', '/').trim('/')
            for (file in inside) {
                if ((file.name.endsWith(".safetensors", ignoreCase = true) || file.name.endsWith(".bin", ignoreCase = true)) && !file.name.startsWith(".")) {
                    val fileDir = file.dirKey.replace('\\', '/').trimEnd('/')
                    val decodedDir = try {
                        java.net.URLDecoder.decode(fileDir, "UTF-8").replace('\\', '/').trimEnd('/')
                    } catch (_: Exception) {
                        fileDir
                    }
                    if (fileDir.endsWith("/$targetVoicesSubdir") || decodedDir.endsWith("/$targetVoicesSubdir") ||
                        file.uriString.contains("/$targetVoicesSubdir/", ignoreCase = true) ||
                        file.uriString.contains("%2F$targetVoicesSubdir%2F", ignoreCase = true)
                    ) {
                        packVoices.add(file.name.substringBeforeLast('.'))
                    }
                }
            }
            if (packVoices.isNotEmpty() || modality.equals(org.bindx.core.Modality.TTS, ignoreCase = true)) {
                discoveredVoicesByModelId[rawId] = org.bindx.runtime.common.ui.VoiceNames.normalizeAndGroup(packVoices)
            }

            out[root] = info
            android.util.Log.i(
                "SafModelLoader",
                "Manifest pack dirKey=$root id=$rawId modality=$modality complete=$complete missing=$missing size=$totalSize voices=${discoveredVoicesByModelId[rawId]}",
            )
        }
        return out
    }
}
