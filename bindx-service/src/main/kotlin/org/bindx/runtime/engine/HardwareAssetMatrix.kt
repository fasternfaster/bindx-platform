package org.bindx.runtime.engine

import android.os.Build

enum class OptimizationTier {
    FULLY_ACCELERATED,    // Tier 1: .serialized.bin on Hexagon HTP NPU
    SUB_OPTIMAL_FALLBACK, // Tier 2: .gguf on NPU-capable device
    PLATFORM_NATIVE       // Tier 3: .gguf on Tensor/MediaTek/Exynos/standard SoC
}

data class OptimizationReport(
    val tier: OptimizationTier,
    val badge: String,
    val userMessage: String,
    val isNpuCapable: Boolean,
    val hasSidecar: Boolean,
    val sidecarWarning: String? = null
) {
    /**
     * Compact label used for display in inspector and AIDL onRoutingDecided.
     */
    fun formatRouteLabel(modelName: String): String {
        return "$modelName ($badge)"
    }
}

object HardwareAssetMatrix {
    private val SNAPDRAGON_FLAGSHIP_REGEX = Regex(".*(SM8550|SM8650|SM8750).*", RegexOption.IGNORE_CASE)

    fun isSnapdragonFlagship(socModel: String = getSocModel()): Boolean {
        return socModel.matches(SNAPDRAGON_FLAGSHIP_REGEX)
    }

    fun getSocModel(): String {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MODEL.uppercase()
        } else {
            Build.HARDWARE.uppercase()
        }
    }

    fun evaluate(
        modelUriOrPath: String,
        hasSidecar: Boolean = true,
        socModel: String = getSocModel(),
        isQnnActive: Boolean? = null,
        modality: String? = null
    ): OptimizationReport {
        val isFlagshipSnapdragon = isSnapdragonFlagship(socModel)
        val clean = org.bindx.runtime.storage.SafModelLoader.decodeUri(
            modelUriOrPath.substringBefore('?').substringBefore('#')
        )
        val isNonLlm = modality.equals("STT", ignoreCase = true) ||
                modality.equals("TTS", ignoreCase = true) ||
                clean.contains("whisper", ignoreCase = true) ||
                clean.contains("piper", ignoreCase = true)

        val isGenieOrNpuBundle = clean.endsWith("genie_config.json", ignoreCase = true) ||
                clean.contains("geniex", ignoreCase = true) ||
                clean.contains("qairt", ignoreCase = true) ||
                clean.contains("qwen3_4b", ignoreCase = true)

        val isSerializedBin = !isNonLlm && (
            clean.endsWith(".bin", ignoreCase = true) ||
            clean.endsWith(".serialized.bin", ignoreCase = true) ||
            isGenieOrNpuBundle
        )

        val tier = when {
            isNonLlm -> OptimizationTier.PLATFORM_NATIVE
            isFlagshipSnapdragon && isSerializedBin && isQnnActive != false -> OptimizationTier.FULLY_ACCELERATED
            isFlagshipSnapdragon && isSerializedBin && isQnnActive == false -> OptimizationTier.SUB_OPTIMAL_FALLBACK
            isFlagshipSnapdragon && !isSerializedBin -> OptimizationTier.SUB_OPTIMAL_FALLBACK
            else -> OptimizationTier.PLATFORM_NATIVE
        }

        val badge = when (tier) {
            OptimizationTier.FULLY_ACCELERATED -> "🟢 NPU (HTP)"
            OptimizationTier.SUB_OPTIMAL_FALLBACK -> "🟡 CPU Fallback"
            OptimizationTier.PLATFORM_NATIVE -> "🟢 CPU (KleidiAI)"
        }

        val userMessage = when (tier) {
            OptimizationTier.FULLY_ACCELERATED ->
                "Hardware Accelerated: Executing full graph on Qualcomm Hexagon NPU."
            OptimizationTier.SUB_OPTIMAL_FALLBACK ->
                "Compatibility Mode: Your device supports NPU acceleration, but this model is GGUF format. Running on CPU cores."
            OptimizationTier.PLATFORM_NATIVE ->
                "Platform Optimized: Running on CPU with Arm KleidiAI / NEON vectorization."
        }

        val sidecarWarning = if (!hasSidecar) {
            "Unmanaged Asset: Missing metadata sidecar. Operating on inferred parameters (2048 ctx, defaults)."
        } else null

        return OptimizationReport(
            tier = tier,
            badge = badge,
            userMessage = userMessage,
            isNpuCapable = isFlagshipSnapdragon,
            hasSidecar = hasSidecar,
            sidecarWarning = sidecarWarning
        )
    }
}
