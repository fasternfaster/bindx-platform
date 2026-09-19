package org.bindx.runtime.engine.archive

import android.content.Context
import android.util.Log
import com.geniex.sdk.LlmWrapper
import com.geniex.sdk.bean.ComputeUnitValue
import com.geniex.sdk.bean.GenerationConfig
import com.geniex.sdk.bean.LlmCreateInput
import com.geniex.sdk.bean.LlmStreamResult
import com.geniex.sdk.bean.ModelConfig
import com.geniex.sdk.bean.RuntimeIdValue
import com.geniex.sdk.bean.SamplerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.bindx.runtime.engine.EngineConfig
import org.bindx.runtime.engine.HardwareAssetMatrix
import org.bindx.runtime.engine.InferenceEngine
import org.bindx.runtime.engine.InferenceException
import org.bindx.runtime.engine.TokenListener
import org.bindx.runtime.storage.SafModelLoader
import java.io.File

/**
 * Archived legacy experiment for raw Qualcomm GenieX / QAIRT execution.
 * Moved out of active compilation path to archive/experiments/geniex/.
 */
class GenieXEngine(private val context: Context) : InferenceEngine {

    companion object {
        private const val TAG = "GenieXEngine"

        @Volatile
        private var librariesLoaded = false

        fun ensureLibrariesLoaded(context: Context) {
            if (librariesLoaded) return
            synchronized(this) {
                if (librariesLoaded) return

                val nativeDir = context.applicationInfo.nativeLibraryDir
                val pluginsBaseDir = File(context.filesDir, "geniex_plugins")
                val qairtSubdir = File(pluginsBaseDir, "qairt")

                // 1. Set environment variables FIRST
                try {
                    android.system.Os.setenv("GENIEX_PLUGIN_PATH", pluginsBaseDir.absolutePath, true)
                    android.system.Os.setenv("ADSP_LIBRARY_PATH", "$nativeDir;/vendor/lib/rfsa/adsp;/system/lib/rfsa/adsp", true)
                    Log.i(TAG, "Configured GENIEX_PLUGIN_PATH: ${pluginsBaseDir.absolutePath}")
                } catch (t: Throwable) {
                    Log.w(TAG, "Failed to set environment variables: ${t.message}")
                }

                // 2. Wipe stale symlinks and scaffold plugin directory + QNN/DSP dependencies
                try {
                    pluginsBaseDir.deleteRecursively()
                    qairtSubdir.mkdirs()

                    val sourceSo = File(nativeDir, "libgeniex_plugin_qairt.so")
                    val targetSo = File(qairtSubdir, "libgeniex_plugin.so")

                    if (sourceSo.exists()) {
                        try {
                            android.system.Os.symlink(sourceSo.absolutePath, targetSo.absolutePath)
                        } catch (t: Throwable) {
                            sourceSo.copyTo(targetSo, overwrite = true)
                        }
                    }

                    // Symlink ALL native shared libraries (libQnnSystem.so, libQnnHtp.so, skels, stubs)
                    // into pluginsBaseDir so QNN's system loader and FastRPC find them immediately
                    File(nativeDir).listFiles()?.forEach { file ->
                        if (file.isFile && file.name.endsWith(".so")) {
                            val dest = File(pluginsBaseDir, file.name)
                            if (!dest.exists()) {
                                try {
                                    android.system.Os.symlink(file.absolutePath, dest.absolutePath)
                                } catch (t: Throwable) {
                                    file.copyTo(dest, overwrite = true)
                                }
                            }
                        }
                    }
                    Log.i(TAG, "Scaffolded canonical plugin and all native runtime libraries into ${pluginsBaseDir.absolutePath}")
                } catch (t: Throwable) {
                    Log.w(TAG, "Failed to scaffold plugin directory: ${t.message}")
                }

                // 3. Preload native libraries in dependency order
                val libs = listOf(
                    "geniex_core",
                    "QnnSystem",
                    "QnnHtp",
                    "geniex_plugin_qairt",
                    "geniex",
                    "npu_jni"
                )
                for (lib in libs) {
                    try {
                        System.loadLibrary(lib)
                        Log.i(TAG, "Successfully loaded native library: lib$lib.so")
                    } catch (t: Throwable) {
                        Log.w(TAG, "Library lib$lib.so note: ${t.message}")
                    }
                }
                librariesLoaded = true
            }
        }
    }

    init {
        ensureLibrariesLoaded(context)
    }

    private var activeWrapper: LlmWrapper? = null
    private var activeModelDir: File? = null

    fun isAvailable(): Boolean {
        return HardwareAssetMatrix.isSnapdragonFlagship()
    }

    override fun loadModel(fd: Int, fileSize: Long, params: EngineConfig): Boolean {
        ensureLibrariesLoaded(context)
        unload()

        val rawUri = params.modelUri ?: run {
            Log.e(TAG, "GenieXEngine loadModel requires modelUri")
            throw InferenceException("GenieXEngine requires modelUri to locate model bundle directory.")
        }

        val decodedPath = SafModelLoader.decodeUri(rawUri.removePrefix("file://"))
        var candidateDir = File(decodedPath)

        // If fileUriString points to genie_config.json or a shard file inside the bundle dir
        if (candidateDir.isFile) {
            candidateDir = candidateDir.parentFile ?: candidateDir
        }

        // Check well-known locations if directory doesn't exist
        if (!candidateDir.exists()) {
            val fallbackAppDir = File(context.getExternalFilesDir(null), "models/qwen3_4b")
            val fallbackSdcardDir = File("/sdcard/Android/data/org.bindx.runtime/files/models/qwen3_4b")
            val fallbackDocDir = File("/sdcard/Documents/LLM Models/qwen3_4b-geniex_qairt-w4a16-qualcomm_snapdragon_8_elite")

            candidateDir = when {
                fallbackAppDir.exists() -> fallbackAppDir
                fallbackSdcardDir.exists() -> fallbackSdcardDir
                fallbackDocDir.exists() -> fallbackDocDir
                else -> candidateDir
            }
        }

        val configFile = File(candidateDir, "genie_config.json")
        if (!configFile.exists()) {
            val err = "GenieXEngine: genie_config.json not found in directory: ${candidateDir.absolutePath}"
            Log.e(TAG, err)
            throw InferenceException(err)
        }

        val tokenizerFile = File(candidateDir, "tokenizer.json")
        val tokenizerPath = if (tokenizerFile.exists()) tokenizerFile.absolutePath else ""

        val modelName = candidateDir.name.ifBlank { "geniex_model" }
        Log.i(TAG, "Loading GenieX model bundle from: ${candidateDir.absolutePath} (name=$modelName, tokenizer=$tokenizerPath)")

        try {
            val modelConfig = ModelConfig().apply {
                // QAIRT / Hexagon NPU context size is compiled into the binary shards & genie_config.json
                nCtx = 0
                nThreads = if (params.threadCount > 0) params.threadCount else 3
            }

            val input = LlmCreateInput(
                model_name = modelName,
                model_path = configFile.absolutePath,
                tokenizer_path = tokenizerPath,
                config = modelConfig,
                runtime_id = RuntimeIdValue.QAIRT.value,
                compute_unit = ComputeUnitValue.NPU.value
            )

            val buildResult = runBlocking(Dispatchers.IO) {
                LlmWrapper.builder()
                    .llmCreateInput(input)
                    .build()
            }

            if (buildResult.isSuccess) {
                activeWrapper = buildResult.getOrNull()
                activeModelDir = candidateDir
                Log.i(TAG, "GenieX model successfully loaded onto Snapdragon Hexagon NPU!")
                return true
            } else {
                val err = "Failed to instantiate GenieX LlmWrapper: ${buildResult.exceptionOrNull()?.message}"
                Log.e(TAG, err, buildResult.exceptionOrNull())
                throw InferenceException(err, buildResult.exceptionOrNull())
            }
        } catch (e: InferenceException) {
            throw e
        } catch (e: Exception) {
            val err = "GenieXEngine model initialization failed: ${e.message}"
            Log.e(TAG, err, e)
            throw InferenceException(err, e)
        }
    }

    override fun streamInference(prompt: String, callback: TokenListener) {
        val wrapper = activeWrapper ?: run {
            Log.e(TAG, "Cannot stream inference: activeWrapper is null")
            throw InferenceException("GenieXEngine is not ready: no model resident.")
        }

        val genConfig = GenerationConfig().apply {
            maxTokens = 512
            samplerConfig = SamplerConfig().apply {
                temperature = 0.7f
                topP = 0.95f
                topK = 40
            }
        }

        try {
            runBlocking(Dispatchers.IO) {
                wrapper.generateStreamFlow(prompt, genConfig).collect { result ->
                    when (result) {
                        is LlmStreamResult.Token -> {
                            val keepGoing = callback.onToken(result.text)
                            if (!keepGoing) {
                                wrapper.stopStream()
                            }
                        }
                        is LlmStreamResult.Completed -> {
                            Log.i(TAG, "GenieX generation completed. Profile: ${result.profile}")
                        }
                        is LlmStreamResult.Error -> {
                            Log.e(TAG, "GenieX generation error: ${result.throwable.message}", result.throwable)
                            throw InferenceException("GenieX generation error: ${result.throwable.message}", result.throwable)
                        }
                    }
                }
            }
        } catch (e: InferenceException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Exception during GenieX stream inference: ${e.message}", e)
            throw InferenceException("GenieX streaming failed: ${e.message}", e)
        }
    }

    override fun unload() {
        try {
            activeWrapper?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Error closing GenieX wrapper: ${e.message}")
        }
        activeWrapper = null
        activeModelDir = null
    }

    override fun isReady(): Boolean {
        return activeWrapper != null
    }
}
