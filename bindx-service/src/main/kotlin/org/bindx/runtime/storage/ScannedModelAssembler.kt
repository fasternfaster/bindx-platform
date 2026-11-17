package org.bindx.runtime.storage

import org.bindx.core.Modality
import org.bindx.core.ModelTier
import org.bindx.runtime.data.db.LocalModelEntity
import org.json.JSONObject

/**
 * Turns a flat file list into catalog rows. Extracted from [SafModelLoader]. Behavior unchanged.
 */
internal object ScannedModelAssembler {
    fun assemble(scannedFiles: List<ScannedFile>): List<LocalModelEntity> {
        android.util.Log.i(
            "SafModelLoader",
            ">>> processScannedFiles() started with ${scannedFiles.size} files: ${scannedFiles.map { it.name }}",
        )
        val index = ModelSidecarIndex()
        val genieBundleDirs = mutableMapOf<String, ScannedFile>()

        // Pass 1: Parse JSON sidecar metadata. bindx.json is the directory envelope
        // (ManifestPackGrouper), not a stem sidecar: ingesting it would replace the GGUF's own modality.
        scannedFiles.filter { it.name.endsWith(".json", ignoreCase = true) }.forEach { file ->
            if (file.name.equals(ManifestPackGrouper.MANIFEST_FILE, ignoreCase = true)) return@forEach
            try {
                if (file.name.equals("genie_config.json", ignoreCase = true)) {
                    genieBundleDirs[file.dirKey] = file
                    file.parentDirName?.let { genieBundleDirs[it] = file }
                }
                val content = file.openStream()?.bufferedReader().use { it?.readText() }
                if (!content.isNullOrEmpty()) {
                    index.ingest(file.name, content, file.dirKey)
                    val json = JSONObject(content)
                    val ctxBins = index.extractModelFileBins(json)
                    if (ctxBins.isNotEmpty()) {
                        index.recordCtxBins(file.dirKey, file.parentDirName, ctxBins)
                        android.util.Log.i("SafModelLoader", "Found ctx-bins in ${file.name} for dirKey=${file.dirKey}: $ctxBins")
                    }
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

        // Pass 1.5: Sherpa-ONNX transducer packs - one catalog model per folder (AST-01.5)
        val sherpaPacksByDir = SherpaPackGrouper.group(scannedFiles)
        val sherpaComponentUris = sherpaPacksByDir.values.flatMap { it.componentUris }.toSet()

        // Pass 1.6: EPContext image folders (kind.txt + one subfolder per NPU graph) - one model per folder
        val epContextFolders = EpContextFolderGrouper.group(scannedFiles)
        val epContextComponentUris = epContextFolders.values.flatMap { it.componentUris }.toSet()

        // Pass 1.7: Manifest-based directory model packs (AST-01.5 / GAP-AST-02)
        val manifestPacksByDir = ManifestPackGrouper.group(scannedFiles)
        val manifestComponentUris = manifestPacksByDir.values.flatMap { it.componentUris }.toSet()

        // Pass 2: Partition .gguf files into three distinct pools.
        // mmproj files: auxiliary vision/audio projectors for libmtmd.
        // mtp files: speculative-decoding draft models (--model-draft); not base models, no projector.
        // All others: base model candidates eligible for projector pairing.
        val mmprojFiles = scannedFiles.filter { it.name.contains("mmproj", ignoreCase = true) }

        // Candidate weight files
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
        val mtpRegex = Regex("""(?i)(^|[-_.])mtp([-_.]|${'$'})""")
        val mtpUriSet: Set<String> =
            candidateFiles
                .filter { mtpRegex.containsMatchIn(it.name) }
                .map { it.uriString }
                .toSet()

        // Pass 3: Multi-part Shard aggregation
        val secondaryShardLengths = mutableMapOf<String, Long>()
        val secondaryShardUris = mutableSetOf<String>()

        for (file in candidateFiles) {
            val isInsideGenieBundle = file.dirKey in genieBundleDirs || file.parentDirName in genieBundleDirs
            if (isInsideGenieBundle) {
                // All .bin files inside a Genie bundle folder are shards of the unified GENIE_BUNDLE model
                secondaryShardUris.add(file.uriString)
                android.util.Log.i("SafModelLoader", "Suppressing Genie child shard: ${file.name} in dirKey=${file.dirKey}")
                continue
            }
            if (file.uriString in epContextComponentUris) {
                secondaryShardUris.add(file.uriString)
                android.util.Log.i("SafModelLoader", "Suppressing EPContext graph file: ${file.name} in dirKey=${file.dirKey}")
                continue
            }
            val coveringPack = manifestPackFor(file, manifestPacksByDir)
            // A llama pack keeps entry_points.weights as the catalog GGUF and hides the other files.
            // A llama manifest that does not name a file in the folder leaves the GGUFs alone.
            // Every other manifest is one directory row, so the whole folder is suppressed here.
            val isInsideManifestPack = when {
                coveringPack?.keepsWeightRow == true -> file.uriString in coveringPack.componentUris
                coveringPack?.engine.equals(Lfm3DepthManifest.ENGINE_LLAMA, ignoreCase = true) -> false
                else -> file.uriString in manifestComponentUris || file.dirKey in manifestPacksByDir || (file.parentDirName != null && file.parentDirName in manifestPacksByDir)
            }
            if (isInsideManifestPack) {
                secondaryShardUris.add(file.uriString)
                android.util.Log.i("SafModelLoader", "Suppressing manifest pack component: ${file.name} in dirKey=${file.dirKey}")
                continue
            }
            val isInsideSherpaPack =
                file.uriString in sherpaComponentUris ||
                    file.dirKey in sherpaPacksByDir ||
                    (file.parentDirName != null && file.parentDirName in sherpaPacksByDir)
            if (isInsideSherpaPack && SherpaPackGrouper.isComponent(file.name)) {
                secondaryShardUris.add(file.uriString)
                android.util.Log.i("SafModelLoader", "Suppressing Sherpa pack component: ${file.name} in dirKey=${file.dirKey}")
                continue
            }

            val dirBins = index.ctxBins(file.dirKey, file.parentDirName)
            val shardInfo = ShardClassifier.classify(file.name, dirBins)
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

        // Pre-inspect all mmproj files for dimension and projector-type metadata.
        // projectionDim may be 0 in older conversions; treat 0 as unknown (skip check).
        val mmprojInfoByUri: Map<String, WeightFileInspector.GgufInfo?> =
            mmprojFiles.associate { proj ->
                proj.uriString to
                    try {
                        proj.openStream()?.use { WeightFileInspector.inspectGgufInfo(it, proj.name) }
                    } catch (_: Exception) {
                        null
                    }
            }

        // Pass 4: Build LocalModelEntities for primary files
        val models = mutableListOf<LocalModelEntity>()
        for (file in candidateFiles) {
            val dirBins = index.ctxBins(file.dirKey, file.parentDirName)
            val shardInfo = ShardClassifier.classify(file.name, dirBins)

            // Direct unconditional secondary shard suppression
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
            // Suppress standalone MTP draft models: companion to base model, not a standalone model
            if (file.uriString in mtpUriSet) {
                android.util.Log.i("SafModelLoader", "SUPPRESSING standalone MTP model from models list: ${file.name}")
                continue
            }

            val baseName = file.name.substringBeforeLast(".")
            var extraSize = 0L
            if (shardInfo.isShard) {
                extraSize =
                    secondaryShardLengths["${file.dirKey}:${shardInfo.groupKey}"]
                        ?: file.parentDirName?.let { secondaryShardLengths["$it:${shardInfo.groupKey}"] }
                        ?: (if (file.dirKey.isBlank()) secondaryShardLengths[shardInfo.groupKey] else null)
                        ?: 0L
            } else {
                0L
                    ?: file.parentDirName?.let { secondaryShardLengths["$it:${shardInfo.groupKey}"] }
                    ?: secondaryShardLengths[shardInfo.groupKey]
                    ?: 0L
            }
            val llamaWeights = llamaPackFor(file, manifestPacksByDir)
                ?.takeIf { file.name.equals(it.weightFileName, ignoreCase = true) }
            val aggregatedLength = llamaWeights?.totalSize ?: (file.length + extraSize)

            val sidecar = index.lookup(file.name, file.dirKey)

            val isLiteRt =
                file.name.endsWith(".litertlm", ignoreCase = true) ||
                    file.name.endsWith(".tflite", ignoreCase = true)

            // Inspect base model header for embedding_length (used in dimension compatibility check)
            // and modality. For non-.gguf files fall back to inspectWeightFile / inspect.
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
            // Only query for mmproj-*.gguf when handling GGUF architectures. For monolithic formats (.litertlm), companionPath is null.
            val pairing: FolderPairing =
                if (isMtp || isLiteRt) {
                    FolderPairing(null, null, null)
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
                dirBins.isNotEmpty() ||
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

            val dirMetadataSidecar =
                if (file.dirKey.isNotBlank()) {
                    index["${file.dirKey}:metadata"]
                        ?: file.parentDirName?.let { index["$it:metadata"] }
                } else {
                    null
                }
            val resolvedDisplayName = index.resolveDisplayName(sidecar, baseName, file.parentDirName, shardInfo, dirMetadataSidecar)
            val resolvedModelId = index.resolveModelId(sidecar, baseName, file.parentDirName, shardInfo, dirMetadataSidecar)

            val existingModalitiesCsv = sidecar?.modalitiesCsv?.ifBlank { dirMetadataSidecar?.modalitiesCsv }.orEmpty()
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
                            ?: dirMetadataSidecar?.contextWindow?.takeIf { it > 0 }
                            // The GGUF's own `<arch>.context_length` (raw; the load default caps it, see
                            // ModelTuningPrefs.modelDefaultNCtx). 0 = unknown -> hub default.
                            ?: baseInfo?.contextLength?.takeIf { it > 0 }
                            ?: 0,
                    fileUriString = file.uriString,
                    sizeBytes = modelTotalBytes,
                    isAvailable = Modality.isUsable(modality) && classificationError == null,
                    pairedProjectorUriString = matchingProjector?.uriString,
                    pairedDraftModelUriString = matchingDraftModel?.uriString,
                    hasSidecar = sidecar != null || dirMetadataSidecar != null,
                    modalitiesCsv = resolvedModalitiesCsv,
                    classificationError = classificationError,
                    defaultTemperature = baseInfo?.samplingTemp,
                    defaultTopK = baseInfo?.samplingTopK,
                )
            models.add(entity)
            android.util.Log.i(
                "SafModelLoader",
                "EMITTING MODEL: id=${entity.modelId}, name=${entity.displayName}, modality=${entity.modality}, size=${entity.sizeBytes}, tier=${entity.tier}, draft=${entity.pairedDraftModelUriString}, mmproj=${entity.pairedProjectorUriString}, lfm3=${lfm3Variant ?: "-"}, error=${entity.classificationError ?: "-"}",
            )
        }

        // Pass 4b: Emit unified GENIE_BUNDLE model entities for directories with genie_config.json
        for (genieFile in genieBundleDirs.values.distinctBy { it.dirKey }) {
            val dirKey = genieFile.dirKey
            val parentDirName = genieFile.parentDirName ?: "qwen3_4b"
            val dirMetadataSidecar =
                index["$dirKey:metadata"]
                    ?: index["$parentDirName:metadata"]
                    ?: index["$dirKey:genie_config"]
                    ?: index["$parentDirName:genie_config"]

            val resolvedModelId =
                dirMetadataSidecar?.id?.takeIf { it.isNotBlank() }
                    ?: if (parentDirName.contains("qwen3_4b", ignoreCase = true)) "qwen3_4b" else parentDirName.lowercase()
            val resolvedDisplayName =
                dirMetadataSidecar?.displayName?.takeIf { it.isNotBlank() }
                    ?: if (parentDirName.contains(
                            "qwen3_4b",
                            ignoreCase = true,
                        )
                    ) {
                        "Qwen3-4B"
                    } else {
                        parentDirName.replace("-", " ").replace("_", " ")
                    }

            val totalBundleSize = candidateFiles.filter { it.dirKey == dirKey || it.parentDirName == parentDirName }.sumOf { it.length }

            val bundleUriString =
                if (genieFile.uriString.endsWith("genie_config.json", ignoreCase = true)) {
                    ModelFolderUris.parentDirectoryUri(genieFile.uriString)
                } else {
                    genieFile.uriString
                }

            val entity =
                LocalModelEntity(
                    modelId = resolvedModelId,
                    displayName = resolvedDisplayName,
                    modality = Modality.TEXT_LLM,
                    tier = ModelTier.MEDIUM,
                    contextWindow = dirMetadataSidecar?.contextWindow?.takeIf { it > 0 } ?: 4096,
                    fileUriString = bundleUriString,
                    sizeBytes = if (totalBundleSize > 0) totalBundleSize else 3_166_769_152L,
                    isAvailable = true,
                    hasSidecar = true,
                    modalitiesCsv = Modality.TEXT_LLM,
                )
            models.add(entity)
            android.util.Log.i(
                "SafModelLoader",
                "EMITTING UNIFIED GENIE_BUNDLE MODEL: id=${entity.modelId}, name=${entity.displayName}, size=${entity.sizeBytes}, uri=${entity.fileUriString}",
            )
        }

        // Pass 4c: Emit unified Sherpa STT pack entities (AST-01.5 / STT-02.4)
        for (pack in sherpaPacksByDir.values.distinctBy { it.dirKey }) {
            val parentDirName =
                pack.parentDirName ?: pack.dirKey
                    .substringAfterLast('/')
                    .substringAfterLast('\\')
                    .ifBlank { "sherpa-stt" }
            val dirMetadataSidecar =
                index["${pack.dirKey}:metadata"]
                    ?: index["$parentDirName:metadata"]
                    ?: index["${pack.dirKey}:$parentDirName"]
                    ?: index.lookup("$parentDirName.json", pack.dirKey)

            val resolvedModelId =
                dirMetadataSidecar?.id?.takeIf { it.isNotBlank() }
                    ?: parentDirName.lowercase().replace(" ", "_")
            val baseDisplay =
                dirMetadataSidecar?.displayName?.takeIf { it.isNotBlank() }
                    ?: parentDirName.replace("-", " ").replace("_", " ")
            val resolvedDisplayName =
                if (pack.complete) {
                    baseDisplay
                } else {
                    "$baseDisplay (missing ${pack.missing.joinToString(", ")})"
                }

            val modality = if (pack.complete) Modality.STT else Modality.UNCLASSIFIED
            // STT packs are tens–hundreds of MB; use tighter bands than LLM GGUF thresholds.
            val tier =
                dirMetadataSidecar?.tier?.takeIf { it.isNotBlank() } ?: when {
                    pack.totalSize < 100_000_000L -> ModelTier.NANO

                    // ~33-80 MB mobile Zipformer
                    pack.totalSize < 350_000_000L -> ModelTier.SMALL

                    // ~200-313 MB packs
                    pack.totalSize < 700_000_000L -> ModelTier.MEDIUM

                    else -> ModelTier.LARGE
                }

            val entity =
                LocalModelEntity(
                    modelId = resolvedModelId,
                    displayName = resolvedDisplayName,
                    modality = modality,
                    tier = tier,
                    contextWindow = dirMetadataSidecar?.contextWindow?.takeIf { it > 0 } ?: 0,
                    fileUriString = pack.directoryUri,
                    sizeBytes = pack.totalSize,
                    isAvailable = pack.complete && Modality.isUsable(modality),
                    hasSidecar = dirMetadataSidecar != null,
                    modalitiesCsv = if (pack.complete) Modality.STT else "",
                )
            models.add(entity)
            android.util.Log.i(
                "SafModelLoader",
                "EMITTING UNIFIED SHERPA_STT PACK: id=${entity.modelId}, name=${entity.displayName}, " +
                    "complete=${pack.complete}, size=${entity.sizeBytes}, uri=${entity.fileUriString}",
            )
        }

        // Pass 4d: Emit EPContext image folders
        for (folder in epContextFolders.values) {
            val sidecar = index["${folder.dirKey}:metadata"]
            val baseDisplay = sidecar?.displayName?.takeIf { it.isNotBlank() }
                ?: folder.folderName.replace("-", " ").replace("_", " ")
            val entity =
                LocalModelEntity(
                    modelId = sidecar?.id?.takeIf { it.isNotBlank() } ?: folder.folderName,
                    displayName = if (folder.complete) baseDisplay else "$baseDisplay (missing ${folder.missing.joinToString(", ")})",
                    modality = when {
                        !folder.complete -> Modality.UNCLASSIFIED
                        folder.kind == EpContextFolderGrouper.KIND_INPAINT -> Modality.IMAGE_EDIT
                        else -> Modality.TEXT_TO_IMAGE
                    },
                    tier = sidecar?.tier?.takeIf { it.isNotBlank() } ?: ModelTier.MEDIUM,
                    contextWindow = 0,
                    fileUriString = folder.directoryUri,
                    sizeBytes = folder.totalSize,
                    isAvailable = folder.complete,
                    hasSidecar = sidecar != null,
                    modalitiesCsv = if (folder.complete) {
                        if (folder.kind == EpContextFolderGrouper.KIND_INPAINT) Modality.IMAGE_EDIT else Modality.TEXT_TO_IMAGE
                    } else {
                        ""
                    },
                )
            models.add(entity)
            android.util.Log.i(
                "SafModelLoader",
                "EMITTING EPCONTEXT FOLDER: id=${entity.modelId}, kind=${folder.kind}, complete=${folder.complete}, size=${entity.sizeBytes}, uri=${entity.fileUriString}",
            )
        }

        // Pass 4e: Emit manifest-based directory model packs (AST-01.5 / GAP-AST-02).
        // A LLAMA_CPP pack is already the weights GGUF from pass 4.
        for (pack in manifestPacksByDir.values.distinctBy { it.dirKey }) {
            if (pack.engine.equals(Lfm3DepthManifest.ENGINE_LLAMA, ignoreCase = true)) continue
            val entity =
                LocalModelEntity(
                    modelId = pack.modelId,
                    displayName = if (pack.complete) pack.displayName else "${pack.displayName} (missing ${pack.missing.joinToString(", ")})",
                    modality = if (pack.complete) pack.modality else Modality.UNCLASSIFIED,
                    tier = pack.tier,
                    contextWindow = 0,
                    fileUriString = pack.directoryUri,
                    sizeBytes = pack.totalSize,
                    isAvailable = pack.complete,
                    hasSidecar = true,
                    modalitiesCsv = if (pack.complete) pack.modality else "",
                )
            models.add(entity)
            android.util.Log.i(
                "SafModelLoader",
                "EMITTING MANIFEST_PACK: id=${entity.modelId}, name=${entity.displayName}, complete=${pack.complete}, size=${entity.sizeBytes}, uri=${entity.fileUriString}",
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
        val sherpaPacksByDir = SherpaPackGrouper.group(scannedFiles)
        val sherpaComponentUris = sherpaPacksByDir.values.flatMap { it.componentUris }.toSet()
        val epContextFolders = EpContextFolderGrouper.group(scannedFiles)
        val epContextComponentUris = epContextFolders.values.flatMap { it.componentUris }.toSet()
        val manifestPacksByDir = ManifestPackGrouper.group(scannedFiles)
        val manifestComponentUris = manifestPacksByDir.values.flatMap { it.componentUris }.toSet()

        return scannedFiles
            .distinctBy { it.uriString }
            .filter { file ->
                val name = file.name
                file.uriString in sherpaComponentUris ||
                    file.uriString in epContextComponentUris ||
                    file.uriString in manifestComponentUris ||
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
    private fun llamaPackFor(file: ScannedFile, packs: Map<String, ManifestPackInfo>): ManifestPackInfo? = manifestPackFor(file, packs)?.takeIf { it.keepsWeightRow }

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
        val drafts = sameDirGguf.filter { it.uriString in mtpUriSet }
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
