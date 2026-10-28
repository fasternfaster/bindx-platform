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

        // Pass 1: Parse JSON sidecar metadata
        scannedFiles.filter { it.name.endsWith(".json", ignoreCase = true) }.forEach { file ->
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
                android.util.Log.w("SafModelLoader", "Error reading json ${file.name}: ${e.message}")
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
            val isInsideManifestPack = file.uriString in manifestComponentUris || file.dirKey in manifestPacksByDir || (file.parentDirName != null && file.parentDirName in manifestPacksByDir)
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
            val extraSize =
                secondaryShardLengths["${file.dirKey}:${shardInfo.groupKey}"]
                    ?: file.parentDirName?.let { secondaryShardLengths["$it:${shardInfo.groupKey}"] }
                    ?: secondaryShardLengths[shardInfo.groupKey]
                    ?: 0L
            val aggregatedLength = file.length + extraSize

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
            val matchingProjector: ScannedFile? =
                if (isMtp || isLiteRt) {
                    null
                } else {
                    findProjector(
                        file,
                        baseInfo,
                        candidateFiles,
                        mmprojFiles,
                        mmprojInfoByUri,
                        mtpUriSet,
                    )
                }
            val matchingDraftModel: ScannedFile? =
                if (isMtp) {
                    null
                } else {
                    findDraftModel(
                        file,
                        candidateFiles,
                        mtpUriSet,
                    )
                }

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
            val resolvedModalitiesCsv =
                if (matchingProjector != null) {
                    projectorModalitiesCsv(
                        existingModalitiesCsv = existingModalitiesCsv,
                        modality = modality,
                        projectorHasAudio = mmprojInfoByUri[matchingProjector.uriString]?.hasAudioEncoder == true,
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
                            ?: 2048,
                    fileUriString = file.uriString,
                    sizeBytes = aggregatedLength,
                    isAvailable = Modality.isUsable(modality),
                    pairedProjectorUriString = matchingProjector?.uriString,
                    pairedDraftModelUriString = matchingDraftModel?.uriString,
                    hasSidecar = sidecar != null || dirMetadataSidecar != null,
                    modalitiesCsv = resolvedModalitiesCsv,
                )
            models.add(entity)
            android.util.Log.i(
                "SafModelLoader",
                "EMITTING MODEL: id=${entity.modelId}, name=${entity.displayName}, modality=${entity.modality}, size=${entity.sizeBytes}, tier=${entity.tier}, draft=${entity.pairedDraftModelUriString}, mmproj=${entity.pairedProjectorUriString}",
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
                    genieFile.uriString.substringBeforeLast('/')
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
                    modality = if (folder.complete) Modality.TEXT_TO_IMAGE else Modality.UNCLASSIFIED,
                    tier = sidecar?.tier?.takeIf { it.isNotBlank() } ?: ModelTier.MEDIUM,
                    contextWindow = 0,
                    fileUriString = folder.directoryUri,
                    sizeBytes = folder.totalSize,
                    isAvailable = folder.complete,
                    hasSidecar = sidecar != null,
                    modalitiesCsv = if (folder.complete) Modality.TEXT_TO_IMAGE else "",
                )
            models.add(entity)
            android.util.Log.i(
                "SafModelLoader",
                "EMITTING EPCONTEXT FOLDER: id=${entity.modelId}, kind=${folder.kind}, complete=${folder.complete}, size=${entity.sizeBytes}, uri=${entity.fileUriString}",
            )
        }

        // Pass 4e: Emit manifest-based directory model packs (AST-01.5 / GAP-AST-02)
        for (pack in manifestPacksByDir.values.distinctBy { it.dirKey }) {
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
     * Selects the best mmproj companion for [file] using strict directory co-location,
     * an optional physical-dimension disqualifier, a parameter-scale disqualifier,
     * and token-Jaccard scoring as the final disambiguation step.
     *
     * Returns null and logs a warning when the result is ambiguous or no compatible
     * candidate exists in the same directory.
     */
    private fun findProjector(
        file: ScannedFile,
        baseInfo: WeightFileInspector.GgufInfo?,
        candidateFiles: List<ScannedFile>,
        mmprojFiles: List<ScannedFile>,
        mmprojInfoByUri: Map<String, WeightFileInspector.GgufInfo?>,
        mtpUriSet: Set<String>,
    ): ScannedFile? {
        // Step 1: co-location prerequisite — only consider projectors in the same directory.
        val sameDirProjectors = mmprojFiles.filter { it.dirKey == file.dirKey }
        if (sameDirProjectors.isEmpty()) return null

        // Step 2: Case A — strict 1-to-1 (exactly one base model AND one projector in folder).
        // MTP files are excluded from the base-model count; they are not base models.
        val allBaseFilesInDir =
            candidateFiles.filter {
                it.dirKey == file.dirKey && it.uriString !in mtpUriSet
            }
        if (allBaseFilesInDir.size == 1 && sameDirProjectors.size == 1) {
            android.util.Log.i(
                "SafModelLoader",
                "mmproj Case A pair: ${file.name} <-> ${sameDirProjectors.first().name}",
            )
            return sameDirProjectors.first()
        }

        // Step 3: filter physically incompatible candidates.
        val baseDim = baseInfo?.embeddingLength ?: 0
        val baseScale = extractScaleToken(file.name)
        val candidates =
            sameDirProjectors.filter { proj ->
                val info = mmprojInfoByUri[proj.uriString]
                val projDim = info?.projectionDim ?: 0
                val dimConflict = projDim > 0 && baseDim > 0 && projDim != baseDim
                val projScale = extractScaleToken(proj.name)
                val scaleConflict = baseScale != null && projScale != null && baseScale != projScale
                !dimConflict && !scaleConflict
            }
        if (candidates.isEmpty()) {
            android.util.Log.i(
                "SafModelLoader",
                "mmproj no compatible candidate for ${file.name} (scale/dim filter eliminated all)",
            )
            return null
        }

        // Step 4: token-Jaccard scoring.
        val baseTokens = normalizeTokens(file.name)
        val scored =
            candidates
                .map { proj -> proj to jaccard(baseTokens, normalizeTokens(proj.name)) }
                .sortedByDescending { it.second }

        val (best, bestScore) = scored[0]
        val runnerUpScore = scored.getOrNull(1)?.second ?: 0.0

        return if (bestScore >= 0.65 && (scored.size == 1 || bestScore - runnerUpScore > 0.15)) {
            android.util.Log.i(
                "SafModelLoader",
                "mmproj Jaccard pair: ${file.name} <-> ${best.name} (score=$bestScore)",
            )
            best
        } else {
            android.util.Log.w(
                "SafModelLoader",
                "mmproj pairing ambiguous for ${file.name}. " +
                    "Candidates: ${scored.map { "${it.first.name}:${'$'}{\"%.2f\".format(it.second)}" }}",
            )
            null
        }
    }

    /**
     * Extracts the first parameter-scale token (e.g. "2b", "9b", "e2b", "e4b") from [name]
     * by splitting on delimiters and pattern-matching each token.
     * Uses token splitting rather than \\b word-boundary anchors because Java treats '_'
     * as a word character, which causes \\b to fail on underscore-delimited filenames.
     */
    internal fun extractScaleToken(name: String): String? = name
        .lowercase()
        .split(Regex("""[-_.\s]+"""))
        .firstOrNull { it.matches(Regex("""e?\d+b""")) }

    /**
     * Normalizes [fileName] to a set of semantic tokens for Jaccard comparison.
     *
     * 1. Strip extension.
     * 2. Remove quant/precision tags (Q4_K_M, BF16, F16, etc.).
     * 3. Remove leading role prefixes (mmproj-, model-, ggml-).
     * 4. Split on delimiters; drop blank tokens; lowercase.
     *
     * Note: "mtp" is NOT stripped here. MTP files are segregated in Pass 2 and never
     * reach this function as base models.
     */
    internal fun normalizeTokens(fileName: String): Set<String> {
        var s = fileName.substringBeforeLast(".")
        // Strip quant/precision tags: -Q4_K_M, -BF16, _F16, etc.
        // q\d[a-z0-9_]* covers Q4, Q4_K_M, Q8_0 without leaving stray suffix tokens.
        s =
            s.replace(
                Regex("""(?i)[-_](q\d[a-z0-9_]*|iq\d[a-z0-9_]*|bf16|fp16|f16|fp32|f32)(?=${'$'}|[._-])"""),
                "",
            )
        // Strip known leading role prefixes (requires a delimiter after the keyword).
        s = s.replace(Regex("""(?i)^(mmproj|model|ggml)[-_.]"""), "")
        return s
            .lowercase()
            .split(Regex("""[-_.\s]+"""))
            .filter { it.isNotBlank() }
            .toSet()
    }

    /** Jaccard similarity between two token sets. Returns 0.0 when both sets are empty. */
    internal fun jaccard(
        a: Set<String>,
        b: Set<String>,
    ): Double {
        val union = a.union(b).size
        return if (union == 0) 0.0 else a.intersect(b).size.toDouble() / union
    }

    /**
     * Finds a matching co-located MTP speculative decoding draft model for [file].
     *
     * Rules:
     * 1. Co-location: must reside in the exact same directory (same dirKey).
     * 2. 1-to-1 matching: if there is only 1 base model and 1 MTP draft model in the folder, pair them.
     * 3. Multi-model folder: disambiguate by scale token (e.g. 2b, e2b) and token-Jaccard similarity.
     */
    internal fun findDraftModel(
        file: ScannedFile,
        candidateFiles: List<ScannedFile>,
        mtpUriSet: Set<String>,
    ): ScannedFile? {
        val sameDirMtpFiles = candidateFiles.filter { it.dirKey == file.dirKey && it.uriString in mtpUriSet }
        if (sameDirMtpFiles.isEmpty()) return null

        val allBaseFilesInDir = candidateFiles.filter { it.dirKey == file.dirKey && it.uriString !in mtpUriSet }
        if (allBaseFilesInDir.size == 1 && sameDirMtpFiles.size == 1) {
            android.util.Log.i("SafModelLoader", "MTP Case A pair: ${file.name} <-> ${sameDirMtpFiles.first().name}")
            return sameDirMtpFiles.first()
        }

        val baseScale = extractScaleToken(file.name)
        val compatibleMtp =
            sameDirMtpFiles.filter { mtp ->
                val mtpScale = extractScaleToken(mtp.name)
                baseScale == null || mtpScale == null || baseScale == mtpScale
            }
        if (compatibleMtp.isEmpty()) return null
        if (compatibleMtp.size == 1) return compatibleMtp.first()

        val baseTokens = normalizeTokens(file.name)
        val scored =
            compatibleMtp
                .map { mtp ->
                    // Normalize MTP tokens stripping 'mtp' prefix/token for comparison
                    val mtpTokens = normalizeTokens(mtp.name).filter { it != "mtp" }.toSet()
                    mtp to jaccard(baseTokens, mtpTokens)
                }.sortedByDescending { it.second }

        val (best, bestScore) = scored[0]
        val runnerUpScore = scored.getOrNull(1)?.second ?: 0.0

        return if (bestScore >= 0.50 && (scored.size == 1 || bestScore - runnerUpScore > 0.10)) {
            android.util.Log.i("SafModelLoader", "MTP Jaccard pair: ${file.name} <-> ${best.name} (score=$bestScore)")
            best
        } else {
            null
        }
    }

    /**
     * Modality tags of a GGUF that has a paired mmproj: the model sees ([Modality.VISION]) and, when the
     * mmproj carries an audio encoder (`clip.has_audio_encoder`), also hears ([Modality.STT]: speech-in).
     * Sidecar tags are kept; TEXT_LLM leads for a text model.
     */
    internal fun projectorModalitiesCsv(existingModalitiesCsv: String, modality: String, projectorHasAudio: Boolean): String {
        val parts = existingModalitiesCsv.split(',').map { it.trim() }.filter { it.isNotBlank() }.toMutableList()
        if (parts.isEmpty()) parts.add(Modality.TEXT_LLM)
        if (!parts.contains(Modality.TEXT_LLM) && modality == Modality.TEXT_LLM) parts.add(0, Modality.TEXT_LLM)
        if (!parts.contains(Modality.VISION)) parts.add(Modality.VISION)
        if (projectorHasAudio && !parts.contains(Modality.STT)) parts.add(Modality.STT)
        return parts.joinToString(",")
    }
}
