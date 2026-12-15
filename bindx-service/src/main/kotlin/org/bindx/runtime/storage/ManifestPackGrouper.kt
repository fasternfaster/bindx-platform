package org.bindx.runtime.storage

import java.io.File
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
    val contextWindow: Int,
    val modalitiesCsv: String,
    val directoryUri: String,
    /** Primary weight file URI when the engine loads a single file directly (e.g. `PIPER`). */
    val primaryFileUri: String?,
    val totalSize: Long,
    val complete: Boolean,
    val missing: List<String>,
    val componentUris: Set<String>,
    val entryPoints: Map<String, String>,
    val voicesDir: String?,
    /** File name of `entry_points.weights` (or `model`) for a llama pack. Null when none is named. */
    val weightFileName: String?,
    /** True when [weightFileName] is present in this folder, so the scanner emits that GGUF. */
    val keepsWeightRow: Boolean,
    /** File name declared in `entry_points.mmproj` when present. */
    val mmprojFileName: String? = null,
    /** File name declared in `entry_points.draft` when present. */
    val draftFileName: String? = null,
)

internal object ManifestPackGrouper {
    const val MANIFEST_FILE = "bindx.json"

    const val ENGINE_SHERPA = "SHERPA_ONNX"
    const val ENGINE_EPCONTEXT_INPAINT = "EPCONTEXT_INPAINT"
    const val ENGINE_QNN = "QNN"
    const val ENGINE_PIPER = "PIPER"
    const val ENGINE_PHONON = "PHONON_ONNX"
    const val ENGINE_WHISPER = "WHISPER_CPP"
    const val ENGINE_GENIE = "GENIE_QAIRT"

    private const val ENGINE_GENIE_ALIAS = "GENIE"

    data class SherpaEntryPoints(
        val encoder: File,
        val decoder: File,
        val joiner: File,
        val tokens: File,
    )

    data class InpaintEntryPoints(
        val textEncoderDir: File,
        val vaeEncoderDir: File,
        val unetDir: File,
        val vaeDecoderDir: File,
    )

    val discoveredVoicesByModelId = java.util.concurrent.ConcurrentHashMap<String, List<String>>()

    fun getOrResolveVoices(
        modelId: String,
        fileUriString: String?,
        context: android.content.Context? = null,
    ): List<String> {
        val embedded = packDirectory(fileUriString)
            ?.let { embeddedVoiceNamesFromManifest(readManifestJson(it)) }
            .orEmpty()
        if (embedded.isNotEmpty()) {
            discoveredVoicesByModelId[modelId] = embedded
            return embedded
        }
        val fresh = voiceDirectory(fileUriString)?.let { voiceNamesIn(it) }.orEmpty()
        if (fresh.isNotEmpty()) {
            discoveredVoicesByModelId[modelId] = fresh
            return fresh
        }
        if (context != null && !fileUriString.isNullOrBlank()) {
            val safVoices = runCatching {
                voiceNamesFromAccessor(SafPackAccessor.fromUri(context, android.net.Uri.parse(fileUriString)))
            }.getOrDefault(emptyList())
            if (safVoices.isNotEmpty()) {
                discoveredVoicesByModelId[modelId] = safVoices
                return safVoices
            }
        }
        return discoveredVoicesByModelId[modelId].orEmpty()
    }

    internal fun embeddedVoiceNamesFromManifest(json: JSONObject?): List<String> {
        val arr = json?.optJSONArray("embedded_voices") ?: return emptyList()
        val defaults = mutableListOf<String>()
        val others = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val name = obj.optString("name").ifBlank { obj.optString("id") }.trim()
            if (name.isEmpty()) continue
            if (obj.optBoolean("default", false)) defaults.add(name) else others.add(name)
        }
        return defaults + others
    }

    internal fun voiceNamesFromAccessor(accessor: SafPackAccessor): List<String> {
        val manifest = readManifestJson(accessor)
        val embedded = embeddedVoiceNamesFromManifest(manifest)
        if (embedded.isNotEmpty()) return embedded
        val voicesSubdir = manifest?.optString("voices_dir")?.takeIf { it.isNotBlank() } ?: "voices"
        val found = accessor.listFiles(voicesSubdir)
            .filter { entry ->
                (entry.name.endsWith(".safetensors", ignoreCase = true) || entry.name.endsWith(".bin", ignoreCase = true)) &&
                    !entry.name.startsWith(".")
            }
            .map { it.name.substringBeforeLast('.') }
        if (found.isEmpty()) return emptyList()
        return org.bindx.runtime.common.ui.VoiceNames.normalizeAndGroup(found)
    }

    /** Reads and validates `bindx.json` (`manifest_version >= 1`) in [dir], or returns null. */
    fun readManifestJson(dir: File): JSONObject? {
        if (!dir.isDirectory) return null
        val manifest = File(dir, MANIFEST_FILE)
        if (!manifest.isFile) return null
        val json = try {
            JSONObject(manifest.readText())
        } catch (_: Exception) {
            return null
        }
        return if (json.optInt("manifest_version", 0) >= 1) json else null
    }

    /** Reads and validates `bindx.json` (`manifest_version >= 1`) via [accessor], or returns null. */
    fun readManifestJson(accessor: SafPackAccessor): JSONObject? {
        val text = accessor.readText(MANIFEST_FILE) ?: return null
        val json = try {
            JSONObject(text)
        } catch (_: Exception) {
            return null
        }
        return if (json.optInt("manifest_version", 0) >= 1) json else null
    }

    fun readManifestId(dir: File): String? = readManifestJson(dir)
        ?.let { it.optString("id").ifBlank { it.optString("model_id") } }
        ?.takeIf { it.isNotBlank() }

    fun readEngine(dir: File): String? = readManifestJson(dir)
        ?.optString("engine")
        ?.takeIf { it.isNotBlank() }

    /**
     * Resolves a relative [relPath] declared in `entry_points` inside [dir], rejecting path traversal
     * outside [dir]. Returns null if the file does not exist or escapes [dir].
     */
    fun resolveEntryFile(dir: File, relPath: String): File? {
        val clean = relPath.trim().replace('\\', '/').trimStart('/')
        if (clean.isEmpty()) return null
        return try {
            val rootCanon = dir.canonicalFile
            val target = File(rootCanon, clean).canonicalFile
            val rootPrefix = rootCanon.path.trimEnd(File.separatorChar) + File.separator
            if (target.path.startsWith(rootPrefix) && target.isFile) target else null
        } catch (_: Exception) {
            null
        }
    }

    fun readSherpaEntryPoints(dir: File): SherpaEntryPoints? {
        val json = readManifestJson(dir) ?: return null
        if (!json.optString("engine").equals(ENGINE_SHERPA, ignoreCase = true)) return null
        val points = json.optJSONObject("entry_points") ?: return null
        val enc = resolveEntryFile(dir, points.optString("encoder")) ?: return null
        val dec = resolveEntryFile(dir, points.optString("decoder")) ?: return null
        val joi = resolveEntryFile(dir, points.optString("joiner")) ?: return null
        val tok = resolveEntryFile(dir, points.optString("tokens")) ?: return null
        return SherpaEntryPoints(encoder = enc, decoder = dec, joiner = joi, tokens = tok)
    }

    fun isSherpaPack(dir: File): Boolean = readSherpaEntryPoints(dir) != null

    fun isSherpaPack(accessor: SafPackAccessor): Boolean {
        val json = readManifestJson(accessor) ?: return false
        if (!json.optString("engine").equals(ENGINE_SHERPA, ignoreCase = true)) return false
        val points = json.optJSONObject("entry_points") ?: return false
        return listOf("encoder", "decoder", "joiner", "tokens").all { points.optString(it).isNotBlank() }
    }

    fun isInpaintPack(dir: File): Boolean =
        readManifestJson(dir)?.let(::isInpaintManifest) == true

    fun isInpaintPack(accessor: SafPackAccessor): Boolean =
        readManifestJson(accessor)?.let(::isInpaintManifest) == true

    private fun isInpaintManifest(json: JSONObject): Boolean {
        val engine = json.optString("engine")
        val modality = ModelModalityClassifier.normalizeKnownModality(json.optString("modality"))
        if (!engine.equals(ENGINE_EPCONTEXT_INPAINT, ignoreCase = true) && modality != Modality.IMAGE_EDIT) {
            return false
        }
        val points = json.optJSONObject("entry_points") ?: return false
        return listOf("text_encoder", "vae_encoder", "unet", "vae_decoder").all {
            points.optString(it).isNotBlank()
        }
    }

    fun stageInpaintPack(context: android.content.Context, packUri: android.net.Uri): File? {
        val accessor = SafPackAccessor.fromUri(context, packUri)
        val json = readManifestJson(accessor)?.takeIf(::isInpaintManifest) ?: return null
        val points = json.optJSONObject("entry_points") ?: return null
        val key = packUri.toString()
        val manifestFile = accessor.stageFile(context, key, MANIFEST_FILE) ?: return null
        val rootDir = manifestFile.parentFile ?: return null
        for (stageKey in listOf("text_encoder", "vae_encoder", "unet", "vae_decoder")) {
            val rel = points.optString(stageKey).trim().replace('\\', '/').trimStart('/')
            if (rel.isBlank()) return null
            val subDir = rel.substringBeforeLast('/', "")
            if (subDir.isNotEmpty()) {
                accessor.stageDirectoryFiles(context, key, subDir) ?: return null
            } else {
                accessor.stageFile(context, key, rel) ?: return null
            }
        }
        return rootDir.takeIf { isInpaintPack(it) }
    }

    fun readInpaintEntryPoints(dir: File): InpaintEntryPoints? {
        val json = readManifestJson(dir) ?: return null
        val engine = json.optString("engine")
        val modality = ModelModalityClassifier.normalizeKnownModality(json.optString("modality"))
        if (!engine.equals(ENGINE_EPCONTEXT_INPAINT, ignoreCase = true) && modality != Modality.IMAGE_EDIT) {
            return null
        }
        val points = json.optJSONObject("entry_points") ?: return null
        val teDir = resolveEntryFile(dir, points.optString("text_encoder"))?.parentFile ?: return null
        val vaeEncDir = resolveEntryFile(dir, points.optString("vae_encoder"))?.parentFile ?: return null
        val unetDir = resolveEntryFile(dir, points.optString("unet"))?.parentFile ?: return null
        val vaeDecDir = resolveEntryFile(dir, points.optString("vae_decoder"))?.parentFile ?: return null
        return InpaintEntryPoints(
            textEncoderDir = teDir,
            vaeEncoderDir = vaeEncDir,
            unetDir = unetDir,
            vaeDecoderDir = vaeDecDir,
        )
    }

    fun isQnnDiffusionPack(dir: File): Boolean =
        readManifestJson(dir)?.let(::isQnnDiffusionManifest) == true

    fun isQnnDiffusionPack(accessor: SafPackAccessor): Boolean =
        readManifestJson(accessor)?.let(::isQnnDiffusionManifest) == true

    private fun isQnnDiffusionManifest(json: JSONObject): Boolean {
        val engine = json.optString("engine")
        val modality = ModelModalityClassifier.normalizeKnownModality(json.optString("modality"))
        if (engine.isNotBlank() && !engine.equals(ENGINE_QNN, ignoreCase = true)) return false
        if (modality != null && modality != Modality.TEXT_TO_IMAGE && modality != Modality.IMAGE_DIFFUSION) {
            return false
        }
        val points = json.optJSONObject("entry_points") ?: return false
        var hasTe = false
        var hasUnet = false
        var hasVae = false
        for (key in points.keys()) {
            val value = points.optString(key).trim().lowercase()
            if (!value.endsWith(".bin")) continue
            when {
                key == "text_encoder" || value.contains("text_encoder") -> hasTe = true
                key == "unet" || value.contains("unet") -> hasUnet = true
                key == "vae" || (value.contains("vae") && !value.contains("encoder")) -> hasVae = true
            }
        }
        return hasTe && hasUnet && hasVae
    }

    fun readPiperConfigRelativePath(dir: File): String? {
        val json = readManifestJson(dir) ?: return null
        if (!json.optString("engine").equals(ENGINE_PIPER, ignoreCase = true)) return null
        return json.optJSONObject("entry_points")?.optString("config")?.takeIf { it.isNotBlank() }
    }

    /** Voice names in a `voices` directory. Empty when the directory is missing or has no voice files. */
    internal fun voiceNamesIn(dir: File): List<String> {
        if (!dir.isDirectory) return emptyList()
        val found = dir.listFiles()?.filter {
            (it.name.endsWith(".safetensors", ignoreCase = true) || it.name.endsWith(".bin", ignoreCase = true)) &&
                !it.name.startsWith(".")
        }?.map { it.name.substringBeforeLast('.') } ?: emptyList()
        if (found.isEmpty()) return emptyList()
        return org.bindx.runtime.common.ui.VoiceNames.normalizeAndGroup(found)
    }

    private fun packDirectory(fileUriString: String?): File? {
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
            var dir = File(decodedPath).let { if (it.isDirectory) it else it.parentFile }
            if (dir == null || !dir.exists()) {
                val canon = ModelFolderUris.getCanonicalPath(fileUriString)
                if (canon.isNotBlank()) {
                    for (prefix in listOf("/sdcard", "/storage/emulated/0")) {
                        val candidate = File("$prefix/$canon").let { if (it.isDirectory) it else it.parentFile }
                        if (candidate != null && candidate.exists()) {
                            dir = candidate
                            break
                        }
                    }
                }
            }
            if (dir != null && dir.exists()) return dir
        } catch (e: Exception) {
            android.util.Log.w("ManifestPackGrouper", "Failed resolving pack directory: ${e.message}")
        }
        return null
    }

    private fun voiceDirectory(fileUriString: String?): File? {
        val dir = packDirectory(fileUriString) ?: return null
        val manifestJson = readManifestJson(dir)
        val voicesSubdir = manifestJson?.optString("voices_dir")?.takeIf { it.isNotBlank() } ?: "voices"
        val voicesDir = File(dir, voicesSubdir)
        return if (voicesDir.isDirectory) voicesDir else null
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

            val rawId = json.optString("id").ifBlank { json.optString("model_id") }.ifBlank {
                manifestFile.parentDirName ?: manifestFile.dirKey.substringAfterLast('/').substringAfterLast('\\')
            }
            val rawName = json.optString("display_name")
                .ifBlank { json.optString("model_name") }
                .ifBlank { json.optString("name") }
                .ifBlank { rawId.replace('-', ' ').replace('_', ' ') }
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

            val weightsRel = entryPoints[Lfm3DepthManifest.ENTRY_WEIGHTS] ?: entryPoints["model"]
            val weightFileName = weightsRel
                ?.substringAfterLast('/')
                ?.substringAfterLast('\\')
                ?.takeIf { it.isNotBlank() }
            val declaredEngine = json.optString("engine")
            val engine = when {
                declaredEngine.isNotBlank() -> declaredEngine
                weightFileName?.endsWith(".gguf", ignoreCase = true) == true -> Lfm3DepthManifest.ENGINE_LLAMA
                entryPoints.containsKey("encoder") && entryPoints.containsKey("tokens") -> ENGINE_SHERPA
                entryPoints.containsKey("text_encoder") && entryPoints.containsKey("unet") && entryPoints.containsKey("vae") -> ENGINE_QNN
                entryPoints.containsKey("unet") && (entryPoints.containsKey("vae_encoder") || entryPoints.containsKey("vae_decoder")) -> ENGINE_EPCONTEXT_INPAINT
                else -> ENGINE_PHONON
            }

            val rawModality = json.optString("modality").ifBlank {
                val arr = json.optJSONArray("modalities")
                if (arr != null && arr.length() > 0) arr.optString(0) else ""
            }
            val modality = ModelModalityClassifier.normalizeKnownModality(rawModality)
                ?: ModelModalityClassifier.classifyFromSidecar(json)
                ?: inferModalityFromEngine(engine)
                ?: Modality.TTS
            val tier = json.optString("tier").ifBlank {
                when {
                    engine.equals(ENGINE_QNN, ignoreCase = true) ||
                        engine.equals(ENGINE_EPCONTEXT_INPAINT, ignoreCase = true) ||
                        engine.equals(ENGINE_GENIE, ignoreCase = true) ||
                        engine.equals(ENGINE_GENIE_ALIAS, ignoreCase = true) -> ModelTier.MEDIUM
                    else -> ModelTier.NANO
                }
            }
            val sampleRate = json.optInt("sample_rate", 24000)
            val contextWindow = ModelModalityClassifier.parseContextWindow(json)
            val voicesDir = json.optString("voices_dir").takeIf { it.isNotBlank() }
            val modalitiesCsv = ModelModalityClassifier.modalitiesCsvFromSidecar(json).ifBlank { modality }

            val root = manifestFile.dirKey
            val rootNormalized = root.replace('\\', '/').trimEnd('/')
            val inside = scannedFiles.filter { file ->
                val fDir = file.dirKey.replace('\\', '/').trimEnd('/')
                fDir == rootNormalized || fDir.startsWith("$rootNormalized/")
            }

            // Required entry points per engine + file presence check
            val missing = mutableListOf<String>()
            val requiredKeys = requiredEntryPointKeys(engine, modality, entryPoints)
            for (req in requiredKeys) {
                if (entryPoints[req].isNullOrBlank()) {
                    missing.add(req)
                }
            }
            for ((_, relPath) in entryPoints) {
                if (findEntryScannedFile(inside, rootNormalized, relPath) == null) {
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

            val mmprojFileName = entryPoints["mmproj"]
                ?.substringAfterLast('/')
                ?.substringAfterLast('\\')
                ?.takeIf { it.isNotBlank() }
            val draftFileName = entryPoints["draft"]
                ?.substringAfterLast('/')
                ?.substringAfterLast('\\')
                ?.takeIf { it.isNotBlank() }

            val primaryFileUri = when {
                engine.equals(ENGINE_PIPER, ignoreCase = true) || engine.equals(ENGINE_WHISPER, ignoreCase = true) ->
                    entryPoints["model"]?.let { findEntryScannedFile(inside, rootNormalized, it)?.uriString }
                else -> null
            }

            val complete = missing.isEmpty()
            val directoryUri = ModelFolderUris.parentDirectoryUri(manifestFile.uriString)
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
                contextWindow = contextWindow,
                modalitiesCsv = modalitiesCsv,
                directoryUri = directoryUri,
                primaryFileUri = primaryFileUri,
                totalSize = totalSize,
                complete = complete,
                missing = missing.distinct(),
                componentUris = inside.map { it.uriString }.toSet() - weightUris,
                entryPoints = entryPoints,
                voicesDir = voicesDir,
                weightFileName = weightFileName,
                keepsWeightRow = keepsWeightRow,
                mmprojFileName = mmprojFileName,
                draftFileName = draftFileName,
            )
            val embeddedVoices = embeddedVoiceNamesFromManifest(json)
            if (embeddedVoices.isNotEmpty()) {
                discoveredVoicesByModelId[rawId] = embeddedVoices
            } else {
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
                if (packVoices.isNotEmpty() || modality.equals(Modality.TTS, ignoreCase = true)) {
                    discoveredVoicesByModelId[rawId] = org.bindx.runtime.common.ui.VoiceNames.normalizeAndGroup(packVoices)
                }
            }

            out[root] = info
            android.util.Log.i(
                "SafModelLoader",
                "Manifest pack dirKey=$root id=$rawId engine=$engine modality=$modality complete=$complete missing=${info.missing} size=$totalSize voices=${discoveredVoicesByModelId[rawId]}",
            )
        }
        return out
    }

    private fun requiredEntryPointKeys(
        engine: String,
        modality: String,
        entryPoints: Map<String, String>,
    ): List<String> = when {
        engine.equals(ENGINE_SHERPA, ignoreCase = true) ->
            listOf("encoder", "decoder", "joiner", "tokens")
        engine.equals(ENGINE_EPCONTEXT_INPAINT, ignoreCase = true) ->
            listOf("text_encoder", "vae_encoder", "unet", "vae_decoder")
        engine.equals(ENGINE_PIPER, ignoreCase = true) ->
            listOf("model", "config")
        engine.equals(ENGINE_QNN, ignoreCase = true) &&
            (modality == Modality.TEXT_TO_IMAGE || modality == Modality.IMAGE_DIFFUSION ||
                entryPoints.containsKey("unet") || entryPoints.containsKey("text_encoder")) ->
            listOf("text_encoder", "unet", "vae")
        else -> emptyList()
    }

    private fun inferModalityFromEngine(engine: String): String? = when {
        engine.equals(ENGINE_SHERPA, ignoreCase = true) ||
            engine.equals(ENGINE_WHISPER, ignoreCase = true) -> Modality.STT
        engine.equals(ENGINE_EPCONTEXT_INPAINT, ignoreCase = true) -> Modality.IMAGE_EDIT
        engine.equals(ENGINE_QNN, ignoreCase = true) -> Modality.TEXT_TO_IMAGE
        engine.equals(ENGINE_PIPER, ignoreCase = true) ||
            engine.equals(ENGINE_PHONON, ignoreCase = true) -> Modality.TTS
        engine.equals(Lfm3DepthManifest.ENGINE_LLAMA, ignoreCase = true) ||
            engine.equals(ENGINE_GENIE, ignoreCase = true) ||
            engine.equals(ENGINE_GENIE_ALIAS, ignoreCase = true) -> Modality.TEXT_LLM
        else -> null
    }

    private fun findEntryScannedFile(
        inside: List<ScannedFile>,
        rootNormalized: String,
        relPath: String,
    ): ScannedFile? {
        val cleanRel = relPath.replace('\\', '/').trimStart('/')
        val targetFileName = cleanRel.substringAfterLast('/')
        val targetSubdir = if (cleanRel.contains('/')) cleanRel.substringBeforeLast('/') else ""
        val decodedRoot = try {
            java.net.URLDecoder.decode(rootNormalized, "UTF-8")
        } catch (_: Exception) {
            rootNormalized
        }
        return inside.firstOrNull { file ->
            val fileDir = file.dirKey.replace('\\', '/').trimEnd('/')
            val decodedDir = try {
                java.net.URLDecoder.decode(fileDir, "UTF-8").replace('\\', '/').trimEnd('/')
            } catch (_: Exception) {
                fileDir
            }
            if (!file.name.equals(targetFileName, ignoreCase = true)) return@firstOrNull false
            if (targetSubdir.isEmpty()) {
                fileDir == rootNormalized || decodedDir == decodedRoot
            } else {
                fileDir.endsWith("/$targetSubdir") || decodedDir.endsWith("/$targetSubdir") ||
                    file.uriString.contains("/$targetSubdir/", ignoreCase = true) ||
                    file.uriString.contains("%2F$targetSubdir%2F", ignoreCase = true)
            }
        }
    }
}
