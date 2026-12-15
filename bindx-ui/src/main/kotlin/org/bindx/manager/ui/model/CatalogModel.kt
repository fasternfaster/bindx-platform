package org.bindx.manager.ui.model

import androidx.compose.ui.graphics.Color
import org.bindx.runtime.common.ui.DEFAULT_MOE_CACHE_MB
import org.bindx.runtime.engine.HardwareAssetMatrix

data class PackageFile(
    val path: String,
    val downloadUrl: String,
    val sizeBytes: Long = 0L,
    /** Lowercase SHA-256 of this file, the Hugging Face LFS oid. */
    val sha256: String = "",
    /** Optional SoC tag (e.g. `SM8750`) when a package bundles per-SoC sidecars. */
    val targetSoc: String? = null,
) {
    fun isCompatibleWith(deviceSoc: String = HardwareAssetMatrix.getSocModel()): Boolean =
        HardwareAssetMatrix.isSocCompatible(targetSoc, deviceSoc)
}

/** A file the user can add to a package download, or leave out. */
data class OptionalFile(
    val name: String,
    val path: String,
    val downloadUrl: String,
    val sizeBytes: Long = 0L,
    val sha256: String = "",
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
    /** Lowercase SHA-256 of this variant's weight, the Hugging Face LFS oid. */
    val sha256: String = "",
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
    /**
     * Short cause on the live-search warning, such as Size or Architecture.
     * Null when the card is a normal result. Set only while Compatible is off.
     */
    val incompatibleLabel: String? = null,
    /** The explanation shown when that warning is tapped. */
    val incompatibleReason: String? = null,
    /** Lowercase SHA-256 of the primary weight, the Hugging Face LFS oid. */
    val sha256: String = "",
    /** Weight filename for a file that is not in the catalog. Used to search Hugging Face. */
    val sourceFileName: String = "",
    /** Files the user can add when downloading this package. Empty means the download stays one tap. */
    val optionalFiles: List<OptionalFile> = emptyList(),
    /** Shown above the optional-file list. Blank when [optionalFiles] is empty. */
    val optionalDescription: String = "",
    /** An add-on download writes into the existing model folder and leaves bindx.json in place. */
    val keepExistingManifest: Boolean = false,
) {
    /** Every published file digest for this card: the primary weight, its package files, and its variants. */
    fun identityDigests(): Set<String> {
        val raw = mutableListOf(sha256)
        raw += packageFiles.map { it.sha256 }
        for (variant in variants) {
            raw += variant.sha256
            raw += variant.packageFiles.map { it.sha256 }
        }
        return raw.mapNotNull { org.bindx.runtime.common.ModelFileIdentity.normalizeSha256(it) }.toSet()
    }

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

    /**
     * Required package files plus the optional files the user checked.
     * [base] keeps the quant the user picked. Unchecked optional files are left out.
     */
    fun withOptional(selected: List<OptionalFile>, base: ModelVariant = activeVariant): ModelVariant {
        val required = base.packageFiles.ifEmpty { packageFiles }
        val picked = selected.map { it.path }.toSet()
        val extra = optionalFiles
            .filter { it.path in picked && required.none { file -> file.path == it.path } }
            .map { PackageFile(it.path, it.downloadUrl, it.sizeBytes, it.sha256) }
        val merged = required + extra
        val bytes = merged.sumOf { it.sizeBytes }
        return base.copy(
            packageFiles = merged,
            sizeBytes = if (bytes > 0L) bytes else base.sizeBytes,
        )
    }

    /**
     * Optional files to fetch into a model folder that is already installed.
     * The job lists only [selected]. Required weights are left untouched.
     */
    fun optionalDownload(selected: List<OptionalFile>): CatalogModel {
        val picked = selected.map { it.path }.toSet()
        val extra = optionalFiles
            .filter { it.path in picked && packageFiles.none { file -> file.path == it.path } }
            .map { PackageFile(it.path, it.downloadUrl, it.sizeBytes, it.sha256) }
        val bytes = extra.sumOf { it.sizeBytes }
        return copy(
            downloadUrl = "",
            packageFiles = extra,
            variants = listOf(
                activeVariant.copy(
                    packageFiles = extra,
                    sizeBytes = bytes,
                    downloadUrl = "",
                ),
            ),
            keepExistingManifest = true,
        )
    }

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
        val cleanUrl = downloadUrl.ifBlank { packageFiles.firstOrNull()?.downloadUrl.orEmpty() }
            .lowercase()
            .substringBefore('?')
            .substringBefore('#')
        if (cleanUrl.isBlank()) return ""
        return when {
            cleanUrl.endsWith(".gguf") -> "GGUF"
            cleanUrl.endsWith(".litertlm") || cleanUrl.endsWith(".tflite") -> "LiteRT"
            cleanUrl.endsWith(".onnx") || cleanUrl.endsWith(".tar.bz2") -> "ONNX"
            cleanUrl.endsWith(".safetensors") -> "Safetensors"
            cleanUrl.endsWith(".serialized.bin") -> "QNN"
            cleanUrl.endsWith(".bin") -> if (modalityCode.equals("STT", ignoreCase = true)) "GGML" else "BIN"
            else -> cleanUrl.substringAfterLast('.', "").uppercase()
        }
    }

    fun isCompatibleWith(deviceSoc: String = HardwareAssetMatrix.getSocModel()): Boolean = HardwareAssetMatrix.isSocCompatible(targetSoc, deviceSoc)

    /**
     * True when this model executes with bounded MoE expert streaming (TensorFold Vulkan or
     * GGUF MoE expert-streaming) rather than loading all weight shards resident into RAM.
     */
    fun isMoeExpertStreamed(variantFormat: String = activeVariant.format): Boolean {
        if (variantFormat.equals("TensorFold", ignoreCase = true)) return true
        val manifest = manifestJson
        if (!manifest.isNullOrBlank()) {
            val engine = runCatching { org.json.JSONObject(manifest).optString("engine") }.getOrDefault("")
            if (engine.equals("TENSORFOLD", ignoreCase = true)) return true
        }
        if (modalityCode.isNotBlank() && !modalityCode.equals("TEXT_LLM", ignoreCase = true)) return false
        return listOf(id, name, hfRepo, description).any { text ->
            text.isNotBlank() && MOE_MODEL_PATTERNS.any { it.containsMatchIn(text) }
        }
    }

    /** Bounded MoE expert cache (MiB) used for RAM footprint estimation, or 0 for dense models. */
    fun estimatedMoeCacheMb(variantFormat: String = activeVariant.format): Int =
        if (isMoeExpertStreamed(variantFormat)) DEFAULT_MOE_CACHE_MB else 0
}

private val MOE_MODEL_PATTERNS = listOf(
    Regex("""(?i)(?:^|[^a-z0-9])a\d+(?:\.\d+)?b(?:$|[^a-z0-9])"""),
    Regex("""(?i)(?:^|[^a-z0-9])\d+x\d+(?:\.\d+)?b(?:$|[^a-z0-9])"""),
    Regex("""(?i)(?:^|[^a-z0-9])\d+(?:\.\d+)?b[-_ ]\d+e(?:$|[^a-z0-9])"""),
    Regex("""(?i)(?:^|[^a-z0-9])(?:moe|mixtral|mixture[- ]of[- ]experts)(?:$|[^a-z0-9])"""),
)

/**
 * Details card for a weight that is on the phone and not in model_catalog.json.
 * [fileJson] is the `MODEL_FILE` extra: name, modality, tier, sizeBytes, format, contextWindow, modalitiesCsv.
 * Returns null when there is no id and no name to show.
 */
fun installedFileCard(id: String?, fileJson: String?, sha: String?): CatalogModel? {
    val o = fileJson?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }
    val name = o?.optString("name").orEmpty().trim()
    val resolvedId = id?.trim().orEmpty().ifBlank { name }
    if (resolvedId.isBlank() && name.isBlank()) return null
    val sizeBytes = o?.optLong("sizeBytes") ?: 0L
    val sizeText = installedSizeText(sizeBytes)
    val digest = org.bindx.runtime.common.ModelFileIdentity.normalizeAll(sha).firstOrNull().orEmpty()
    val contextWindow = o?.optInt("contextWindow") ?: 0
    val downloadUrl = o?.optString("downloadUrl").orEmpty().trim()
    val hfRepo = o?.optString("hfRepo").orEmpty().trim().trim('/').ifBlank {
        org.bindx.runtime.common.ModelFileIdentity.repoFromDownloadUrl(downloadUrl)
    }
    val sourceFileName = o?.optString("fileName").orEmpty().substringAfterLast('/').trim()
    val variant = ModelVariant(
        quant = "Installed",
        format = o?.optString("format").orEmpty().trim(),
        sizeText = sizeText,
        sizeBytes = sizeBytes,
        isDefault = true,
        sha256 = digest,
    )
    return CatalogModel(
        id = resolvedId.ifBlank { name },
        name = name.ifBlank { resolvedId },
        modalityCode = o?.optString("modality").orEmpty().trim(),
        tier = o?.optString("tier").orEmpty().trim(),
        sizeText = sizeText.ifBlank { "N/A" },
        description = "Installed on this phone.",
        downloadUrl = downloadUrl,
        verifiedContext = contextWindow.takeIf { it > 0 } ?: 2048,
        author = hfRepo.substringBefore('/', ""),
        hfRepo = hfRepo,
        modalitiesCsv = o?.optString("modalitiesCsv").orEmpty().trim(),
        variants = listOf(variant),
        sha256 = digest,
        sourceFileName = sourceFileName,
    )
}

private fun installedSizeText(bytes: Long): String {
    if (bytes <= 0L) return ""
    val gib = bytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
    if (gib >= 1.0) return String.format(java.util.Locale.US, "%.1f GB", gib)
    val mib = bytes.toDouble() / (1024.0 * 1024.0)
    if (mib >= 1.0) return String.format(java.util.Locale.US, "%.0f MB", mib)
    return String.format(java.util.Locale.US, "%.0f KB", bytes.toDouble() / 1024.0)
}
