package org.bindx.runtime.engine

interface InferenceEngine {
    fun loadModel(fd: Int, fileSize: Long, params: EngineConfig): Boolean
    fun streamInference(prompt: String, callback: TokenListener)
    fun unload()
    fun isReady(): Boolean
}

enum class ModelFormat {
    AUTO,
    GGUF,
    QNN_SERIALIZED_BIN,
    GENIE_BUNDLE,
    LITERT_BUNDLE
}

class InferenceException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

data class EngineConfig(
    val contextLength: Int = 2048,
    val threadCount: Int = 4,
    val temperature: Float = 0.7f,
    val topP: Float = 0.9f,
    val topK: Int = 40,
    val modelFormat: ModelFormat = ModelFormat.AUTO,
    val modelUri: String? = null
)

fun interface TokenListener {
    fun onToken(token: String): Boolean // Return false to cancel generation
}
