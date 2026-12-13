package org.bindx.runtime.engine

interface InferenceEngine {
    fun loadModel(
        fd: Int,
        fileSize: Long,
        params: EngineConfig,
    ): Boolean

    fun streamInference(
        prompt: String,
        callback: TokenListener,
    )

    fun unload()

    fun isReady(): Boolean
}

enum class ModelFormat {
    AUTO,
    GGUF,
    QNN_SERIALIZED_BIN,
    GENIE_BUNDLE,
    LITERT_BUNDLE,
    TENSORFOLD,
}

enum class AccelerationPreference {
    AUTO, // Default cascade: inspect model for AOT NPU -> GPU -> CPU
    PREFER_NPU, // Attempt Hexagon NPU first; fall back to GPU -> CPU if unsupported
    PREFER_GPU, // Attempt Adreno OpenCL/WebGPU directly; fall back to CPU
    CPU_ONLY, // Force CPU execution directly (bypasses all accelerators)
}

open class InferenceException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

data class EngineConfig(
    val contextLength: Int = 2048,
    val threadCount: Int = 4,
    val temperature: Float = 0.7f,
    val topP: Float = 0.9f,
    val topK: Int = 40,
    val modelFormat: ModelFormat = ModelFormat.AUTO,
    val modelUri: String? = null,
    val accelerationPreference: AccelerationPreference = AccelerationPreference.AUTO,
    val visionAccelerationPreference: AccelerationPreference = AccelerationPreference.AUTO,
    /** Sibling mmproj GGUF. Null leaves the text load unchanged. */
    val projectorUri: String? = null,
    val maxThoughtTokens: Int = -1,
    /** Paired Gemma 4 MTP draft GGUF. Null leaves the text load unchanged. */
    val draftUri: String? = null,
)

fun interface TokenListener {
    fun onToken(token: String): Boolean // Return false to cancel generation
}

/**
 * Mid-loop diffusion progress (IMG-01.2.1).
 * [previewRgba] is 512×512×4 ARGB_8888 when a preview was decoded this step; null for progress-only.
 * Return false to abort generation.
 */
fun interface DiffusionProgressListener {
    fun onProgress(
        step: Int,
        totalSteps: Int,
        previewRgba: ByteArray?,
    ): Boolean
}
