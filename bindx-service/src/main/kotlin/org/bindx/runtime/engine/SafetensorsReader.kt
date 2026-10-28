package org.bindx.runtime.engine

import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Lightweight, zero-dependency parser for Hugging Face Safetensors format.
 * Reads tensor shapes and extracts float32 data buffers for neural voice conditioning prompts.
 */
object SafetensorsReader {

    data class TensorInfo(
        val name: String,
        val shape: LongArray,
        val dtype: String,
        val startOffset: Long,
        val endOffset: Long,
    )

    /**
     * Reads a named tensor (or the first tensor if [tensorName] is null) from a safetensors file as a FloatArray.
     */
    fun readFloatTensor(file: File, tensorName: String? = null): FloatArray? {
        if (!file.exists() || file.length() < 10) return null
        return try {
            val bytes = file.readBytes()
            readFloatTensorFromBytes(bytes, tensorName)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Reads a named tensor from an InputStream.
     */
    fun readFloatTensor(inputStream: InputStream, tensorName: String? = null): FloatArray? {
        return try {
            val bytes = inputStream.readBytes()
            readFloatTensorFromBytes(bytes, tensorName)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Parses Safetensors byte payload. If header validation fails, falls back to parsing as raw F32 buffer.
     */
    fun readFloatTensorFromBytes(bytes: ByteArray, tensorName: String? = null): FloatArray? {
        if (bytes.size < 8) return null
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val headerLenLong = buf.getLong(0)

        if (headerLenLong in 2L until (bytes.size - 8).toLong()) {
            val headerLen = headerLenLong.toInt()
            try {
                val headerJson = String(bytes, 8, headerLen, Charsets.UTF_8)
                val json = JSONObject(headerJson)
                val dataStart = 8 + headerLen

                var targetKey = tensorName
                if (targetKey == null || !json.has(targetKey)) {
                    val keys = json.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        if (k != "__metadata__") {
                            targetKey = k
                            break
                        }
                    }
                }

                if (targetKey != null && json.has(targetKey)) {
                    val tensorObj = json.getJSONObject(targetKey)
                    val offsetsArr = tensorObj.getJSONArray("data_offsets")
                    val start = offsetsArr.getLong(0).toInt()
                    val end = offsetsArr.getLong(1).toInt()
                    val byteLength = end - start
                    val numFloats = byteLength / 4

                    val floatBuf = ByteBuffer.wrap(bytes, dataStart + start, byteLength)
                        .order(ByteOrder.LITTLE_ENDIAN)
                        .asFloatBuffer()
                    val result = FloatArray(numFloats)
                    floatBuf.get(result)
                    return result
                }
            } catch (_: Exception) {
                // Header parse failed; fall back to raw float interpretation
            }
        }

        // Fallback: treat entire payload as raw Little-Endian Float32
        val floatCount = bytes.size / 4
        if (floatCount > 0) {
            val floatBuf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            val result = FloatArray(floatCount)
            floatBuf.get(result)
            return result
        }

        return null
    }
}
