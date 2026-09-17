package org.bindx.runtime.storage

import org.bindx.core.Modality
import org.json.JSONObject
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Reads architecture / tensor metadata from a weight file. Does not inspect filenames.
 */
internal object WeightFileInspector {
    private const val GGUF_MAGIC = 0x46554747 // "GGUF" little-endian
    private const val GGUF_TYPE_STRING = 8
    private const val GGUF_TYPE_ARRAY = 9
    private const val MAX_KV = 256
    private const val MAX_STRING = 4096
    private const val MAX_SAFETENSORS_HEADER = 1_000_000

    fun inspect(input: InputStream, fileName: String): String? {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return try {
            when (ext) {
                "gguf" -> inspectGguf(input)
                "safetensors" -> inspectSafetensors(input)
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun inspectGguf(input: InputStream): String? {
        val reader = LittleEndianReader(input)
        if (reader.readU32().toInt() != GGUF_MAGIC) return null
        reader.readU32() // version
        reader.readU64() // tensor count
        val kvCount = reader.readU64()
        if (kvCount < 0 || kvCount > MAX_KV) return null
        repeat(kvCount.toInt()) {
            val key = reader.readString() ?: return null
            val type = reader.readU32().toInt()
            if (key == "general.architecture" && type == GGUF_TYPE_STRING) {
                val arch = reader.readString() ?: return null
                return ModelModalityClassifier.modalityFromArchitecture(arch)
            }
            if (!reader.skipValue(type)) return null
        }
        return null
    }

    private fun inspectSafetensors(input: InputStream): String? {
        val lenBuf = ByteArray(8)
        if (input.read(lenBuf) != 8) return null
        val headerLen = ByteBuffer.wrap(lenBuf).order(ByteOrder.LITTLE_ENDIAN).long
        if (headerLen <= 0 || headerLen > MAX_SAFETENSORS_HEADER) return null
        val headerBytes = ByteArray(headerLen.toInt())
        var offset = 0
        while (offset < headerBytes.size) {
            val n = input.read(headerBytes, offset, headerBytes.size - offset)
            if (n <= 0) return null
            offset += n
        }
        val header = JSONObject(String(headerBytes, StandardCharsets.UTF_8))
        val keys = header.keys().asSequence().map { it.lowercase() }.toList()
        if (keys.any { it.contains("diffusion") || it.startsWith("unet") || it.contains("vae") }) {
            return Modality.TEXT_TO_IMAGE
        }
        return null
    }

    private class LittleEndianReader(private val input: InputStream) {
        fun readU32(): Long {
            val b = readExact(4)
            return (b[0].toLong() and 0xFF) or
                ((b[1].toLong() and 0xFF) shl 8) or
                ((b[2].toLong() and 0xFF) shl 16) or
                ((b[3].toLong() and 0xFF) shl 24)
        }

        fun readU64(): Long {
            val lo = readU32()
            val hi = readU32()
            return (hi shl 32) or lo
        }

        fun readString(): String? {
            val len = readU64()
            if (len < 0 || len > MAX_STRING) return null
            if (len == 0L) return ""
            return String(readExact(len.toInt()), StandardCharsets.UTF_8)
        }

        fun skipValue(type: Int): Boolean {
            return when (type) {
                0, 1, 7 -> skip(1)
                2, 3 -> skip(2)
                4, 5, 6 -> skip(4)
                10, 11, 12 -> skip(8)
                GGUF_TYPE_STRING -> {
                    val len = readU64()
                    if (len < 0 || len > MAX_STRING) false else skip(len.toInt())
                }
                GGUF_TYPE_ARRAY -> {
                    val elemType = readU32().toInt()
                    val count = readU64()
                    if (count < 0 || count > 10_000) return false
                    repeat(count.toInt()) { if (!skipValue(elemType)) return false }
                    true
                }
                else -> false
            }
        }

        private fun skip(n: Int): Boolean {
            var remaining = n.toLong()
            while (remaining > 0) {
                val skipped = input.skip(remaining)
                if (skipped <= 0) return false
                remaining -= skipped
            }
            return true
        }

        private fun readExact(n: Int): ByteArray {
            val buf = ByteArray(n)
            var offset = 0
            while (offset < n) {
                val r = input.read(buf, offset, n - offset)
                if (r < 0) throw java.io.EOFException()
                offset += r
            }
            return buf
        }
    }
}
