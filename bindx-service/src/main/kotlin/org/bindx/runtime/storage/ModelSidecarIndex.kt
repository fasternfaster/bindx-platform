package org.bindx.runtime.storage

import org.bindx.core.Modality
import org.bindx.core.ModelTier
import org.json.JSONObject

/**
 * Stem-matched `<stem>.json` sidecar lookup table for standalone weight files (GAP-AST-02).
 */
internal class ModelSidecarIndex {
    private val sidecarMap = mutableMapOf<String, ModelSidecar>()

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
                if (stripped.equals("config", ignoreCase = true) ||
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
                        when (modality) {
                            Modality.TTS -> "PIPER"
                            Modality.TEXT_TO_IMAGE -> "STABLE_DIFFUSION_CPP"
                            else -> "LLAMA_CPP"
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
    }

    fun lookup(
        weightFileName: String,
        dirKey: String,
    ): ModelSidecar? {
        val baseName = weightFileName.substringBeforeLast('.')
        if (dirKey.isNotBlank()) {
            sidecarMap["$dirKey:$weightFileName"]?.let { return it }
            sidecarMap["$dirKey:$baseName"]?.let { return it }
            sidecarMap["$dirKey:model_index"]?.let { return it }
        }
        return sidecarMap[baseName]
            ?: sidecarMap[weightFileName]
    }

    fun resolveDisplayName(
        sidecar: ModelSidecar?,
        baseName: String,
        parentDirName: String?,
        shardInfo: ShardInfo,
    ): String {
        if (!sidecar?.displayName.isNullOrBlank()) return sidecar.displayName!!
        if (shardInfo.isShard && baseName.startsWith("part", ignoreCase = true)) {
            if (!parentDirName.isNullOrBlank()) {
                return formatModelDisplayName(null, parentDirName)
            }
            if (shardInfo.groupKey.isNotBlank() && !shardInfo.groupKey.startsWith("part_of_")) {
                return formatModelDisplayName(null, shardInfo.groupKey)
            }
        }
        return formatModelDisplayName(sidecar, baseName)
    }

    fun resolveModelId(
        sidecar: ModelSidecar?,
        baseName: String,
        parentDirName: String?,
        shardInfo: ShardInfo,
    ): String {
        val sidecarId =
            sidecar?.id?.takeIf {
                it.isNotBlank() && !it.equals("config", ignoreCase = true)
            }
        if (sidecarId != null && !sidecarId.startsWith("part", ignoreCase = true)) {
            return sidecarId.removeSuffix(".onnx").removeSuffix(".bin").removeSuffix(".gguf")
        }
        if (shardInfo.isShard && baseName.startsWith("part", ignoreCase = true)) {
            if (!parentDirName.isNullOrBlank()) {
                return parentDirName
            }
            if (shardInfo.groupKey.isNotBlank() && !shardInfo.groupKey.startsWith("part_of_")) {
                return shardInfo.groupKey
            }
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
