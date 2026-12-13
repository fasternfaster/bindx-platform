package org.bindx.runtime.storage

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import org.bindx.core.Modality
import org.bindx.runtime.data.db.LocalModelEntity
import org.json.JSONObject

internal enum class AssetCategory {
    WEIGHTS,
    PROJECTOR,
    DRAFT,
    SIDECAR,
    GRAPH,
    CONFIG,
    VOICES,
}

internal enum class AssetLoadStatus {
    LOADED,
    AVAILABLE,
    UNUSED,
    MISSING,
}

internal data class ModelAssetItem(
    val category: AssetCategory,
    val roleLabel: String,
    val fileName: String,
    val sizeBytes: Long? = null,
    val detail: String? = null,
    val status: AssetLoadStatus,
    val capabilityTags: List<String> = emptyList(),
)

internal data class ModelFolderSummary(
    val folderDisplayPath: String,
    val isDedicatedFolder: Boolean,
    val manifestEngine: String? = null,
    val assets: List<ModelAssetItem> = emptyList(),
    val otherFiles: List<String> = emptyList(),
)

internal data class FolderFileEntry(
    val name: String,
    val sizeBytes: Long? = null,
)

/**
 * Inspects a local model's folder (via SAF or direct filesystem) and classifies
 * weights, projectors, drafts, sidecars, NPU/ONNX subgraphs, configs, and voice packs.
 */
internal object ModelFolderInspector {
    private val KNOWN_WEIGHT_EXTENSIONS = setOf(
        "gguf",
        "litertlm",
        "tflite",
        "onnx",
        "bin",
        "safetensors",
        "pte",
    )

    private val SHARD_SUFFIX_REGEX = Regex("""-\d{4,5}-of-\d{4,5}\.[^.]+$""", RegexOption.IGNORE_CASE)
    private val PART_SHARD_REGEX = Regex("""^part[_-]?\d+.*\.bin$""", RegexOption.IGNORE_CASE)
    private val TTS_SOC_KEY_REGEX = Regex("""^tts_([a-z0-9]+?)(?:_context)?$""", RegexOption.IGNORE_CASE)
    private val TTS_SOC_FILE_REGEX = Regex("""^tts-[a-z0-9]+\.(?:onnx|bin)$""", RegexOption.IGNORE_CASE)

    fun inspect(
        context: Context,
        model: LocalModelEntity,
        isSidecarRequired: Boolean,
        socModel: String,
    ): ModelFolderSummary? {
        if (model.isCloud || model.fileUriString.startsWith("webapi://")) return null

        val modelUri = runCatching { Uri.parse(model.fileUriString) }.getOrNull() ?: return null
        val accessor = SafPackAccessor.fromUri(context, modelUri)
        val manifestJson = ManifestPackGrouper.readManifestJson(accessor)

        val isDirectoryUri = isDirectoryModelUri(context, modelUri, model.fileUriString)
        val modelFileName = if (isDirectoryUri) {
            null
        } else {
            ModelOrigin.leafName(model.fileUriString).takeIf { it.isNotBlank() }
        }

        val isDedicatedFolder = isDirectoryUri ||
            manifestJson != null ||
            accessor.exists("genie_config.json") ||
            accessor.exists("model_index.json") ||
            accessor.exists("model.safetensors.index.json") ||
            accessor.exists("hf_quant_config.json") ||
            run {
                val parentUri = ModelFolderUris.parentDirectoryUri(model.fileUriString)
                val configuredKeys = ModelFolderUris.folderDisplayKeys(
                    SafModelLoader(context).getConfiguredFolderUris(),
                )
                val parentKey = ModelFolderUris.normalizeFolderUriKey(parentUri)
                parentKey !in configuredKeys &&
                    ModelFolderUris.extractParentDirName(model.fileUriString) != null
            }

        val topLevelFiles = accessor.listFiles("").map { entry ->
            FolderFileEntry(
                name = entry.name,
                sizeBytes = accessor.fileSize(entry.relPath),
            )
        }
        val nestedEntryFiles = buildList {
            val ep = manifestJson?.optJSONObject("entry_points") ?: return@buildList
            val seenLower = topLevelFiles.map { it.name.lowercase() }.toMutableSet()
            val keys = ep.keys()
            while (keys.hasNext()) {
                val relTarget = ep.optString(keys.next()).trim()
                if (!relTarget.contains('/') || relTarget.isBlank()) continue
                if (!seenLower.add(relTarget.lowercase())) continue
                if (accessor.exists(relTarget)) {
                    add(FolderFileEntry(name = relTarget, sizeBytes = accessor.fileSize(relTarget)))
                }
            }
        }
        val folderFiles = topLevelFiles + nestedEntryFiles

        val pairedProjectorFileName = model.pairedProjectorUriString
            ?.takeIf { it.isNotBlank() }
            ?.let { ModelOrigin.leafName(it).takeIf { n -> n.isNotBlank() } }
        val pairedProjectorSizeBytes = pairedProjectorFileName?.let { name ->
            accessor.fileSize(name)
                ?: folderFiles.firstOrNull { it.name.equals(name, ignoreCase = true) }?.sizeBytes
        }
        val projectorInfo = pairedProjectorFileName?.let { projName ->
            if (projName.endsWith(".gguf", ignoreCase = true)) {
                val stream = accessor.openInputStream(projName)
                    ?: model.pairedProjectorUriString?.let { uriStr ->
                        runCatching { context.contentResolver.openInputStream(Uri.parse(uriStr)) }.getOrNull()
                    }
                stream?.use { WeightFileInspector.inspectGgufInfo(it, projName) }
            } else {
                null
            }
        }

        val pairedDraftFileName = model.pairedDraftModelUriString
            ?.takeIf { it.isNotBlank() }
            ?.let { ModelOrigin.leafName(it).takeIf { n -> n.isNotBlank() } }
        val pairedDraftSizeBytes = pairedDraftFileName?.let { name ->
            accessor.fileSize(name)
                ?: folderFiles.firstOrNull { it.name.equals(name, ignoreCase = true) }?.sizeBytes
        }

        val voicesDirName = manifestJson?.optString("voices_dir")?.takeIf { it.isNotBlank() }
        val voiceCount = if (manifestJson?.has("voices_dir") == true || model.modality == Modality.TTS) {
            runCatching { ManifestPackGrouper.voiceNamesFromAccessor(accessor).size }.getOrDefault(0)
        } else {
            0
        }

        val folderDisplayPath = if (modelFileName == null) {
            SafModelLoader.formatDisplayPath(model.fileUriString)
        } else {
            SafModelLoader.formatDisplayPath(ModelFolderUris.parentDirectoryUri(model.fileUriString))
        }

        return classifyFolder(
            modelFileName = modelFileName,
            modelSizeBytes = model.sizeBytes,
            modality = model.modality,
            hasSidecar = model.hasSidecar,
            isSidecarRequired = isSidecarRequired,
            pairedProjectorFileName = pairedProjectorFileName,
            pairedProjectorSizeBytes = pairedProjectorSizeBytes,
            projectorInfo = projectorInfo,
            pairedDraftFileName = pairedDraftFileName,
            pairedDraftSizeBytes = pairedDraftSizeBytes,
            folderDisplayPath = folderDisplayPath,
            isDedicatedFolder = isDedicatedFolder,
            folderFiles = folderFiles,
            manifestJson = manifestJson,
            voiceCount = voiceCount,
            voicesDirName = voicesDirName,
            socModel = socModel,
        )
    }

    internal fun classifyFolder(
        modelFileName: String?,
        modelSizeBytes: Long,
        modality: String,
        hasSidecar: Boolean,
        isSidecarRequired: Boolean,
        pairedProjectorFileName: String?,
        pairedProjectorSizeBytes: Long?,
        projectorInfo: WeightFileInspector.GgufInfo?,
        pairedDraftFileName: String?,
        pairedDraftSizeBytes: Long?,
        folderDisplayPath: String,
        isDedicatedFolder: Boolean,
        folderFiles: List<FolderFileEntry>,
        manifestJson: JSONObject?,
        voiceCount: Int,
        voicesDirName: String?,
        socModel: String,
    ): ModelFolderSummary {
        val fileByLower = folderFiles.associateBy { it.name.lowercase() }
        val consumed = mutableSetOf<String>()
        val assets = mutableListOf<ModelAssetItem>()

        val isTensorFoldPack =
            folderFiles.any {
                it.name.equals("model.safetensors.index.json", ignoreCase = true) ||
                    it.name.equals("hf_quant_config.json", ignoreCase = true)
            } && folderFiles.any { it.name.endsWith(".safetensors", ignoreCase = true) }

        // 1. Primary Weights
        if (isTensorFoldPack) {
            val weightShards = folderFiles.filter {
                it.name.endsWith(".safetensors", ignoreCase = true) &&
                    !it.name.equals("mtp_experts_nvfp4.safetensors", ignoreCase = true)
            }
            weightShards.forEach { consumed.add(it.name.lowercase()) }
            val shardBytes = weightShards.sumOf { it.sizeBytes ?: 0L }.takeIf { it > 0L } ?: modelSizeBytes.takeIf { it > 0L }
            assets.add(
                ModelAssetItem(
                    category = AssetCategory.WEIGHTS,
                    roleLabel = "Primary Weights",
                    fileName = "${weightShards.size.coerceAtLeast(1)} safetensors shards",
                    sizeBytes = shardBytes,
                    detail = "TensorFold NVFP4 MoE",
                    status = AssetLoadStatus.LOADED,
                ),
            )
            fileByLower["mtp_experts_nvfp4.safetensors"]?.let { mtpEntry ->
                consumed.add(mtpEntry.name.lowercase())
                assets.add(
                    ModelAssetItem(
                        category = AssetCategory.DRAFT,
                        roleLabel = "MTP Draft Experts",
                        fileName = mtpEntry.name,
                        sizeBytes = mtpEntry.sizeBytes,
                        status = AssetLoadStatus.LOADED,
                    ),
                )
            }
            listOf(
                "config.json" to "Model Config",
                "model.safetensors.index.json" to "Shard Index",
                "hf_quant_config.json" to "Quant Config",
                "tokenizer.json" to "Tokenizer",
                "tokenizer_config.json" to "Tokenizer Config",
            ).forEach { (cfgName, role) ->
                fileByLower[cfgName]?.let { entry ->
                    consumed.add(entry.name.lowercase())
                    assets.add(
                        ModelAssetItem(
                            category = AssetCategory.CONFIG,
                            roleLabel = role,
                            fileName = entry.name,
                            sizeBytes = entry.sizeBytes,
                            status = AssetLoadStatus.LOADED,
                        ),
                    )
                }
            }
        } else if (modelFileName != null) {
            consumed.add(modelFileName.lowercase())
            var shardCount = 1
            if (isDedicatedFolder) {
                val isSplitShard = SHARD_SUFFIX_REGEX.containsMatchIn(modelFileName)
                val isPartShard = PART_SHARD_REGEX.matches(modelFileName)
                if (isSplitShard) {
                    val stemPrefix = SHARD_SUFFIX_REGEX.replace(modelFileName, "")
                    folderFiles.forEach { entry ->
                        val lower = entry.name.lowercase()
                        if (lower != modelFileName.lowercase() &&
                            SHARD_SUFFIX_REGEX.containsMatchIn(entry.name) &&
                            SHARD_SUFFIX_REGEX.replace(entry.name, "").equals(stemPrefix, ignoreCase = true)
                        ) {
                            consumed.add(lower)
                            shardCount++
                        }
                    }
                } else if (isPartShard) {
                    folderFiles.forEach { entry ->
                        val lower = entry.name.lowercase()
                        if (lower != modelFileName.lowercase() && PART_SHARD_REGEX.matches(entry.name)) {
                            consumed.add(lower)
                            shardCount++
                        }
                    }
                }
            }
            val weightSize = if (modelSizeBytes > 0L) {
                modelSizeBytes
            } else {
                fileByLower[modelFileName.lowercase()]?.sizeBytes
            }
            assets.add(
                ModelAssetItem(
                    category = AssetCategory.WEIGHTS,
                    roleLabel = "Primary Weights",
                    fileName = modelFileName,
                    sizeBytes = weightSize,
                    detail = if (shardCount > 1) "$shardCount shards" else null,
                    status = AssetLoadStatus.LOADED,
                ),
            )
        }

        val entryPoints = manifestJson?.optJSONObject("entry_points")

        // 2. Projector (mmproj)
        val manifestMmproj = entryPoints?.optString("mmproj")?.takeIf { it.isNotBlank() }
        val projectorName = pairedProjectorFileName ?: manifestMmproj
        if (projectorName != null) {
            val diskEntry = fileByLower[projectorName.lowercase()]
            val presentOnDisk = pairedProjectorFileName != null || diskEntry != null
            if (presentOnDisk) consumed.add(projectorName.lowercase())
            assets.add(
                ModelAssetItem(
                    category = AssetCategory.PROJECTOR,
                    roleLabel = "Multimodal Projector",
                    fileName = projectorName,
                    sizeBytes = pairedProjectorSizeBytes ?: diskEntry?.sizeBytes,
                    detail = projectorInfo?.projectorType?.takeIf { it.isNotBlank() },
                    status = if (presentOnDisk) AssetLoadStatus.LOADED else AssetLoadStatus.MISSING,
                    capabilityTags = buildProjectorCapabilities(projectorInfo),
                ),
            )
        }

        // 3. Speculative Draft
        val manifestDraft = entryPoints?.optString("draft")?.takeIf { it.isNotBlank() }
        val draftName = pairedDraftFileName ?: manifestDraft
        if (draftName != null) {
            val diskEntry = fileByLower[draftName.lowercase()]
            val presentOnDisk = pairedDraftFileName != null || diskEntry != null
            if (presentOnDisk) consumed.add(draftName.lowercase())
            assets.add(
                ModelAssetItem(
                    category = AssetCategory.DRAFT,
                    roleLabel = "Speculative Draft",
                    fileName = draftName,
                    sizeBytes = pairedDraftSizeBytes ?: diskEntry?.sizeBytes,
                    status = if (presentOnDisk) AssetLoadStatus.LOADED else AssetLoadStatus.MISSING,
                ),
            )
        }

        // 4. Sidecars & Manifest
        var foundSidecarOrManifest = false
        val manifestEntry = fileByLower[ManifestPackGrouper.MANIFEST_FILE]
        if (manifestEntry != null || manifestJson != null) {
            consumed.add(ManifestPackGrouper.MANIFEST_FILE)
            foundSidecarOrManifest = true
            val ver = manifestJson?.optInt("manifest_version", 0)?.takeIf { it > 0 }
            val engine = manifestJson?.optString("engine")?.takeIf { it.isNotBlank() }
            val detail = listOfNotNull(
                ver?.let { "v$it" },
                engine,
            ).joinToString(" • ").takeIf { it.isNotBlank() }
            assets.add(
                ModelAssetItem(
                    category = AssetCategory.SIDECAR,
                    roleLabel = "BindX Manifest",
                    fileName = manifestEntry?.name ?: ManifestPackGrouper.MANIFEST_FILE,
                    sizeBytes = manifestEntry?.sizeBytes,
                    detail = detail,
                    status = AssetLoadStatus.LOADED,
                ),
            )
        }

        if (modelFileName != null) {
            val baseName = modelFileName.substringBeforeLast('.', missingDelimiterValue = modelFileName)
            val candidateSidecars = listOf("$modelFileName.json", "$baseName.json").distinct()
            for (candidate in candidateSidecars) {
                val entry = fileByLower[candidate.lowercase()] ?: continue
                if (consumed.add(entry.name.lowercase())) {
                    foundSidecarOrManifest = true
                    val isVoiceConfig = entry.name.endsWith(".onnx.json", ignoreCase = true) ||
                        modality == Modality.TTS
                    assets.add(
                        ModelAssetItem(
                            category = AssetCategory.SIDECAR,
                            roleLabel = if (isVoiceConfig) "Voice Config" else "Model Sidecar",
                            fileName = entry.name,
                            sizeBytes = entry.sizeBytes,
                            status = AssetLoadStatus.LOADED,
                            capabilityTags = if (isVoiceConfig) listOf(Modality.TTS) else emptyList(),
                        ),
                    )
                }
            }
            if (!foundSidecarOrManifest && !hasSidecar && isSidecarRequired) {
                val expectedName = if (modelFileName.endsWith(".onnx", ignoreCase = true)) {
                    "$modelFileName.json"
                } else {
                    "$baseName.json"
                }
                assets.add(
                    ModelAssetItem(
                        category = AssetCategory.SIDECAR,
                        roleLabel = "Sidecar JSON",
                        fileName = expectedName,
                        detail = "Required beside weights",
                        status = AssetLoadStatus.MISSING,
                    ),
                )
            }
        }

        // 5. NPU / Subgraph Entries from bindx.json
        val deviceSocToken = Lfm3DepthManifest.socToken(socModel)
        if (entryPoints != null) {
            val skipKeys = setOf("weights", "model", "mmproj", "draft")
            val keys = entryPoints.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (key.lowercase() in skipKeys) continue
                val relTarget = entryPoints.optString(key).trim()
                if (relTarget.isBlank()) continue
                val leafTarget = relTarget.substringAfterLast('/')
                val diskEntry = fileByLower[relTarget.lowercase()] ?: fileByLower[leafTarget.lowercase()]
                val existsOnDisk = diskEntry != null

                if (key.equals("default_voice", ignoreCase = true)) {
                    if (existsOnDisk) {
                        consumed.add(relTarget.lowercase())
                        consumed.add(leafTarget.lowercase())
                        assets.add(
                            ModelAssetItem(
                                category = AssetCategory.VOICES,
                                roleLabel = "Default Voice",
                                fileName = relTarget,
                                sizeBytes = diskEntry?.sizeBytes,
                                status = AssetLoadStatus.LOADED,
                                capabilityTags = listOf(Modality.TTS),
                            ),
                        )
                    } else if (voiceCount == 0) {
                        assets.add(
                            ModelAssetItem(
                                category = AssetCategory.VOICES,
                                roleLabel = "Default Voice",
                                fileName = relTarget,
                                status = AssetLoadStatus.MISSING,
                                capabilityTags = listOf(Modality.TTS),
                            ),
                        )
                    }
                    continue
                }

                val ttsMatch = TTS_SOC_KEY_REGEX.matchEntire(key)
                if (ttsMatch != null) {
                    val keySoc = ttsMatch.groupValues[1].lowercase()
                    val matchesDevice = deviceSocToken.isNotBlank() && keySoc == deviceSocToken
                    if (existsOnDisk) {
                        consumed.add(relTarget.lowercase())
                        consumed.add(leafTarget.lowercase())
                    }
                    val isContextBin = key.endsWith("_context", ignoreCase = true)
                    val role = if (matchesDevice) {
                        if (isContextBin) {
                            "NPU TTS Context (${keySoc.uppercase()})"
                        } else {
                            "NPU TTS Graph (${keySoc.uppercase()})"
                        }
                    } else {
                        if (isContextBin) {
                            "Other-SoC TTS Context"
                        } else {
                            "Other-SoC TTS Graph"
                        }
                    }
                    val status = when {
                        matchesDevice && existsOnDisk -> AssetLoadStatus.LOADED
                        matchesDevice -> AssetLoadStatus.MISSING
                        else -> AssetLoadStatus.UNUSED
                    }
                    assets.add(
                        ModelAssetItem(
                            category = AssetCategory.GRAPH,
                            roleLabel = role,
                            fileName = relTarget,
                            sizeBytes = diskEntry?.sizeBytes,
                            status = status,
                            capabilityTags = listOf(Modality.TTS),
                        ),
                    )
                } else {
                    if (existsOnDisk) {
                        consumed.add(relTarget.lowercase())
                        consumed.add(leafTarget.lowercase())
                    }
                    val isTokenizerEntry = key.equals("tokens", ignoreCase = true) ||
                        leafTarget.equals("tokens.txt", ignoreCase = true) ||
                        leafTarget.startsWith("tokenizer", ignoreCase = true)
                    assets.add(
                        ModelAssetItem(
                            category = if (isTokenizerEntry) AssetCategory.CONFIG else AssetCategory.GRAPH,
                            roleLabel = humanizeEntryPointRole(key, isTokenizerEntry),
                            fileName = relTarget,
                            sizeBytes = diskEntry?.sizeBytes,
                            status = if (existsOnDisk) AssetLoadStatus.LOADED else AssetLoadStatus.MISSING,
                        ),
                    )
                }
            }
        }

        // Catch unconsumed other-SoC TTS graphs in dedicated folders
        if (isDedicatedFolder) {
            folderFiles
                .filter { entry ->
                    entry.name.lowercase() !in consumed &&
                        TTS_SOC_FILE_REGEX.matches(entry.name)
                }
                .sortedBy { it.name.lowercase() }
                .forEach { entry ->
                    consumed.add(entry.name.lowercase())
                    assets.add(
                        ModelAssetItem(
                            category = AssetCategory.GRAPH,
                            roleLabel = "Other-SoC Graph",
                            fileName = entry.name,
                            sizeBytes = entry.sizeBytes,
                            status = AssetLoadStatus.UNUSED,
                            capabilityTags = listOf(Modality.TTS),
                        ),
                    )
                }
        }

        // 6. Configs & Tokenizers (only in dedicated folders so shared root files aren't conflated)
        if (isDedicatedFolder) {
            folderFiles
                .filter { it.name.lowercase() !in consumed }
                .sortedBy { it.name.lowercase() }
                .forEach { entry ->
                    val classified = classifyConfigFile(entry) ?: return@forEach
                    consumed.add(entry.name.lowercase())
                    assets.add(classified)
                }
        }

        // 7. Voices
        if (voiceCount > 0) {
            assets.add(
                ModelAssetItem(
                    category = AssetCategory.VOICES,
                    roleLabel = "Voice Pack",
                    fileName = "$voiceCount voices",
                    detail = "${voicesDirName ?: "voices"}/",
                    status = AssetLoadStatus.LOADED,
                    capabilityTags = listOf(Modality.TTS),
                ),
            )
        }

        val otherFiles = if (isDedicatedFolder) {
            folderFiles
                .map { it.name }
                .filter { name ->
                    !name.startsWith(".") && !name.contains("/") && name.lowercase() !in consumed
                }
                .sortedBy { it.lowercase() }
        } else {
            emptyList()
        }

        val manifestEngine =
            manifestJson?.optString("engine")?.takeIf { it.isNotBlank() }
                ?: if (folderFiles.any {
                        it.name.equals("model.safetensors.index.json", ignoreCase = true) ||
                            it.name.equals("hf_quant_config.json", ignoreCase = true)
                    }
                ) {
                    "TensorFold Vulkan"
                } else {
                    null
                }
        return ModelFolderSummary(
            folderDisplayPath = folderDisplayPath,
            isDedicatedFolder = isDedicatedFolder,
            manifestEngine = manifestEngine,
            assets = assets,
            otherFiles = otherFiles,
        )
    }

    private fun buildProjectorCapabilities(info: WeightFileInspector.GgufInfo?): List<String> {
        if (info == null) return emptyList()
        val caps = mutableListOf<String>()
        if (info.hasVisionEncoder != false) caps.add(Modality.VISION)
        if (info.hasAudioEncoder == true) caps.add(Modality.STT)
        if (info.hasGenAudioEncoder == true) caps.add(Modality.TTS)
        return caps
    }

    private fun humanizeEntryPointRole(key: String, isTokenizer: Boolean): String {
        if (isTokenizer) return "Tokens / Vocabulary"
        return when (key.lowercase()) {
            "encoder" -> "Encoder Graph"
            "decoder" -> "Decoder Graph"
            "joiner" -> "Joiner Graph"
            "unet" -> "UNet Graph"
            "vae", "vae_decoder" -> "VAE Decoder"
            "vae_encoder" -> "VAE Encoder"
            "text_encoder" -> "Text Encoder"
            else -> key
                .split('_', '-')
                .filter { it.isNotBlank() }
                .joinToString(" ") { part ->
                    part.replaceFirstChar { c -> c.uppercaseChar() }
                } + " Graph"
        }
    }

    private fun classifyConfigFile(entry: FolderFileEntry): ModelAssetItem? {
        val lower = entry.name.lowercase()
        val (role, status) = when {
            lower == "genie_config.json" -> "Genie Config" to AssetLoadStatus.LOADED
            lower == "model_index.json" -> "Pipeline Config" to AssetLoadStatus.LOADED
            lower == "model.safetensors.index.json" -> "Shard Index" to AssetLoadStatus.LOADED
            lower == "hf_quant_config.json" -> "Quantization Config" to AssetLoadStatus.LOADED
            lower == "tokenizer.json" -> "Tokenizer" to AssetLoadStatus.LOADED
            lower == "tokens.txt" -> "Tokens" to AssetLoadStatus.LOADED
            lower.endsWith(".model") -> "Tokenizer Model" to AssetLoadStatus.LOADED
            lower == "config.json" -> "Model Config" to AssetLoadStatus.AVAILABLE
            lower == "generation_config.json" -> "Generation Config" to AssetLoadStatus.AVAILABLE
            lower == "tokenizer_config.json" -> "Tokenizer Config" to AssetLoadStatus.AVAILABLE
            lower == "special_tokens_map.json" -> "Special Tokens" to AssetLoadStatus.AVAILABLE
            lower == "vocab.json" || lower == "vocab.txt" || lower == "merges.txt" ->
                "Vocabulary" to AssetLoadStatus.AVAILABLE
            lower == "preprocessor_config.json" -> "Preprocessor Config" to AssetLoadStatus.AVAILABLE
            lower == "chat_template.jinja" -> "Chat Template" to AssetLoadStatus.AVAILABLE
            else -> return null
        }
        return ModelAssetItem(
            category = AssetCategory.CONFIG,
            roleLabel = role,
            fileName = entry.name,
            sizeBytes = entry.sizeBytes,
            status = status,
        )
    }

    private fun isDirectoryModelUri(context: Context, uri: Uri, rawUri: String): Boolean {
        if (uri.scheme == "file" || uri.scheme == null) {
            val f = uri.path?.let { File(it) }
            if (f != null && f.isDirectory) return true
        }
        val doc = runCatching { DocumentFile.fromSingleUri(context, uri) }.getOrNull()
        if (doc?.isDirectory == true) return true
        val leaf = ModelOrigin.leafName(rawUri)
        val ext = leaf.substringAfterLast('.', "").lowercase()
        return ext.isBlank() || ext !in KNOWN_WEIGHT_EXTENSIONS
    }
}
