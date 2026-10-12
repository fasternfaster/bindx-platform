package org.bindx.runtime.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.util.Log
import java.io.File
import java.nio.FloatBuffer
import java.nio.IntBuffer

/**
 * One precompiled QNN EPContext ONNX graph (`model.onnx` wrapper + `model.bin` context) run through
 * ONNX Runtime's QNN execution provider on the Hexagon HTP. Inputs (fp32, or int32 token ids) and fp32
 * outputs are bound by name.
 *
 * The session is opened from the wrapper's file path so ORT resolves `ep_cache_context` (`./model.bin`)
 * next to it. CPU fallback is disabled: a graph that cannot run fully on QNN fails to load instead of
 * silently running on the CPU.
 */
class EpContextModel private constructor(
    val name: String,
    private val env: OrtEnvironment,
    private val session: OrtSession,
    val inputs: Map<String, LongArray>,
    val outputs: Map<String, LongArray>,
) : AutoCloseable {

    companion object {
        private const val TAG = "EpContextModel"

        init {
            try {
                System.loadLibrary("onnxruntime")
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to preload libonnxruntime: ${t.message}", t)
            }
        }

        /** Fixed v79 profiles of the SD 1.5 inpainting graphs: 512x512, batch 1, sequence 77. */
        val SD15_INPAINT_UNET_512 = mapOf(
            "sample" to longArrayOf(1, 9, 64, 64),
            "timestep" to longArrayOf(1),
            "encoder_hidden_states" to longArrayOf(1, 77, 768),
        )
        val SD15_VAE_ENCODER_512 = mapOf("sample" to longArrayOf(1, 3, 512, 512))
        val SD15_VAE_DECODER_512 = mapOf("latent_sample" to longArrayOf(1, 4, 64, 64))
        val CLIP_L_TEXT_ENCODER_77 = mapOf("tokens" to longArrayOf(1, 77))

        /**
         * Returns null when [declared] matches [expected] exactly (same names, same static shapes),
         * otherwise a message naming the first mismatch.
         */
        fun checkProfile(declared: Map<String, LongArray>, expected: Map<String, LongArray>): String? {
            if (declared.keys != expected.keys) {
                return "inputs ${declared.keys.sorted()} != expected ${expected.keys.sorted()}"
            }
            for ((k, want) in expected) {
                val got = declared.getValue(k)
                if (!got.contentEquals(want)) {
                    return "input $k shape ${got.contentToString()} != expected ${want.contentToString()}"
                }
            }
            return null
        }

        /**
         * Opens [dir]/model.onnx on the QNN HTP backend. When [expectedInputs] is given, the graph's
         * declared input profile must match it or the session is closed and loading fails.
         */
        fun open(dir: File, expectedInputs: Map<String, LongArray>? = null): EpContextModel {
            val wrapper = File(dir, "model.onnx")
            require(wrapper.isFile) { "missing ${wrapper.absolutePath}" }
            require(File(dir, "model.bin").isFile) { "missing ${dir.absolutePath}/model.bin" }
            val env = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions()
            opts.addConfigEntry("session.disable_cpu_ep_fallback", "1")
            opts.addQnn(
                mapOf(
                    "backend_path" to "libQnnHtp.so",
                    "htp_performance_mode" to "burst",
                    "htp_graph_finalization_optimization_mode" to "3",
                ),
            )
            val session = env.createSession(wrapper.absolutePath, opts)
            val inputs = shapes(session.inputInfo.mapValues { it.value.info }, allowInt = true)
            val outputs = shapes(session.outputInfo.mapValues { it.value.info }, allowInt = false)
            if (expectedInputs != null) {
                val err = checkProfile(inputs, expectedInputs)
                if (err != null) {
                    session.close()
                    throw IllegalStateException("${dir.name}: $err")
                }
            }
            return EpContextModel(dir.name, env, session, inputs, outputs)
        }

        private fun shapes(info: Map<String, Any>, allowInt: Boolean): Map<String, LongArray> = info.mapValues { (k, v) ->
            val t = v as? TensorInfo ?: throw IllegalStateException("$k is not a tensor")
            val okType = t.type == ai.onnxruntime.OnnxJavaType.FLOAT || (allowInt && t.type == ai.onnxruntime.OnnxJavaType.INT32)
            require(okType) { "$k is ${t.type}, expected fp32${if (allowInt) " or int32" else ""}" }
            require(t.shape.all { it > 0 }) { "$k has a dynamic shape ${t.shape.contentToString()}" }
            t.shape
        }
    }

    /**
     * Runs the graph. Every declared input must be present with its full element count, as a
     * FloatArray (fp32 inputs) or an IntArray (int32 inputs such as token ids).
     */
    fun run(feeds: Map<String, Any>): Map<String, FloatArray> {
        require(feeds.keys == inputs.keys) { "$name feeds ${feeds.keys} != inputs ${inputs.keys}" }
        val tensors = feeds.map { (k, data) ->
            val shape = inputs.getValue(k)
            val n = shape.fold(1L) { a, b -> a * b }
            val size = when (data) {
                is FloatArray -> data.size
                is IntArray -> data.size
                else -> throw IllegalArgumentException("$name input $k must be FloatArray or IntArray")
            }
            require(size.toLong() == n) { "$name input $k has $size values, expected $n" }
            k to when (data) {
                is FloatArray -> OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape)
                else -> OnnxTensor.createTensor(env, IntBuffer.wrap(data as IntArray), shape)
            }
        }.toMap()
        try {
            session.run(tensors).use { result ->
                return outputs.keys.associateWith { k ->
                    val t = result.get(k).orElseThrow { IllegalStateException("$name: no output $k") } as OnnxTensor
                    val buf = t.floatBuffer
                    FloatArray(buf.remaining()).also { buf.get(it) }
                }
            }
        } finally {
            tensors.values.forEach { it.close() }
        }
    }

    override fun close() {
        session.close()
    }
}
