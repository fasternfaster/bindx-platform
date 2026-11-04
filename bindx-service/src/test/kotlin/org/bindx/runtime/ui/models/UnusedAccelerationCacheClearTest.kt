package org.bindx.runtime.ui.models

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import java.io.File
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.engine.AccelerationPreference
import org.bindx.runtime.engine.LoadAccelerator
import org.bindx.runtime.storage.LiteRtModelCache
import org.bindx.runtime.storage.LiteRtPeakCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UnusedAccelerationCacheClearTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun createModel(
        modelId: String = "gemma-4-e2b",
        displayName: String = "Gemma 4 E2B",
        fileUriString: String = "file:///storage/emulated/0/Download/gemma-4-e2b.litertlm",
    ) = LocalModelEntity(
        modelId = modelId,
        displayName = displayName,
        modality = "TEXT_LLM",
        tier = "SMALL",
        contextWindow = 2048,
        fileUriString = fileUriString,
        sizeBytes = 2_000_000_000L,
    )

    private fun setupMockContext(cacheRoot: File, filesRoot: File): Context {
        val context = mockk<Context>(relaxed = true)
        every { context.cacheDir } returns cacheRoot
        every { context.filesDir } returns filesRoot
        return context
    }

    @Test
    fun activeGpu_keepsGpuCaches_clearsCpuAndNpuCaches() {
        val cacheRoot = temp.newFolder("cache")
        val filesRoot = temp.newFolder("files")
        val litertDir = File(cacheRoot, "litert_cache").apply { mkdirs() }
        val context = setupMockContext(cacheRoot, filesRoot)

        val gpuProgram = File(litertDir, "gemma-4-e2b_mldrift_program_cache.bin").apply { writeBytes(ByteArray(200)) }
        val gpuWeight = File(litertDir, "gemma-4-e2b_mldrift_weight_cache.bin").apply { writeBytes(ByteArray(500)) }
        val gpuOpenCl = File(litertDir, "gemma-4-e2b.opencl_cache").apply { writeBytes(ByteArray(150)) }
        val cpuCache = File(litertDir, "gemma-4-e2b.xnnpack_cache").apply { writeBytes(ByteArray(300)) }
        val npuQnn = File(litertDir, "gemma-4-e2b_qnn_cache.bin").apply { writeBytes(ByteArray(400)) }
        val npuHtp = File(litertDir, "gemma-4-e2b_htp.bin").apply { writeBytes(ByteArray(600)) }
        val npuGeneric = File(litertDir, "gemma-4-e2b_npu.bin").apply { writeBytes(ByteArray(700)) }

        val model = createModel()

        val unusedFiles = LiteRtModelCache.unusedCacheFiles(context, model, LoadAccelerator.GPU)
        val unusedNames = unusedFiles.map { it.name }.toSet()
        assertEquals(
            setOf(
                "gemma-4-e2b.xnnpack_cache",
                "gemma-4-e2b_qnn_cache.bin",
                "gemma-4-e2b_htp.bin",
                "gemma-4-e2b_npu.bin",
            ),
            unusedNames,
        )

        val unusedBytes = LiteRtModelCache.unusedCacheSizeBytes(context, model, LoadAccelerator.GPU)
        assertEquals(300L + 400L + 600L + 700L, unusedBytes)

        val cleared = LiteRtModelCache.clearUnusedCaches(context, model, LoadAccelerator.GPU)
        assertEquals(2000L, cleared)

        // Active GPU files remain intact on disk
        assertTrue(gpuProgram.exists())
        assertEquals(200L, gpuProgram.length())
        assertTrue(gpuWeight.exists())
        assertEquals(500L, gpuWeight.length())
        assertTrue(gpuOpenCl.exists())
        assertEquals(150L, gpuOpenCl.length())

        // Inactive CPU and NPU files have been deleted
        assertFalse(cpuCache.exists())
        assertFalse(npuQnn.exists())
        assertFalse(npuHtp.exists())
        assertFalse(npuGeneric.exists())

        // Re-query shows 0 unused bytes
        assertEquals(0L, LiteRtModelCache.unusedCacheSizeBytes(context, model, LoadAccelerator.GPU))
    }

    @Test
    fun activeCpu_keepsCpuCaches_clearsGpuAndNpuCaches() {
        val cacheRoot = temp.newFolder("cache")
        val filesRoot = temp.newFolder("files")
        val litertDir = File(cacheRoot, "litert_cache").apply { mkdirs() }
        val context = setupMockContext(cacheRoot, filesRoot)

        val cpuCache = File(litertDir, "gemma-4-e2b.xnnpack_cache").apply { writeBytes(ByteArray(350)) }
        val gpuProgram = File(litertDir, "gemma-4-e2b_mldrift_program_cache.bin").apply { writeBytes(ByteArray(250)) }
        val gpuWeight = File(litertDir, "gemma-4-e2b_mldrift_weight_cache.bin").apply { writeBytes(ByteArray(450)) }
        val npuQnn = File(litertDir, "gemma-4-e2b_qnn_cache.bin").apply { writeBytes(ByteArray(650)) }

        val model = createModel()

        val unusedBytes = LiteRtModelCache.unusedCacheSizeBytes(context, model, LoadAccelerator.CPU)
        assertEquals(250L + 450L + 650L, unusedBytes)

        val cleared = LiteRtModelCache.clearUnusedCaches(context, model, LoadAccelerator.CPU)
        assertEquals(1350L, cleared)

        // Active CPU cache remains intact
        assertTrue(cpuCache.exists())
        assertEquals(350L, cpuCache.length())

        // Inactive GPU and NPU caches are deleted
        assertFalse(gpuProgram.exists())
        assertFalse(gpuWeight.exists())
        assertFalse(npuQnn.exists())

        assertEquals(0L, LiteRtModelCache.unusedCacheSizeBytes(context, model, LoadAccelerator.CPU))
    }

    @Test
    fun activeNpu_keepsNpuCaches_clearsCpuAndGpuCaches() {
        val cacheRoot = temp.newFolder("cache")
        val filesRoot = temp.newFolder("files")
        val litertDir = File(cacheRoot, "litert_cache").apply { mkdirs() }
        val context = setupMockContext(cacheRoot, filesRoot)

        val npuQnn = File(litertDir, "gemma-4-e2b_qnn_cache.bin").apply { writeBytes(ByteArray(500)) }
        val npuHtp = File(litertDir, "gemma-4-e2b_htp.bin").apply { writeBytes(ByteArray(600)) }
        val cpuCache = File(litertDir, "gemma-4-e2b.xnnpack_cache").apply { writeBytes(ByteArray(300)) }
        val gpuProgram = File(litertDir, "gemma-4-e2b_mldrift_program_cache.bin").apply { writeBytes(ByteArray(200)) }

        val model = createModel()

        val unusedBytes = LiteRtModelCache.unusedCacheSizeBytes(context, model, LoadAccelerator.NPU)
        assertEquals(300L + 200L, unusedBytes)

        val cleared = LiteRtModelCache.clearUnusedCaches(context, model, LoadAccelerator.NPU)
        assertEquals(500L, cleared)

        // Active NPU caches remain intact
        assertTrue(npuQnn.exists())
        assertEquals(500L, npuQnn.length())
        assertTrue(npuHtp.exists())
        assertEquals(600L, npuHtp.length())

        // Inactive CPU and GPU caches are deleted
        assertFalse(cpuCache.exists())
        assertFalse(gpuProgram.exists())

        assertEquals(0L, LiteRtModelCache.unusedCacheSizeBytes(context, model, LoadAccelerator.NPU))
    }

    @Test
    fun clearUnusedCaches_doesNotTouchOtherModelsOrGeneralAppCache() {
        val cacheRoot = temp.newFolder("cache")
        val filesRoot = temp.newFolder("files")
        val litertDir = File(cacheRoot, "litert_cache").apply { mkdirs() }
        val audioDir = File(cacheRoot, "tts_audio").apply { mkdirs() }
        val attachDir = File(filesRoot, "attachment_cache").apply { mkdirs() }
        val context = setupMockContext(cacheRoot, filesRoot)

        // Target model caches
        val targetCpu = File(litertDir, "gemma-4-e2b.xnnpack_cache").apply { writeBytes(ByteArray(100)) }
        val targetGpu = File(litertDir, "gemma-4-e2b_mldrift_program_cache.bin").apply { writeBytes(ByteArray(200)) }

        // Sibling model caches (must NOT be touched)
        val otherModelCpu = File(litertDir, "qwen-2.5-7b.xnnpack_cache").apply { writeBytes(ByteArray(300)) }
        val otherModelGpu = File(litertDir, "qwen-2.5-7b_mldrift_program_cache.bin").apply { writeBytes(ByteArray(400)) }

        // General application cache artifacts (must NOT be touched)
        val rootAppCache = File(cacheRoot, "app_session_cache.tmp").apply { writeBytes(ByteArray(50)) }
        val audioClip = File(audioDir, "voice_turn_01.wav").apply { writeBytes(ByteArray(500)) }
        val attachment = File(attachDir, "image_preview.png").apply { writeBytes(ByteArray(800)) }

        val model = createModel(modelId = "gemma-4-e2b", displayName = "Gemma 4 E2B")

        // Clear target model with active GPU -> should delete targetCpu only
        val cleared = LiteRtModelCache.clearUnusedCaches(context, model, LoadAccelerator.GPU)
        assertEquals(100L, cleared)

        // Target CPU cache is deleted
        assertFalse(targetCpu.exists())
        // Target active GPU cache is preserved
        assertTrue(targetGpu.exists())

        // Sibling model caches are completely untouched
        assertTrue(otherModelCpu.exists())
        assertEquals(300L, otherModelCpu.length())
        assertTrue(otherModelGpu.exists())
        assertEquals(400L, otherModelGpu.length())

        // General application files are completely untouched
        assertTrue(rootAppCache.exists())
        assertEquals(50L, rootAppCache.length())
        assertTrue(audioClip.exists())
        assertEquals(500L, audioClip.length())
        assertTrue(attachment.exists())
        assertEquals(800L, attachment.length())
    }

    @Test
    fun unmarkedModelCacheFiles_arePreservedAsActiveSharedArtifacts() {
        val cacheRoot = temp.newFolder("cache")
        val filesRoot = temp.newFolder("files")
        val litertDir = File(cacheRoot, "litert_cache").apply { mkdirs() }
        val context = setupMockContext(cacheRoot, filesRoot)

        val unmarked = File(litertDir, "gemma-4-e2b_shared_metadata.bin").apply { writeBytes(ByteArray(250)) }
        val cpuCache = File(litertDir, "gemma-4-e2b.xnnpack_cache").apply { writeBytes(ByteArray(300)) }

        val model = createModel()

        // Unmarked files count toward every peak and are never considered dormant
        val unusedFiles = LiteRtModelCache.unusedCacheFiles(context, model, LoadAccelerator.GPU)
        assertEquals(listOf(cpuCache), unusedFiles)

        LiteRtModelCache.clearUnusedCaches(context, model, LoadAccelerator.GPU)
        assertTrue(unmarked.exists())
        assertFalse(cpuCache.exists())
    }

    @Test
    fun ggufModels_returnZeroBytes_andClearIsNoOp() {
        val cacheRoot = temp.newFolder("cache")
        val filesRoot = temp.newFolder("files")
        val litertDir = File(cacheRoot, "litert_cache").apply { mkdirs() }
        val context = setupMockContext(cacheRoot, filesRoot)

        val dummyFile = File(litertDir, "phi-2.xnnpack_cache").apply { writeBytes(ByteArray(100)) }

        val ggufModel = createModel(
            modelId = "phi-2",
            displayName = "Phi 2",
            fileUriString = "file:///storage/emulated/0/Download/phi-2.gguf",
        )

        assertEquals(emptyList<File>(), LiteRtModelCache.unusedCacheFiles(context, ggufModel, LoadAccelerator.GPU))
        assertEquals(0L, LiteRtModelCache.unusedCacheSizeBytes(context, ggufModel, LoadAccelerator.GPU))
        assertEquals(0L, LiteRtModelCache.clearUnusedCaches(context, ggufModel, LoadAccelerator.GPU))

        // Existing files on disk remain untouched
        assertTrue(dummyFile.exists())
    }

    @Test
    fun modelFileItself_isNeverTreatedAsCacheOrDeleted() {
        val cacheRoot = temp.newFolder("cache")
        val filesRoot = temp.newFolder("files")
        val litertDir = File(cacheRoot, "litert_cache").apply { mkdirs() }
        val context = setupMockContext(cacheRoot, filesRoot)

        val modelFile = File(litertDir, "gemma-4-e2b.litertlm").apply { writeBytes(ByteArray(1024)) }
        val tfliteFile = File(litertDir, "gemma-4-e2b.tflite").apply { writeBytes(ByteArray(1024)) }

        val model = createModel()

        val unused = LiteRtModelCache.unusedCacheFiles(context, model, LoadAccelerator.CPU)
        assertTrue(unused.none { it.name.endsWith(".litertlm") || it.name.endsWith(".tflite") })

        LiteRtModelCache.clearUnusedCaches(context, model, LoadAccelerator.CPU)
        assertTrue(modelFile.exists())
        assertTrue(tfliteFile.exists())
    }

    @Test
    fun accelerationPreferenceOverloads_correctlyResolveActiveCache() {
        val cacheRoot = temp.newFolder("cache")
        val filesRoot = temp.newFolder("files")
        val litertDir = File(cacheRoot, "litert_cache").apply { mkdirs() }
        val context = setupMockContext(cacheRoot, filesRoot)

        val cpu = File(litertDir, "gemma-4-e2b.xnnpack_cache").apply { writeBytes(ByteArray(100)) }
        val gpu = File(litertDir, "gemma-4-e2b_mldrift_program_cache.bin").apply { writeBytes(ByteArray(200)) }
        val npu = File(litertDir, "gemma-4-e2b_qnn_cache.bin").apply { writeBytes(ByteArray(300)) }

        val model = createModel()

        // AUTO maps to GPU peak -> CPU + NPU are unused (100 + 300 = 400)
        assertEquals(400L, LiteRtModelCache.unusedCacheSizeBytes(context, model, AccelerationPreference.AUTO))

        // PREFER_GPU maps to GPU peak -> CPU + NPU are unused (400)
        assertEquals(400L, LiteRtModelCache.unusedCacheSizeBytes(context, model, AccelerationPreference.PREFER_GPU))

        // PREFER_NPU maps to NPU peak -> CPU + GPU are unused (100 + 200 = 300)
        assertEquals(300L, LiteRtModelCache.unusedCacheSizeBytes(context, model, AccelerationPreference.PREFER_NPU))

        // CPU_ONLY maps to CPU peak -> GPU + NPU are unused (200 + 300 = 500)
        assertEquals(500L, LiteRtModelCache.unusedCacheSizeBytes(context, model, AccelerationPreference.CPU_ONLY))
    }

    @Test
    fun formatCacheBytes_formatsUnitsAccurately() {
        assertEquals("0 B", formatCacheBytes(-10L))
        assertEquals("0 B", formatCacheBytes(0L))
        assertEquals("512 B", formatCacheBytes(512L))
        assertEquals("2.0 KB", formatCacheBytes(2048L))
        assertEquals("10.0 MB", formatCacheBytes(10L * 1024L * 1024L))
        assertEquals("1.5 GB", formatCacheBytes((1.5 * 1024L * 1024L * 1024L).toLong()))
    }

    @Test
    fun peakCacheMapping_andCountsTowardPeakRules() {
        assertEquals(LiteRtPeakCache.GPU, LiteRtModelCache.toPeakCache(LoadAccelerator.GPU))
        assertEquals(LiteRtPeakCache.CPU, LiteRtModelCache.toPeakCache(LoadAccelerator.CPU))
        assertEquals(LiteRtPeakCache.NPU, LiteRtModelCache.toPeakCache(LoadAccelerator.NPU))

        assertTrue(LiteRtModelCache.countsTowardPeak("gemma.xnnpack_cache", LiteRtPeakCache.ALL))
        assertTrue(LiteRtModelCache.countsTowardPeak("gemma.xnnpack_cache", LiteRtPeakCache.CPU))
        assertFalse(LiteRtModelCache.countsTowardPeak("gemma.xnnpack_cache", LiteRtPeakCache.GPU))
        assertFalse(LiteRtModelCache.countsTowardPeak("gemma.xnnpack_cache", LiteRtPeakCache.NPU))

        assertTrue(LiteRtModelCache.countsTowardPeak("gemma_mldrift_weight_cache.bin", LiteRtPeakCache.GPU))
        assertFalse(LiteRtModelCache.countsTowardPeak("gemma_mldrift_weight_cache.bin", LiteRtPeakCache.CPU))
        assertFalse(LiteRtModelCache.countsTowardPeak("gemma_mldrift_weight_cache.bin", LiteRtPeakCache.NPU))

        assertTrue(LiteRtModelCache.countsTowardPeak("gemma_qnn_cache.bin", LiteRtPeakCache.NPU))
        assertFalse(LiteRtModelCache.countsTowardPeak("gemma_qnn_cache.bin", LiteRtPeakCache.CPU))
        assertFalse(LiteRtModelCache.countsTowardPeak("gemma_qnn_cache.bin", LiteRtPeakCache.GPU))

        // Unmarked files count for CPU, GPU, NPU
        assertTrue(LiteRtModelCache.countsTowardPeak("gemma_unmarked.bin", LiteRtPeakCache.CPU))
        assertTrue(LiteRtModelCache.countsTowardPeak("gemma_unmarked.bin", LiteRtPeakCache.GPU))
        assertTrue(LiteRtModelCache.countsTowardPeak("gemma_unmarked.bin", LiteRtPeakCache.NPU))
    }
}
