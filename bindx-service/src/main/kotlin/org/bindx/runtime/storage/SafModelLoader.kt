package org.bindx.runtime.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import org.bindx.core.Modality
import org.bindx.core.ModelTier
import org.bindx.runtime.data.db.LocalModelEntity
import org.json.JSONObject

class SafModelLoader(private val context: Context) {

    data class ModelSidecar(
        val id: String,
        val displayName: String?,
        val modality: String?,
        val tier: String,
        val contextWindow: Int,
        val engine: String,
        /** Comma-separated modality tags for UI chips (may include ANY_TO_ANY / extras). */
        val modalitiesCsv: String = ""
    )

    fun persistUriPermission(treeUri: Uri) {
        try {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(treeUri, flags)
        } catch (_: Exception) {
            // Might already be persisted or not granted
        }
    }

    data class ScannedFile(
        val name: String,
        val length: Long,
        val uriString: String,
        val parentDirName: String?,
        val dirKey: String,
        val openStream: () -> java.io.InputStream?
    )

    data class ShardInfo(
        val isShard: Boolean,
        val isPrimary: Boolean,
        val groupKey: String,
        val partIndex: Int,
        val totalParts: Int
    )

    object ShardClassifier {
        // e.g. part1_of_4.bin, model_part1_of_4.bin, model.part1.of.4.bin
        private val PART_OF_REGEX = Regex("""^(.*?)(?:^|[-._])part0*(\d+)[-._]of[-._]0*(\d+)\.(bin|gguf)$""", RegexOption.IGNORE_CASE)
        // e.g. llama-3-8b-00001-of-00003.gguf
        private val GGUF_SHARD_REGEX = Regex("""^(.*?)-0*(\d{1,5})-of-0*(\d{1,5})\.(gguf|bin)$""", RegexOption.IGNORE_CASE)
        // e.g. model.part-01.gguf, model.part1.bin
        private val PART_NUM_REGEX = Regex("""^(.*?)[-._]part[-._]?0*(\d+)\.(bin|gguf)$""", RegexOption.IGNORE_CASE)

        fun classify(fileName: String, ctxBins: List<String> = emptyList()): ShardInfo {
            val ctxIndex = ctxBins.indexOfFirst { it.equals(fileName, ignoreCase = true) }
            if (ctxIndex >= 0) {
                return ShardInfo(
                    isShard = true,
                    isPrimary = (ctxIndex == 0),
                    groupKey = "genie_ctx_bins",
                    partIndex = ctxIndex + 1,
                    totalParts = ctxBins.size
                )
            }

            val partOfMatch = PART_OF_REGEX.matchEntire(fileName)
            if (partOfMatch != null) {
                val prefix = partOfMatch.groupValues[1].trimEnd('-', '.', '_')
                val partIndex = partOfMatch.groupValues[2].toIntOrNull() ?: 1
                val totalParts = partOfMatch.groupValues[3].toIntOrNull() ?: 1
                val key = prefix.ifBlank { "part_of_$totalParts" }
                return ShardInfo(
                    isShard = true,
                    isPrimary = (partIndex == 1),
                    groupKey = key,
                    partIndex = partIndex,
                    totalParts = totalParts
                )
            }

            val ggufMatch = GGUF_SHARD_REGEX.matchEntire(fileName)
            if (ggufMatch != null) {
                val prefix = ggufMatch.groupValues[1].trimEnd('-', '.', '_')
                val partIndex = ggufMatch.groupValues[2].toIntOrNull() ?: 1
                val totalParts = ggufMatch.groupValues[3].toIntOrNull() ?: 1
                return ShardInfo(
                    isShard = true,
                    isPrimary = (partIndex == 1),
                    groupKey = prefix,
                    partIndex = partIndex,
                    totalParts = totalParts
                )
            }

            val partNumMatch = PART_NUM_REGEX.matchEntire(fileName)
            if (partNumMatch != null) {
                val prefix = partNumMatch.groupValues[1].trimEnd('-', '.', '_')
                val partIndex = partNumMatch.groupValues[2].toIntOrNull() ?: 1
                return ShardInfo(
                    isShard = true,
                    isPrimary = (partIndex == 1),
                    groupKey = prefix,
                    partIndex = partIndex,
                    totalParts = 0
                )
            }

            return ShardInfo(
                isShard = false,
                isPrimary = true,
                groupKey = fileName.substringBeforeLast('.'),
                partIndex = 1,
                totalParts = 1
            )
        }
    }

    fun scanFolder(treeUri: Uri): List<LocalModelEntity> {
        if (treeUri.scheme == "file" || treeUri.scheme == null) {
            val raw = treeUri.path ?: treeUri.toString().removePrefix("file://")
            val clean = decodeUri(raw)
            return scanDirectory(java.io.File(clean))
        }

        android.util.Log.i("SafModelLoader", ">>> scanFolder() called with: $treeUri")
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: run {
            android.util.Log.w("SafModelLoader", "DocumentFile.fromTreeUri returned null for $treeUri")
            return emptyList()
        }
        val scannedFiles = mutableListOf<ScannedFile>()

        fun collectFilesRecursively(dir: DocumentFile, depth: Int = 0) {
            if (depth > 4) return
            dir.listFiles().forEach { f ->
                if (f.isDirectory) {
                    collectFilesRecursively(f, depth + 1)
                } else {
                    val n = f.name ?: ""
                    if (!n.endsWith(".ignore") && !n.endsWith(".tmp")) {
                        val uriStr = f.uri.toString()
                        scannedFiles.add(
                            ScannedFile(
                                name = n,
                                length = f.length(),
                                uriString = uriStr,
                                parentDirName = extractParentDirName(uriStr),
                                dirKey = extractDirKey(uriStr),
                                openStream = { context.contentResolver.openInputStream(f.uri) }
                            )
                        )
                    }
                }
            }
        }
        try {
            collectFilesRecursively(root)
        } catch (e: Exception) {
            android.util.Log.w("SafModelLoader", "Failed listing files in $treeUri: ${e.message}")
        }

        return processScannedFiles(scannedFiles)
    }

    /**
     * Scans a local filesystem directory recursively (for file:// URIs and test automation).
     */
    fun scanDirectory(dir: java.io.File): List<LocalModelEntity> {
        android.util.Log.i("SafModelLoader", ">>> scanDirectory() called with: ${dir.absolutePath}")
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        val scannedFiles = mutableListOf<ScannedFile>()

        fun collectFilesRecursively(f: java.io.File, depth: Int = 0) {
            if (depth > 4) return
            val children = f.listFiles() ?: return
            for (c in children) {
                if (c.isDirectory) {
                    collectFilesRecursively(c, depth + 1)
                } else {
                    if (!c.name.endsWith(".ignore") && !c.name.endsWith(".tmp")) {
                        scannedFiles.add(
                            ScannedFile(
                                name = c.name,
                                length = c.length(),
                                uriString = fileToUriString(c),
                                parentDirName = c.parentFile?.name,
                                dirKey = c.parentFile?.absolutePath ?: "",
                                openStream = { c.inputStream() }
                            )
                        )
                    }
                }
            }
        }
        collectFilesRecursively(dir)

        return processScannedFiles(scannedFiles)
    }

    fun processScannedFiles(scannedFiles: List<ScannedFile>): List<LocalModelEntity> {
        android.util.Log.i("SafModelLoader", ">>> processScannedFiles() started with ${scannedFiles.size} files: ${scannedFiles.map { it.name }}")
        val sidecarMap = mutableMapOf<String, ModelSidecar>()
        val dirCtxBinsMap = mutableMapOf<String, List<String>>()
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
                    ingestSidecarJson(sidecarMap, file.name, content, file.dirKey)
                    val json = JSONObject(content)
                    val ctxBins = extractModelFileBins(json)
                    if (ctxBins.isNotEmpty()) {
                        dirCtxBinsMap[file.dirKey] = ctxBins
                        file.parentDirName?.let { dirCtxBinsMap[it] = ctxBins }
                        android.util.Log.i("SafModelLoader", "Found ctx-bins in ${file.name} for dirKey=${file.dirKey}: $ctxBins")
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("SafModelLoader", "Error reading json ${file.name}: ${e.message}")
            }
        }

        // Pass 1.5: Sherpa-ONNX transducer packs - one catalog model per folder (AST-01.5)
        // Structural co-presence of encoder/decoder/joiner ONNX + tokens; not filename→modality.
        data class SherpaPackInfo(
            val dirKey: String,
            val parentDirName: String?,
            val directoryUri: String,
            val totalSize: Long,
            val complete: Boolean,
            val missing: List<String>,
            val componentUris: Set<String>
        )

        fun isSherpaEncoder(name: String) =
            name.endsWith(".onnx", ignoreCase = true) && name.contains("encoder", ignoreCase = true)
        fun isSherpaDecoder(name: String) =
            name.endsWith(".onnx", ignoreCase = true) && name.contains("decoder", ignoreCase = true)
        fun isSherpaJoiner(name: String) =
            name.endsWith(".onnx", ignoreCase = true) && name.contains("joiner", ignoreCase = true)
        fun isSherpaTokens(name: String): Boolean {
            val lower = name.lowercase()
            return lower == "tokens.txt" ||
                (lower.startsWith("tokens") && !lower.endsWith(".onnx") && !lower.endsWith(".json"))
        }
        fun isSherpaComponent(name: String) =
            isSherpaEncoder(name) || isSherpaDecoder(name) || isSherpaJoiner(name) || isSherpaTokens(name)

        val sherpaPacksByDir = mutableMapOf<String, SherpaPackInfo>()
        scannedFiles.groupBy { it.dirKey }.forEach { (dirKey, filesInDir) ->
            if (dirKey.isBlank()) return@forEach
            val enc = filesInDir.filter { isSherpaEncoder(it.name) }
            val dec = filesInDir.filter { isSherpaDecoder(it.name) }
            val joi = filesInDir.filter { isSherpaJoiner(it.name) }
            val tok = filesInDir.filter { isSherpaTokens(it.name) }
            val roleCount = listOf(enc.isNotEmpty(), dec.isNotEmpty(), joi.isNotEmpty()).count { it }
            val hasTok = tok.isNotEmpty()
            // Pack attempt: >=2 transducer roles, or any role + tokens, or all three roles
            val isPackAttempt = roleCount >= 2 || (roleCount >= 1 && hasTok)
            if (!isPackAttempt) return@forEach

            val missing = mutableListOf<String>()
            if (enc.isEmpty()) missing += "encoder*.onnx"
            if (dec.isEmpty()) missing += "decoder*.onnx"
            if (joi.isEmpty()) missing += "joiner*.onnx"
            if (!hasTok) missing += "tokens.txt"
            val complete = missing.isEmpty()

            val components = enc + dec + joi + tok
            val anchor = components.firstOrNull() ?: return@forEach
            val directoryUri = when {
                anchor.uriString.contains("://") && anchor.uriString.contains("/") ->
                    anchor.uriString.substringBeforeLast('/')
                else ->
                    anchor.uriString.substringBeforeLast('\\').substringBeforeLast('/')
            }
            val totalSize = components.sumOf { it.length }
            val info = SherpaPackInfo(
                dirKey = dirKey,
                parentDirName = anchor.parentDirName,
                directoryUri = directoryUri,
                totalSize = totalSize,
                complete = complete,
                missing = missing,
                componentUris = components.map { it.uriString }.toSet()
            )
            sherpaPacksByDir[dirKey] = info
            anchor.parentDirName?.let { sherpaPacksByDir.putIfAbsent(it, info) }
            android.util.Log.i(
                "SafModelLoader",
                "Sherpa pack dirKey=$dirKey complete=$complete missing=$missing size=$totalSize uri=$directoryUri"
            )
        }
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
            if (isInsideSherpaPack && isSherpaComponent(file.name)) {
                secondaryShardUris.add(file.uriString)
                android.util.Log.i("SafModelLoader", "Suppressing Sherpa pack component: ${file.name} in dirKey=${file.dirKey}")
                continue
            }

            val dirBins = dirCtxBinsMap[file.dirKey] ?: file.parentDirName?.let { dirCtxBinsMap[it] }.orEmpty()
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
            val dirBins = dirCtxBinsMap[file.dirKey] ?: file.parentDirName?.let { dirCtxBinsMap[it] }.orEmpty()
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

            val sidecar = lookupSidecar(sidecarMap, file.name, file.dirKey)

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
                sidecarMap["${file.dirKey}:metadata"]
                    ?: file.parentDirName?.let { sidecarMap["$it:metadata"] }
            } else null
            val resolvedDisplayName = resolveDisplayName(sidecar, baseName, file.parentDirName, shardInfo, dirMetadataSidecar)
            val resolvedModelId = resolveModelId(sidecar, baseName, file.parentDirName, shardInfo, dirMetadataSidecar)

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
            val dirMetadataSidecar = sidecarMap["$dirKey:metadata"]
                ?: sidecarMap["$parentDirName:metadata"]
                ?: sidecarMap["$dirKey:genie_config"]
                ?: sidecarMap["$parentDirName:genie_config"]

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
            val dirMetadataSidecar = sidecarMap["${pack.dirKey}:metadata"]
                ?: sidecarMap["$parentDirName:metadata"]
                ?: sidecarMap["${pack.dirKey}:$parentDirName"]
                ?: lookupSidecar(sidecarMap, "$parentDirName.json", pack.dirKey)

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

    private fun resolveDisplayName(
        sidecar: ModelSidecar?,
        baseName: String,
        parentDirName: String?,
        shardInfo: ShardInfo,
        dirMetadataSidecar: ModelSidecar? = null
    ): String {
        if (!sidecar?.displayName.isNullOrBlank()) return sidecar.displayName!!
        if (shardInfo.isShard) {
            val metaName = dirMetadataSidecar?.displayName?.takeIf { it.isNotBlank() }
            if (metaName != null) return metaName
            if (baseName.startsWith("part", ignoreCase = true)) {
                if (!parentDirName.isNullOrBlank()) {
                    return formatModelDisplayName(null, parentDirName)
                }
                if (shardInfo.groupKey.isNotBlank() && !shardInfo.groupKey.startsWith("part_of_")) {
                    return formatModelDisplayName(null, shardInfo.groupKey)
                }
            }
        }
        val metaName = dirMetadataSidecar?.displayName?.takeIf { it.isNotBlank() }
        if (metaName != null && parentDirName?.equals(dirMetadataSidecar.id, ignoreCase = true) == true) {
            return metaName
        }
        return formatModelDisplayName(sidecar, baseName)
    }

    private fun resolveModelId(
        sidecar: ModelSidecar?,
        baseName: String,
        parentDirName: String?,
        shardInfo: ShardInfo,
        dirMetadataSidecar: ModelSidecar? = null
    ): String {
        val sidecarId = sidecar?.id?.takeIf {
            it.isNotBlank() && !it.equals("genie_config", ignoreCase = true) && !it.equals("config", ignoreCase = true)
        }
        if (sidecarId != null && !sidecarId.startsWith("part", ignoreCase = true)) {
            return sidecarId.removeSuffix(".onnx").removeSuffix(".bin").removeSuffix(".gguf")
        }
        if (shardInfo.isShard) {
            val metaId = dirMetadataSidecar?.id?.takeIf { it.isNotBlank() }
            if (metaId != null && !metaId.startsWith("part", ignoreCase = true)) {
                return metaId
            }
            if (baseName.startsWith("part", ignoreCase = true)) {
                if (!parentDirName.isNullOrBlank()) {
                    return parentDirName
                }
                if (shardInfo.groupKey.isNotBlank() && !shardInfo.groupKey.startsWith("part_of_")) {
                    return shardInfo.groupKey
                }
            }
        }
        val metaId = dirMetadataSidecar?.id?.takeIf { it.isNotBlank() }
        if (metaId != null && parentDirName?.equals(metaId, ignoreCase = true) == true) {
            return metaId
        }
        return baseName
    }

    private fun extractModelFileBins(json: JSONObject): List<String> {
        val bins = mutableListOf<String>()
        val engine = json.optJSONObject("engine")
        val model = engine?.optJSONObject("model") ?: json.optJSONObject("model")
        val binary = model?.optJSONObject("binary")
        val arr = binary?.optJSONArray("ctx-bins")
            ?: model?.optJSONArray("ctx-bins")
            ?: json.optJSONArray("ctx-bins")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i)
                if (s.isNotBlank()) bins.add(s)
            }
        }
        val modelFiles = json.optJSONObject("model_files")
        if (modelFiles != null && bins.isEmpty()) {
            val iter = modelFiles.keys()
            val list = mutableListOf<String>()
            while (iter.hasNext()) list.add(iter.next())
            list.sort()
            bins.addAll(list)
        }
        return bins
    }

    private fun ingestSidecarJson(
        sidecarMap: MutableMap<String, ModelSidecar>,
        fileName: String,
        content: String?,
        dirKey: String = ""
    ) {
        if (content.isNullOrEmpty()) return
        val json = JSONObject(content)
        val rawId = json.optString("id").ifBlank { json.optString("model_id") }
        val id = if (rawId.isNotBlank()) {
            rawId
        } else {
            val stripped = fileName.removeSuffix(".json")
            if (stripped.equals("genie_config", ignoreCase = true) || stripped.equals("config", ignoreCase = true)) {
                ""
            } else {
                stripped
            }
        }
        val displayName = json.optString("display_name")
            .ifBlank { json.optString("model_name") }
            .ifBlank { json.optString("name") }
            .takeIf { it.isNotBlank() }
        val modality = ModelModalityClassifier.classifyFromSidecar(json)
        val modalitiesCsv = ModelModalityClassifier.modalitiesCsvFromSidecar(json)
        val sidecar = ModelSidecar(
            id = id,
            displayName = displayName,
            modality = modality,
            tier = json.optString("tier", ModelTier.SMALL),
            contextWindow = ModelModalityClassifier.parseContextWindow(json),
            engine = json.optString("engine", if (modality == Modality.TTS) "PIPER" else "LLAMA_CPP"),
            modalitiesCsv = modalitiesCsv
        )
        ModelModalityClassifier.sidecarLookupKeys(id, fileName).forEach { key ->
            val isGeneric = key.equals("metadata", ignoreCase = true) ||
                key.equals("config", ignoreCase = true) ||
                key.equals("genie_config", ignoreCase = true) ||
                key.equals("model", ignoreCase = true)
            if (!isGeneric) {
                sidecarMap[key] = sidecar
            }
            if (dirKey.isNotBlank()) sidecarMap["$dirKey:$key"] = sidecar
        }
        // Associate model_files from metadata.json
        val modelFiles = json.optJSONObject("model_files")
        if (modelFiles != null) {
            val iter = modelFiles.keys()
            while (iter.hasNext()) {
                val binName = iter.next()
                sidecarMap[binName] = sidecar
                sidecarMap[binName.substringBeforeLast('.')] = sidecar
                if (dirKey.isNotBlank()) {
                    sidecarMap["$dirKey:$binName"] = sidecar
                    sidecarMap["$dirKey:${binName.substringBeforeLast('.')}"] = sidecar
                }
            }
        }
        // Associate ctx-bins from genie_config.json
        val ctxBins = extractModelFileBins(json)
        for (binName in ctxBins) {
            sidecarMap[binName] = sidecar
            sidecarMap[binName.substringBeforeLast('.')] = sidecar
            if (dirKey.isNotBlank()) {
                sidecarMap["$dirKey:$binName"] = sidecar
                sidecarMap["$dirKey:${binName.substringBeforeLast('.')}"] = sidecar
            }
        }
    }

    private fun lookupSidecar(
        sidecarMap: Map<String, ModelSidecar>,
        weightFileName: String,
        dirKey: String = ""
    ): ModelSidecar? {
        val baseName = weightFileName.substringBeforeLast('.')
        if (dirKey.isNotBlank()) {
            sidecarMap["$dirKey:$weightFileName"]?.let { return it }
            sidecarMap["$dirKey:$baseName"]?.let { return it }
            sidecarMap["$dirKey:metadata"]?.let { return it }
            sidecarMap["$dirKey:genie_config"]?.let { return it }
            sidecarMap["$dirKey:config"]?.let { return it }
            sidecarMap["$dirKey:model"]?.let { return it }
        }
        return sidecarMap[baseName]
            ?: sidecarMap[weightFileName]
    }

    private fun fileToUriString(file: java.io.File): String {
        return Uri.fromFile(file)?.toString() ?: file.toURI().toString()
    }

    private fun formatModelDisplayName(sidecar: ModelSidecar?, baseName: String): String {
        if (!sidecar?.displayName.isNullOrBlank()) return sidecar!!.displayName!!
        return baseName.replace("-", " ").replace("_", " ")
    }

    fun applyUserOverrides(models: List<LocalModelEntity>): List<LocalModelEntity> {
        val namePrefs = context.getSharedPreferences("bindx_model_display_names", Context.MODE_PRIVATE)
        val classPrefs = context.getSharedPreferences(PREFS_MODEL_CLASSIFICATIONS, Context.MODE_PRIVATE)
        val disabledPrefs = context.getSharedPreferences(PREFS_DISABLED_MODELS, Context.MODE_PRIVATE)
        return models.map { model ->
            val customName = namePrefs.getString("name_${model.modelId}", null)
            val customMod = classPrefs.getString("modality_${model.modelId}", null)
                ?.takeIf { Modality.isUsable(it) }
            var out = model
            if (!customName.isNullOrBlank()) out = out.copy(displayName = customName)
            if (customMod != null) out = out.copy(modality = customMod, isAvailable = true)
            if (disabledPrefs.contains(model.modelId)) {
                val isDisabled = disabledPrefs.getBoolean(model.modelId, false)
                out = out.copy(isAvailable = !isDisabled)
            }
            out
        }
    }

    fun getConfiguredFolderUris(): Set<String> {
        val prefs = context.getSharedPreferences("bindx_prefs", Context.MODE_PRIVATE)
        val singleFolderUri = prefs.getString("selected_folder_uri", null)
        val savedSet = prefs.getStringSet("configured_folder_uris", null)?.toSet() ?: emptySet()
        val combined = if (!singleFolderUri.isNullOrBlank() && !savedSet.contains(singleFolderUri)) {
            savedSet + singleFolderUri
        } else {
            savedSet
        }
        val deduped = dedupeFolderUris(combined)
        // Persist collapse when size shrinks or any URI was replaced by a preferred alias.
        val needsPersist = combined.isNotEmpty() && (
            deduped.size < combined.size ||
                deduped != combined ||
                folderDisplayKeys(combined) != folderDisplayKeys(deduped)
            )
        if (needsPersist) {
            prefs.edit().putStringSet("configured_folder_uris", deduped.toHashSet()).apply()
            val singleFolder = prefs.getString("selected_folder_uri", null)
            if (singleFolder != null && singleFolder !in deduped) {
                prefs.edit().putString("selected_folder_uri", deduped.firstOrNull()).apply()
            }
        }
        if (deduped.isNotEmpty()) return deduped
        val defaultDocDir = java.io.File("/sdcard/Documents/LLM Models")
        return if (defaultDocDir.exists()) setOf(Uri.fromFile(defaultDocDir).toString()) else emptySet()
    }

    /**
     * Collapse file:// / content:// (and alternate tree IDs) that share the same
     * display/canonical path. Prefers content:// so persisted SAF grants win.
     */
    fun dedupeFolderUris(uris: Set<String>): Set<String> = Companion.dedupeFolderUris(uris)

    fun dedupeFolderUris(uris: Collection<String>): Set<String> = Companion.dedupeFolderUris(uris)

    /** Remove [targetUri] and every alias that shares its display/canonical path. */
    fun removeFolderAliases(uris: Set<String>, targetUri: String): Set<String> =
        Companion.removeFolderAliases(uris, targetUri)

    /** UI-facing collapse by display label; prefers content:// over file://. */
    fun dedupeByDisplayLabel(uris: Collection<String>): List<String> =
        Companion.dedupeByDisplayLabel(uris)

    private fun folderDisplayKeys(uris: Collection<String>): Set<String> =
        Companion.folderDisplayKeys(uris)

    /**
     * Unified discovery: Scans user-configured SAF tree directories or direct storage paths.
     * Automatically falls back to all configured directories if treeUris is empty.
     */
    fun scanAllAvailableModels(treeUris: Collection<Uri> = emptyList()): List<LocalModelEntity> {
        val urisToScan = if (treeUris.isNotEmpty()) treeUris else getConfiguredFolderUris().map { Uri.parse(it) }
        return urisToScan.flatMap { uri ->
            try {
                scanFolder(uri)
            } catch (e: Exception) {
                android.util.Log.w("SafModelLoader", "Failed scanning folder $uri: ${e.message}")
                emptyList()
            }
        }.distinctBy { it.modelId }
    }

    fun scanAllAvailableModels(treeUri: Uri?): List<LocalModelEntity> {
        return scanAllAvailableModels(if (treeUri != null) listOf(treeUri) else emptyList())
    }

    companion object {
        const val PREFS_MODEL_CLASSIFICATIONS = "bindx_model_classifications"
        const val PREFS_DISABLED_MODELS = "bindx_disabled_models"

        fun getModelCacheSizeBytes(context: Context, model: LocalModelEntity): Long {
            val clean = model.fileUriString.lowercase()
            val isLiteRt = clean.endsWith(".litertlm") || clean.endsWith(".tflite")
            if (!isLiteRt) return 0L

            val dirsToCheck = listOfNotNull(
                context.cacheDir?.let { java.io.File(it, "litert_cache") }?.takeIf { it.exists() && it.isDirectory },
                context.cacheDir?.takeIf { it.exists() && it.isDirectory },
                context.filesDir?.let { java.io.File(it, "litert_cache") }?.takeIf { it.exists() && it.isDirectory },
                context.filesDir?.takeIf { it.exists() && it.isDirectory }
            ).distinct()

            val rawFileName = decodeUri(model.fileUriString).substringAfterLast('/')
            val baseName = rawFileName.substringBeforeLast('.')
            val searchTokens = listOf(
                model.modelId,
                baseName,
                model.displayName,
                model.displayName.replace(" ", "_"),
                model.displayName.replace(" ", "-"),
                model.displayName.filter { it.isLetterOrDigit() }
            ).filter { it.isNotBlank() && it.length >= 3 }.map { it.lowercase() }.distinct()

            var totalBytes = 0L
            val countedFiles = mutableSetOf<String>()

            for (dir in dirsToCheck) {
                val files = dir.listFiles() ?: continue
                for (file in files) {
                    if (file.isDirectory) continue
                    val fname = file.name.lowercase()
                    if (fname.endsWith(".litertlm") || fname.endsWith(".tflite")) continue
                    if (searchTokens.any { fname.contains(it) }) {
                        if (countedFiles.add(file.absolutePath)) {
                            totalBytes += file.length()
                        }
                    }
                }
            }
            return totalBytes
        }

        /** JVM-safe decode (android.net.Uri.decode is null in plain unit tests). */
        fun decodeUri(s: String): String {
            return try {
                java.net.URLDecoder.decode(s.replace("+", "%2B"), Charsets.UTF_8.name())
            } catch (_: Exception) {
                s
            }
        }

        fun dedupeFolderUris(uris: Collection<String>): Set<String> {
            val seen = linkedMapOf<String, String>() // display/canonical key -> best URI
            for (uri in uris) {
                if (uri.isBlank()) continue
                val key = normalizeFolderUriKey(uri)
                val existing = seen[key]
                if (existing == null) {
                    seen[key] = uri
                } else if (preferContentUri(uri, existing)) {
                    seen[key] = uri
                }
            }
            return LinkedHashSet(seen.values)
        }

        fun removeFolderAliases(uris: Set<String>, targetUri: String): Set<String> {
            if (targetUri.isBlank()) return uris
            val targetKey = normalizeFolderUriKey(targetUri)
            val targetDisplay = formatDisplayPath(targetUri).trim().lowercase()
            return uris.filterNot { uri ->
                if (uri.isBlank()) return@filterNot true
                normalizeFolderUriKey(uri) == targetKey ||
                    formatDisplayPath(uri).trim().lowercase() == targetDisplay
            }.toSet()
        }

        /**
         * UI-facing collapse by [formatDisplayPath] so twins never render even if
         * prefs briefly still hold aliases. Prefers content:// over file://.
         */
        fun dedupeByDisplayLabel(uris: Collection<String>): List<String> {
            val seen = linkedMapOf<String, String>()
            for (uri in uris) {
                if (uri.isBlank()) continue
                val label = formatDisplayPath(uri).trim().lowercase()
                val existing = seen[label]
                if (existing == null) {
                    seen[label] = uri
                } else if (preferContentUri(uri, existing)) {
                    seen[label] = uri
                }
            }
            return seen.values.toList()
        }

        fun folderDisplayKeys(uris: Collection<String>): Set<String> =
            uris.filter { it.isNotBlank() }.map { normalizeFolderUriKey(it) }.toSet()

        fun preferContentUri(candidate: String, incumbent: String): Boolean {
            val candContent = candidate.startsWith("content://", ignoreCase = true)
            val incContent = incumbent.startsWith("content://", ignoreCase = true)
            return candContent && !incContent
        }

        /** Key by canonical/display path for ALL schemes so file:// + content:// twins collapse. */
        fun normalizeFolderUriKey(uriStr: String): String {
            val canon = getCanonicalPath(uriStr).trim().lowercase()
            if (canon.isNotBlank()) return "path:$canon"
            val display = formatDisplayPath(uriStr).trim().lowercase()
            if (display.isNotBlank()) return "display:$display"
            return decodeUri(uriStr).trim().trimEnd('/').lowercase()
        }

        fun formatDisplayPath(uriString: String): String {
            val decoded = decodeUri(uriString)
            return when {
                decoded.startsWith("content://") -> {
                    val docPart = decoded.substringAfter("/document/", "").ifEmpty {
                        decoded.substringAfter("/tree/", "")
                    }
                    if (docPart.contains(":")) {
                        val volume = docPart.substringBefore(":")
                        val relPath = docPart.substringAfter(":").trimStart('/')
                        val volumePrefix = if (volume.equals("primary", ignoreCase = true)) "Internal Storage" else "SD Card"
                        if (relPath.isNotEmpty()) "$volumePrefix/$relPath" else volumePrefix
                    } else {
                        decoded.substringAfterLast("/")
                    }
                }
                decoded.startsWith("file://") -> {
                    val path = decoded.removePrefix("file://")
                    val clean = when {
                        path.startsWith("/storage/emulated/0/") -> path.removePrefix("/storage/emulated/0/")
                        path.startsWith("/sdcard/") -> path.removePrefix("/sdcard/")
                        else -> path.trimStart('/')
                    }
                    "Internal Storage/$clean"
                }
                else -> decoded
            }
        }

        fun getCanonicalPath(uriStr: String): String {
            val decoded = decodeUri(uriStr).trim()
            val raw = when {
                decoded.startsWith("content://") -> {
                    val doc = decoded.substringAfter("/document/", "").ifEmpty {
                        decoded.substringAfter("/tree/", "")
                    }
                    if (doc.contains(":")) {
                        doc.substringAfter(":")
                    } else {
                        doc.substringAfterLast("/")
                    }
                }
                decoded.startsWith("file://") || decoded.startsWith("/") -> {
                    decoded.removePrefix("file://")
                        .replace("/storage/emulated/0/", "")
                        .replace("/sdcard/", "")
                }
                else -> decoded
            }
            return raw.trim('/')
        }

        fun isModelInFolder(modelFileUri: String, folderUri: String): Boolean {
            val decModel = decodeUri(modelFileUri).trim()
            val decFolder = decodeUri(folderUri).trim()

            // 1. Direct prefix match after decode
            val cleanFolder = decFolder.trimEnd('/')
            if (decModel.startsWith("$cleanFolder/")) return true
            if (decModel.startsWith(cleanFolder)) return true

            // 2. Canonical relative path match
            val modelCanon = getCanonicalPath(decModel)
            val folderCanon = getCanonicalPath(decFolder)
            val modelDirCanon = modelCanon.substringBeforeLast('/', "")

            if (folderCanon.isNotBlank()) {
                // Exact directory match or subdirectory
                if (modelDirCanon == folderCanon || modelDirCanon.startsWith("$folderCanon/")) {
                    return true
                }
                // Match if model directory ends with folder relative path (e.g. Documents/LLM Models matching LLM Models)
                if (modelDirCanon.endsWith("/$folderCanon") || modelDirCanon == folderCanon) {
                    return true
                }
                // Or if folder base name matches model directory leaf (e.g. LLM Models)
                val folderBase = folderCanon.substringAfterLast('/')
                if (folderBase.isNotBlank() && modelDirCanon.endsWith("/$folderBase")) {
                    return true
                }
            }

            return false
        }

        fun extractParentDirName(uriOrPath: String): String? {
            val decoded = decodeUri(uriOrPath).trimEnd('/')
            val lastSlash = decoded.lastIndexOf('/')
            if (lastSlash <= 0) return null
            val withoutFile = decoded.substring(0, lastSlash)
            val parentSlash = withoutFile.lastIndexOf('/')
            val raw = if (parentSlash >= 0) withoutFile.substring(parentSlash + 1) else withoutFile
            val clean = raw.substringAfterLast(':')
            return clean.takeIf {
                it.isNotBlank() &&
                    !it.equals("LLM Models", ignoreCase = true) &&
                    !it.equals("Documents", ignoreCase = true) &&
                    !it.equals("Download", ignoreCase = true) &&
                    !it.equals("Downloads", ignoreCase = true) &&
                    !it.equals("primary", ignoreCase = true)
            }
        }

        fun extractDirKey(uriOrPath: String): String {
            val decoded = decodeUri(uriOrPath).trimEnd('/')
            val lastSlash = decoded.lastIndexOf('/')
            return if (lastSlash > 0) decoded.substring(0, lastSlash) else ""
        }
    }

    /**
     * Resolves a file or SAF content URI into a detached POSIX file descriptor integer
     * that can be passed directly into JNI mmap().
     */
    fun openNativeFd(fileUri: Uri): Int {
        return try {
            if (fileUri.scheme == "file") {
                val file = java.io.File(fileUri.path ?: "")
                val pfd = android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
                pfd.detachFd()
            } else {
                val pfd = context.contentResolver.openFileDescriptor(fileUri, "r")
                    ?: throw IllegalArgumentException("Cannot open ParcelFileDescriptor for URI: $fileUri")
                pfd.detachFd()
            }
        } catch (e: Exception) {
            android.util.Log.e("SafModelLoader", "Failed to open native FD for URI $fileUri: ${e.message}")
            throw e
        }
    }
}

/**
 * Classifies models from sidecar JSON fields and weight-file metadata only.
 * Filenames are never used as a classification signal.
 */
internal object ModelModalityClassifier {
    const val CLASSIFICATION_SCHEMA = 2

    fun sidecarLookupKeys(id: String, jsonFileName: String): List<String> {
        val keys = linkedSetOf<String>()
        if (id.isNotBlank()) keys.add(id)
        val withoutJson = jsonFileName.removeSuffix(".json")
        if (withoutJson.isNotBlank()) keys.add(withoutJson)
        // Voice configs ship as `voice.onnx.json` next to weight `voice.onnx`
        if (withoutJson.endsWith(".onnx", ignoreCase = true)) {
            keys.add(withoutJson.dropLast(".onnx".length))
        }
        return keys.toList()
    }

    fun classifyFromSidecar(json: JSONObject): String? {
        // Prefer first usable entry when modality is comma-separated or modalities[] is present
        val modalityField = json.optString("modality")
        if (modalityField.contains(',') || modalityField.contains(';')) {
            modalityField.split(',', ';').map { it.trim() }.forEach { part ->
                normalizeKnownModality(part)?.let { return it }
            }
        } else {
            normalizeKnownModality(modalityField)?.let { return it }
        }
        val modalitiesArr = json.optJSONArray("modalities")
        if (modalitiesArr != null) {
            for (i in 0 until modalitiesArr.length()) {
                normalizeKnownModality(modalitiesArr.optString(i))?.let { return it }
            }
        }
        normalizeKnownModality(json.optString("task"))?.let { return it }

        val runtime = json.optString("runtime")
        if (runtime.contains("geniex", ignoreCase = true) || runtime.contains("qairt", ignoreCase = true)) {
            return Modality.TEXT_LLM
        }
        if (json.has("dialog")) {
            return Modality.TEXT_LLM
        }

        val engine = json.optString("engine")
        when {
            engine.equals("PIPER", ignoreCase = true) -> return Modality.TTS
            engine.equals("WHISPER_CPP", ignoreCase = true) || engine.equals("WHISPER", ignoreCase = true) -> return Modality.STT
            engine.equals("STABLE_DIFFUSION_CPP", ignoreCase = true) ||
                engine.equals("STABLE_DIFFUSION", ignoreCase = true) -> return Modality.TEXT_TO_IMAGE
            engine.equals("LLAMA_CPP", ignoreCase = true) -> return Modality.TEXT_LLM
        }

        if (json.has("phoneme_id_map") || json.has("piper_version") ||
            (json.has("espeak") && json.has("audio"))
        ) {
            return Modality.TTS
        }

        val architectures = json.optJSONArray("architectures")
        val arch = when {
            architectures != null && architectures.length() > 0 -> architectures.optString(0)
            else -> json.optString("model_type")
        }
        modalityFromArchitecture(arch)?.let { return it }
        return null
    }

    /**
     * Prefer explicit context_window, then context_length / n_ctx (GGUF/HF sidecars).
     * Returns 2048 only when none are present (weak default - UI must not treat it as a hard max).
     */
    fun parseContextWindow(json: JSONObject): Int {
        val candidates = listOf(
            json.optInt("context_window", 0),
            json.optInt("context_length", 0),
            json.optInt("n_ctx", 0),
            json.optJSONObject("dialog")?.optJSONObject("context")?.optInt("size", 0) ?: 0,
            json.optJSONObject("llama")?.optInt("context_length", 0) ?: 0,
            json.optJSONObject("llama")?.optInt("n_ctx", 0) ?: 0
        )
        // 0 = unknown / not applicable (e.g. Whisper). UI must not treat this as a hard max.
        return candidates.firstOrNull { it > 0 } ?: 0
    }

    /**
     * Build a CSV of modality tags for multi-chip UI.
     * Supports `modalities` JSON array, comma-separated `modality`/`task`, and any-to-any / omni flags.
     */
    fun modalitiesCsvFromSidecar(json: JSONObject): String {
        val tags = linkedSetOf<String>()

        fun addRaw(raw: String?) {
            if (raw.isNullOrBlank()) return
            raw.split(',', ';', '|').map { it.trim() }.filter { it.isNotBlank() }.forEach { part ->
                val omni = part.uppercase().replace('-', '_').replace(' ', '_')
                if (omni in setOf("ANY_TO_ANY", "ANY2ANY", "OMNI", "MULTIMODAL_OMNI", "ANY_ANY")) {
                    tags.add("ANY_TO_ANY")
                } else {
                    normalizeKnownModality(part)?.let { tags.add(it) } ?: tags.add(part.trim())
                }
            }
        }

        val arr = json.optJSONArray("modalities")
        if (arr != null) {
            for (i in 0 until arr.length()) addRaw(arr.optString(i))
        }
        addRaw(json.optString("modality"))
        addRaw(json.optString("task"))

        if (json.optBoolean("any_to_any", false) || json.optBoolean("omni", false) ||
            json.optString("architecture").equals("any-to-any", ignoreCase = true) ||
            json.optString("model_type").contains("omni", ignoreCase = true)
        ) {
            tags.add("ANY_TO_ANY")
        }

        return tags.joinToString(",")
    }

    fun normalizeKnownModality(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val key = raw.trim().uppercase().replace('-', '_').replace(' ', '_')
        Modality.ALL.firstOrNull { it.equals(raw.trim(), ignoreCase = true) || it == key }?.let { return it }
        return when (key) {
            "TEXT", "TEXT_GENERATION", "TEXTGENERATION", "LLM" -> Modality.TEXT_LLM
            "TEXT_TO_SPEECH", "TEXT_TO_AUDIO", "SPEECH_SYNTHESIS" -> Modality.TTS
            "AUTOMATIC_SPEECH_RECOGNITION", "SPEECH_TO_TEXT", "ASR" -> Modality.STT
            "IMAGE_GENERATION" -> Modality.TEXT_TO_IMAGE
            "IMAGE_TEXT_TO_TEXT", "VISUAL_QUESTION_ANSWERING", "IMAGE_TO_TEXT" -> Modality.VISION
            else -> null
        }
    }

    fun modalityFromArchitecture(arch: String?): String? {
        if (arch.isNullOrBlank()) return null
        val a = arch.lowercase()
        return when {
            a.contains("whisper") -> Modality.STT
            a.contains("clip") -> Modality.VISION
            a.contains("diffusion") || a == "ldm" -> Modality.TEXT_TO_IMAGE
            else -> Modality.TEXT_LLM
        }
    }

    fun resolveModality(
        sidecarModality: String?,
        fileModality: String?,
        hasProjector: Boolean,
        isGenieOrQnn: Boolean = false,
        isLiteRt: Boolean = false
    ): String {
        sidecarModality?.takeIf { Modality.isUsable(it) }?.let { return it }
        fileModality?.takeIf { Modality.isUsable(it) }?.let { return it }
        if (hasProjector) return Modality.VISION
        if (isGenieOrQnn || isLiteRt) return Modality.TEXT_LLM
        return Modality.UNCLASSIFIED
    }
}
