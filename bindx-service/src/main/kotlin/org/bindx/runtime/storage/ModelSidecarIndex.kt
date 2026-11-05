package org.bindx.runtime.storage

import org.bindx.core.Modality
import org.bindx.core.ModelTier
import org.json.JSONObject

/**
 * Sidecar lookup table extracted from [SafModelLoader]. Behavior unchanged.
 */
internal class ModelSidecarIndex {
    private val sidecarMap = mutableMapOf<String, ModelSidecar>()
    private val dirCtxBinsMap = mutableMapOf<String, List<String>>()

    operator fun get(key: String): ModelSidecar? = sidecarMap[key]

    fun ctxBins(
        dirKey: String,
        parentDirName: String?,
    ): List<String> = dirCtxBinsMap[dirKey] ?: parentDirName?.let { dirCtxBinsMap[it] }.orEmpty()

    fun recordCtxBins(
        dirKey: String,
        parentDirName: String?,
        bins: List<String>,
    ) {
        dirCtxBinsMap[dirKey] = bins
        parentDirName?.let { dirCtxBinsMap[it] = bins }
    }

    fun extractModelFileBins(json: JSONObject): List<String> {
        val bins = mutableListOf<String>()
        val engine = json.optJSONObject("engine")
        val model = engine?.optJSONObject("model") ?: json.optJSONObject("model")
        val binary = model?.optJSONObject("binary")
        val arr =
            binary?.optJSONArray("ctx-bins")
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

    fun ingest(
        fileName: String,
        content: String?,
        dirKey: String,
    ) {
        if (content.isNullOrEmpty()) return
        val json = JSONObject(content)
        val rawId = json.optString("id").ifBlank { json.optString("model_id") }
        val id =
            if (rawId.isNotBlank()) {
                rawId
            } else {
                val stripped = fileName.removeSuffix(".json")
                if (stripped.equals("genie_config", ignoreCase = true) ||
                    stripped.equals("config", ignoreCase = true) ||
                    stripped.equals("model_index", ignoreCase = true)
                ) {
                    ""
                } else {
                    stripped
                }
            }
        val displayName =
            json
                .optString("display_name")
                .ifBlank { json.optString("model_name") }
                .ifBlank { json.optString("name") }
                .takeIf { it.isNotBlank() }
        val modality = ModelModalityClassifier.classifyFromSidecar(json)
        val modalitiesCsv = ModelModalityClassifier.modalitiesCsvFromSidecar(json)
        val sidecar =
            ModelSidecar(
                id = id,
                displayName = displayName,
                modality = modality,
                tier = json.optString("tier", ModelTier.SMALL),
                contextWindow = ModelModalityClassifier.parseContextWindow(json),
                engine =
                    json.optString("engine").ifBlank {
                        val runtime = json.optString("runtime")
                        if (runtime.contains("qnn", ignoreCase = true) || runtime.contains("qairt", ignoreCase = true)) {
                            "QNN"
                        } else {
                            when (modality) {
                                Modality.TTS -> "PIPER"
                                Modality.TEXT_TO_IMAGE -> "STABLE_DIFFUSION_CPP"
                                else -> "LLAMA_CPP"
                            }
                        }
                    },
                modalitiesCsv = modalitiesCsv,
            )
        ModelModalityClassifier.sidecarLookupKeys(id, fileName).forEach { key ->
            val isGeneric =
                key.equals("bindx", ignoreCase = true) ||
                    key.equals("manifest", ignoreCase = true) ||
                    key.equals("metadata", ignoreCase = true) ||
                    key.equals("config", ignoreCase = true) ||
                    key.equals("genie_config", ignoreCase = true) ||
                    key.equals("model_index", ignoreCase = true) ||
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

    fun lookup(
        weightFileName: String,
        dirKey: String,
    ): ModelSidecar? {
        val baseName = weightFileName.substringBeforeLast('.')
        if (dirKey.isNotBlank()) {
            sidecarMap["$dirKey:$weightFileName"]?.let { return it }
            sidecarMap["$dirKey:$baseName"]?.let { return it }
            sidecarMap["$dirKey:metadata"]?.let { return it }
            sidecarMap["$dirKey:genie_config"]?.let { return it }
            sidecarMap["$dirKey:model_index"]?.let { return it }
            sidecarMap["$dirKey:config"]?.let { return it }
            sidecarMap["$dirKey:model"]?.let { return it }
        }
        return sidecarMap[baseName]
            ?: sidecarMap[weightFileName]
    }

    fun resolveDisplayName(
        sidecar: ModelSidecar?,
        baseName: String,
        parentDirName: String?,
        shardInfo: ShardInfo,
        dirMetadataSidecar: ModelSidecar? = null,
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

    fun resolveModelId(
        sidecar: ModelSidecar?,
        baseName: String,
        parentDirName: String?,
        shardInfo: ShardInfo,
        dirMetadataSidecar: ModelSidecar? = null,
    ): String {
        val sidecarId =
            sidecar?.id?.takeIf {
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

    private fun formatModelDisplayName(
        sidecar: ModelSidecar?,
        baseName: String,
    ): String {
        if (!sidecar?.displayName.isNullOrBlank()) return sidecar!!.displayName!!
        return baseName.replace("-", " ").replace("_", " ")
    }
}
