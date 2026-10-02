package org.bindx.runtime.service

import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import org.bindx.core.TokenPipeHelper

/**
 * Second binder hop for a prompt that does not fit in [org.bindx.core.InferenceRequest].
 * Frame: 4-byte big-endian prompt length, prompt bytes, 4-byte big-endian system length, system bytes.
 * System length 0 keeps the system prompt on the parcel.
 * The write end is closed on the writer thread after the frame is flushed.
 */
internal object LargePromptFrame {
    private const val TAG = "LargePromptFrame"
    const val MAX_BYTES = 10 * 1024 * 1024

    data class Payload(
        val prompt: String,
        val system: String?,
    )

    fun openReadEnd(
        prompt: ByteArray,
        system: ByteArray?,
    ): ParcelFileDescriptor {
        val pipe = TokenPipeHelper.createPipe()
        val writeEnd = pipe[1]
        Thread {
            try {
                DataOutputStream(TokenPipeHelper.openOutputStream(writeEnd)).use { out ->
                    out.writeInt(prompt.size)
                    if (prompt.isNotEmpty()) out.write(prompt)
                    val systemBytes = system ?: ByteArray(0)
                    out.writeInt(systemBytes.size)
                    if (systemBytes.isNotEmpty()) out.write(systemBytes)
                    out.flush()
                }
            } catch (e: Exception) {
                Log.e(TAG, "large prompt write failed: ${e.message}")
            } finally {
                try {
                    writeEnd.close()
                } catch (_: Exception) {
                }
            }
        }.apply {
            name = "BindX-LargePrompt"
            isDaemon = true
            start()
        }
        return pipe[0]
    }

    fun read(fd: ParcelFileDescriptor): Payload {
        DataInputStream(TokenPipeHelper.openInputStream(fd)).use { input ->
            val promptLen = readLen(input, "prompt")
            val promptBytes = readExact(input, promptLen)
            val systemLen = readLen(input, "system")
            val system = if (systemLen == 0) {
                null
            } else {
                String(readExact(input, systemLen), Charsets.UTF_8)
            }
            return Payload(String(promptBytes, Charsets.UTF_8), system)
        }
    }

    private fun readLen(input: DataInputStream, label: String): Int {
        val length = try {
            input.readInt()
        } catch (e: EOFException) {
            throw IllegalStateException("Large prompt pipe truncated: missing $label length", e)
        }
        if (length < 0 || length > MAX_BYTES) {
            throw IllegalStateException("Large prompt pipe $label length invalid: $length")
        }
        return length
    }

    private fun readExact(input: DataInputStream, length: Int): ByteArray {
        if (length == 0) return ByteArray(0)
        val bytes = ByteArray(length)
        var readTotal = 0
        while (readTotal < length) {
            val n = input.read(bytes, readTotal, length - readTotal)
            if (n < 0) {
                throw IllegalStateException("Large prompt pipe truncated: $readTotal/$length")
            }
            readTotal += n
        }
        return bytes
    }
}
