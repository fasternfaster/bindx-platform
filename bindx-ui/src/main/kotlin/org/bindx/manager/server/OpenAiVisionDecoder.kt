package org.bindx.manager.server

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.util.Base64
import org.bindx.core.FrameMemoryHelper

data class DecodedVisionImage(
    val bytes: ByteArray,
    val width: Int,
    val height: Int,
    val format: Int,
)

/**
 * Decodes OpenAI multimodal `image_url` / `input_image` base64 data URIs into Lane 3
 * SharedMemory-ready frame descriptors (SEC-08.4, IPC-03).
 */
object OpenAiVisionDecoder {

    private const val MAX_IMAGE_BYTES = 16 * 1024 * 1024 // 16 MB per image

    fun decodeDataUri(uri: String): DecodedVisionImage {
        val trimmed = uri.trim()
        if (!trimmed.startsWith("data:", ignoreCase = true)) {
            throw IllegalArgumentException("Only base64 data:image/... URIs are supported for vision inputs")
        }
        val commaIdx = trimmed.indexOf(',')
        if (commaIdx < 0) {
            throw IllegalArgumentException("Malformed image data URI")
        }
        val meta = trimmed.substring(5, commaIdx).lowercase()
        if (!meta.contains(";base64")) {
            throw IllegalArgumentException("Image data URI must be base64-encoded")
        }
        val b64Payload = trimmed.substring(commaIdx + 1).replace(Regex("\\s+"), "")
        val rawBytes = try {
            Base64.getDecoder().decode(b64Payload)
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid base64 image payload: ${e.message}")
        }
        if (rawBytes.isEmpty() || rawBytes.size > MAX_IMAGE_BYTES) {
            throw IllegalArgumentException("Image payload size out of bounds (${rawBytes.size} bytes)")
        }

        // Fast pure-Kotlin PNG header check (works on JVM unit tests & Android)
        parsePngDimensions(rawBytes)?.let { (w, h) ->
            return DecodedVisionImage(
                bytes = rawBytes,
                width = w,
                height = h,
                format = FrameMemoryHelper.FORMAT_PNG,
            )
        }

        // Fast pure-Kotlin JPEG header check
        parseJpegDimensions(rawBytes)?.let { (w, h) ->
            return DecodedVisionImage(
                bytes = rawBytes,
                width = w,
                height = h,
                format = FrameMemoryHelper.FORMAT_JPEG,
            )
        }

        // Fallback on Android for WebP / other BitmapFactory-supported formats -> transcode to PNG
        val bmp = runCatching { BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) }.getOrNull()
            ?: throw IllegalArgumentException("Unsupported or unreadable image format (expected PNG or JPEG)")
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        val pngBytes = out.toByteArray()
        val w = bmp.width
        val h = bmp.height
        bmp.recycle()
        return DecodedVisionImage(
            bytes = pngBytes,
            width = w,
            height = h,
            format = FrameMemoryHelper.FORMAT_PNG,
        )
    }

    internal fun parsePngDimensions(bytes: ByteArray): Pair<Int, Int>? {
        if (bytes.size < 24) return null
        val sig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        for (i in sig.indices) {
            if (bytes[i] != sig[i]) return null
        }
        val width = readBigEndianInt(bytes, 16)
        val height = readBigEndianInt(bytes, 20)
        if (width <= 0 || height <= 0) return null
        return width to height
    }

    internal fun parseJpegDimensions(bytes: ByteArray): Pair<Int, Int>? {
        if (bytes.size < 4 || (bytes[0].toInt() and 0xFF) != 0xFF || (bytes[1].toInt() and 0xFF) != 0xD8) {
            return null
        }
        var pos = 2
        while (pos + 4 < bytes.size) {
            if ((bytes[pos].toInt() and 0xFF) != 0xFF) return null
            while (pos < bytes.size && (bytes[pos].toInt() and 0xFF) == 0xFF) pos++
            if (pos >= bytes.size) return null
            val marker = bytes[pos++].toInt() and 0xFF
            if (marker == 0xD9 || marker == 0xDA) break
            if (pos + 2 > bytes.size) return null
            val segLen = ((bytes[pos].toInt() and 0xFF) shl 8) or (bytes[pos + 1].toInt() and 0xFF)
            if (segLen < 2 || pos + segLen > bytes.size) return null
            if (marker in listOf(0xC0, 0xC1, 0xC2, 0xC3)) {
                if (pos + 7 > bytes.size) return null
                val height = ((bytes[pos + 3].toInt() and 0xFF) shl 8) or (bytes[pos + 4].toInt() and 0xFF)
                val width = ((bytes[pos + 5].toInt() and 0xFF) shl 8) or (bytes[pos + 6].toInt() and 0xFF)
                if (width > 0 && height > 0) return width to height
            }
            pos += segLen
        }
        return null
    }

    private fun readBigEndianInt(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
}
