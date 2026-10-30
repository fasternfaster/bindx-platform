package org.bindx.runtime.engine

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.nio.LongBuffer

/**
 * One precompiled QNN EPContext ONNX graph (`model.onnx` wrapper + `model.bin` context) run through
 * ONNX Runtime's QNN execution provider on the Hexagon HTP. Inputs (fp32, int32, int64, or bool)
 * and fp32 outputs are bound by name.
 *
 * The session is opened from the wrapper's file path so ORT resolves `ep_cache_context` next to it
 * (`./model.bin` for an SD folder, or the chipset file named inside a TTS wrapper). CPU fallback is
 * disabled: a graph that cannot run fully on QNN fails to load instead of silently running on the CPU.
 */
class EpContextModel private constructor(
    val name: String,
    private val env: OrtEnvironment,
    private val session: OrtSession,
    val inputs: Map<String, LongArray>,
    val inputTypes: Map<String, OnnxJavaType>,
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
         * Opens [dir]/model.onnx with sibling [dir]/model.bin on the QNN HTP backend.
         * When [expectedInputs] is given, the graph's declared input profile must match it or the
         * session is closed and loading fails.
         */
        fun open(dir: File, expectedInputs: Map<String, LongArray>? = null): EpContextModel =
            openWrapper(File(dir, "model.onnx"), File(dir, "model.bin"), expectedInputs)

        /**
         * Opens [wrapper] on the QNN HTP backend. [contextBin] must sit beside it; ORT loads whichever
         * file the wrapper's `ep_cache_context` names, and that name has to be [contextBin].
         */
        fun openWrapper(
            wrapper: File,
            contextBin: File,
            expectedInputs: Map<String, LongArray>? = null,
        ): EpContextModel {
            require(wrapper.isFile) { "missing ${wrapper.absolutePath}" }
            require(contextBin.isFile) { "missing ${contextBin.absolutePath}" }
            require(contextBin.parentFile?.absolutePath == wrapper.parentFile?.absolutePath) {
                "context binary must sit beside ${wrapper.name}"
            }
            val label = wrapper.parentFile?.name ?: wrapper.name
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
            val inputInfo = session.inputInfo.mapValues { it.value.info }
            val inputs = shapes(inputInfo, allowExtra = true)
            val inputTypes = types(inputInfo)
            val outputs = shapes(session.outputInfo.mapValues { it.value.info }, allowExtra = false)
            if (expectedInputs != null) {
                val err = checkProfile(inputs, expectedInputs)
                if (err != null) {
                    session.close()
                    throw IllegalStateException("$label: $err")
                }
            }
            return EpContextModel(label, env, session, inputs, inputTypes, outputs)
        }

        private fun types(info: Map<String, Any>): Map<String, OnnxJavaType> = info.mapValues { (k, v) ->
            (v as? TensorInfo ?: throw IllegalStateException("$k is not a tensor")).type
        }

        private fun shapes(info: Map<String, Any>, allowExtra: Boolean): Map<String, LongArray> = info.mapValues { (k, v) ->
            val t = v as? TensorInfo ?: throw IllegalStateException("$k is not a tensor")
            val extra = allowExtra && (t.type == OnnxJavaType.INT32 || t.type == OnnxJavaType.INT64 || t.type == OnnxJavaType.BOOL)
            require(t.type == OnnxJavaType.FLOAT || extra) {
                "$k is ${t.type}, expected fp32${if (allowExtra) ", int32, int64, or bool" else ""}"
            }
            require(t.shape.all { it > 0 }) { "$k has a dynamic shape ${t.shape.contentToString()}" }
            t.shape
        }
    }

    /**
     * Runs the graph. Every declared input must be present with its full element count:
     * FloatArray for fp32, IntArray for int32, LongArray for int64, ByteArray of 0/1 for bool.
     */
    fun run(feeds: Map<String, Any>): Map<String, FloatArray> {
        require(feeds.keys == inputs.keys) { "$name feeds ${feeds.keys} != inputs ${inputs.keys}" }
        val tensors = feeds.map { (k, data) ->
            val shape = inputs.getValue(k)
            val n = shape.fold(1L) { a, b -> a * b }
            val size = when (data) {
                is FloatArray -> data.size
                is IntArray -> data.size
                is LongArray -> data.size
                is ByteArray -> data.size
                else -> throw IllegalArgumentException("$name input $k must be FloatArray, IntArray, LongArray, or ByteArray")
            }
            require(size.toLong() == n) { "$name input $k has $size values, expected $n" }
            k to tensor(k, data, shape)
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

    private fun tensor(name: String, data: Any, shape: LongArray): OnnxTensor {
        val type = inputTypes.getValue(name)
        return when (type) {
            OnnxJavaType.FLOAT -> OnnxTensor.createTensor(env, FloatBuffer.wrap(data as FloatArray), shape)
            OnnxJavaType.INT32 -> OnnxTensor.createTensor(env, IntBuffer.wrap(data as IntArray), shape)
            OnnxJavaType.INT64 -> OnnxTensor.createTensor(env, LongBuffer.wrap(data as LongArray), shape)
            OnnxJavaType.BOOL -> {
                val bytes = data as ByteArray
                val buf = ByteBuffer.allocateDirect(bytes.size)
                buf.put(bytes)
                buf.rewind()
                OnnxTensor.createTensor(env, buf, shape, OnnxJavaType.BOOL)
            }
            else -> throw IllegalArgumentException("$name input type $type is not supported")
        }
    }

    override fun close() {
        session.close()
    }
}
