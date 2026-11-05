package org.bindx.runtime.ui.models

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModelCacheRefreshTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `stamp changes when a litert cache file is added, rewritten, or removed`() {
        val cacheRoot = temp.newFolder("cache")
        val filesRoot = temp.newFolder("files")
        val litert = File(cacheRoot, LITERT_CACHE_DIR).apply { mkdirs() }
        val blob = File(litert, "gemma_mldrift_program_cache.bin")
        val set = modelCacheWatchSet(cacheRoot, filesRoot)

        val missing = modelCacheDirectoryStamp(set.cacheDirs, set.parentDirs)
        blob.writeBytes(ByteArray(32))
        blob.setLastModified(1_000L)
        val written = modelCacheDirectoryStamp(set.cacheDirs, set.parentDirs)
        blob.writeBytes(ByteArray(64))
        blob.setLastModified(2_000L)
        val rewritten = modelCacheDirectoryStamp(set.cacheDirs, set.parentDirs)
        blob.delete()
        val removed = modelCacheDirectoryStamp(set.cacheDirs, set.parentDirs)

        assertNotEquals(missing, written)
        assertNotEquals(written, rewritten)
        assertNotEquals(rewritten, removed)
    }

    @Test
    fun `stamp ignores files nested under a different cache subdirectory`() {
        val cacheRoot = temp.newFolder("cache")
        File(cacheRoot, LITERT_CACHE_DIR).mkdirs()
        val audio = File(cacheRoot, "tts_audio").apply { mkdirs() }
        val wav = File(audio, "turn.wav").apply { writeText("short") }
        val set = modelCacheWatchSet(cacheRoot, null)
        val before = modelCacheDirectoryStamp(set.cacheDirs, set.parentDirs)

        wav.writeText("a longer clip")

        assertEquals(before, modelCacheDirectoryStamp(set.cacheDirs, set.parentDirs))
    }

    @Test
    fun `stamp changes when a cache file sits directly in the cache root`() {
        val cacheRoot = temp.newFolder("cache")
        val rootBlob = File(cacheRoot, "gemma.xnnpack_cache")
        val set = modelCacheWatchSet(cacheRoot, null)
        val before = modelCacheDirectoryStamp(set.cacheDirs, set.parentDirs)
        rootBlob.writeBytes(ByteArray(8))
        assertNotEquals(before, modelCacheDirectoryStamp(set.cacheDirs, set.parentDirs))
    }

    @Test
    fun `revision bumps on a real cache change and on resume, and ignores a no-op event`() {
        val cacheRoot = temp.newFolder("cache")
        val litert = File(cacheRoot, LITERT_CACHE_DIR).apply { mkdirs() }
        val blob = File(litert, "gemma_mldrift_weight_cache.bin")
        val set = modelCacheWatchSet(cacheRoot, null)
        val revision = ModelCacheRevision()
        revision.prime(set.cacheDirs, set.parentDirs)

        assertFalse(revision.onDirectoryEvent(set.cacheDirs, set.parentDirs, CACHE_EVENT_CLOSE_WRITE))
        assertEquals(0, revision.value)

        blob.writeBytes(ByteArray(16))
        assertTrue(revision.onDirectoryEvent(set.cacheDirs, set.parentDirs, CACHE_EVENT_CLOSE_WRITE or 0x40000000))
        assertEquals(1, revision.value)
        assertFalse(revision.onDirectoryEvent(set.cacheDirs, set.parentDirs, CACHE_EVENT_MODIFY))

        blob.delete()
        assertTrue(revision.onDirectoryEvent(set.cacheDirs, set.parentDirs, CACHE_EVENT_DELETE))
        assertEquals(2, revision.value)

        assertFalse(revision.onDirectoryEvent(set.cacheDirs, set.parentDirs, 0x00000020))
        revision.onResume(set.cacheDirs, set.parentDirs)
        revision.onResume(set.cacheDirs, set.parentDirs)
        assertEquals(4, revision.value)
    }

    @Test
    fun `revision notices a litert_cache directory that appears after prime`() {
        val cacheRoot = temp.newFolder("cache")
        val litert = File(cacheRoot, LITERT_CACHE_DIR)
        val set = modelCacheWatchSet(cacheRoot, null)
        val revision = ModelCacheRevision()
        revision.prime(set.cacheDirs, set.parentDirs)

        litert.mkdirs()
        File(litert, "gemma.bin").writeBytes(ByteArray(4))
        assertTrue(revision.onDirectoryEvent(set.cacheDirs, set.parentDirs, CACHE_EVENT_CREATE))
        assertEquals(1, revision.value)
    }

    @Test
    fun `in-app cache clear increments shared mutation version for all active observers`() {
        val before = currentInAppCacheMutationVersion()
        notifyModelCacheChanged()
        assertEquals(before + 1, currentInAppCacheMutationVersion())
    }

    @Test
    fun `isModelCacheRequired only flags LiteRT models with zero cache and GPU or NPU target`() {
        // LiteRT with zero cache and GPU target -> true
        assertTrue(isModelCacheRequired("file:///sdcard/models/gemma-2b.litertlm", "GPU", 0L))
        assertTrue(isModelCacheRequired("content://downloads/model.tflite", "Adreno GPU", 0L))
        assertTrue(isModelCacheRequired("file:///sdcard/models/qwen.litertlm", "NPU", 0L))

        // LiteRT with existing cache -> false
        assertFalse(isModelCacheRequired("file:///sdcard/models/gemma-2b.litertlm", "GPU", 1024L))

        // LiteRT with CPU target -> false
        assertFalse(isModelCacheRequired("file:///sdcard/models/gemma-2b.litertlm", "CPU", 0L))

        // GGUF even on GPU -> false (GGUF does not compile/require shader cache files)
        assertFalse(isModelCacheRequired("file:///sdcard/models/qwen-2.5-7b.gguf", "GPU", 0L))
        assertFalse(isModelCacheRequired("file:///sdcard/models/llama-3.2-3b.gguf", "\uD83D\uDFE2 GPU (OpenCL)", 0L))

        // ONNX / GGML / Safetensors -> false
        assertFalse(isModelCacheRequired("file:///sdcard/models/encoder.onnx", "GPU", 0L))
        assertFalse(isModelCacheRequired("file:///sdcard/models/whisper-base.bin", "GPU", 0L))
        assertFalse(isModelCacheRequired("file:///sdcard/models/model.safetensors", "GPU", 0L))
    }
}
