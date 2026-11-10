package org.bindx.manager.ui.model

import androidx.compose.ui.graphics.Color
import org.bindx.runtime.engine.HardwareAssetMatrix

data class PackageFile(
    val path: String,
    val downloadUrl: String,
    val sizeBytes: Long = 0L,
)

data class ModelBenchmark(
    val tokensPerSec: Double? = null,
    val latencyMs: Double? = null,
    val rtf: Double? = null,
    val isStreaming: Boolean = false,
    val secondsPerImage: Double? = null,
    val resolution: String = "",
    val device: String = "",
    val notes: String = "",
    val source: String = "",
)

data class ModelVariant(
    val quant: String,
    val format: String,
    val sizeText: String,
    val sizeBytes: Long = 0L,
    val downloadUrl: String = "",
    val packageFiles: List<PackageFile> = emptyList(),
    val isDefault: Boolean = false,
) {
    val isPackage: Boolean get() = packageFiles.isNotEmpty()
}

data class CatalogModel(
    val id: String,
    val name: String,
    val modalityCode: String,
    val tier: String,
    val sizeText: String,
    val description: String,
    val downloadUrl: String = "",
    val packageFiles: List<PackageFile> = emptyList(),
    val manifestJson: String? = null,
    val curatedSets: List<String> = emptyList(),
    val benchmarks: Map<String, ModelBenchmark> = emptyMap(),
    val targetSoc: String? = null,
    val verifiedContext: Int = 2048,
    val cacheOverheadMb: Int = 0,
    val author: String = "",
    val hfRepo: String = "",
    val variants: List<ModelVariant> = emptyList(),
    val isGated: Boolean = false,
    val sttMode: String = "",
    val modalitiesCsv: String = "",
    val verified: Boolean = false,
    /** A live Hub model that is not in model_catalog.json. The download confirms the file list first. */
    val confirmDownload: Boolean = false,
) {
    val displayTags: List<String> get() = org.bindx.runtime.common.ui.ModalityTags.of(modalityCode, modalitiesCsv)
    val isMultimodal: Boolean get() = org.bindx.runtime.common.ui.ModalityTags.isMultimodal(modalityCode, modalitiesCsv)
    val taskTag: String get() = if (isMultimodal) "Multimodal" else org.bindx.runtime.common.ui.commonModalityFace(modalityCode).first
    val taskColor: Color get() = if (isMultimodal) org.bindx.runtime.common.ui.MultimodalWhite else org.bindx.runtime.common.ui.commonModalityColor(modalityCode)
    val isPackage: Boolean get() = packageFiles.isNotEmpty()

    val resolvedAuthor: String
        get() = author.ifBlank { hfRepo.substringBefore('/', "").trim() }

    val activeVariant: ModelVariant
        get() = variants.firstOrNull { it.isDefault } ?: variants.firstOrNull() ?: ModelVariant(
            quant = "Default",
            format = detectFormat(),
            sizeText = sizeText,
            downloadUrl = downloadUrl,
            packageFiles = packageFiles,
            isDefault = true,
        )

    /** Keeps the quant the user picked, including its byte size, on the model that is enqueued. */
    fun forDownload(variant: ModelVariant): CatalogModel {
        val url = variant.downloadUrl.ifBlank { downloadUrl }
        val label = variant.sizeText.ifBlank { sizeText }
        val files = variant.packageFiles.ifEmpty { packageFiles }
        val sized = variant.copy(downloadUrl = url, sizeText = label, packageFiles = files, isDefault = true)
        val rest = variants.filterNot { it.downloadUrl == url && it.quant == variant.quant }
        return copy(
            downloadUrl = url,
            sizeText = label,
            packageFiles = files,
            variants = listOf(sized) + rest,
        )
    }

    fun detectFormat(): String {
        val cleanUrl = downloadUrl.lowercase().substringBefore('?').substringBefore('#')
        return when {
            cleanUrl.endsWith(".gguf") -> "GGUF"
            cleanUrl.endsWith(".litertlm") || cleanUrl.endsWith(".tflite") -> "LiteRT"
            cleanUrl.endsWith(".onnx") -> "ONNX"
            cleanUrl.endsWith(".safetensors") -> "Safetensors"
            cleanUrl.endsWith(".serialized.bin") -> "QNN"
            cleanUrl.endsWith(".bin") -> if (modalityCode.equals("STT", ignoreCase = true)) "GGML" else "BIN"
            else -> cleanUrl.substringAfterLast('.', "").uppercase().ifBlank { "GGUF" }
        }
    }

    fun isCompatibleWith(deviceSoc: String = HardwareAssetMatrix.getSocModel()): Boolean = HardwareAssetMatrix.isSocCompatible(targetSoc, deviceSoc)
}
