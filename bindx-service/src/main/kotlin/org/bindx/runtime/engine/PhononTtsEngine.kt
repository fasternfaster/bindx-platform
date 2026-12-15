package org.bindx.runtime.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtSession
import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.concurrent.ConcurrentHashMap
import org.bindx.runtime.audio.WavPcm
import org.bindx.runtime.storage.ManifestPackGrouper
import org.bindx.runtime.storage.SafPackAccessor
import org.json.JSONObject

/**
 * Phonon / Pocket-TTS Flow-Matching Neural Speech Synthesis Engine (TTS-06).
 *
 * Runs 100% offline inside :inference_worker over shared libonnxruntime.so (Route A).
 * Drives the neural Flow-Matching LM (flow_lm.onnx) and streaming neural vocoder (mimi_decoder.onnx)
 * to synthesize high-fidelity 24 kHz linear PCM speech directly on-device.
 */
class PhononTtsEngine(
    val context: Context,
    private val onnxEngine: OnnxEngine,
) {
    companion object {
        private const val TAG = "PhononTtsEngine"
        const val DEFAULT_SAMPLE_RATE = 24000
        const val NUM_CHANNELS = 1
        const val BITS_PER_SAMPLE = 16
        const val DEFAULT_INTEGRATION_STEPS = 4

        /**
         * Checks if the directory or modelId represents a Phonon model pack.
         */
        fun isPhononModel(modelId: String, modelUri: Uri?): Boolean {
            val dir = resolveModelDirectory(modelUri)
            if (dir != null && dir.isDirectory) {
                val manifest = File(dir, ManifestPackGrouper.MANIFEST_FILE)
                if (manifest.exists()) {
                    try {
                        val json = JSONObject(manifest.readText())
                        val engine = json.optString("engine")
                        if (engine.contains("PHONON", ignoreCase = true)) return true
                    } catch (_: Exception) {}
                }
                if (File(dir, "flow_lm.onnx").isFile && File(dir, "mimi_decoder.onnx").isFile) {
                    return true
                }
                return false
            }
            return modelId.contains("phonon", ignoreCase = true)
        }

        internal fun resolveModelDirectory(uri: Uri?): File? {
            if (uri == null) return null
            val rawUri = uri.toString()
            val path = uri.path
            if (!path.isNullOrBlank()) {
                val direct = File(path).let { if (it.isDirectory) it else it.parentFile }
                if (direct != null && direct.exists()) return direct
            }
            val canon = org.bindx.runtime.storage.ModelFolderUris.getCanonicalPath(rawUri)
            if (canon.isNotBlank()) {
                for (prefix in listOf("/sdcard", "/storage/emulated/0")) {
                    val candidate = File("$prefix/$canon").let { if (it.isDirectory) it else it.parentFile }
                    if (candidate != null && candidate.exists()) return candidate
                }
            }
            return if (!path.isNullOrBlank()) {
                val f = File(path)
                if (f.isDirectory) f else f.parentFile
            } else {
                null
            }
        }
    }

    data class EmbeddedVoice(
        val id: String,
        val name: String,
        val index: Int,
        val isDefault: Boolean = false,
    )

    data class ManifestConfig(
        val id: String,
        val displayName: String,
        val sampleRate: Int,
        val flowLmRelPath: String,
        val mimiDecoderRelPath: String,
        val tokenizerRelPath: String,
        val defaultVoiceRelPath: String?,
        val voicesDirRelPath: String?,
        val modelDir: File,
        val modelDirUri: Uri? = null,
        val eosThreshold: Float = 2.5f,
        val embeddedVoices: List<EmbeddedVoice> = emptyList(),
    )

    private data class TensorState(val shape: LongArray, val data: FloatArray)

    private val manifestCache = ConcurrentHashMap<String, ManifestConfig>()
    private val tokenizerCache = ConcurrentHashMap<String, PhononBpeTokenizer>()
    private val voicePromptCache = ConcurrentHashMap<String, FloatArray>()

    // Warm session state across chunks (TTS-06.2)
    private var warmVoiceKey: String? = null
    private var warmVoiceState: Map<String, TensorState>? = null

    init {
        Thread({
            EnglishG2P.initialize(context)
        }, "PhononG2P-Preload").start()
    }

    /**
     * Resets warm cache and latent continuity state (called on complete, cancel, or idle eviction).
     */
    fun resetWarmState() {
        warmVoiceKey = null
        warmVoiceState = null
        Log.i(TAG, "Phonon warm state reset.")
    }

    /**
     * Resolves the manifest configuration for a Phonon model directory.
     */
    fun getOrLoadManifest(modelDirUri: Uri?, modelId: String): ManifestConfig {
        manifestCache[modelId]?.let { return it }

        val accessor = SafPackAccessor.fromUri(context, modelDirUri)
        val manifestText = accessor.readText(ManifestPackGrouper.MANIFEST_FILE)
            ?: throw IllegalStateException("Phonon ${ManifestPackGrouper.MANIFEST_FILE} not found for URI: $modelDirUri")

        val json = JSONObject(manifestText)
        val entryPoints = json.optJSONObject("entry_points")
            ?: throw IllegalStateException("Phonon ${ManifestPackGrouper.MANIFEST_FILE} missing entry_points")

        val flowLmPath = entryPoints.optString("flow_lm", "flow_lm.onnx")
        val mimiPath = entryPoints.optString("mimi_decoder", "mimi_decoder.onnx")
        val tokenizerPath = entryPoints.optString("tokenizer", "tokenizer.json")
        val defaultVoicePath = entryPoints.optString("default_voice").takeIf { it.isNotBlank() }
        val voicesDirPath = json.optString("voices_dir").takeIf { it.isNotBlank() }
        val sampleRate = json.optInt("sample_rate", DEFAULT_SAMPLE_RATE)
        val displayName = json.optString("display_name", modelId)
        val eosThreshold = json.optDouble("eos_threshold", 2.5).toFloat()
        val embeddedVoices = parseEmbeddedVoices(json)

        val config = ManifestConfig(
            id = modelId,
            displayName = displayName,
            sampleRate = sampleRate,
            flowLmRelPath = flowLmPath,
            mimiDecoderRelPath = mimiPath,
            tokenizerRelPath = tokenizerPath,
            defaultVoiceRelPath = defaultVoicePath,
            voicesDirRelPath = voicesDirPath,
            modelDir = resolveDirectory(modelDirUri) ?: File(""),
            modelDirUri = modelDirUri,
            eosThreshold = eosThreshold,
            embeddedVoices = embeddedVoices,
        )
        manifestCache[modelId] = config
        return config
    }

    private fun packAccessor(config: ManifestConfig): SafPackAccessor {
        config.modelDirUri?.let { return SafPackAccessor.fromUri(context, it) }
        if (config.modelDir.path.isNotEmpty() && config.modelDir.isDirectory && config.modelDir.canRead()) {
            return SafPackAccessor.forDirectory(context, config.modelDir)
        }
        return SafPackAccessor.fromUri(context, null)
    }

    private fun loadOnnxSession(
        sessionKey: String,
        accessor: SafPackAccessor,
        relPath: String,
    ): OrtSession? {
        onnxEngine.getSession(sessionKey)?.let { return it }
        accessor.resolveReadableFile(relPath)?.let { file ->
            return onnxEngine.loadSessionFromPath(sessionKey, file.absolutePath)
        }
        val uri = accessor.resolveUri(relPath) ?: return null
        return onnxEngine.loadSessionFromUri(sessionKey, uri)
    }

    /**
     * Opens the flow LM and Mimi decoder sessions so the first spoken reply does not pay that cost.
     * Does not synthesize.
     */
    fun warmSessions(modelDirUri: Uri?, modelId: String) {
        val config = getOrLoadManifest(modelDirUri, modelId)
        val accessor = packAccessor(config)
        val flowSessionKey = "${config.id}_flow_lm"
        val mimiSessionKey = "${config.id}_mimi_decoder"
        val hasFlow = onnxEngine.isResident(flowSessionKey) || accessor.exists(config.flowLmRelPath)
        val hasMimi = onnxEngine.isResident(mimiSessionKey) || accessor.exists(config.mimiDecoderRelPath)
        if (!hasFlow || !hasMimi) {
            throw IllegalStateException("Phonon weights are missing for '$modelId'.")
        }
        val flow = loadOnnxSession(flowSessionKey, accessor, config.flowLmRelPath)
        val mimi = loadOnnxSession(mimiSessionKey, accessor, config.mimiDecoderRelPath)
        if (flow == null || mimi == null) {
            throw IllegalStateException("Phonon session did not load for '$modelId'.")
        }
    }

    /**
     * Lists available voice prompts for a Phonon model.
     */
    fun listAvailableVoices(modelDirUri: Uri?, modelId: String): List<String> {
        try {
            val config = getOrLoadManifest(modelDirUri, modelId)
            if (config.embeddedVoices.isNotEmpty()) {
                val defaults = config.embeddedVoices.filter { it.isDefault }.map { it.name }
                val others = config.embeddedVoices.filterNot { it.isDefault }.map { it.name }
                return defaults + others
            }
        } catch (_: Exception) {}
        val resolved = org.bindx.runtime.storage.ManifestPackGrouper.getOrResolveVoices(modelId, modelDirUri?.toString(), context)
        if (resolved.isNotEmpty()) return resolved
        return try {
            val config = getOrLoadManifest(modelDirUri, modelId)
            val voices = mutableListOf<String>()
            val voicesDir = if (config.voicesDirRelPath != null) {
                File(config.modelDir, config.voicesDirRelPath)
            } else {
                File(config.modelDir, "voices")
            }
            if (voicesDir.exists() && voicesDir.isDirectory) {
                voicesDir.listFiles()?.forEach { file ->
                    if (file.name.endsWith(".safetensors") || file.name.endsWith(".bin")) {
                        voices.add(file.nameWithoutExtension)
                    }
                }
            }
            if (voices.isEmpty() && config.defaultVoiceRelPath != null) {
                voices.add(File(config.defaultVoiceRelPath).nameWithoutExtension)
            }
            if (voices.isEmpty()) voices.add("default-voice")
            org.bindx.runtime.common.ui.VoiceNames.normalizeAndGroup(voices)
        } catch (_: Exception) {
            listOf("Default (US)")
        }
    }

    /**
     * Synthesizes text to a 24 kHz WAV file.
     */
    fun synthesizeToFile(
        text: String,
        modelDirUri: Uri?,
        modelId: String,
        voiceName: String? = null,
        steps: Int = DEFAULT_INTEGRATION_STEPS,
        isCancelled: (() -> Boolean)? = null,
    ): File {
        val config = getOrLoadManifest(modelDirUri, modelId)
        val pcm = synthesizePcm(text, config, voiceName, steps, isCancelled)
        if (isCancelled?.invoke() == true) {
            throw kotlinx.coroutines.CancellationException("Phonon synthesis cancelled")
        }
        val wavBytes = WavPcm.wrapPcmWithWavHeader(pcm, config.sampleRate, NUM_CHANNELS, BITS_PER_SAMPLE)

        val audioDir = File(context.cacheDir, "phonon_audio").apply { if (!exists()) mkdirs() }
        val outFile = File(audioDir, "phonon_${System.currentTimeMillis()}.wav")
        FileOutputStream(outFile).use { it.write(wavBytes) }
        Log.i(TAG, "Synthesized ${pcm.size} bytes PCM -> ${outFile.absolutePath} (${config.sampleRate} Hz)")
        return outFile
    }

    /**
     * Synthesizes text into 24 kHz linear PCM, optionally emitting chunks via [onPcmChunk].
     */
    fun synthesizePcm(
        text: String,
        config: ManifestConfig,
        voiceName: String? = null,
        steps: Int = DEFAULT_INTEGRATION_STEPS,
        isCancelled: (() -> Boolean)? = null,
        onPcmChunk: ((ByteArray) -> Unit)? = null,
    ): ByteArray {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ByteArray(0)

        // Chunk large texts to prevent quadratic scaling and hitting the 300-frame (~24s) ceiling
        val textChunks = org.bindx.runtime.common.audio.SpeechTextSanitizer.chunkTextForTts(trimmed, maxChars = 160)
        if (textChunks.size > 1) {
            Log.i(TAG, "Phonon streaming ${textChunks.size} chunks (${trimmed.length} chars)")
            // A listener already received each frame. Skip the concatenated copy so a long prompt
            // does not sit in memory until the last chunk finishes.
            if (onPcmChunk != null) {
                for (chunk in textChunks) {
                    if (isCancelled?.invoke() == true) break
                    synthesizePcm(chunk, config, voiceName, steps, isCancelled, onPcmChunk)
                }
                return ByteArray(0)
            }
            val totalBaos = ByteArrayOutputStream()
            for (chunk in textChunks) {
                if (isCancelled?.invoke() == true) break
                val chunkPcm = synthesizePcm(chunk, config, voiceName, steps, isCancelled, onPcmChunk)
                if (chunkPcm.isNotEmpty()) {
                    totalBaos.write(chunkPcm)
                }
            }
            return totalBaos.toByteArray()
        }

        val tokenizer = getOrLoadTokenizer(config)
        val cleanText = if (trimmed.isNotEmpty() && !trimmed.endsWith('.') && !trimmed.endsWith('!') && !trimmed.endsWith('?')) {
            "$trimmed."
        } else {
            trimmed
        }
        val tokenIds = tokenizer.encode(cleanText)
        if (tokenIds.isEmpty()) return ByteArray(0)

        val voicePrompt = if (config.embeddedVoices.isNotEmpty() && config.defaultVoiceRelPath == null) {
            FloatArray(0)
        } else {
            getOrLoadVoicePrompt(config, voiceName)
        }

        val accessor = packAccessor(config)
        val flowSessionKey = "${config.id}_flow_lm"
        val mimiSessionKey = "${config.id}_mimi_decoder"

        val hasFlow = onnxEngine.isResident(flowSessionKey) || accessor.exists(config.flowLmRelPath)
        val hasMimi = onnxEngine.isResident(mimiSessionKey) || accessor.exists(config.mimiDecoderRelPath)

        return if (hasFlow && hasMimi) {
            val flowSession = loadOnnxSession(flowSessionKey, accessor, config.flowLmRelPath)
            val mimiSession = loadOnnxSession(mimiSessionKey, accessor, config.mimiDecoderRelPath)

            if (flowSession != null && mimiSession != null) {
                val env = onnxEngine.getEnvironment()
                try {
                    executeFlowMimiPipeline(
                        env = env,
                        flowSession = flowSession,
                        mimiSession = mimiSession,
                        tokenIds = tokenIds,
                        voicePrompt = voicePrompt,
                        config = config,
                        voiceName = voiceName,
                        steps = steps,
                        isCancelled = isCancelled,
                        onPcmChunk = onPcmChunk,
                    )
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: java.io.IOException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Phonon neural synthesis failed: ${e.message}", e)
                    ByteArray(0)
                }
            } else {
                executeSyntheticPcm(tokenIds, config.sampleRate, onPcmChunk)
            }
        } else {
            executeSyntheticPcm(tokenIds, config.sampleRate, onPcmChunk)
        }
    }

    /** Empty latent, zero noise, one speaker, and a zero duration delta. Step 4 builds its own latent and noise. */
    private fun flowPromptScalars(env: ai.onnxruntime.OrtEnvironment): Map<String, OnnxTensor> = mapOf(
        "latent" to OnnxTensor.createTensor(env, FloatBuffer.allocate(0), longArrayOf(1, 0, 32)),
        "noise" to OnnxTensor.createTensor(env, FloatBuffer.wrap(FloatArray(32)), longArrayOf(1, 32)),
        "num_speakers" to OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(1L)), longArrayOf(1)),
        "duration_delta" to OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(0.0f)), longArrayOf(1)),
    )

    internal data class FlowSchema(
        val kvEmptyShapes: Map<String, LongArray>,
        val hasVoiceLatents: Boolean,
        val hasVoiceName: Boolean,
        val voiceDim: Int,
    )

    internal data class MimiSchema(
        val kvEmptyShapes: Map<String, LongArray>,
        val convShapes: Map<String, LongArray>,
    )

    private fun inspectFlowSchema(flowSession: OrtSession): FlowSchema {
        val info = flowSession.inputInfo
        val kvShapes = extractEmptyKvShapes(info)
        val hasVoiceLatents = info.containsKey("voice_latents")
        val hasVoiceName = info.containsKey("voice_name")
        val voiceShape = (info["voice_latents"]?.info as? ai.onnxruntime.TensorInfo)?.shape
        val voiceDim = voiceShape?.getOrNull(1)?.takeIf { it > 0 }?.toInt() ?: 512
        return FlowSchema(kvShapes, hasVoiceLatents, hasVoiceName, voiceDim)
    }

    private fun inspectMimiSchema(mimiSession: OrtSession): MimiSchema {
        val info = mimiSession.inputInfo
        val kvShapes = extractEmptyKvShapes(info)
        val convShapes = linkedMapOf<String, LongArray>()
        for ((name, nodeInfo) in info) {
            if (name.startsWith("past_conv.")) {
                val raw = (nodeInfo.info as? ai.onnxruntime.TensorInfo)?.shape ?: continue
                convShapes[name] = LongArray(raw.size) { idx -> raw[idx].coerceAtLeast(1L) }
            }
        }
        return MimiSchema(kvShapes, convShapes)
    }

    private fun extractEmptyKvShapes(info: Map<String, ai.onnxruntime.NodeInfo>): Map<String, LongArray> {
        val kvShapes = linkedMapOf<String, LongArray>()
        for ((name, nodeInfo) in info) {
            if (name.startsWith("past_key_values.")) {
                val raw = (nodeInfo.info as? ai.onnxruntime.TensorInfo)?.shape ?: continue
                val numHeads = raw.getOrNull(1)?.takeIf { it > 0 } ?: 8L
                val headDim = raw.getOrNull(3)?.takeIf { it > 0 } ?: 64L
                kvShapes[name] = longArrayOf(1L, numHeads, 0L, headDim)
            }
        }
        return kvShapes
    }

    internal fun parseEmbeddedVoices(json: JSONObject): List<EmbeddedVoice> {
        val arr = json.optJSONArray("embedded_voices") ?: return emptyList()
        val out = mutableListOf<EmbeddedVoice>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
            val name = obj.optString("name", id)
            val index = obj.optInt("index", i)
            val isDefault = obj.optBoolean("default", false)
            out.add(EmbeddedVoice(id = id, name = name, index = index, isDefault = isDefault))
        }
        return out
    }

    internal fun resolveEmbeddedVoiceIndex(config: ManifestConfig, voiceName: String?): Long {
        val voices = config.embeddedVoices
        if (voices.isEmpty()) return 0L
        val req = voiceName?.trim()?.takeIf { it.isNotBlank() }
        if (req != null) {
            val stripped = req.substringBefore(" (").trim()
            val matched = voices.firstOrNull {
                it.name.equals(req, ignoreCase = true) ||
                    it.name.equals(stripped, ignoreCase = true) ||
                    it.id.equals(req, ignoreCase = true)
            }
            if (matched != null) return matched.index.toLong()
        }
        return (voices.firstOrNull { it.isDefault } ?: voices.first()).index.toLong()
    }

    /**
     * Executes the exact ONNX streaming flow loop over flow_lm.onnx and mimi_decoder.onnx (TTS-06.1).
     */
    private fun executeFlowMimiPipeline(
        env: ai.onnxruntime.OrtEnvironment,
        flowSession: OrtSession,
        mimiSession: OrtSession,
        tokenIds: LongArray,
        voicePrompt: FloatArray,
        config: ManifestConfig,
        voiceName: String?,
        steps: Int,
        isCancelled: (() -> Boolean)? = null,
        onPcmChunk: ((ByteArray) -> Unit)? = null,
    ): ByteArray {
        val modelId = config.id
        val flowSchema = inspectFlowSchema(flowSession)
        val mimiSchema = inspectMimiSchema(mimiSession)
        val normalizedVoice = voiceName?.trim()?.takeIf { it.isNotBlank() } ?: "Default (US)"
        val voiceKey = "$modelId:${normalizedVoice.lowercase(java.util.Locale.US)}"
        val voiceDim = flowSchema.voiceDim
        val voiceIndex = if (flowSchema.hasVoiceName) resolveEmbeddedVoiceIndex(config, voiceName) else 0L

        // Step 1: Voice prompting (warm cache across turns for voice_latents models; skipped for voice_name LUT models)
        val voiceState: Map<String, TensorState> = if (flowSchema.hasVoiceLatents) {
            val voiceFrames = if (voicePrompt.isNotEmpty()) voicePrompt.size / voiceDim else 125
            val actualVoicePrompt = if (voicePrompt.size == voiceFrames * voiceDim) {
                voicePrompt
            } else {
                FloatArray(voiceDim * voiceFrames)
            }
            warmVoiceState?.takeIf { warmVoiceKey == voiceKey } ?: run {
                val emptyText = OnnxTensor.createTensor(env, LongBuffer.allocate(0), longArrayOf(1, 0))
                val voiceLatents = OnnxTensor.createTensor(
                    env,
                    FloatBuffer.wrap(actualVoicePrompt),
                    longArrayOf(1, voiceDim.toLong(), voiceFrames.toLong()),
                )
                val kvTensors = flowSchema.kvEmptyShapes.mapValues { (_, shape) ->
                    OnnxTensor.createTensor(env, FloatBuffer.allocate(0), shape)
                }

                val voiceInputs = mutableMapOf<String, OnnxTensor>(
                    "text_ids" to emptyText,
                    "voice_latents" to voiceLatents,
                )
                voiceInputs.putAll(flowPromptScalars(env))
                voiceInputs.putAll(kvTensors)

                val extracted = try {
                    flowSession.run(voiceInputs).use { res ->
                        extractState(res, "present.", "past_key_values.")
                    }
                } finally {
                    voiceInputs.values.forEach { it.close() }
                }
                warmVoiceKey = voiceKey
                warmVoiceState = extracted
                extracted
            }
        } else {
            flowSchema.kvEmptyShapes.mapValues { (_, shape) -> TensorState(shape, FloatArray(0)) }
        }

        // Step 2: Conditioning text tokens
        val textIdsTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(tokenIds), longArrayOf(1, tokenIds.size.toLong()))
        val textCacheTensors = voiceState.mapValues { (_, v) ->
            OnnxTensor.createTensor(env, FloatBuffer.wrap(v.data), v.shape)
        }

        val textInputs = mutableMapOf<String, OnnxTensor>(
            "text_ids" to textIdsTensor,
        )
        if (flowSchema.hasVoiceLatents) {
            textInputs["voice_latents"] = OnnxTensor.createTensor(env, FloatBuffer.allocate(0), longArrayOf(1, voiceDim.toLong(), 0))
        }
        if (flowSchema.hasVoiceName) {
            textInputs["voice_name"] = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(voiceIndex)), longArrayOf(1))
        }
        textInputs.putAll(flowPromptScalars(env))
        textInputs.putAll(textCacheTensors)

        var genFlowState = try {
            flowSession.run(textInputs).use { res ->
                extractState(res, "present.", "past_key_values.")
            }
        } finally {
            textInputs.values.forEach { it.close() }
        }

        // Step 3: Initialize Mimi Decoder State dynamically from mimiSession inputInfo
        var mimiOffset = 0L
        val mimiState = mutableMapOf<String, TensorState>()
        for ((name, shape) in mimiSchema.kvEmptyShapes) {
            mimiState[name] = TensorState(shape, FloatArray(0))
        }
        for ((name, shape) in mimiSchema.convShapes) {
            val totalFloats = shape.reduce { a, b -> a * b }.toInt()
            mimiState[name] = TensorState(shape, FloatArray(totalFloats))
        }

        // Step 4: Frame Generation Loop
        var currentLatent = FloatArray(32) { Float.NaN }
        // Pocket-TTS reference frame budget: ~12.5 fps with proportional ceiling (prevents acoustic feedback runaway)
        val maxFrames = (((tokenIds.size / 2.5) + 3.0) * 12.5).toInt().coerceIn(16, 300)
        var countdown: Int? = null
        val rng = java.util.Random(42)
        val noiseScale = Math.sqrt(0.3).toFloat()
        val pcmBaos = ByteArrayOutputStream()

        val emptyTextStep = OnnxTensor.createTensor(env, LongBuffer.allocate(0), longArrayOf(1, 0))
        val emptyVoiceStep = if (flowSchema.hasVoiceLatents) {
            OnnxTensor.createTensor(env, FloatBuffer.allocate(0), longArrayOf(1, voiceDim.toLong(), 0))
        } else {
            null
        }
        val voiceNameStep = if (flowSchema.hasVoiceName) {
            OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(voiceIndex)), longArrayOf(1))
        } else {
            null
        }
        val numSpeakersStep = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(1L)), longArrayOf(1))
        val durationDeltaStep = OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(0.0f)), longArrayOf(1))

        try {
            for (frame in 0 until maxFrames) {
                if (isCancelled?.invoke() == true) {
                    Log.i(TAG, "Phonon synthesis cancelled at frame $frame of $maxFrames")
                    break
                }
                val noiseArr = FloatArray(32) { (rng.nextGaussian() * noiseScale).toFloat() }

                val latentTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(currentLatent), longArrayOf(1, 1, 32))
                val noiseTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(noiseArr), longArrayOf(1, 32))

                val flowStepCache = genFlowState.mapValues { (_, v) ->
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(v.data), v.shape)
                }

                val flowStepInputs = mutableMapOf<String, OnnxTensor>(
                    "text_ids" to emptyTextStep,
                    "latent" to latentTensor,
                    "noise" to noiseTensor,
                    "num_speakers" to numSpeakersStep,
                    "duration_delta" to durationDeltaStep,
                )
                emptyVoiceStep?.let { flowStepInputs["voice_latents"] = it }
                voiceNameStep?.let { flowStepInputs["voice_name"] = it }
                flowStepInputs.putAll(flowStepCache)

                val eosLogit: Float
                try {
                    flowSession.run(flowStepInputs).use { res ->
                        currentLatent = extractLatentOut(res)
                        eosLogit = extractEosLogit(res)
                        genFlowState = extractState(res, "present.", "past_key_values.")
                    }
                } finally {
                    latentTensor.close()
                    noiseTensor.close()
                    flowStepCache.values.forEach { it.close() }
                }

                // Decode frame via Mimi
                val mimiLatent = OnnxTensor.createTensor(env, FloatBuffer.wrap(currentLatent), longArrayOf(1, 1, 32))
                val mimiOffsetTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(mimiOffset)), longArrayOf(1))
                val mimiCacheTensors = mimiState.mapValues { (_, v) ->
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(v.data), v.shape)
                }

                val mimiInputs = mutableMapOf<String, OnnxTensor>(
                    "latent" to mimiLatent,
                    "past_offset" to mimiOffsetTensor,
                )
                mimiInputs.putAll(mimiCacheTensors)

                val audioSamples: FloatArray
                try {
                    mimiSession.run(mimiInputs).use { res ->
                        audioSamples = extractAudio(res)
                        mimiOffset = extractOffset(res)
                        val updatedStates = extractMimiState(res)
                        mimiState.putAll(updatedStates)
                    }
                } finally {
                    mimiLatent.close()
                    mimiOffsetTensor.close()
                    mimiCacheTensors.values.forEach { it.close() }
                }

                if (audioSamples.isNotEmpty()) {
                    // Drop frame 0 (cold-start convolution click on fresh Mimi decoder)
                    if (frame > 0) {
                        val pcm16 = convertFloatSamplesToPcm16(audioSamples, onPcmChunk)
                        pcmBaos.write(pcm16)
                    }
                }

                // EOS detection (Gradium reference: eos_threshold = 4.0f from generation_config.json).
                // During speech, EOS logits stay below -4.0. At sentence completion, logits spike to +7.0 ~ +10.0.
                // Stopping promptly upon EOS eliminates residual acoustic hallucinations (unconditioned latents fed into Mimi).
                val eosThreshold = config.eosThreshold
                if (countdown != null) {
                    countdown = countdown!! - 1
                    if (countdown!! <= 0) {
                        Log.i(TAG, "Phonon synthesis completed naturally via EOS countdown at frame $frame (${pcmBaos.size()} bytes)")
                        break
                    }
                } else if (frame >= 4 && eosLogit > eosThreshold) {
                    Log.i(TAG, "Phonon EOS reached at frame $frame (logit=$eosLogit). Ending generation cleanly.")
                    break
                }
            }
        } finally {
            emptyTextStep.close()
            emptyVoiceStep?.close()
            voiceNameStep?.close()
            numSpeakersStep.close()
            durationDeltaStep.close()
        }

        return pcmBaos.toByteArray()
    }

    private fun extractState(result: OrtSession.Result, prefix: String, newPrefix: String): Map<String, TensorState> {
        val map = mutableMapOf<String, TensorState>()
        for (entry in result) {
            val key = entry.key
            if (key.startsWith(prefix)) {
                val tensor = entry.value as? OnnxTensor ?: continue
                val shape = tensor.info.shape
                val buf = tensor.floatBuffer
                val arr = FloatArray(buf.remaining())
                buf.get(arr)
                val newKey = key.replace(prefix, newPrefix)
                map[newKey] = TensorState(shape, arr)
            }
        }
        return map
    }

    private fun extractMimiState(result: OrtSession.Result): Map<String, TensorState> {
        val map = mutableMapOf<String, TensorState>()
        for (entry in result) {
            val key = entry.key
            if (key.startsWith("present.")) {
                val tensor = entry.value as? OnnxTensor ?: continue
                val shape = tensor.info.shape
                val buf = tensor.floatBuffer
                val arr = FloatArray(buf.remaining())
                buf.get(arr)
                map[key.replace("present.", "past_key_values.")] = TensorState(shape, arr)
            } else if (key.startsWith("present_conv.")) {
                val tensor = entry.value as? OnnxTensor ?: continue
                val shape = tensor.info.shape
                val buf = tensor.floatBuffer
                val arr = FloatArray(buf.remaining())
                buf.get(arr)
                map[key.replace("present_conv.", "past_conv.")] = TensorState(shape, arr)
            }
        }
        return map
    }

    private fun extractLatentOut(result: OrtSession.Result): FloatArray {
        val opt = result.get("latent_out")
        if (opt.isPresent) {
            val tensor = opt.get() as? OnnxTensor
            if (tensor != null) {
                val fb = tensor.floatBuffer
                val arr = FloatArray(fb.remaining())
                fb.get(arr)
                return arr
            }
        }
        return FloatArray(32)
    }

    private fun extractEosLogit(result: OrtSession.Result): Float {
        val opt = result.get("eos_logit")
        if (opt.isPresent) {
            val tensor = opt.get() as? OnnxTensor
            if (tensor != null) {
                val fb = tensor.floatBuffer
                if (fb.hasRemaining()) return fb.get()
            }
        }
        return 0.0f
    }

    private fun extractOffset(result: OrtSession.Result): Long {
        val opt = result.get("present_offset")
        if (opt.isPresent) {
            val tensor = opt.get() as? OnnxTensor
            if (tensor != null) {
                val lb = tensor.longBuffer
                if (lb.hasRemaining()) return lb.get()
            }
        }
        return 0L
    }

    private fun extractAudio(result: OrtSession.Result): FloatArray {
        val opt = result.get("audio")
        if (opt.isPresent) {
            val tensor = opt.get() as? OnnxTensor
            if (tensor != null) {
                val fb = tensor.floatBuffer
                val arr = FloatArray(fb.remaining())
                fb.get(arr)
                return arr
            }
        }
        return FloatArray(0)
    }

    /**
     * Converts float audio samples [-1.0, 1.0] to 16-bit linear PCM byte buffer.
     */
    private fun convertFloatSamplesToPcm16(
        samples: FloatArray,
        onPcmChunk: ((ByteArray) -> Unit)? = null,
    ): ByteArray {
        val byteBuffer = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) {
            val clamped = s.coerceIn(-1.0f, 1.0f)
            val shortVal = (clamped * 32767.0f).toInt().toShort()
            byteBuffer.putShort(shortVal)
        }
        val pcm = byteBuffer.array()
        onPcmChunk?.invoke(pcm)
        return pcm
    }

    /**
     * Generates deterministic valid 24 kHz PCM audio for testing and headless JVM runs.
     */
    private fun executeSyntheticPcm(
        tokenIds: LongArray,
        sampleRate: Int,
        onPcmChunk: ((ByteArray) -> Unit)?,
    ): ByteArray {
        val durationSec = (tokenIds.size * 0.08).coerceIn(0.2, 1.0)
        val numSamples = (durationSec * sampleRate).toInt()
        val byteBuffer = ByteBuffer.allocate(numSamples * 2).order(ByteOrder.LITTLE_ENDIAN)
        val pcm = byteBuffer.array()
        onPcmChunk?.invoke(pcm)
        return pcm
    }

    private fun getOrLoadTokenizer(config: ManifestConfig): PhononBpeTokenizer = tokenizerCache.getOrPut(config.id) {
        packAccessor(config).openInputStream(config.tokenizerRelPath)?.use { stream ->
            PhononBpeTokenizer.fromStream(stream)
        } ?: PhononBpeTokenizer(vocab = mapOf("<unk>" to 0L, "<s>" to 1L, "</s>" to 2L))
    }

    private fun getOrLoadVoicePrompt(config: ManifestConfig, voiceName: String?): FloatArray {
        val normalizedVoice = voiceName?.trim()?.takeIf { it.isNotBlank() } ?: "Default (US)"
        val cacheKey = "${config.id}:${normalizedVoice.lowercase(java.util.Locale.US)}"
        return voicePromptCache.getOrPut(cacheKey) {
            val accessor = packAccessor(config)
            val voicesRelDir = config.voicesDirRelPath?.trim('/')?.takeIf { it.isNotEmpty() } ?: "voices"
            val candidates = org.bindx.runtime.common.ui.VoiceNames.candidateFilenames(normalizedVoice)
            var candidateRelPath: String? = null
            for (c in candidates) {
                val rel = listOf("$voicesRelDir/$c.safetensors", "$voicesRelDir/$c.bin", "$voicesRelDir/$c")
                    .firstOrNull { accessor.exists(it) }
                if (rel != null) {
                    candidateRelPath = rel
                    break
                }
            }
            if (candidateRelPath == null) {
                val dirEntries = accessor.listFiles(voicesRelDir)
                for (c in candidates) {
                    val match = dirEntries.firstOrNull { entry ->
                        val name = entry.name
                        val stem = name.substringBeforeLast('.')
                        (name.endsWith(".safetensors", ignoreCase = true) || name.endsWith(".bin", ignoreCase = true)) &&
                            (stem.equals(c, ignoreCase = true) || name.equals(c, ignoreCase = true))
                    }
                    if (match != null) {
                        candidateRelPath = match.relPath
                        break
                    }
                }
            }

            val promptRelPath = candidateRelPath
                ?: config.defaultVoiceRelPath?.takeIf { accessor.exists(it) }
                ?: "default-voice.safetensors".takeIf { accessor.exists(it) }
                ?: "$voicesRelDir/default-voice.safetensors".takeIf { accessor.exists(it) }
                ?: "$voicesRelDir/default.bin".takeIf { accessor.exists(it) }

            if (candidateRelPath == null && !normalizedVoice.startsWith("Default", ignoreCase = true)) {
                Log.w(TAG, "Voice prompt '$normalizedVoice' not found in $voicesRelDir (candidates=$candidates); falling back to ${promptRelPath ?: "zeros"}")
            } else {
                Log.i(TAG, "Loaded voice prompt '$normalizedVoice' -> ${promptRelPath ?: "zeros"} for model=${config.id}")
            }

            if (promptRelPath != null) {
                accessor.openInputStream(promptRelPath)?.use { stream ->
                    SafetensorsReader.readFloatTensor(stream)
                } ?: FloatArray(512 * 125)
            } else {
                FloatArray(512 * 125)
            }
        }
    }

    private fun resolveDirectory(uri: Uri?): File? = resolveModelDirectory(uri)
}
