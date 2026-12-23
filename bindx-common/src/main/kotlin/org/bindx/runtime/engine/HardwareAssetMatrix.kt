package org.bindx.runtime.engine

import android.os.Build
import org.bindx.runtime.common.UriUtils

enum class OptimizationTier {
    FULLY_ACCELERATED, // Tier 1: .serialized.bin on Hexagon HTP NPU, or .litertlm on NPU/GPU
    SUB_OPTIMAL_FALLBACK, // Tier 2: .gguf on NPU-capable device, or failed accelerator fallback
    PLATFORM_NATIVE, // Tier 3: .gguf on Tensor/MediaTek/Exynos/standard SoC
}

/** Pre-download SoC recommendation for a catalog model (`AST-05.6`). */
data class SocModelRecommendation(
    val badge: String,
    val detail: String,
    val isNpuRecommended: Boolean,
)

data class OptimizationReport(
    val tier: OptimizationTier,
    val badge: String,
    val userMessage: String,
    val isNpuCapable: Boolean,
    val hasSidecar: Boolean,
    val sidecarWarning: String? = null,
) {
    /**
     * Compact label used for display in inspector and AIDL onRoutingDecided.
     */
    fun formatRouteLabel(modelName: String): String = "$modelName ($badge)"
}

object HardwareAssetMatrix {
    private val SNAPDRAGON_FLAGSHIP_REGEX = Regex(".*(SM8550|SM8650|SM8750).*", RegexOption.IGNORE_CASE)
    private val QUALCOMM_SM_PATTERN = Regex("\\b(SM[0-9]{4})[A-Z0-9-]*\\b", RegexOption.IGNORE_CASE)

    /** Image modalities whose graphs run dedicated on the Hexagon NPU (no CPU/GPU path). */
    private val NPU_DEDICATED_IMAGE_MODALITIES = listOf("TEXT_TO_IMAGE", "IMAGE_GENERATION", "IMAGE_DIFFUSION", "IMAGE_EDIT")

    const val NPU_ONLY_IMAGE_BADGE = "🟢 NPU-only (HTP)"
    const val NPU_ONLY_IMAGE_MESSAGE =
        "NPU-only: Diffusion graph runs dedicated on the Qualcomm Hexagon NPU. CPU and GPU are not applicable."

    /**
     * Resolves raw chipset strings, Qualcomm codenames, or board properties to canonical SoC IDs (`AST-05.6`).
     * e.g., "sun" -> "SM8750", "pineapple" -> "SM8650", "kalama" -> "SM8550", "QUALCOMM SM8750-AB" -> "SM8750".
     */
    fun canonicalSocModel(raw: String): String {
        val trimmed = raw.trim().uppercase()
        if (trimmed.isEmpty()) return ""
        return when {
            trimmed.contains("SM8750") || trimmed.contains("SUN") -> "SM8750"

            trimmed.contains("SM8650") || trimmed.contains("PINEAPPLE") -> "SM8650"

            trimmed.contains("SM8550") || trimmed.contains("KALAMA") -> "SM8550"

            trimmed.contains("SM8450") || trimmed.contains("TARO") -> "SM8450"

            trimmed.contains("SM8350") || trimmed.contains("LAHAINA") -> "SM8350"

            trimmed.contains("SM8250") || trimmed.contains("KONA") -> "SM8250"

            trimmed.contains("SC8380XP") -> "SC8380XP"

            trimmed.contains("TENSOR G4") -> "TENSOR_G4"

            trimmed.contains("TENSOR G3") -> "TENSOR_G3"

            trimmed.contains("DIMENSITY 9300") -> "DIMENSITY_9300"

            trimmed.contains("EXYNOS 2400") -> "EXYNOS_2400"

            else -> {
                val smMatch = QUALCOMM_SM_PATTERN.find(trimmed)
                smMatch?.groupValues?.get(1)?.uppercase() ?: trimmed
            }
        }
    }

    /**
     * Human-readable display label for detected hardware SoC (`AST-05.6`).
     */
    fun getSocDisplayName(soc: String = getSocModel()): String {
        val canonical = canonicalSocModel(soc)
        return when (canonical) {
            "SM8750" -> "Snapdragon 8 Elite (SM8750)"
            "SM8650" -> "Snapdragon 8 Gen 3 (SM8650)"
            "SM8550" -> "Snapdragon 8 Gen 2 (SM8550)"
            "SM8450" -> "Snapdragon 8 Gen 1 (SM8450)"
            "SM8350" -> "Snapdragon 888 (SM8350)"
            "SM8250" -> "Snapdragon 865 (SM8250)"
            "SC8380XP" -> "Snapdragon X Elite"
            "TENSOR_G4" -> "Google Tensor G4"
            "TENSOR_G3" -> "Google Tensor G3"
            "DIMENSITY_9300" -> "MediaTek Dimensity 9300"
            "EXYNOS_2400" -> "Samsung Exynos 2400"
            else -> soc.ifBlank { "Standard Device" }
        }
    }

    /**
     * Verifies if a model compiled for [targetSoc] can execute on [deviceSoc] (`AST-05.6`).
     * Models without a specific targetSoc (`null` or blank) are universal across platforms.
     */
    fun isSocCompatible(targetSoc: String?, deviceSoc: String = getSocModel()): Boolean {
        if (targetSoc.isNullOrBlank()) return true
        val targetCanonical = canonicalSocModel(targetSoc)
        val deviceCanonical = canonicalSocModel(deviceSoc)
        return targetCanonical.equals(deviceCanonical, ignoreCase = true)
    }

    fun isSnapdragonFlagship(socModel: String = getSocModel()): Boolean = canonicalSocModel(socModel).matches(SNAPDRAGON_FLAGSHIP_REGEX)

    fun getSocModel(): String {
        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MODEL.orEmpty()
        } else {
            ""
        }
        val candidate = soc.ifBlank {
            getSystemProp("ro.soc.model")
                .ifBlank { getSystemProp("ro.board.platform") }
                .ifBlank { getSystemProp("ro.hardware.chipname") }
                .ifBlank { Build.HARDWARE.orEmpty() }
                .ifBlank { Build.BOARD.orEmpty() }
        }
        return canonicalSocModel(candidate)
    }

    private fun getSystemProp(key: String): String = runCatching {
        val clazz = Class.forName("android.os.SystemProperties")
        val getMethod = clazz.getMethod("get", String::class.java)
        (getMethod.invoke(null, key) as? String).orEmpty().trim()
    }.getOrDefault("")

    /**
     * Pre-download chipset recommendation (`AST-05.6`):
     * Recommends `.serialized.bin` / LiteRT NPU for Qualcomm Hexagon flagship targets, and GGUF/CPU for unaccelerated SoCs.
     */
    fun preDownloadRecommendation(
        downloadUrlOrPath: String,
        modality: String? = null,
        socModel: String = getSocModel(),
    ): SocModelRecommendation {
        val npuCapable = isSnapdragonFlagship(socModel)
        val clean = downloadUrlOrPath.lowercase().substringBefore('?').substringBefore('#')
        val mod = modality?.trim()?.uppercase().orEmpty()
        val isLiteRt = clean.endsWith(".litertlm") || clean.endsWith(".tflite")
        val isSerializedBin = clean.endsWith(".serialized.bin") ||
            clean.endsWith("genie_config.json") ||
            clean.contains("geniex") ||
            clean.contains("qairt")
        val isNpuAsset = isLiteRt || isSerializedBin
        val isLlmOrVision = mod.isEmpty() || mod in setOf("TEXT_LLM", "TEXT", "LLM", "VISION", "MULTIMODAL")

        return when {
            npuCapable && isNpuAsset -> SocModelRecommendation(
                badge = "⚡ Hexagon NPU Ready ($socModel)",
                detail = "Recommended for $socModel: runs on Qualcomm Hexagon NPU via LiteRT / QNN.",
                isNpuRecommended = true,
            )

            npuCapable && isLlmOrVision -> SocModelRecommendation(
                badge = "🟢 GGUF GPU / CPU ($socModel)",
                detail = "Runs on $socModel via Adreno GPU (OpenCL) or KleidiAI CPU; .litertlm / .serialized.bin NPU builds are also supported on this SoC.",
                isNpuRecommended = false,
            )

            npuCapable -> SocModelRecommendation(
                badge = "🟢 On-Device Ready ($socModel)",
                detail = "Optimized for $socModel on-device execution.",
                isNpuRecommended = false,
            )

            !npuCapable && isNpuAsset -> SocModelRecommendation(
                badge = "🟡 NPU Target (GGUF/CPU recommended)",
                detail = "Detected SoC (${socModel.ifBlank { "Standard" }}) has no Hexagon HTP profile; prefer GGUF/CPU models.",
                isNpuRecommended = false,
            )

            else -> SocModelRecommendation(
                badge = "🟢 Recommended for CPU (KleidiAI / NEON)",
                detail = "Recommended GGUF / ONNX / GGML format for ${socModel.ifBlank { "this device" }} CPU execution.",
                isNpuRecommended = false,
            )
        }
    }

    fun evaluate(
        modelUriOrPath: String,
        hasSidecar: Boolean = true,
        socModel: String = getSocModel(),
        isQnnActive: Boolean? = null,
        modality: String? = null,
        activeBackend: String? = null,
        preference: AccelerationPreference? = null,
    ): OptimizationReport {
        val isFlagshipSnapdragon = isSnapdragonFlagship(socModel)
        val clean =
            UriUtils.decodeUri(
                modelUriOrPath.substringBefore('?').substringBefore('#'),
            )
        // IMG-01.2.2.1: diffusion graphs are NPU-dedicated (CPU/GPU not applicable).
        val isNpuDedicatedImage =
            modality != null && NPU_DEDICATED_IMAGE_MODALITIES.any { modality.equals(it, ignoreCase = true) }
        val isNonLlm =
            modality.equals("STT", ignoreCase = true) ||
                modality.equals("TTS", ignoreCase = true) ||
                modality.equals("TEXT_TO_IMAGE", ignoreCase = true) ||
                (modality != null && !modality.equals("TEXT_LLM", ignoreCase = true) && !modality.equals("VISION", ignoreCase = true))

        val cleanLeaf = clean.substringAfterLast('/').substringAfterLast('\\')
        val isTensorFold =
            !isNonLlm && (
                activeBackend?.contains("TensorFold", ignoreCase = true) == true ||
                    cleanLeaf.equals("config.json", ignoreCase = true)
                )

        val isLiteRtBundle =
            !isNonLlm && (
                clean.endsWith(".litertlm", ignoreCase = true) ||
                    clean.endsWith(".tflite", ignoreCase = true)
                )

        val isGenieOrNpuBundle =
            clean.endsWith("genie_config.json", ignoreCase = true) ||
                clean.contains("geniex", ignoreCase = true) ||
                clean.contains("qairt", ignoreCase = true)

        val isSerializedBin =
            !isNonLlm && (
                clean.endsWith(".bin", ignoreCase = true) ||
                    clean.endsWith(".serialized.bin", ignoreCase = true) ||
                    isGenieOrNpuBundle
                )

        val isNpuModel = isSerializedBin || isLiteRtBundle
        val isGpuActive = activeBackend?.contains("GPU", ignoreCase = true) == true
        val isNpuActive =
            activeBackend?.contains("NPU", ignoreCase = true) == true ||
                activeBackend?.contains("HTP", ignoreCase = true) == true
        val isExplicitCpu =
            activeBackend?.equals("CPU", ignoreCase = true) == true ||
                activeBackend?.contains("CPU Fallback", ignoreCase = true) == true
        // ENG-16.1: intentional CPU_ONLY is chosen path, not cascade Fallback.
        val cpuChosen = preference == AccelerationPreference.CPU_ONLY
        // A GGUF on the CPU is a fallback only when an accelerator was asked for AND the runtime reports the
        // model actually landed on the CPU (or a GPU load failed over to CPU). AUTO routes GGUF to the CPU on
        // purpose (Sprint 23: LFM3 read "CPU Fallback" on AUTO). A preference alone is not evidence: the tuning
        // sheet has no live backend, so PREFER_GPU there warned for Gemma 4 GGUF running on the Adreno GPU.
        val acceleratorRequested =
            preference == AccelerationPreference.PREFER_GPU || preference == AccelerationPreference.PREFER_NPU
        val ggufAcceleratorMissed =
            activeBackend?.contains("CPU Fallback", ignoreCase = true) == true ||
                (acceleratorRequested && isExplicitCpu)

        val tier =
            when {
                isNpuDedicatedImage -> OptimizationTier.FULLY_ACCELERATED

                isTensorFold -> OptimizationTier.FULLY_ACCELERATED

                isNonLlm -> OptimizationTier.PLATFORM_NATIVE

                cpuChosen -> OptimizationTier.PLATFORM_NATIVE

                // GGUF (llama.cpp OpenCL) on the Adreno GPU is accelerated, not a CPU fallback.
                !isNpuModel && isGpuActive -> OptimizationTier.FULLY_ACCELERATED

                // GGUF (dedicated LFM3-HTP or llama.cpp ggml-hexagon) on Hexagon NPU is accelerated.
                !isNpuModel && isNpuActive -> OptimizationTier.FULLY_ACCELERATED

                isFlagshipSnapdragon && isNpuModel && isGpuActive -> OptimizationTier.FULLY_ACCELERATED

                isFlagshipSnapdragon && isNpuModel && isExplicitCpu -> OptimizationTier.SUB_OPTIMAL_FALLBACK

                isFlagshipSnapdragon && isNpuModel && isQnnActive != false -> OptimizationTier.FULLY_ACCELERATED

                isFlagshipSnapdragon && isNpuModel && isQnnActive == false -> OptimizationTier.SUB_OPTIMAL_FALLBACK

                isFlagshipSnapdragon && !isNpuModel && ggufAcceleratorMissed -> OptimizationTier.SUB_OPTIMAL_FALLBACK

                else -> OptimizationTier.PLATFORM_NATIVE
            }

        val badge =
            when (tier) {
                OptimizationTier.FULLY_ACCELERATED -> {
                    when {
                        isNpuDedicatedImage -> NPU_ONLY_IMAGE_BADGE
                        isTensorFold -> "🟢 TensorFold Vulkan"
                        isGpuActive && !isNpuModel -> "🟢 GPU (OpenCL)"
                        isGpuActive -> "🟢 GPU (LiteRT)"
                        isLiteRtBundle -> "🟢 NPU (LiteRT)"
                        else -> "🟢 NPU (HTP)"
                    }
                }

                OptimizationTier.SUB_OPTIMAL_FALLBACK -> {
                    "🟡 CPU Fallback"
                }

                OptimizationTier.PLATFORM_NATIVE -> {
                    if (cpuChosen) {
                        "🟢 CPU"
                    } else {
                        "🟢 CPU (KleidiAI)"
                    }
                }
            }

        val userMessage =
            when (tier) {
                OptimizationTier.FULLY_ACCELERATED -> {
                    when {
                        isNpuDedicatedImage -> NPU_ONLY_IMAGE_MESSAGE
                        isGpuActive && !isNpuModel -> "Hardware Accelerated: Executing on Qualcomm Adreno GPU via llama.cpp OpenCL."
                        isGpuActive -> "Hardware Accelerated: Executing on Qualcomm Adreno GPU via LiteRT-LM OpenCL."
                        isLiteRtBundle -> "Hardware Accelerated: Executing on Qualcomm Hexagon NPU via LiteRT-LM."
                        else -> "Hardware Accelerated: Executing full graph on Qualcomm Hexagon NPU."
                    }
                }

                OptimizationTier.SUB_OPTIMAL_FALLBACK -> {
                    if (isNpuModel) {
                        "Compatibility Mode: Your device supports NPU/GPU acceleration, but this model is running in CPU fallback mode."
                    } else {
                        "Compatibility Mode: GPU or NPU acceleration was requested, but this GGUF model is running on CPU cores."
                    }
                }

                OptimizationTier.PLATFORM_NATIVE -> {
                    if (cpuChosen) {
                        "CPU selected: Executing on CPU as requested."
                    } else {
                        "Platform Optimized: Running on CPU with Arm KleidiAI / NEON vectorization."
                    }
                }
            }

        val sidecarWarning =
            if (!hasSidecar) {
                "Unmanaged Asset: Missing metadata sidecar. Operating on inferred parameters (2048 ctx, defaults)."
            } else {
                null
            }

        return OptimizationReport(
            tier = tier,
            badge = badge,
            userMessage = userMessage,
            isNpuCapable = isFlagshipSnapdragon,
            hasSidecar = hasSidecar,
            sidecarWarning = sidecarWarning,
        )
    }
}
