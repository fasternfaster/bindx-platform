package org.bindx.runtime.storage

import org.bindx.core.Modality
import org.bindx.core.ModelTier
import org.bindx.runtime.data.db.LocalModelEntity

/**
 * Turns a flat file list into catalog rows via canonical `bindx.json` directory manifests
 * and standalone weight-file / stem-sidecar inspection (GAP-AST-02).
 */
internal object ScannedModelAssembler {
    fun assemble(scannedFiles: List<ScannedFile>): List<LocalModelEntity> {
        android.util.Log.i(
            "SafModelLoader",
            ">>> processScannedFiles() started with ${scannedFiles.size} files: ${scannedFiles.map { it.name }}",
        )
        // Pass 1: Manifest-based directory model packs (AST-01.5 / GAP-AST-02)
        val manifestPacksByDir = ManifestPackGrouper.group(scannedFiles)
        val manifestComponentUris = manifestPacksByDir.values.flatMap { it.componentUris }.toSet()
        val tensorFoldPacks = TensorFoldPackDetector.detect(scannedFiles, manifestPacksByDir.keys)
        val tensorFoldComponentUris = tensorFoldPacks.flatMap { it.componentUris }.toSet()

        // Pass 1b: Parse standalone <stem>.json sidecars (skipping bundle manifests and legacy files).
        val index = ModelSidecarIndex()
        scannedFiles.filter { it.name.endsWith(".json", ignoreCase = true) }.forEach { file ->
            val lower = file.name.lowercase()
            if (lower == ManifestPackGrouper.MANIFEST_FILE ||
                lower == "metadata.json" ||
                lower == "genie_config.json" ||
                lower.endsWith(".onnx.json")
            ) {
                return@forEach
            }
            if (file.uriString in manifestComponentUris || file.uriString in tensorFoldComponentUris) return@forEach
            try {
                val content = file.openStream()?.bufferedReader().use { it?.readText() }
                if (!content.isNullOrEmpty()) {
                    index.ingest(file.name, content, file.dirKey)
                }
            } catch (e: Exception) {
                // AST-02.2.4: Downgrade or skip warning when arbitrary non-BindX JSON sits beside a .litertlm bundle
                val hasLiteRtBundle = scannedFiles.any { f ->
                    f.dirKey == file.dirKey && (f.name.endsWith(".litertlm", ignoreCase = true) || f.name.endsWith(".tflite", ignoreCase = true))
                }
                if (hasLiteRtBundle) {
                    android.util.Log.d("SafModelLoader", "Skipped optional JSON sidecar ${file.name}: ${e.message}")
                } else {
                    android.util.Log.w("SafModelLoader", "Error reading json ${file.name}: ${e.message}")
                }
            }
        }

        // Pass 2: Partition weight files.
        // mmproj files: auxiliary vision/audio projectors for libmtmd.
        // mtp files: speculative-decoding draft models (--model-draft); not base models, no projector.
        // All others: base model candidates eligible for projector pairing.
        val mmprojFiles = scannedFiles.filter { it.name.contains("mmproj", ignoreCase = true) }

        val candidateFiles =
            scannedFiles.filter { file ->
                val name = file.name
                !name.contains("mmproj", ignoreCase = true) && (
                    name.endsWith(".gguf", ignoreCase = true) || name.endsWith(".bin", ignoreCase = true) ||
                        name.endsWith(".task", ignoreCase = true) || name.endsWith(".onnx", ignoreCase = true) ||
                        name.endsWith(".tflite", ignoreCase = true) || name.endsWith(".litertlm", ignoreCase = true) ||
                        name.endsWith(".safetensors", ignoreCase = true)
                    )
            }

        // MTP (multi-token prediction) draft models: companions for speculative decoding.
        // Excluded from base-model counts and never assigned a projector.
        val mtpRegex = Regex("""(?i)(^|[-_.])(mtp|dflash2?)([-_.]|${'$'})""")
        val mtpUriSet: Set<String> =
            candidateFiles
                .filter { mtpRegex.containsMatchIn(it.name) }
                .map { it.uriString }
                .toSet()

        // Pass 3: Multi-part shard aggregation & manifest pack component suppression
        val secondaryShardLengths = mutableMapOf<String, Long>()
        val secondaryShardUris = mutableSetOf<String>()

        for (file in candidateFiles) {
            val coveringPack = manifestPackFor(file, manifestPacksByDir)
            // A llama pack keeps entry_points.weights as the catalog GGUF and hides the other files.
            // A llama manifest that does not name a file in the folder leaves the GGUFs alone.
            // Every other manifest is one directory/entry row, so the whole folder is suppressed here.
            val isInsideManifestPack = when {
                coveringPack?.keepsWeightRow == true -> file.uriString in coveringPack.componentUris
                coveringPack?.engine.equals(Lfm3DepthManifest.ENGINE_LLAMA, ignoreCase = true) -> false
                else -> file.uriString in manifestComponentUris || file.dirKey in manifestPacksByDir || (file.parentDirName != null && file.parentDirName in manifestPacksByDir)
            }
            if (isInsideManifestPack || file.uriString in tensorFoldComponentUris) {
                secondaryShardUris.add(file.uriString)
                android.util.Log.i("SafModelLoader", "Suppressing pack component: ${file.name} in dirKey=${file.dirKey}")
                continue
            }

            val shardInfo = ShardClassifier.classify(file.name)
            android.util.Log.i(
                "SafModelLoader",
                "Pass 3 candidate: ${file.name}, isShard=${shardInfo.isShard}, isPrimary=${shardInfo.isPrimary}, partIndex=${shardInfo.partIndex}, totalParts=${shardInfo.totalParts}, groupKey=${shardInfo.groupKey}",
            )
            if (shardInfo.isShard && !shardInfo.isPrimary) {
                val key1 = "${file.dirKey}:${shardInfo.groupKey}"
                val key2 = "${file.parentDirName}:${shardInfo.groupKey}"
                val key3 = shardInfo.groupKey
                secondaryShardLengths[key1] = (secondaryShardLengths[key1] ?: 0L) + file.length
                secondaryShardLengths[key2] = (secondaryShardLengths[key2] ?: 0L) + file.length
                secondaryShardLengths[key3] = (secondaryShardLengths[key3] ?: 0L) + file.length
                secondaryShardUris.add(file.uriString)
                android.util.Log.i("SafModelLoader", "Recorded secondary shard: ${file.name} (${file.length} bytes)")
            }
        }

        // Pre-inspect all mmproj files (and any explicitly declared manifest mmproj files) for header metadata.
        val declaredMmprojFiles = manifestPacksByDir.values.mapNotNull { pack ->
            val name = pack.mmprojFileName ?: return@mapNotNull null
            scannedFiles.firstOrNull {
                val dirNorm = it.dirKey.replace('\\', '/').trimEnd('/')
                val rootNorm = pack.dirKey.replace('\\', '/').trimEnd('/')
                (dirNorm == rootNorm || dirNorm.startsWith("$rootNorm/")) && it.name.equals(name, ignoreCase = true)
            }
        }
        val mmprojInfoByUri: Map<String, WeightFileInspector.GgufInfo?> =
            (mmprojFiles + declaredMmprojFiles)
                .distinctBy { it.uriString }
                .associate { proj ->
                    proj.uriString to
                        try {
                            proj.openStream()?.use { WeightFileInspector.inspectGgufInfo(it, proj.name) }
                        } catch (_: Exception) {
                            null
                        }
                }

        // Pass 4: Build LocalModelEntities for standalone weights and LLAMA_CPP manifest weights
        val models = mutableListOf<LocalModelEntity>()
        for (file in candidateFiles) {
            val shardInfo = ShardClassifier.classify(file.name)

            if (shardInfo.isShard && !shardInfo.isPrimary) {
                android.util.Log.i(
                    "SafModelLoader",
                    "SUPPRESSING secondary shard from models list: ${file.name} (isShard=${shardInfo.isShard}, isPrimary=${shardInfo.isPrimary})",
                )
                continue
            }
            if (file.uriString in secondaryShardUris) {
                android.util.Log.i("SafModelLoader", "SUPPRESSING file in secondaryShardUris: ${file.name}")
                continue
            }
            if (file.uriString in mtpUriSet) {
                android.util.Log.i("SafModelLoader", "SUPPRESSING standalone MTP model from models list: ${file.name}")
                continue
            }

            val baseName = file.name.substringBeforeLast(".")
            val extraSize = if (shardInfo.isShard) {
                secondaryShardLengths["${file.dirKey}:${shardInfo.groupKey}"]
                    ?: file.parentDirName?.let { secondaryShardLengths["$it:${shardInfo.groupKey}"] }
                    ?: (if (file.dirKey.isBlank()) secondaryShardLengths[shardInfo.groupKey] else null)
                    ?: 0L
            } else {
                0L
            }
            val llamaWeights = llamaPackFor(file, manifestPacksByDir)
                ?.takeIf { file.name.equals(it.weightFileName, ignoreCase = true) }
            val aggregatedLength = llamaWeights?.totalSize ?: (file.length + extraSize)

            val sidecar = index.lookup(file.name, file.dirKey)

            val isLiteRt =
                file.name.endsWith(".litertlm", ignoreCase = true) ||
                    file.name.endsWith(".tflite", ignoreCase = true)

            val baseInfo: WeightFileInspector.GgufInfo? =
                if (file.name.endsWith(".gguf", ignoreCase = true)) {
                    try {
                        file.openStream()?.use { WeightFileInspector.inspectGgufInfo(it, file.name) }
                    } catch (_: Exception) {
                        null
                    }
                } else {
                    null
                }

            val weightInfo: WeightFileInspector.WeightFileInfo? =
                try {
                    file.openStream()?.use { WeightFileInspector.inspectWeightFile(it, file.name) }
                } catch (_: Exception) {
                    null
                }

            val fileModality =
                baseInfo?.modality ?: weightInfo?.primaryModality ?: try {
                    file.openStream()?.use { WeightFileInspector.inspect(it, file.name) }
                } catch (_: Exception) {
                    null
                }

            val isMtp = file.uriString in mtpUriSet
            val pairing: FolderPairing =
                if (isMtp || isLiteRt) {
                    FolderPairing(null, null, null)
                } else if (llamaWeights != null && (llamaWeights.mmprojFileName != null || llamaWeights.draftFileName != null)) {
                    findDeclaredCompanions(file, baseInfo, llamaWeights, scannedFiles, mmprojInfoByUri)
                } else {
                    findCompanions(
                        file,
                        baseInfo,
                        candidateFiles,
                        mmprojFiles,
                        mmprojInfoByUri,
                        mtpUriSet,
                        secondaryShardUris,
                    )
                }
            val matchingProjector: ScannedFile? = pairing.projector
            val projectorInfo = matchingProjector?.let { mmprojInfoByUri[it.uriString] }
            val lfm3Variant = if (isMtp || isLiteRt) null else Lfm3Family.variant(baseInfo)
            val classificationError: String? =
                pairing.problem ?: lfm3Variant?.let { Lfm3Family.projectorProblem(it, file.name, matchingProjector?.name, projectorInfo) }
            if (classificationError != null) {
                android.util.Log.e("SafModelLoader", "MODEL_CLASSIFICATION_ERROR ${file.name}: $classificationError")
            }
            val matchingDraftModel: ScannedFile? = pairing.draft
            val companionLength =
                if (llamaWeights == null) {
                    (matchingProjector?.length ?: 0L) + (matchingDraftModel?.length ?: 0L)
                } else {
                    0L
                }
            val modelTotalBytes = aggregatedLength + companionLength

            val isGenieOrQnn =
                file.name.endsWith(".serialized.bin", ignoreCase = true) ||
                    sidecar?.engine?.contains("qnn", ignoreCase = true) == true

            val modality =
                ModelModalityClassifier.resolveModality(
                    sidecarModality = sidecar?.modality,
                    fileModality = fileModality,
                    hasProjector = matchingProjector != null,
                    isGenieOrQnn = isGenieOrQnn,
                    isLiteRt = false,
                )

            val tier =
                sidecar?.tier ?: weightInfo?.tier ?: when {
                    aggregatedLength < 800_000_000L -> ModelTier.NANO
                    aggregatedLength < 2_000_000_000L -> ModelTier.SMALL
                    aggregatedLength < 4_500_000_000L -> ModelTier.MEDIUM
                    else -> ModelTier.LARGE
                }

            val resolvedDisplayName = index.resolveDisplayName(sidecar, baseName, file.parentDirName, shardInfo)
            val resolvedModelId = index.resolveModelId(sidecar, baseName, file.parentDirName, shardInfo)

            val existingModalitiesCsv = sidecar?.modalitiesCsv.orEmpty()
            val seesVideo =
                baseInfo?.seesVideo == true ||
                    projectorInfo?.seesVideo == true ||
                    lfm3Variant?.seesVideo == true

            val resolvedModalitiesCsv =
                if (matchingProjector != null) {
                    projectorModalitiesCsv(
                        existingModalitiesCsv = existingModalitiesCsv,
                        modality = modality,
                        projectorHasAudio = projectorInfo?.hasAudioEncoder == true,
                        // An mmproj without the key predates the flag and is a vision projector.
                        projectorHasVision = projectorInfo?.hasVisionEncoder ?: (projectorInfo?.hasAudioEncoder != true),
                        seesVideo = seesVideo,
                        projectorSpeaks = projectorInfo?.hasGenAudioEncoder == true,
                    )
                } else if (weightInfo != null && weightInfo.modalities.isNotEmpty()) {
                    val set = linkedSetOf<String>()
                    if (existingModalitiesCsv.isNotBlank()) {
                        set.addAll(existingModalitiesCsv.split(',').map { it.trim() }.filter { it.isNotBlank() })
                    }
                    set.addAll(weightInfo.modalities)
                    set.joinToString(",")
                } else {
                    existingModalitiesCsv
                }

            val entity =
                LocalModelEntity(
                    modelId = resolvedModelId,
                    displayName = resolvedDisplayName,
                    modality = modality,
                    tier = tier,
                    contextWindow =
                        sidecar?.contextWindow?.takeIf { it > 0 }
                            // The GGUF's own `<arch>.context_length` (raw; the load default caps it, see
                            // ModelTuningPrefs.modelDefaultNCtx). 0 = unknown -> hub default.
                            ?: baseInfo?.contextLength?.takeIf { it > 0 }
                            ?: 0,
                    fileUriString = file.uriString,
                    sizeBytes = modelTotalBytes,
                    isAvailable = Modality.isUsable(modality) && classificationError == null,
                    pairedProjectorUriString = matchingProjector?.uriString,
                    pairedDraftModelUriString = matchingDraftModel?.uriString,
                    hasSidecar = sidecar != null,
                    modalitiesCsv = resolvedModalitiesCsv,
                    classificationError = classificationError,
                    defaultTemperature = baseInfo?.samplingTemp,
                    defaultTopK = baseInfo?.samplingTopK,
                    family = baseInfo?.architecture.orEmpty().ifBlank { inferFamilyFromName(file.name) },
                )
            models.add(entity)
            android.util.Log.i(
                "SafModelLoader",
                "EMITTING MODEL: id=${entity.modelId}, name=${entity.displayName}, modality=${entity.modality}, size=${entity.sizeBytes}, tier=${entity.tier}, draft=${entity.pairedDraftModelUriString}, mmproj=${entity.pairedProjectorUriString}, lfm3=${lfm3Variant ?: "-"}, error=${entity.classificationError ?: "-"}",
            )
        }

        // Pass 4b: Emit manifest-based directory model packs (AST-01.5 / GAP-AST-02).
        // A LLAMA_CPP pack is already the weights GGUF from Pass 4.
        for (pack in manifestPacksByDir.values.distinctBy { it.dirKey }) {
            if (pack.engine.equals(Lfm3DepthManifest.ENGINE_LLAMA, ignoreCase = true)) continue
            val entity =
                LocalModelEntity(
                    modelId = pack.modelId,
                    displayName = if (pack.complete) pack.displayName else "${pack.displayName} (missing ${pack.missing.joinToString(", ")})",
                    modality = if (pack.complete) pack.modality else Modality.UNCLASSIFIED,
                    tier = pack.tier,
                    contextWindow = pack.contextWindow,
                    fileUriString = pack.primaryFileUri ?: pack.directoryUri,
                    sizeBytes = pack.totalSize,
                    isAvailable = pack.complete && Modality.isUsable(pack.modality),
                    hasSidecar = true,
                    modalitiesCsv = if (pack.complete) pack.modalitiesCsv else "",
                    family = inferFamilyFromName(pack.modelId),
                )
            models.add(entity)
            android.util.Log.i(
                "SafModelLoader",
                "EMITTING MANIFEST_PACK: id=${entity.modelId}, engine=${pack.engine}, name=${entity.displayName}, complete=${pack.complete}, size=${entity.sizeBytes}, uri=${entity.fileUriString}",
            )
        }

        // Pass 4c: Emit TensorFold sharded safetensors / NVFP4 directory packs (ENG-01.9.2).
        for (pack in tensorFoldPacks) {
            val entity =
                LocalModelEntity(
                    modelId = pack.modelId,
                    displayName = pack.displayName,
                    modality = Modality.TEXT_LLM,
                    tier = ModelTier.LARGE,
                    contextWindow = pack.contextWindow,
                    fileUriString = pack.primaryFileUri,
                    sizeBytes = pack.totalSize,
                    isAvailable = true,
                    hasSidecar = true,
                    modalitiesCsv = Modality.TEXT_LLM,
                    family = pack.family,
                )
            models.add(entity)
            android.util.Log.i(
                "SafModelLoader",
                "EMITTING TENSORFOLD_PACK: id=${entity.modelId}, name=${entity.displayName}, size=${entity.sizeBytes}, uri=${entity.fileUriString}",
            )
        }

        android.util.Log.i(
            "SafModelLoader",
            ">>> processScannedFiles() DONE. Emitted ${models.size} models: ${models.map { "${it.displayName} [${it.modelId}]" }}",
        )
        return models
    }

    /**
     * Cumulative byte footprint of all discovered model weights, component shards, companions
     * (mmproj, MTP draft), manifests, and JSON sidecars in [scannedFiles] (AST-01.7).
     */
    fun totalDiscoveredFootprintBytes(scannedFiles: List<ScannedFile>): Long {
        if (scannedFiles.isEmpty()) return 0L
        val manifestPacksByDir = ManifestPackGrouper.group(scannedFiles)
        val manifestComponentUris = manifestPacksByDir.values.flatMap { it.componentUris }.toSet()
        val tensorFoldComponentUris =
            TensorFoldPackDetector.detect(scannedFiles, manifestPacksByDir.keys)
                .flatMap { it.componentUris }
                .toSet()

        return scannedFiles
            .distinctBy { it.uriString }
            .filter { file ->
                val name = file.name
                file.uriString in manifestComponentUris ||
                    file.uriString in tensorFoldComponentUris ||
                    manifestPackFor(file, manifestPacksByDir) != null ||
                    name.endsWith(".json", ignoreCase = true) ||
                    name.contains("mmproj", ignoreCase = true) ||
                    name.endsWith(".gguf", ignoreCase = true) ||
                    name.endsWith(".bin", ignoreCase = true) ||
                    name.endsWith(".task", ignoreCase = true) ||
                    name.endsWith(".onnx", ignoreCase = true) ||
                    name.endsWith(".tflite", ignoreCase = true) ||
                    name.endsWith(".litertlm", ignoreCase = true) ||
                    name.endsWith(".safetensors", ignoreCase = true)
            }.sumOf { it.length }
    }

    /** Manifest pack whose folder contains [file], including a companion in a subfolder. */
    private fun manifestPackFor(file: ScannedFile, packs: Map<String, ManifestPackInfo>): ManifestPackInfo? {
        val dir = file.dirKey.replace('\\', '/').trimEnd('/')
        return packs.values.firstOrNull { pack ->
            val root = pack.dirKey.replace('\\', '/').trimEnd('/')
            dir == root || dir.startsWith("$root/")
        }
    }

    /** A llama manifest pack whose weights GGUF stays the catalog row, including files in a subfolder. */
    private fun llamaPackFor(file: ScannedFile, packs: Map<String, ManifestPackInfo>): ManifestPackInfo? =
        manifestPackFor(file, packs)?.takeIf { it.keepsWeightRow }

    internal fun inferFamilyFromName(name: String): String {
        val lower = name.lowercase()
        return when {
            lower.contains("gemma-4") || lower.contains("gemma4") -> "gemma4"
            lower.contains("gemma-3") || lower.contains("gemma3") -> "gemma3"
            lower.contains("gemma-2") || lower.contains("gemma2") || lower.contains("gemma") -> "gemma"
            lower.contains("qwen4") -> "qwen4"
            lower.contains("qwen3.5") || lower.contains("qwen35") -> "qwen35"
            lower.contains("qwen3") -> "qwen3"
            lower.contains("qwen2") || lower.contains("qwen") -> "qwen2"
            lower.contains("lfm3") -> "lfm3"
            lower.contains("lfm2") -> "lfm2"
            lower.contains("llama-3") || lower.contains("llama3") || lower.contains("llama") -> "llama"
            lower.contains("phi-3") || lower.contains("phi3") || lower.contains("phi-4") || lower.contains("phi4") -> "phi"
            lower.contains("bonsai") -> "bonsai"
            lower.contains("whisper") -> "whisper"
            lower.contains("sherpa") -> "sherpa"
            lower.contains("piper") -> "piper"
            lower.contains("phonon") -> "phonon"
            else -> ""
        }
    }

    /** Pairs explicit `mmproj` / `draft` files declared in `bindx.json` for a `LLAMA_CPP` pack. */
    private fun findDeclaredCompanions(
        file: ScannedFile,
        baseInfo: WeightFileInspector.GgufInfo?,
        pack: ManifestPackInfo,
        scannedFiles: List<ScannedFile>,
        mmprojInfoByUri: Map<String, WeightFileInspector.GgufInfo?>,
    ): FolderPairing {
        val rootNorm = pack.dirKey.replace('\\', '/').trimEnd('/')
        val inside = scannedFiles.filter {
            val d = it.dirKey.replace('\\', '/').trimEnd('/')
            d == rootNorm || d.startsWith("$rootNorm/")
        }
        val projector = pack.mmprojFileName?.let { wanted ->
            inside.firstOrNull { it.name.equals(wanted, ignoreCase = true) }
                ?: return FolderPairing(
                    null,
                    null,
                    "Manifest in '${pack.folderName}' declares mmproj '$wanted' which is missing from the folder.",
                )
        }
        val draft = pack.draftFileName?.let { wanted ->
            inside.firstOrNull { it.name.equals(wanted, ignoreCase = true) }
                ?: return FolderPairing(
                    null,
                    null,
                    "Manifest in '${pack.folderName}' declares draft '$wanted' which is missing from the folder.",
                )
        }
        if (projector != null) {
            val projDim = mmprojInfoByUri[projector.uriString]?.projectionDim ?: 0
            val baseDim = baseInfo?.embeddingLength ?: 0
            if (projDim > 0 && baseDim > 0 && projDim != baseDim) {
                return FolderPairing(
                    null,
                    null,
                    "${projector.name} projects to $projDim but ${file.name} has embedding size $baseDim; they are not one model.",
                )
            }
        }
        return FolderPairing(projector, draft, null)
    }

    /** The companions of a base GGUF (mmproj, MTP draft), or the reason its folder cannot be used. */
    internal data class FolderPairing(val projector: ScannedFile?, val draft: ScannedFile?, val problem: String?)

    private const val FOLDER_RULE =
        "Keep one model GGUF, at most one mmproj and at most one mtp- draft GGUF per folder."

    /**
     * Folder rule (Sprint 23): a model folder holds exactly one main model GGUF, at most one mmproj, and
     * optionally one MTP (multi-token prediction) draft GGUF for that model, e.g. `gemma-4-E2B/` with
     * `gemma-4-E2B_q4_0-it.gguf` + `mtp-gemma-4-E2B-it-Q4_0.gguf` + `mmproj-....gguf`. BindX never chooses
     * between files: a folder with a companion (mmproj or MTP) and more than one model GGUF, or with more than
     * one mmproj or MTP file, is a classification error that names the folder, and none of its models load.
     * Secondary shards are part of their model. A folder without companions is not checked.
     */
    internal fun folderLayoutProblem(
        folder: String,
        modelGgufNames: List<String>,
        mmprojNames: List<String>,
        mtpNames: List<String> = emptyList(),
    ): String? {
        fun list(names: List<String>) = names.sorted().joinToString()
        return when {
            mmprojNames.size > 1 -> "Folder '$folder' holds ${mmprojNames.size} mmproj files (${list(mmprojNames)}). $FOLDER_RULE"

            mtpNames.size > 1 -> "Folder '$folder' holds ${mtpNames.size} MTP draft files (${list(mtpNames)}). $FOLDER_RULE"

            (mmprojNames.isNotEmpty() || mtpNames.isNotEmpty()) && modelGgufNames.size > 1 ->
                "Folder '$folder' holds ${modelGgufNames.size} model GGUFs (${list(modelGgufNames)}) next to " +
                    "${list(mmprojNames + mtpNames)}. $FOLDER_RULE"

            else -> null
        }
    }

    /**
     * Pairs [file] with the single mmproj and the single MTP draft in its folder under [folderLayoutProblem].
     * A projector whose output size (`clip.vision.projection_dim`) differs from the model's embedding size is
     * an error too.
     */
    private fun findCompanions(
        file: ScannedFile,
        baseInfo: WeightFileInspector.GgufInfo?,
        candidateFiles: List<ScannedFile>,
        mmprojFiles: List<ScannedFile>,
        mmprojInfoByUri: Map<String, WeightFileInspector.GgufInfo?>,
        mtpUriSet: Set<String>,
        secondaryShardUris: Set<String>,
    ): FolderPairing {
        if (!file.name.endsWith(".gguf", ignoreCase = true)) return FolderPairing(null, null, null)
        val sameDirGguf =
            candidateFiles.filter {
                it.dirKey == file.dirKey && it.name.endsWith(".gguf", ignoreCase = true) && it.uriString !in secondaryShardUris
            }
        val projectors = mmprojFiles.filter { it.dirKey == file.dirKey }
        val drafts =
            candidateFiles.filter {
                it.dirKey == file.dirKey && it.name.endsWith(".gguf", ignoreCase = true) && it.uriString in mtpUriSet
            }
        if (projectors.isEmpty() && drafts.isEmpty()) return FolderPairing(null, null, null)
        val models = sameDirGguf.filter { it.uriString !in mtpUriSet }
        val folder = file.parentDirName ?: file.dirKey
        folderLayoutProblem(folder, models.map { it.name }, projectors.map { it.name }, drafts.map { it.name })?.let {
            return FolderPairing(null, null, it)
        }
        val projector = projectors.singleOrNull()
        val draft = drafts.singleOrNull()
        if (projector != null) {
            val projDim = mmprojInfoByUri[projector.uriString]?.projectionDim ?: 0
            val baseDim = baseInfo?.embeddingLength ?: 0
            if (projDim > 0 && baseDim > 0 && projDim != baseDim) {
                return FolderPairing(
                    null,
                    null,
                    "${projector.name} projects to $projDim but ${file.name} has embedding size $baseDim; they are not one model.",
                )
            }
        }
        android.util.Log.i("SafModelLoader", "folder pair: ${file.name} mmproj=${projector?.name ?: "-"} mtp=${draft?.name ?: "-"}")
        return FolderPairing(projector, draft, null)
    }

    /**
     * Modality tags of a GGUF that has a paired mmproj: the model sees ([Modality.VISION]) and, when the
     * mmproj carries an audio encoder (`clip.has_audio_encoder`), also hears ([Modality.STT]: speech-in);
     * with a speech-out decoder (`clip.has_gen_audio_encoder`) it also speaks ([Modality.TTS]).
     * Sidecar tags are kept; TEXT_LLM leads for a text model.
     */
    internal fun projectorModalitiesCsv(
        existingModalitiesCsv: String,
        modality: String,
        projectorHasAudio: Boolean,
        projectorHasVision: Boolean = true,
        seesVideo: Boolean = false,
        projectorSpeaks: Boolean = false,
    ): String {
        val parts = existingModalitiesCsv.split(',').map { it.trim() }.filter { it.isNotBlank() }.toMutableList()
        if (parts.isEmpty()) parts.add(Modality.TEXT_LLM)
        if (!parts.contains(Modality.TEXT_LLM) && modality == Modality.TEXT_LLM) parts.add(0, Modality.TEXT_LLM)
        if (projectorHasVision && !parts.contains(Modality.VISION)) parts.add(Modality.VISION)
        if (projectorHasVision && seesVideo && !parts.contains(Lfm3Family.VIDEO_TAG)) parts.add(Lfm3Family.VIDEO_TAG)
        if (projectorHasAudio && !parts.contains(Modality.STT)) parts.add(Modality.STT)
        // Speech-out decoder (`clip.has_gen_audio_encoder`, LFM3-Audio / LFM3-Omni). Capability tag only:
        // a TTS request to such a model fails by name until the speech-out path lands (SpeechOutGate).
        if (projectorSpeaks && !parts.contains(Modality.TTS)) parts.add(Modality.TTS)
        return parts.joinToString(",")
    }
}
