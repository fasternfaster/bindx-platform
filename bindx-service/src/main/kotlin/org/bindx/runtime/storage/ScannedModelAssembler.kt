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
        android.util.Log.i("SafModelLoader", ">>> processScannedFiles() started with ${scannedFiles.size} files: ${scannedFiles.map { it.name }}")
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

        // Pass 2: Separate auxiliary multimodal projectors (mmproj) from base models
        val mmprojFiles = scannedFiles.filter { it.name.contains("mmproj", ignoreCase = true) }

        // Candidate weight files
        val candidateFiles = scannedFiles.filter { file ->
            val name = file.name
            !name.contains("mmproj", ignoreCase = true) && (
                name.endsWith(".gguf", ignoreCase = true) || name.endsWith(".bin", ignoreCase = true) ||
                name.endsWith(".task", ignoreCase = true) || name.endsWith(".onnx", ignoreCase = true) ||
                name.endsWith(".tflite", ignoreCase = true) || name.endsWith(".litertlm", ignoreCase = true) ||
                name.endsWith(".safetensors", ignoreCase = true)
            )
        }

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
            val isInsideSherpaPack = file.uriString in sherpaComponentUris ||
                file.dirKey in sherpaPacksByDir ||
                (file.parentDirName != null && file.parentDirName in sherpaPacksByDir)
            if (isInsideSherpaPack && SherpaPackGrouper.isComponent(file.name)) {
                secondaryShardUris.add(file.uriString)
                android.util.Log.i("SafModelLoader", "Suppressing Sherpa pack component: ${file.name} in dirKey=${file.dirKey}")
                continue
            }

            val dirBins = index.ctxBins(file.dirKey, file.parentDirName)
            val shardInfo = ShardClassifier.classify(file.name, dirBins)
            android.util.Log.i("SafModelLoader", "Pass 3 candidate: ${file.name}, isShard=${shardInfo.isShard}, isPrimary=${shardInfo.isPrimary}, partIndex=${shardInfo.partIndex}, totalParts=${shardInfo.totalParts}, groupKey=${shardInfo.groupKey}")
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

        // Pass 4: Build LocalModelEntities for primary files
        val models = mutableListOf<LocalModelEntity>()
        for (file in candidateFiles) {
            val dirBins = index.ctxBins(file.dirKey, file.parentDirName)
            val shardInfo = ShardClassifier.classify(file.name, dirBins)

            // Direct unconditional secondary shard suppression
            if (shardInfo.isShard && !shardInfo.isPrimary) {
                android.util.Log.i("SafModelLoader", "SUPPRESSING secondary shard from models list: ${file.name} (isShard=${shardInfo.isShard}, isPrimary=${shardInfo.isPrimary})")
                continue
            }
            if (file.uriString in secondaryShardUris) {
                android.util.Log.i("SafModelLoader", "SUPPRESSING file in secondaryShardUris: ${file.name}")
                continue
            }

            val baseName = file.name.substringBeforeLast(".")
            val extraSize = secondaryShardLengths["${file.dirKey}:${shardInfo.groupKey}"]
                ?: file.parentDirName?.let { secondaryShardLengths["$it:${shardInfo.groupKey}"] }
                ?: secondaryShardLengths[shardInfo.groupKey]
                ?: 0L
            val aggregatedLength = file.length + extraSize

            val sidecar = index.lookup(file.name, file.dirKey)

            val matchingProjector = mmprojFiles.find { proj ->
                val projName = proj.name
                val prefix = baseName.take(6).lowercase()
                projName.lowercase().contains(prefix) || mmprojFiles.size == 1
            }

            val fileModality = try {
                file.openStream()?.use { WeightFileInspector.inspect(it, file.name) }
            } catch (_: Exception) {
                null
            }

            val isGenieOrQnn = dirBins.isNotEmpty() ||
                file.name.endsWith(".serialized.bin", ignoreCase = true) ||
                sidecar?.engine?.contains("qnn", ignoreCase = true) == true

            val isLiteRt = file.name.endsWith(".litertlm", ignoreCase = true) ||
                file.name.endsWith(".tflite", ignoreCase = true)

            val modality = ModelModalityClassifier.resolveModality(
                sidecarModality = sidecar?.modality,
                fileModality = fileModality,
                hasProjector = matchingProjector != null,
                isGenieOrQnn = isGenieOrQnn,
                isLiteRt = isLiteRt
            )

            val tier = sidecar?.tier ?: when {
                aggregatedLength < 800_000_000L -> ModelTier.NANO
                aggregatedLength < 2_000_000_000L -> ModelTier.SMALL
                aggregatedLength < 4_500_000_000L -> ModelTier.MEDIUM
                else -> ModelTier.LARGE
            }

            val dirMetadataSidecar = if (file.dirKey.isNotBlank()) {
                index["${file.dirKey}:metadata"]
                    ?: file.parentDirName?.let { index["$it:metadata"] }
            } else null
            val resolvedDisplayName = index.resolveDisplayName(sidecar, baseName, file.parentDirName, shardInfo, dirMetadataSidecar)
            val resolvedModelId = index.resolveModelId(sidecar, baseName, file.parentDirName, shardInfo, dirMetadataSidecar)

            val entity = LocalModelEntity(
                modelId = resolvedModelId,
                displayName = resolvedDisplayName,
                modality = modality,
                tier = tier,
                contextWindow = sidecar?.contextWindow?.takeIf { it > 0 }
                    ?: dirMetadataSidecar?.contextWindow?.takeIf { it > 0 }
                    ?: 2048,
                fileUriString = file.uriString,
                sizeBytes = aggregatedLength,
                isAvailable = Modality.isUsable(modality),
                pairedProjectorUriString = matchingProjector?.uriString,
                hasSidecar = sidecar != null || dirMetadataSidecar != null,
                modalitiesCsv = sidecar?.modalitiesCsv?.ifBlank { dirMetadataSidecar?.modalitiesCsv }.orEmpty()
            )
            models.add(entity)
            android.util.Log.i("SafModelLoader", "EMITTING MODEL: id=${entity.modelId}, name=${entity.displayName}, modality=${entity.modality}, size=${entity.sizeBytes}, tier=${entity.tier}")
        }

        // Pass 4b: Emit unified GENIE_BUNDLE model entities for directories with genie_config.json
        for (genieFile in genieBundleDirs.values.distinctBy { it.dirKey }) {
            val dirKey = genieFile.dirKey
            val parentDirName = genieFile.parentDirName ?: "qwen3_4b"
            val dirMetadataSidecar = index["$dirKey:metadata"]
                ?: index["$parentDirName:metadata"]
                ?: index["$dirKey:genie_config"]
                ?: index["$parentDirName:genie_config"]

            val resolvedModelId = dirMetadataSidecar?.id?.takeIf { it.isNotBlank() }
                ?: if (parentDirName.contains("qwen3_4b", ignoreCase = true)) "qwen3_4b" else parentDirName.lowercase()
            val resolvedDisplayName = dirMetadataSidecar?.displayName?.takeIf { it.isNotBlank() }
                ?: if (parentDirName.contains("qwen3_4b", ignoreCase = true)) "Qwen3-4B" else parentDirName.replace("-", " ").replace("_", " ")

            val totalBundleSize = candidateFiles.filter { it.dirKey == dirKey || it.parentDirName == parentDirName }.sumOf { it.length }

            val bundleUriString = if (genieFile.uriString.endsWith("genie_config.json", ignoreCase = true)) {
                genieFile.uriString.substringBeforeLast('/')
            } else {
                genieFile.uriString
            }

            val entity = LocalModelEntity(
                modelId = resolvedModelId,
                displayName = resolvedDisplayName,
                modality = Modality.TEXT_LLM,
                tier = ModelTier.MEDIUM,
                contextWindow = dirMetadataSidecar?.contextWindow?.takeIf { it > 0 } ?: 4096,
                fileUriString = bundleUriString,
                sizeBytes = if (totalBundleSize > 0) totalBundleSize else 3_166_769_152L,
                isAvailable = true,
                hasSidecar = true,
                modalitiesCsv = Modality.TEXT_LLM
            )
            models.add(entity)
            android.util.Log.i("SafModelLoader", "EMITTING UNIFIED GENIE_BUNDLE MODEL: id=${entity.modelId}, name=${entity.displayName}, size=${entity.sizeBytes}, uri=${entity.fileUriString}")
        }

        // Pass 4c: Emit unified Sherpa STT pack entities (AST-01.5 / ENG-03.4)
        for (pack in sherpaPacksByDir.values.distinctBy { it.dirKey }) {
            val parentDirName = pack.parentDirName ?: pack.dirKey.substringAfterLast('/').substringAfterLast('\\').ifBlank { "sherpa-stt" }
            val dirMetadataSidecar = index["${pack.dirKey}:metadata"]
                ?: index["$parentDirName:metadata"]
                ?: index["${pack.dirKey}:$parentDirName"]
                ?: index.lookup("$parentDirName.json", pack.dirKey)

            val resolvedModelId = dirMetadataSidecar?.id?.takeIf { it.isNotBlank() }
                ?: parentDirName.lowercase().replace(" ", "_")
            val baseDisplay = dirMetadataSidecar?.displayName?.takeIf { it.isNotBlank() }
                ?: parentDirName.replace("-", " ").replace("_", " ")
            val resolvedDisplayName = if (pack.complete) {
                baseDisplay
            } else {
                "$baseDisplay (missing ${pack.missing.joinToString(", ")})"
            }

            val modality = if (pack.complete) Modality.STT else Modality.UNCLASSIFIED
            // STT packs are tens–hundreds of MB; use tighter bands than LLM GGUF thresholds.
            val tier = dirMetadataSidecar?.tier?.takeIf { it.isNotBlank() } ?: when {
                pack.totalSize < 100_000_000L -> ModelTier.NANO   // ~33-80 MB mobile Zipformer
                pack.totalSize < 350_000_000L -> ModelTier.SMALL  // ~200-313 MB packs
                pack.totalSize < 700_000_000L -> ModelTier.MEDIUM
                else -> ModelTier.LARGE
            }

            val entity = LocalModelEntity(
                modelId = resolvedModelId,
                displayName = resolvedDisplayName,
                modality = modality,
                tier = tier,
                contextWindow = dirMetadataSidecar?.contextWindow?.takeIf { it > 0 } ?: 0,
                fileUriString = pack.directoryUri,
                sizeBytes = pack.totalSize,
                isAvailable = pack.complete && Modality.isUsable(modality),
                hasSidecar = dirMetadataSidecar != null,
                modalitiesCsv = if (pack.complete) Modality.STT else ""
            )
            models.add(entity)
            android.util.Log.i(
                "SafModelLoader",
                "EMITTING UNIFIED SHERPA_STT PACK: id=${entity.modelId}, name=${entity.displayName}, " +
                    "complete=${pack.complete}, size=${entity.sizeBytes}, uri=${entity.fileUriString}"
            )
        }

        android.util.Log.i("SafModelLoader", ">>> processScannedFiles() DONE. Emitted ${models.size} models: ${models.map { "${it.displayName} [${it.modelId}]" }}")
        return models
    }
}
