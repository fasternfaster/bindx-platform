package org.bindx.runtime.storage

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A catalog row addresses its pack through the storage framework, so decoding that URI is the only way to read
 * the pack's own files (SPEC STT-05.2). Both shapes the app actually stores are covered: a percent-encoded
 * `content://` document id and a plain `file://` path.
 */
class LiveSpeechInUriPathTest {
    @Test
    fun externalStorageDocumentIdDecodesToTheRealPath() {
        val uri = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FLLM%20Models" +
            "/document/primary%3ADocuments%2FLLM%20Models%2FLiquidAI%2FLFM3-Omni-2B-GGUF" +
            "%2FLFM3-Omni-2B-Q4_K_M.gguf"
        val path = LiveSpeechIn.decodeUriToPath(uri)
        assertEquals(
            File("/sdcard", "Documents/LLM Models/LiquidAI/LFM3-Omni-2B-GGUF/LFM3-Omni-2B-Q4_K_M.gguf").path,
            path,
        )
        assertEquals("LFM3-Omni-2B-GGUF", path?.let { File(it).parentFile?.name })
    }

    @Test
    fun fileUriStillDecodes() {
        val path = LiveSpeechIn.decodeUriToPath(
            "file:///sdcard/Documents/LLM%20Models/LiquidAI/LFM3-Omni-2B-GGUF/LFM3-Omni-2B-Q4_K_M.gguf",
        )
        assertEquals(
            File("/sdcard", "Documents/LLM Models/LiquidAI/LFM3-Omni-2B-GGUF/LFM3-Omni-2B-Q4_K_M.gguf").path,
            path,
        )
    }

    @Test
    fun aDecodedPathIsOnlyReturnedAsRealWhenItExists() {
        val dir = java.nio.file.Files.createTempDirectory("uri-real-").toFile()
        val weights = File(dir, "LFM3-Omni-2B-Q4_K_M.gguf")
        weights.writeBytes(byteArrayOf(1))
        // The pure decode names a path; the resolving form refuses one that is not there.
        val missing = File(dir, "nope.gguf").path
        assertNull(LiveSpeechIn.resolveExistingUriPath("file://$missing"))
        assertEquals(weights.path, LiveSpeechIn.resolveExistingUriPath("file://${weights.path}"))
    }

    @Test
    fun junkAndEmptyAreNull() {
        assertNull(LiveSpeechIn.decodeUriToPath(""))
        assertNull(LiveSpeechIn.decodeUriToPath("   "))
        assertNull(LiveSpeechIn.decodeUriToPath("LFM3-Omni-2B-Q4_K_M"))
    }
}
