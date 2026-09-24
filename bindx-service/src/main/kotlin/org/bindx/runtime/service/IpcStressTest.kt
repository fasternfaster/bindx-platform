package org.bindx.testing

import android.util.Log
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.core.TextPipeHelper
import java.util.UUID

/**
 * Integration test helper for TC-IPC-002. Not a JUnit test - called from TestControlReceiver.
 * For real Binder crossing, TestControlReceiver does actual streamInference call.
 */
object IpcStressTest {
    private const val TAG = "TC-IPC-002"

    fun generate50kTokenPrompt(): String {
        val token = "The quick brown fox jumps over the lazy dog. "
        val tokenBytes = token.toByteArray(Charsets.UTF_8).size
        val targetBytes = 250000
        val sb = StringBuilder(targetBytes + 100)
        var currentBytes = 0
        while (currentBytes < targetBytes) {
            sb.append(token)
            currentBytes += tokenBytes
        }
        return sb.toString()
    }

    fun generate2MBPrompt(): String {
        val chunk = "Lorem ipsum dolor sit amet, consectetur adipiscing elit. "
        val chunkBytes = chunk.toByteArray(Charsets.UTF_8).size
        val targetBytes = 2 * 1024 * 1024
        val sb = StringBuilder(targetBytes + 1000)
        var currentBytes = 0
        while (currentBytes < targetBytes) {
            sb.append(chunk)
            currentBytes += chunkBytes
        }
        return sb.toString()
    }

    fun generate5MBPrompt(): String {
        val chunk = "Stress test payload for IPC-02 pipe transport verification. "
        val chunkBytes = chunk.toByteArray(Charsets.UTF_8).size
        val targetBytes = 5 * 1024 * 1024
        val sb = StringBuilder(targetBytes + 1000)
        var currentBytes = 0
        while (currentBytes < targetBytes) {
            sb.append(chunk)
            currentBytes += chunkBytes
        }
        return sb.toString()
    }

    fun runAll(): Boolean {
        return try {
            Log.i(TAG, "Running pipe roundtrip tests")
            
            val prompt50k = generate50kTokenPrompt()
            val req50k = InferenceRequest(requestId = UUID.randomUUID().toString(), prompt = prompt50k, modality = Modality.TEXT_LLM)
            val piped50k = if (TextPipeHelper.shouldUsePipe(prompt50k)) TextPipeHelper.createPipedRequest(req50k) else req50k
            val resolved50k = TextPipeHelper.resolvePrompt(piped50k)
            val pass50k = resolved50k == prompt50k
            Log.i(TAG, "50k tokens: ${if(pass50k) "PASS" else "FAIL"}")

            val prompt2MB = generate2MBPrompt()
            val req2MB = InferenceRequest(requestId = UUID.randomUUID().toString(), prompt = prompt2MB, modality = Modality.TEXT_LLM)
            val piped2MB = TextPipeHelper.createPipedRequest(req2MB)
            val resolved2MB = TextPipeHelper.resolvePrompt(piped2MB)
            val pass2MB = resolved2MB == prompt2MB
            Log.i(TAG, "2MB: ${if(pass2MB) "PASS" else "FAIL"}")

            pass50k && pass2MB
        } catch (e: Exception) {
            Log.e(TAG, "runAll failed: ${e.message}", e)
            false
        }
    }
}
