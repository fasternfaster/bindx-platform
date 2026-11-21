package org.bindx.runtime.engine.worker

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.File
import org.bindx.runtime.audio.WavPcm
import org.bindx.runtime.engine.ClipTokenizer
import org.bindx.runtime.engine.EpContextInpaintPipeline
import org.bindx.runtime.engine.EpContextModel
import org.bindx.runtime.engine.EpContextUNetResidency
import org.bindx.runtime.engine.InpaintConditioning
import org.bindx.runtime.engine.LlamaEngine
import org.bindx.runtime.engine.PiperTtsEngine
import org.bindx.runtime.engine.RawImageDecoder
import org.bindx.runtime.engine.SherpaSttEngine
import org.bindx.runtime.engine.WhisperEngine
import org.bindx.runtime.storage.ManifestPackGrouper
import org.bindx.runtime.storage.SafModelLoader
import org.json.JSONObject

/**
 * ADB probes that used to construct engines in the daemon.
 * Log lines stay on the worker process.
 */
internal class WorkerDiagnostics(
    private val context: Context,
    private val piper: () -> PiperTtsEngine,
    private val whisper: () -> WhisperEngine,
    private val sherpa: () -> SherpaSttEngine,
    private val llama: () -> LlamaEngine? = { null },
) {
    private val tag = "TestControlReceiver"

    fun run(probeType: String?, args: Bundle?): String {
        val bundle = args ?: Bundle()
        return try {
            when (probeType) {
                "PIPER_SYNTH_CHECK" -> piperCheck(bundle)
                "WHISPER_BATCH_CHECK" -> whisperCheck(bundle)
                "SHERPA_INIT_CHECK" -> sherpaCheck(bundle)
                "WORKER_SELF_TERMINATE" -> selfTerminate()
                "EPCONTEXT_CHECK" -> epContextCheck(bundle)
                "LFM3_DEPTH_CHECK" -> lfm3DepthCheck(bundle)
                "INPAINT_INPUTS_CHECK" -> inpaintInputsCheck(bundle)
                "INPAINT_E2E_CHECK" -> inpaintE2eCheck(bundle)
                "RAW_DECODE_CHECK" -> rawDecodeCheck(bundle)
                "DUAL_STREAM_TELEMETRY_CHECK" -> dualStreamTelemetryCheck(bundle)
                else -> errorJson("unknown probe ${probeType.orEmpty()}")
            }
        } catch (e: Exception) {
            Log.e(tag, "TEST_${probeType ?: "PROBE"}_FAILED: ${e.message}", e)
            errorJson(e.message ?: "probe failed")
        }
    }

    private fun selfTerminate(): String {
        val pid = android.os.Process.myPid()
        Log.i(tag, "WORKER_SELF_TERMINATE pid=$pid")
        android.os.Process.killProcess(pid)
        return "terminated"
    }

    private fun piperCheck(args: Bundle): String {
        val text = args.getString("text") ?: "BindX on device speech synthesis is operational."
        val modelId = args.getString("modelId") ?: "piper_tts"
        val displayName = args.getString("displayName")
        val uri = args.getString("modelUri")?.let { Uri.parse(it) }
        return try {
            val file = piper().synthesizeToFile(text, uri, modelId)
            Log.i(
                tag,
                "TEST_TTS_SUCCESS: Synthesized ${file.length()} bytes to ${file.absolutePath} for model $displayName",
            )
            JSONObject()
                .put("ok", true)
                .put("bytes", file.length())
                .put("path", file.absolutePath)
                .toString()
        } catch (e: Exception) {
            Log.e(tag, "TEST_TTS_FAILED: ${e.message}", e)
            errorJson(e.message ?: "tts failed")
        }
    }

    private fun whisperCheck(args: Bundle): String {
        val text = args.getString("text") ?: "Hello from BindX."
        val wavPath = args.getString("wavPath")
        val sttUri = args.getString("sttUri")
        val sttModelId = args.getString("sttModelId") ?: return failStt("missing stt model")
        val displayName = args.getString("sttDisplayName") ?: sttModelId
        val wavFile = if (!wavPath.isNullOrBlank()) {
            File(wavPath)
        } else {
            val ttsUri = args.getString("ttsUri")?.let { Uri.parse(it) }
            val ttsId = args.getString("ttsModelId")
            if (ttsId.isNullOrBlank()) return failStt("No TTS model to generate fixture WAV")
            piper().synthesizeToFile(text, ttsUri, ttsId)
        }
        if (!wavFile.isFile || wavFile.length() < 44L) {
            return failStt("WAV missing or too small: ${wavFile.absolutePath}")
        }
        val wavBytes = wavFile.readBytes()
        val dataUri = "data:audio/wav;base64," + android.util.Base64.encodeToString(wavBytes, android.util.Base64.NO_WRAP)
        val pcm = WavPcm.decodePrompt(dataUri)
        if (pcm == null || pcm.samples.isEmpty()) {
            return failStt("Could not decode mono WAV (${wavBytes.size} bytes)")
        }
        val modelUri = Uri.parse(sttUri ?: return failStt("missing stt uri"))
        val rawFile = if (modelUri.scheme == "file") File(modelUri.path ?: "") else null
        val filePath = if (rawFile != null && rawFile.exists()) rawFile.absolutePath else null
        var fd = -1
        if (filePath == null) {
            fd = try {
                SafModelLoader(context).openNativeFd(modelUri)
            } catch (e: Exception) {
                return failStt("openNativeFd ${e.message}")
            }
        }
        val t0 = System.currentTimeMillis()
        val loaded = whisper().load(filePath, fd, sttModelId)
        if (fd >= 0) {
            try {
                ParcelFileDescriptor.adoptFd(fd).close()
            } catch (_: Exception) {
            }
        }
        if (!loaded) return failStt("whisper_init failed for $sttModelId")
        val transcript = whisper().transcribe(pcm.samples)
        val dur = System.currentTimeMillis() - t0
        if (transcript.isNullOrBlank()) return failStt("empty transcript after ${dur}ms")
        val expected = text.lowercase()
        val got = transcript.lowercase()
        val tokens = expected.split(Regex("[^a-z0-9]+")).filter { it.length >= 3 }
        val hits = tokens.count { got.contains(it) }
        Log.i(
            tag,
            "TEST_STT_SUCCESS: model=$displayName wav=${wavFile.name} " +
                "samples=${pcm.samples.size} dur=${dur}ms hits=$hits/${tokens.size} " +
                "transcript='$transcript' session=whisper-test",
        )
        return JSONObject()
            .put("ok", true)
            .put("transcript", transcript)
            .put("durationMs", dur)
            .put("samples", pcm.samples.size)
            .put("hits", hits)
            .put("tokens", tokens.size)
            .put("wavPath", wavFile.absolutePath)
            .put("displayName", displayName)
            .put("promptUri", dataUri)
            .toString()
    }

    private fun sherpaCheck(args: Bundle): String {
        val fixturePath = args.getString("fixture")
        val modelDirOverride = args.getString("modelDir")
        val modelDir = if (!modelDirOverride.isNullOrBlank()) {
            File(modelDirOverride)
        } else {
            val roots = listOfNotNull(
                File("/sdcard/Documents/LLM Models"),
                File("/sdcard/Android/data/org.bindx.runtime/files/models"),
                context.getExternalFilesDir(null)?.let { File(it, "models") },
                File(context.filesDir, "models"),
            )
            roots.asSequence()
                .filter { it.isDirectory }
                .flatMap { it.listFiles()?.asSequence().orEmpty() }
                .firstOrNull { ManifestPackGrouper.isSherpaPack(it) }
                ?: return errorJson("no canonical bindx.json sherpa pack found")
        }
        if (!modelDir.isDirectory) {
            Log.e(tag, "TEST_SHERPA_STT_FAILED: Model directory not found: ${modelDir.absolutePath}")
            return errorJson("model directory not found")
        }
        val loaded = sherpa().loadFromDir(modelDir.absolutePath)
        if (!loaded) {
            Log.e(tag, "TEST_SHERPA_STT_FAILED: Failed to initialize SherpaSttEngine from ${modelDir.absolutePath}")
            return errorJson("sherpa init failed")
        }
        val wavFile = if (!fixturePath.isNullOrBlank()) File(fixturePath) else File(modelDir, "test_wavs/0.wav")
        if (!wavFile.isFile || wavFile.length() < 44L) {
            Log.e(tag, "TEST_SHERPA_STT_FAILED: Test audio fixture not found: ${wavFile.absolutePath}")
            return errorJson("fixture missing")
        }
        val pcm = WavPcm.decodeWav(wavFile.readBytes())
        if (pcm == null || pcm.samples.isEmpty()) {
            Log.e(tag, "TEST_SHERPA_STT_FAILED: Failed to decode mono WAV: ${wavFile.absolutePath}")
            return errorJson("wav decode failed")
        }
        val samples = if (pcm.sampleRate != 16000) {
            WavPcm.resampleTo(pcm.samples, pcm.sampleRate, 16000)
        } else {
            pcm.samples
        }
        sherpa().reset()
        val chunkSize = 1600
        var offset = 0
        val latencies = mutableListOf<Long>()
        val partials = mutableListOf<String>()
        while (offset < samples.size) {
            val end = (offset + chunkSize).coerceAtMost(samples.size)
            val chunk = samples.copyOfRange(offset, end)
            val durMs = sherpa().feedPcm(chunk)
            if (durMs >= 0) latencies.add(durMs)
            val partial = sherpa().getPartial()
            if (partial.isNotBlank() && (partials.isEmpty() || partials.last() != partial)) {
                partials.add(partial)
                Log.i(tag, "TEST_SHERPA_STT_PARTIAL: '$partial' (chunk=${offset / chunkSize})")
            }
            offset = end
        }
        sherpa().inputFinished()
        val finalTranscript = sherpa().getPartial()
        val avgLatency = if (latencies.isNotEmpty()) latencies.average() else 0.0
        val maxLatency = if (latencies.isNotEmpty()) latencies.maxOrNull() ?: 0L else 0L
        Log.i(
            tag,
            "TEST_SHERPA_STT_LATENCY: chunkAvgMs=${String.format("%.2f", avgLatency)} chunkMaxMs=$maxLatency chunks=${latencies.size}",
        )
        if (finalTranscript.isBlank()) {
            Log.e(tag, "TEST_SHERPA_STT_FAILED: Final transcript is empty")
            return errorJson("empty transcript")
        }
        Log.i(
            tag,
            "TEST_SHERPA_STT_SUCCESS: samples=${samples.size} chunks=${latencies.size} " +
                "avgLatencyMs=${String.format("%.2f", avgLatency)} partialsCount=${partials.size} " +
                "transcript='$finalTranscript'",
        )
        return JSONObject().put("ok", true).put("transcript", finalTranscript).toString()
    }

    /**
     * Loads each EPContext graph in `dir` on the QNN HTP backend one at a time, checks its fixed
     * 512 profile, runs it once on a fixed pseudo-random input, and logs load/run times and output stats.
     */
    private fun epContextCheck(args: Bundle): String {
        val dir = File(args.getString("dir") ?: return errorJson("missing dir"))
        val ep = ManifestPackGrouper.readInpaintEntryPoints(dir)
            ?: return errorJson("missing or incomplete bindx.json")
        val graphs = listOf(
            ep.vaeEncoderDir.name to EpContextModel.SD15_VAE_ENCODER_512,
            ep.unetDir.name to EpContextModel.SD15_INPAINT_UNET_512,
            ep.vaeDecoderDir.name to EpContextModel.SD15_VAE_DECODER_512,
            ep.textEncoderDir.name to EpContextModel.CLIP_L_TEXT_ENCODER_77,
        )
        val prompt = args.getString("prompt") ?: "a red sports car on a beach"
        val out = JSONObject().put("dir", dir.absolutePath)
        var ok = true
        for ((sub, profile) in graphs) {
            val t0 = System.nanoTime()
            if (!File(dir, sub).isDirectory) {
                Log.i(tag, "TEST_EPCONTEXT_GRAPH graph=$sub absent")
                continue
            }
            try {
                EpContextModel.open(File(dir, sub), profile).use { model ->
                    val loadMs = (System.nanoTime() - t0) / 1_000_000
                    val rng = java.util.Random(42)
                    val tokens = ClipTokenizer.encode(prompt)
                    val feeds: Map<String, Any> = model.inputs.mapValues { (name, shape) ->
                        val n = shape.fold(1L) { a, b -> a * b }.toInt()
                        when (name) {
                            "timestep" -> floatArrayOf(500f)
                            "tokens" -> tokens
                            else -> FloatArray(n) { rng.nextGaussian().toFloat() * 0.5f }
                        }
                    }
                    model.run(feeds)
                    val t1 = System.nanoTime()
                    val result = model.run(feeds)
                    val runMs = (System.nanoTime() - t1) / 1_000_000
                    val stats = result.map { (k, v) ->
                        val finite = v.all { it.isFinite() }
                        val mean = v.average()
                        val std = kotlin.math.sqrt(v.fold(0.0) { a, x -> a + (x - mean) * (x - mean) } / v.size)
                        "$k n=${v.size} finite=$finite mean=${"%.4f".format(mean)} std=${"%.4f".format(std)}"
                    }
                    val shapes = model.inputs.entries.joinToString { "${it.key}${it.value.contentToString()}" }
                    Log.i(tag, "TEST_EPCONTEXT_GRAPH graph=$sub profile=ok inputs=[$shapes] loadMs=$loadMs runMs=$runMs ${stats.joinToString()}")
                    if (result.values.any { v -> v.any { !it.isFinite() } }) ok = false
                    if ("tokens" in model.inputs) {
                        val used = tokens.indexOfFirst { it == 49407 } + 1
                        val emb = result.values.first()
                        val outFile = File(context.getExternalFilesDir(null), "${sub}_out_f32.raw")
                        val bb = java.nio.ByteBuffer.allocate(emb.size * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        bb.asFloatBuffer().put(emb)
                        outFile.writeBytes(bb.array())
                        Log.i(tag, "TEST_EPCONTEXT_TOKENS graph=$sub prompt='$prompt' tokens=${tokens.take(used)} out=${outFile.absolutePath}")
                    }
                    out.put(sub, JSONObject().put("loadMs", loadMs).put("runMs", runMs))
                }
            } catch (e: Exception) {
                ok = false
                Log.e(tag, "TEST_EPCONTEXT_FAILED graph=$sub: ${e.message}", e)
                out.put(sub, JSONObject().put("error", e.message))
            }
        }
        Log.i(tag, if (ok) "TEST_EPCONTEXT_SUCCESS" else "TEST_EPCONTEXT_FAILED")
        return out.put("ok", ok).toString()
    }

    /**
     * Loads one EPContext folder (model.onnx + model.bin) and times repeated executes.
     * The LFM3 depthformer takes hidden_states fp32 [1,2048], codes int64 [1,12], masked bool [1,12].
     */
    private fun lfm3DepthCheck(args: Bundle): String {
        val dir = File(args.getString("dir") ?: return errorJson("missing dir"))
        val passes = (args.getString("passes") ?: "3").toIntOrNull()?.coerceIn(1, 12) ?: 3
        val frames = (args.getString("frames") ?: "10").toIntOrNull()?.coerceIn(1, 50) ?: 10
        val t0 = System.nanoTime()
        return try {
            EpContextModel.open(dir).use { model ->
                val loadMs = (System.nanoTime() - t0) / 1_000_000
                val hidden = FloatArray(2048) { i -> ((i % 17) - 8) / 64f }
                val codes = LongArray(12) { 0L }
                val masked = ByteArray(12) { 1 }
                val feeds = linkedMapOf<String, Any>(
                    "hidden_states" to hidden,
                    "codes" to codes,
                    "masked" to masked,
                )
                val warmup0 = System.nanoTime()
                val warm = model.run(feeds)
                val warmupMs = (System.nanoTime() - warmup0) / 1_000_000
                val times = LongArray(frames * passes)
                var last = warm
                for (i in times.indices) {
                    val a = System.nanoTime()
                    last = model.run(feeds)
                    times[i] = (System.nanoTime() - a) / 1_000_000
                }
                val logits = last.getValue("logits")
                val outShape = model.outputs.getValue("logits")
                val vocab = outShape.last().toInt()
                val codebooks = if (outShape.size >= 2) outShape[outShape.size - 2].toInt() else 1
                val finite = logits.all { it.isFinite() }
                val mean = logits.average()
                val std = kotlin.math.sqrt(logits.fold(0.0) { a, x -> a + (x - mean) * (x - mean) } / logits.size)
                val argmax = if (logits.size == codebooks * vocab) {
                    (0 until codebooks).joinToString(",") { cb ->
                        val base = cb * vocab
                        var best = 0
                        var bestV = Float.NEGATIVE_INFINITY
                        for (k in 0 until vocab) {
                            val v = logits[base + k]
                            if (v > bestV) {
                                bestV = v
                                best = k
                            }
                        }
                        best.toString()
                    }
                } else {
                    "shape=${outShape.contentToString()} n=${logits.size}"
                }
                val meanMs = times.average()
                Log.i(
                    tag,
                    "LFM3_DEPTH loadMs=$loadMs warmupMs=$warmupMs frames=$frames passes=$passes " +
                        "n=${times.size} meanMs=${"%.2f".format(meanMs)} minMs=${times.minOrNull()} maxMs=${times.maxOrNull()} " +
                        "finite=$finite std=${"%.4f".format(std)} argmax=$argmax",
                )
                if (!finite) Log.e(tag, "LFM3_DEPTH_FAILED non-finite logits")
                JSONObject()
                    .put("ok", finite)
                    .put("loadMs", loadMs)
                    .put("warmupMs", warmupMs)
                    .put("meanMs", meanMs)
                    .put("minMs", times.minOrNull())
                    .put("maxMs", times.maxOrNull())
                    .toString()
            }
        } catch (e: Exception) {
            Log.e(tag, "LFM3_DEPTH_FAILED: ${e.message}", e)
            errorJson(e.message ?: "depth check failed")
        }
    }

    /**
     * Builds inpainting conditioning from `image` and `mask` files (decoded and scaled to 512x512),
     * runs `dir`/vae_encoder_npu, and writes the 9-channel UNet sample (zero noise latent) and the
     * scaled source-image latent to the app files dir.
     */
    private fun inpaintInputsCheck(args: Bundle): String {
        val dir = File(args.getString("dir") ?: return errorJson("missing dir"))
        val image = readPixels512(args.getString("image") ?: return errorJson("missing image"))
        val mask = readPixels512(args.getString("mask") ?: return errorJson("missing mask"))
        val t0 = System.nanoTime()
        EpContextModel.open(File(dir, "vae_encoder_npu"), EpContextModel.SD15_VAE_ENCODER_512).use { enc ->
            val t1 = System.nanoTime()
            val e = InpaintConditioning.encode(enc, image, mask)
            val encMs = (System.nanoTime() - t1) / 1_000_000
            val sample = InpaintConditioning.unetSample(FloatArray(4 * 64 * 64), e.latentMask, e.maskedImageLatent)
            val files = context.getExternalFilesDir(null)
            writeF32(File(files, "inpaint_unet_sample_f32.raw"), sample)
            writeF32(File(files, "inpaint_image_latent_f32.raw"), e.imageLatent)
            val maskCount = e.latentMask.count { it > 0.5f }
            Log.i(
                tag,
                "TEST_INPAINT_INPUTS_SUCCESS loadMs=${(t1 - t0) / 1_000_000} encodeMs=$encMs (2 encodes) " +
                    "latentMaskOnes=$maskCount/4096 maskedLatentMean=${"%.4f".format(e.maskedImageLatent.average())} " +
                    "imageLatentMean=${"%.4f".format(e.imageLatent.average())}",
            )
            return JSONObject().put("ok", true).put("encodeMs", encMs).toString()
        }
    }

    /**
     * End-to-end NPU inpaint of `image` with `mask` and `prompt`, or image-to-image when `strength` is
     * given without a mask; writes inpaint_out.png to the app files dir.
     */
    private fun inpaintE2eCheck(args: Bundle): String {
        val dir = File(args.getString("dir") ?: return errorJson("missing dir"))
        val image = readPixels512(args.getString("image") ?: return errorJson("missing image"))
        val strength = args.getString("strength")?.toFloatOrNull()
        val maskPath = args.getString("mask")
        val prompt = args.getString("prompt") ?: "a red sports car on a beach"
        val steps = args.getString("steps")?.toIntOrNull() ?: 28
        EpContextUNetResidency.install(context)
        val pipeline = EpContextInpaintPipeline(dir, context)
        val r = when {
            maskPath != null -> pipeline.generate(prompt, "", image, readPixels512(maskPath), steps = steps, strength = strength ?: 1f)
            strength != null -> pipeline.imageToImage(prompt, "", image, strength, steps = steps)
            else -> return errorJson("missing mask or strength")
        }
        val bmp = android.graphics.Bitmap.createBitmap(r.argb, InpaintConditioning.SIZE, InpaintConditioning.SIZE, android.graphics.Bitmap.Config.ARGB_8888)
        val out = File(context.getExternalFilesDir(null), "inpaint_out.png")
        out.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        Log.i(tag, "TEST_INPAINT_E2E_SUCCESS prompt='$prompt' steps=$steps strength=$strength timings=${r.timingsMs} out=${out.absolutePath}")
        return JSONObject().put("ok", true).put("timings", JSONObject(r.timingsMs as Map<*, *>)).toString()
    }

    private fun readPixels512(path: String): IntArray = RawImageDecoder.resize(RawImageDecoder.decodeFile(path), InpaintConditioning.SIZE, InpaintConditioning.SIZE).argb

    /**
     * Decodes `image` with [RawImageDecoder] and with BitmapFactory defaults; writes both as RGB
     * bytes (raw_decode.rgb, default_decode.rgb) to the app files dir for comparison with PIL.
     */
    private fun rawDecodeCheck(args: Bundle): String {
        val path = args.getString("image") ?: return errorJson("missing image")
        val raw = RawImageDecoder.decodeFile(path)
        val def = android.graphics.BitmapFactory.decodeFile(path) ?: return errorJson("cannot decode $path")
        val defPx = IntArray(def.width * def.height).also { def.getPixels(it, 0, def.width, 0, 0, def.width, def.height) }
        fun rgb(px: IntArray) = ByteArray(px.size * 3).also { b ->
            for (i in px.indices) {
                b[3 * i] = (px[i] shr 16).toByte()
                b[3 * i + 1] = (px[i] shr 8).toByte()
                b[3 * i + 2] = px[i].toByte()
            }
        }
        val dir = context.getExternalFilesDir(null)
        File(dir, "raw_decode.rgb").writeBytes(rgb(raw.argb))
        File(dir, "default_decode.rgb").writeBytes(rgb(defPx))
        val diff = raw.argb.indices.count { (raw.argb[it] and 0xFFFFFF) != (defPx[it] and 0xFFFFFF) }
        Log.i(tag, "TEST_RAW_DECODE ${raw.width}x${raw.height} colorSpace=${def.colorSpace} pixelsDifferFromDefault=$diff")
        return JSONObject().put("ok", true).put("width", raw.width).put("height", raw.height).put("differFromDefault", diff).toString()
    }

    /** Reports g_active_mutex hold/wait stats, solo vs overlap timings, and resident llama contexts. */
    private fun dualStreamTelemetryCheck(args: Bundle): String {
        val reset = args.getBoolean("reset", false)
        val engine = llama()
        val telemetry = runCatching { JSONObject(engine?.lockTelemetryJson(reset) ?: "{}") }.getOrDefault(JSONObject())
        val contexts = runCatching { JSONObject(engine?.residentContextsJson() ?: "{}") }.getOrDefault(JSONObject())
        Log.i(tag, "TEST_DUAL_STREAM_TELEMETRY reset=$reset telemetry=$telemetry contexts=$contexts")
        return JSONObject()
            .put("ok", true)
            .put("resident", engine != null)
            .put("telemetry", telemetry)
            .put("residentContexts", contexts)
            .toString()
    }

    private fun writeF32(file: File, data: FloatArray) {
        val bb = java.nio.ByteBuffer.allocate(data.size * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        bb.asFloatBuffer().put(data)
        file.writeBytes(bb.array())
    }

    private fun failStt(message: String): String {
        Log.e(tag, "TEST_STT_FAILED: $message")
        return errorJson(message)
    }

    private fun errorJson(message: String): String = JSONObject().put("ok", false).put("error", message).toString()
}
