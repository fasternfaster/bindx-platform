package org.bindx.runtime.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtSession
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.LongBuffer
import java.util.concurrent.ConcurrentHashMap
import org.bindx.runtime.audio.WavPcm
import org.bindx.runtime.common.audio.SpeechTextSanitizer
import org.bindx.runtime.storage.ManifestPackGrouper
import org.json.JSONObject

/**
 * High-quality neural Text-to-Speech synthesis engine powered by Piper VITS ONNX models.
 * Runs 100% offline with zero internet access, outputting studio-quality PCM audio (16,000 Hz or 22,050 Hz).
 */
class PiperTtsEngine(
    private val context: Context,
    private val onnxEngine: OnnxEngine,
) {
    companion object {
        private const val TAG = "PiperTtsEngine"
        const val DEFAULT_SAMPLE_RATE = 22050
        const val NUM_CHANNELS = 1
        const val BITS_PER_SAMPLE = 16

        /** One ONNX run stays inside this many characters so a long prompt cannot blow the phoneme tensor. */
        private const val MAX_CHUNK_CHARS = 160

        /**
         * Cache key must include URI so two Piper voices (e.g. lessac-low @16kHz vs ryan-medium @22kHz)
         * never share phoneme_id_map / sampleRate even if modelIds collide or URIs move after rescan.
         * Logcat smoking gun: wrong map across voices → unintelligible speech (not A4 tone).
         * Separate issue: LMKD reclaim of org.bindx.runtime after large LLM load can corrupt a
         * resident OrtSession — prefer unload+reload around TTS (see InferencePipeline).
         */
        fun configCacheKey(
            modelId: String,
            modelUri: Uri?,
        ): String = "$modelId|${modelUri?.toString().orEmpty()}"

        /**
         * Strip markdown/symbols before G2P. Display UI keeps rich markdown; synth text must be prose.
         * Leading "?" / fences / tables otherwise produce garbage phoneme IDs.
         */
        fun sanitizeForSpeech(text: String): String {
            var s = text
            s = s.replace(Regex("""<\s*think(?:ing)?\b[^>]*>[\s\S]*?<\s*/\s*think(?:ing)?\b[^>]*>""", RegexOption.IGNORE_CASE), " ")
            s = s.replace(Regex("""<\s*think(?:ing)?\b[^>]*>?[\s\S]*$""", RegexOption.IGNORE_CASE), " ")
            s = s.replace(Regex("""<\s*/?\s*think(?:ing)?\b[^>]*>?""", RegexOption.IGNORE_CASE), " ")
            s = s.replace(Regex("""</?(?:sub|sup)\b[^>]*>""", RegexOption.IGNORE_CASE), " ")
            s = s.replace(Regex("""</?u\b[^>]*>""", RegexOption.IGNORE_CASE), "")
            s = s.replace(Regex("```[\\s\\S]*?```"), " ")
            s = s.replace(Regex("`([^`]+)`"), " $1 ")
            s = s.replace(Regex("!\\[[^\\]]*\\]\\([^)]*\\)"), " ")
            s = s.replace(Regex("\\[([^\\]]+)\\]\\([^)]*\\)"), " $1 ")
            s = s.replace(Regex("^\\s*\\|.*\\|\\s*$", RegexOption.MULTILINE)) { m ->
                val line = m.value.trim()
                val rawCells = line.removePrefix("|").removeSuffix("|").split(Regex("""(?<!\\)\|"""))
                val cells = rawCells.map { it.trim().replace("\\|", "|") }.filter { it.isNotEmpty() }
                if (cells.isEmpty() || cells.all { cell -> cell.all { it == '-' || it == ':' } }) {
                    ""
                } else {
                    val rowText = cells.joinToString(", ").trimEnd(',', ';')
                    if (rowText.endsWith(".") || rowText.endsWith("!") || rowText.endsWith("?")) {
                        rowText
                    } else {
                        "$rowText."
                    }
                }
            }
            s = s.replace(Regex("^\\s*[-|:\\s]{3,}\\s*$", RegexOption.MULTILINE), " ")
            s = s.replace(Regex("^#{1,6}\\s*", RegexOption.MULTILINE), "")
            s = s.replace(Regex("^\\s*[-*+]\\s+", RegexOption.MULTILINE), "")
            s = s.replace(Regex("^\\s*\\d+\\.\\s+", RegexOption.MULTILINE), "")
            // Convert parentheses to periods for natural pause prosody without double dots
            val parenPattern = Regex("""([,;:]?\s*)\(([^()]+)\)(\s*[.,;:!?]?)""")
            var prev: String
            do {
                prev = s
                s = parenPattern.replace(s) { m ->
                    val inner = m.groupValues[2].trim()
                    if (inner.isEmpty()) return@replace " "
                    val innerClean = if (inner.endsWith('.') || inner.endsWith('!') || inner.endsWith('?')) {
                        inner
                    } else {
                        "$inner."
                    }
                    val innerCap = innerClean.replaceFirstChar { if (it.isLowerCase()) it.titlecase(java.util.Locale.US) else it.toString() }
                    ". $innerCap "
                }
            } while (s != prev && s.contains('(') && s.contains(')'))
            s = s.replace(Regex("""[()]"""), " ")
            s = s.replace(Regex("""\.{2,}"""), ".")
            s = s.replace(Regex("""\.\s*\."""), ". ")
            s = s.replace(Regex("""[,;:]+\s*\."""), ".")
            s = s.replace(Regex("""\.\s*[,;:]+"""), ".")
            s = s.replace(Regex("[*_~>`#|]"), "")
            s = s.replace('\r', ' ').replace('\n', ' ')
            s = s.replace(Regex("\\s{2,}"), " ").trim()
            s = s.trimStart('?', '!', '.', ',', ';', ':', '-', '—', '…', '"', '\'', '“', '”')
            return s.trim()
        }
    }

    data class VoiceConfig(
        val sampleRate: Int = DEFAULT_SAMPLE_RATE,
        val phonemeIdMap: Map<String, LongArray> = emptyMap(),
        val noiseScale: Float = 0.333f,
        val lengthScale: Float = 1.0f,
        val noiseW: Float = 0.8f,
        /** URI this config was loaded for; used to detect stale cache hits. */
        val sourceUri: String? = null,
    )

    private val configCache = ConcurrentHashMap<String, VoiceConfig>()

    class MissingConfigException(
        message: String,
    ) : IllegalStateException(message)

    /**
     * Resolves voice config (sample rate, phoneme ID mappings) from an adjacent JSON sidecar or cache.
     * Supports both `file://` and SAF `content://` model URIs.
     *
     * @throws MissingConfigException if no usable `phoneme_id_map` can be loaded (do not play audio).
     */
    fun getOrLoadConfig(
        modelUri: Uri?,
        modelId: String,
    ): VoiceConfig {
        val key = configCacheKey(modelId, modelUri)
        configCache[key]?.let { cached ->
            val uriStr = modelUri?.toString()
            if (cached.phonemeIdMap.isNotEmpty() &&
                (cached.sourceUri == null || cached.sourceUri == uriStr)
            ) {
                return cached
            }
            // Stale or URI-mismatched entry — never reuse across voices.
            configCache.remove(key)
            Log.w(TAG, "Evicted Piper config cache for key='$key' (uri mismatch or empty map)")
        }

        val jsonText = modelUri?.let { readAdjacentSidecarJson(it) }
        if (jsonText != null) {
            try {
                val config = parseVoiceConfigJson(jsonText).copy(sourceUri = modelUri?.toString())
                if (config.phonemeIdMap.isNotEmpty()) {
                    configCache[key] = config
                    Log.i(
                        TAG,
                        "Loaded Piper config for '$modelId' (key=$key): sampleRate=${config.sampleRate}, " +
                            "noiseScale=${config.noiseScale}, ${config.phonemeIdMap.size} phoneme mappings",
                    )
                    return config
                }
                Log.e(TAG, "Piper sidecar for '$modelId' has empty phoneme_id_map")
            } catch (e: MissingConfigException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed parsing Piper config json for '$modelId': ${e.message}")
            }
        } else {
            Log.e(
                TAG,
                "No Piper voice config declared in ${ManifestPackGrouper.MANIFEST_FILE} entry_points.config for '$modelId' (uri=$modelUri).",
            )
        }

        throw MissingConfigException(
            "Piper voice '$modelId' is missing a readable voice config with phoneme_id_map declared in " +
                "${ManifestPackGrouper.MANIFEST_FILE} entry_points.config. uri=$modelUri",
        )
    }

    /**
     * Parses a Piper voice JSON sidecar into [VoiceConfig].
     * Visible for unit tests.
     */
    fun parseVoiceConfigJson(jsonText: String): VoiceConfig {
        val json = JSONObject(jsonText)
        val sampleRate =
            json.optJSONObject("audio")?.optInt("sample_rate", DEFAULT_SAMPLE_RATE)
                ?: DEFAULT_SAMPLE_RATE
        val inf = json.optJSONObject("inference")
        // Clamp noise_scale for clean, stable cadence
        val noiseScale = (inf?.optDouble("noise_scale", 0.333) ?: 0.333).toFloat().coerceIn(0.05f, 1.0f)
        val lengthScale = (inf?.optDouble("length_scale", 1.0) ?: 1.0).toFloat()
        val noiseW = (inf?.optDouble("noise_w", 0.8) ?: 0.8).toFloat()

        val map = mutableMapOf<String, LongArray>()
        val idMapObj = json.optJSONObject("phoneme_id_map")
        if (idMapObj != null) {
            val keys = idMapObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val arr = idMapObj.getJSONArray(k)
                map[k] = LongArray(arr.length()) { arr.getLong(it) }
            }
        }
        return VoiceConfig(sampleRate, map, noiseScale, lengthScale, noiseW, sourceUri = null)
    }

    /**
     * Reads Piper voice config declared by `bindx.json` `entry_points.config` for [modelUri] (`file://` or `content://`).
     */
    internal fun readAdjacentSidecarJson(modelUri: Uri): String? = when (modelUri.scheme) {
        "file", null -> {
            readFileSidecarJson(modelUri)
        }

        "content" -> {
            readContentSidecarJson(modelUri)
        }

        else -> {
            Log.w(TAG, "Unsupported model URI scheme for Piper config: ${modelUri.scheme}")
            null
        }
    }

    private fun readFileSidecarJson(modelUri: Uri): String? {
        return try {
            val target = File(modelUri.path ?: return null)
            val parent = if (target.isDirectory) target else target.parentFile ?: return null
            val configRel = ManifestPackGrouper.readPiperConfigRelativePath(parent) ?: return null
            val configFile = ManifestPackGrouper.resolveEntryFile(parent, configRel) ?: return null
            configFile.readText()
        } catch (e: Exception) {
            Log.w(TAG, "Failed reading file:// Piper bindx.json config: ${e.message}")
            null
        }
    }

    private fun readContentSidecarJson(modelUri: Uri): String? {
        val displayName = queryDisplayName(modelUri)
        // Read bindx.json in the model folder via SAF DocumentContract, then open entry_points.config only.
        try {
            if (DocumentsContract.isDocumentUri(context, modelUri)) {
                val docId = DocumentsContract.getDocumentId(modelUri)
                val slash = docId.lastIndexOf('/')
                val parentId = if (slash > 0) docId.substring(0, slash) else docId
                val manifestUri = DocumentsContract.buildDocumentUriUsingTree(
                    modelUri,
                    "$parentId/${ManifestPackGrouper.MANIFEST_FILE}",
                )
                val manifestText = openUriAsText(manifestUri)
                if (!manifestText.isNullOrBlank()) {
                    val configRel = extractPiperConfigRel(manifestText)
                    if (!configRel.isNullOrBlank()) {
                        val cleanRel = configRel.trim().replace('\\', '/').trimStart('/')
                        val configUri = DocumentsContract.buildDocumentUriUsingTree(modelUri, "$parentId/$cleanRel")
                        openUriAsText(configUri)?.let { return it }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "SAF bindx.json Piper config lookup failed: ${e.message}")
        }

        // Direct URI rewrite fallback ONLY for bindx.json -> declared entry_points.config when displayName is known.
        if (!displayName.isNullOrBlank()) {
            val encodedName = Uri.encode(displayName)
            val raw = modelUri.toString()
            val manifestUris = linkedSetOf(
                raw.replace(displayName, ManifestPackGrouper.MANIFEST_FILE),
                raw.replace(encodedName, ManifestPackGrouper.MANIFEST_FILE),
            ).filter { it != raw }
            for (mUri in manifestUris) {
                val manifestText = openUriAsText(Uri.parse(mUri)) ?: continue
                val configRel = extractPiperConfigRel(manifestText) ?: continue
                val cleanRel = configRel.trim().replace('\\', '/').trimStart('/')
                if (cleanRel.contains('/')) continue
                val cfgUris = linkedSetOf(
                    raw.replace(displayName, cleanRel),
                    raw.replace(encodedName, Uri.encode(cleanRel)),
                ).filter { it != raw }
                for (cUri in cfgUris) {
                    openUriAsText(Uri.parse(cUri))?.let { return it }
                }
            }
        }

        Log.e(TAG, "No bindx.json entry_points.config found for content:// Piper model uri=$modelUri")
        return null
    }

    private fun extractPiperConfigRel(manifestText: String): String? {
        val json = try {
            JSONObject(manifestText)
        } catch (_: Exception) {
            return null
        }
        if (json.optInt("manifest_version", 0) < 1) return null
        val engine = json.optString("engine")
        if (engine.isNotBlank() && !engine.equals(ManifestPackGrouper.ENGINE_PIPER, ignoreCase = true)) {
            return null
        }
        return json.optJSONObject("entry_points")?.optString("config")?.takeIf { it.isNotBlank() }
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        context.contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else {
                    null
                }
            }
    } catch (e: Exception) {
        Log.w(TAG, "DISPLAY_NAME query failed for $uri: ${e.message}")
        null
    } ?: uri.lastPathSegment?.substringAfterLast(':')

    private fun openUriAsText(uri: Uri): String? = try {
        context.contentResolver
            .openInputStream(uri)
            ?.bufferedReader()
            .use { it?.readText() }
    } catch (_: Exception) {
        null
    }

    /**
     * Synthesizes text into a WAV audio file on local storage, returning its absolute path.
     */
    fun synthesizeToFile(
        text: String,
        modelUri: Uri?,
        modelId: String = "piper_default",
    ): File {
        val speakable = sanitizeForSpeech(text)
        if (speakable.isBlank()) {
            throw MissingConfigException("TTS text empty after sanitizeForSpeech; refusing to synthesize.")
        }
        val audioDir = File(context.cacheDir, "tts_audio").apply { if (!exists()) mkdirs() }
        val outputFile = File(audioDir, "tts_${System.currentTimeMillis()}.wav")

        val config = getOrLoadConfig(modelUri, modelId)
        val pcmData = synthesizePcm(speakable, modelUri, modelId, config)
        val wavBytes = WavPcm.wrapPcmWithWavHeader(pcmData, config.sampleRate, NUM_CHANNELS, BITS_PER_SAMPLE)

        FileOutputStream(outputFile).use { it.write(wavBytes) }
        Log.i(
            TAG,
            "Synthesized '${speakable.take(30)}...' to ${outputFile.absolutePath} " +
                "(${wavBytes.size} bytes @ ${config.sampleRate} Hz, modelId=$modelId, " +
                "maps=${config.phonemeIdMap.size}, uri=$modelUri)",
        )
        return outputFile
    }

    /**
     * Synthesizes text into raw 16-bit mono PCM bytes.
     */
    fun synthesizePcm(
        text: String,
        modelUri: Uri?,
        modelId: String = "piper_default",
        config: VoiceConfig = getOrLoadConfig(modelUri, modelId),
        onPcmChunk: ((ByteArray) -> Unit)? = null,
    ): ByteArray {
        // Config is required first: empty phoneme maps must not produce the A4 "meh" tone.
        if (config.phonemeIdMap.isEmpty()) {
            throw MissingConfigException(
                "Piper voice '$modelId' has empty phoneme_id_map; refusing to synthesize audio.",
            )
        }
        // Fail loud if URI-bound config drifted (cross-voice map mix-up).
        val uriStr = modelUri?.toString()
        if (config.sourceUri != null && uriStr != null && config.sourceUri != uriStr) {
            throw MissingConfigException(
                "Piper config URI mismatch for '$modelId': config from ${config.sourceUri} but synth uri=$uriStr. " +
                    "Refusing to synthesize (would produce gibberish).",
            )
        }

        // Prefer a freshly loaded session when absent. Resident sessions may be corrupted after
        // LMKD reclaim under LLM memory pressure (1st OK, later garbage) — callers should unload
        // after TTS / before large LLM loads (InferencePipeline).
        val session =
            if (modelUri != null) {
                onnxEngine.getSession(modelId) ?: onnxEngine.loadSessionFromUri(modelId, modelUri)
            } else {
                onnxEngine.getSession(modelId)
            }

        if (session != null) {
            try {
                val chunks = SpeechTextSanitizer.chunkTextForTts(text.trim(), maxChars = MAX_CHUNK_CHARS)
                if (chunks.isEmpty()) return ByteArray(0)
                if (chunks.size > 1) {
                    Log.i(TAG, "Piper streaming ${chunks.size} chunks (${text.length} chars) modelId=$modelId")
                }
                val kept = if (onPcmChunk == null) ByteArrayOutputStream() else null
                for (chunk in chunks) {
                    val pcm = runPiperInference(session, chunk, config)
                    validatePcmOrThrow(pcm, chunk, modelId, config)
                    onPcmChunk?.invoke(pcm)
                    kept?.write(pcm)
                }
                return kept?.toByteArray() ?: ByteArray(0)
            } catch (e: MissingConfigException) {
                throw e
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: java.io.IOException) {
                throw e
            } catch (e: OutOfMemoryError) {
                Log.e(TAG, "OOM during Piper synth for '$modelId' — fail loud (no gibberish fallback)", e)
                throw IllegalStateException(
                    "Piper OOM for '$modelId' (likely LLM+TTS memory pressure). Retry after freeing models.",
                    e,
                )
            } catch (e: Exception) {
                Log.e(TAG, "Piper neural inference failed (${e.message}); not using tone fallback.", e)
                throw IllegalStateException(
                    "Piper neural inference failed for '$modelId': ${e.message}",
                    e,
                )
            }
        }

        val cause = onnxEngine.lastLoadError(modelId)
            ?: if (modelUri == null) "no model file registered" else "session was not created"
        throw MissingConfigException("Piper ONNX session not loaded for '$modelId': $cause (uri=$modelUri).")
    }

    /**
     * Fail loud on empty/absurdly short PCM — typical symptom of corrupted OrtSession after LMKD
     * or wrong sample-rate/map pairing. Prefer error over unintelligible playback.
     */
    private fun validatePcmOrThrow(
        pcm: ByteArray,
        text: String,
        modelId: String,
        config: VoiceConfig,
    ) {
        if (pcm.isEmpty()) {
            throw IllegalStateException("Piper returned empty PCM for '$modelId'")
        }
        // ~20ms of audio per character is a very loose lower bound for English speech.
        val minBytes =
            (text.length * config.sampleRate * 2 * 0.02)
                .toInt()
                .coerceIn(512, config.sampleRate) // 0.25s..1s floor
        if (text.length >= 12 && pcm.size < minBytes) {
            throw IllegalStateException(
                "Piper PCM suspiciously short for '$modelId': ${pcm.size} bytes for ${text.length} chars " +
                    "@ ${config.sampleRate} Hz (minExpected~$minBytes). Possible OOM/corrupt session — refuse play.",
            )
        }
    }

    init {
        // Pre-warm English G2P dictionary in background
        Thread({
            EnglishG2P.initialize(context)
        }, "PiperG2P-Preload").start()
    }

    /**
     * Executes ONNX tensor graph for Piper VITS model.
     */
    private fun runPiperInference(
        session: OrtSession,
        text: String,
        config: VoiceConfig,
    ): ByteArray {
        val env = onnxEngine.getEnvironment()

        // 1. Convert text to IPA phonemes and map to model token IDs via EnglishG2P
        val phonemeIds = EnglishG2P.textToPhonemeIds(text, config.phonemeIdMap, context)
        val seqLength = phonemeIds.size.toLong()

        val inputIdsBuffer = LongBuffer.wrap(phonemeIds)
        val inputIdsTensor = OnnxTensor.createTensor(env, inputIdsBuffer, longArrayOf(1, seqLength))

        val inputLengthsTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(seqLength)), longArrayOf(1))

        // Scales: noise_scale, length_scale (speed), noise_w
        val scales = floatArrayOf(config.noiseScale, config.lengthScale, config.noiseW)
        val scalesTensor = OnnxTensor.createTensor(env, java.nio.FloatBuffer.wrap(scales), longArrayOf(3))

        val inputs =
            mutableMapOf<String, OnnxTensor>(
                "input" to inputIdsTensor,
                "input_lengths" to inputLengthsTensor,
                "scales" to scalesTensor,
            )

        var sidTensor: OnnxTensor? = null
        if (session.inputNames.contains("sid")) {
            sidTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(0L)), longArrayOf(1))
            inputs["sid"] = sidTensor
        }

        try {
            session.run(inputs).use { results ->
                val outputTensor =
                    results[0] as? OnnxTensor
                        ?: throw IllegalStateException("Piper ONNX returned no audio tensor")
                val floatBuffer = outputTensor.floatBuffer
                val sampleCount = floatBuffer.remaining()

                val byteBuffer = ByteBuffer.allocate(sampleCount * 2).order(ByteOrder.LITTLE_ENDIAN)
                while (floatBuffer.hasRemaining()) {
                    val floatSample = floatBuffer.get().coerceIn(-1.0f, 1.0f)
                    val shortSample = (floatSample * 32767.0f).toInt().toShort()
                    byteBuffer.putShort(shortSample)
                }
                return byteBuffer.array()
            }
        } finally {
            inputIdsTensor.close()
            inputLengthsTensor.close()
            scalesTensor.close()
            sidTensor?.close()
        }
    }

    /**
     * Generates a pleasant synthetic tone PCM waveform matching text cadence for zero-weight fallback.
     */
    private fun generateSyntheticTonePcm(
        text: String,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
    ): ByteArray {
        val durationSeconds = (text.length * 0.05f).coerceIn(0.5f, 3.0f)
        val totalSamples = (sampleRate * durationSeconds).toInt()
        val byteBuffer = ByteBuffer.allocate(totalSamples * 2).order(ByteOrder.LITTLE_ENDIAN)

        val frequency = 440.0 // A4
        for (i in 0 until totalSamples) {
            val t = i.toDouble() / sampleRate
            // Gentle amplitude envelope with attack and decay
            val envelope = Math.sin(Math.PI * (i.toDouble() / totalSamples))
            val sample = (Math.sin(2.0 * Math.PI * frequency * t) * envelope * 16000.0).toInt().toShort()
            byteBuffer.putShort(sample)
        }
        return byteBuffer.array()
    }
}
