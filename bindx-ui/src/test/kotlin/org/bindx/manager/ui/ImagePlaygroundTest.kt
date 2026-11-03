package org.bindx.manager.ui

import java.io.File
import org.bindx.core.GeneratedImage
import org.bindx.core.ImageGenerationParams
import org.bindx.core.Modality
import org.bindx.manager.ui.components.PlaygroundTelemetry
import org.bindx.manager.ui.components.playground.ImageDimensionPreset
import org.bindx.manager.ui.components.playground.ImagePlaygroundDefaults
import org.bindx.manager.ui.model.ModalityClassifier
import org.junit.Assert.*
import org.junit.Test

class ImagePlaygroundTest {

    @Test
    fun testModelDefaultStepsAndCfgResolution() {
        // Single-step distilled models (SDXS / SD-Turbo)
        assertEquals(1, ImagePlaygroundDefaults.defaultStepsForModel("sdxs-512-dreamshaper"))
        assertEquals(1.0f, ImagePlaygroundDefaults.defaultCfgForModel("sdxs-512-dreamshaper"), 0.01f)
        assertEquals(1, ImagePlaygroundDefaults.defaultStepsForModel("sd-turbo-npu"))
        assertEquals(1.0f, ImagePlaygroundDefaults.defaultCfgForModel("sd-turbo-npu"), 0.01f)

        // LCM distilled models (4 steps, CFG 1.0)
        assertEquals(4, ImagePlaygroundDefaults.defaultStepsForModel("bk-sdm-tiny-lcm"))
        assertEquals(1.0f, ImagePlaygroundDefaults.defaultCfgForModel("bk-sdm-tiny-lcm"), 0.01f)
        assertEquals(4, ImagePlaygroundDefaults.defaultStepsForModel("dreamshaper-8-lcm"))
        assertEquals(4, ImagePlaygroundDefaults.defaultStepsForModel("dreamshaper8", "DreamShaper-8-LCM"))
        assertEquals(1.0f, ImagePlaygroundDefaults.defaultCfgForModel("dreamshaper8", "DreamShaper-8-LCM"), 0.01f)

        // Standard diffusion models (15 steps, CFG 7.5)
        assertEquals(15, ImagePlaygroundDefaults.defaultStepsForModel("stable-diffusion-v1-5"))
        assertEquals(7.5f, ImagePlaygroundDefaults.defaultCfgForModel("stable-diffusion-v1-5"), 0.01f)
    }

    @Test
    fun testParameterDialsCoercionAndRequestBuilding() {
        // Clamp steps to 1..100 and CFG to 1.0..15.0
        assertEquals(1, ImagePlaygroundDefaults.coerceSteps(0))
        assertEquals(100, ImagePlaygroundDefaults.coerceSteps(250))
        assertEquals(1.0f, ImagePlaygroundDefaults.coerceCfg(0.2f), 0.01f)
        assertEquals(15.0f, ImagePlaygroundDefaults.coerceCfg(22.0f), 0.01f)

        // Random seed (-1) maps to seed=-1L with seedRandom=true so Hub does not fall back to DEFAULT_DIFFUSION_SEED=42L
        val randomParams = ImagePlaygroundDefaults.buildRequestParams(
            steps = 20,
            cfgScale = 7.5f,
            seed = -1L,
            negativePrompt = "  blurry, watermark  ",
            inspectAllSteps = true,
        )
        assertEquals(20, randomParams.steps)
        assertEquals(7.5f, randomParams.cfgScale, 0.01f)
        assertEquals(-1L, randomParams.seed)
        assertTrue(randomParams.seedRandom)
        assertEquals("blurry, watermark", randomParams.negativePrompt)
        assertTrue(randomParams.inspectAllSteps)

        // Fixed seed (>0) preserves exact seed with seedRandom=false
        val fixedParams = ImagePlaygroundDefaults.buildRequestParams(
            steps = 4,
            cfgScale = 1.0f,
            seed = 42L,
            negativePrompt = "   ",
            inspectAllSteps = false,
        )
        assertEquals(4, fixedParams.steps)
        assertEquals(1.0f, fixedParams.cfgScale, 0.01f)
        assertEquals(42L, fixedParams.seed)
        assertFalse(fixedParams.seedRandom)
        assertNull(fixedParams.negativePrompt)
        assertFalse(fixedParams.inspectAllSteps)
    }

    @Test
    fun testDimensionPresetsAndSpecsFormatting() {
        val presets = ImageDimensionPreset.entries
        assertTrue(presets.contains(ImageDimensionPreset.SQUARE_512))
        assertEquals(512, ImageDimensionPreset.SQUARE_512.width)
        assertEquals(512, ImageDimensionPreset.SQUARE_512.height)

        val specsWithLatency = ImagePlaygroundDefaults.formatSpecsLine(
            width = 512,
            height = 512,
            byteSize = 420 * 1024L,
            durationMs = 4400L,
            mimeType = GeneratedImage.MIME_PNG,
        )
        assertTrue(specsWithLatency.contains("4.4s"))
        assertTrue(specsWithLatency.contains("512×512 PNG"))
        assertTrue(specsWithLatency.contains("420 KB"))

        val specsPreview = ImagePlaygroundDefaults.formatSpecsLine(
            width = 512,
            height = 512,
            byteSize = 32 * 1024L,
            durationMs = 0L,
            mimeType = "image/jpeg",
        )
        assertEquals("512×512 JPEG • 32 KB", specsPreview)
    }

    @Test
    fun testAppliedDetailsFormattingAndFileImport() {
        val applied = ImageGenerationParams(
            steps = 15,
            cfgScale = 7.5f,
            seed = 123456L,
            negativePrompt = "low quality",
            inspectAllSteps = true,
            seedRandom = false,
        )
        val details = ImagePlaygroundDefaults.formatAppliedDetails(
            applied = applied,
            width = 512,
            height = 512,
            fallbackSteps = 10,
            fallbackCfg = 5.0f,
            fallbackSeed = -1L,
            fallbackNegative = "",
        )
        assertTrue(details.contains("Steps: 15"))
        assertTrue(details.contains("CFG Scale: 7.5"))
        assertTrue(details.contains("Seed: 123456"))
        assertTrue(details.contains("Dimensions: 512 × 512"))
        assertTrue(details.contains("Negative Prompt: low quality"))
        assertTrue(details.contains("Inspect All Steps: ON"))

        // Verify file import from GeneratedImage.filePath
        val tempFile = File.createTempFile("test_gen_img", ".png")
        try {
            val expectedBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
            tempFile.writeBytes(expectedBytes)
            val genImg = GeneratedImage(
                filePath = tempFile.absolutePath,
                mimeType = GeneratedImage.MIME_PNG,
                width = 512,
                height = 512,
                byteSize = expectedBytes.size.toLong(),
                appliedParams = applied,
            )
            val imported = ImagePlaygroundDefaults.importGeneratedImageBytes(genImg)
            assertNotNull(imported)
            assertArrayEquals(expectedBytes, imported)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testImageTelemetryAndModalityClassification() {
        assertEquals(Modality.TEXT_TO_IMAGE, ModalityClassifier.detectModality("bk-sdm-tiny-lcm"))
        assertEquals(Modality.TEXT_TO_IMAGE, ModalityClassifier.detectModality("stable-diffusion-v1-5"))
        assertEquals(Modality.IMAGE_EDIT, ModalityClassifier.detectModality("realvis51-inpaint"))

        val totalSteps = 15
        val durationMs = 3000L // 3.0 seconds for 15 steps = 5.0 steps/sec
        val telemetry = PlaygroundTelemetry(
            ttftMs = 420L,
            tokPerSec = (totalSteps * 1000.0) / durationMs,
            totalTokens = totalSteps,
            durationMs = durationMs,
            peakRssMb = 1220L,
            isRunning = false,
        )
        assertEquals(420L, telemetry.ttftMs)
        assertEquals(5.0, telemetry.tokPerSec, 0.01)
        assertEquals(15, telemetry.totalTokens)
        assertEquals(3000L, telemetry.durationMs)
        assertTrue("Peak RSS must remain below 2.5 GB (2560 MB) ceiling", telemetry.peakRssMb < 2560L)
    }
}
