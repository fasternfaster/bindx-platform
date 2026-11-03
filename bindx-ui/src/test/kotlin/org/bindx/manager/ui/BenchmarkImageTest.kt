package org.bindx.manager.ui

import org.bindx.core.DiffusionPreview
import org.bindx.core.Modality
import org.bindx.manager.ui.components.playground.BenchmarkAboutResults
import org.bindx.manager.ui.components.playground.BenchmarkAcceleration
import org.bindx.manager.ui.components.playground.BenchmarkCandidate
import org.bindx.manager.ui.components.playground.BenchmarkCandidateResult
import org.bindx.manager.ui.components.playground.BenchmarkImageRun
import org.bindx.manager.ui.components.playground.BenchmarkModalityGate
import org.bindx.manager.ui.components.playground.BenchmarkSettings
import org.bindx.manager.ui.components.playground.BenchmarkSettingsHeader
import org.bindx.manager.ui.components.playground.BenchmarkTask
import org.bindx.manager.ui.components.playground.SavedBenchmarkConfig
import org.bindx.manager.ui.components.playground.TurnResult
import org.bindx.manager.ui.components.playground.generateMarkdownSummary
import org.bindx.manager.ui.components.playground.imageBenchmarkRequest
import org.bindx.manager.ui.components.playground.matrixColumnsFor
import org.bindx.manager.ui.components.playground.writeBenchmarkPreview
import org.bindx.manager.ui.model.PlaygroundModel
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkImageTest {
    private val sd = PlaygroundModel(id = "dreamshaper8-lcm", displayName = "DreamShaper LCM", modality = Modality.TEXT_TO_IMAGE, format = "QNN", acceleration = "NPU")

    @Test
    fun requestUsesSharedStepsCfgAndSeedAndNoAcceleration() {
        val settings = BenchmarkSettings(imageStepsAuto = false, imageSteps = 8, imageCfg = 2.5f, imageSeed = 42, imageNegative = "blur")
        val req = imageBenchmarkRequest(BenchmarkCandidate(sd), "  apple  ", settings, BenchmarkImageRun.suiteSeed(settings.imageSeed))
        assertEquals(Modality.TEXT_TO_IMAGE, req.modality)
        assertEquals("dreamshaper8-lcm", req.preferredModelId)
        assertEquals("apple", req.prompt)
        assertEquals(8, req.imageParams?.steps)
        assertEquals(2.5f, req.imageParams?.cfgScale ?: 0f, 0.01f)
        assertEquals(42L, req.imageParams?.seed)
        assertEquals(false, req.imageParams?.seedRandom)
        assertEquals("blur", req.imageParams?.negativePrompt)
        assertNull(req.acceleration)
        assertNull(BenchmarkAcceleration.defaultFor(sd, BenchmarkTask.IMAGE))
        assertFalse(BenchmarkAcceleration.hasProfiles(sd, BenchmarkTask.IMAGE))
    }

    @Test
    fun autoUsesEachModelsOwnStepsAndCfgAndTheSameSeed() {
        val settings = BenchmarkSettings(imageStepsAuto = true, imageSteps = 8, imageCfg = 2.5f, imageSeed = 42)
        val lcm = imageBenchmarkRequest(BenchmarkCandidate(sd), "apple", settings, 42L)
        val full = imageBenchmarkRequest(
            BenchmarkCandidate(PlaygroundModel(id = "stable-diffusion-v1-5", displayName = "SD 1.5", modality = Modality.TEXT_TO_IMAGE)),
            "apple",
            settings,
            42L,
        )
        assertEquals(4, lcm.imageParams?.steps)
        assertEquals(1.0f, lcm.imageParams?.cfgScale ?: 0f, 0.01f)
        assertEquals(15, full.imageParams?.steps)
        assertEquals(7.5f, full.imageParams?.cfgScale ?: 0f, 0.01f)
        assertEquals(42L, lcm.imageParams?.seed)
        assertEquals(42L, full.imageParams?.seed)
    }

    @Test
    fun imageEditIsNotAnImageGenerationCandidate() {
        val req = BenchmarkModalityGate.requirements(BenchmarkTask.IMAGE, 0)
        assertEquals("No image generation", BenchmarkModalityGate.disabledReason(listOf(Modality.IMAGE_EDIT), req))
    }

    @Test
    fun zeroSeedDrawsOnePositiveSuiteSeed() {
        assertEquals(42L, BenchmarkImageRun.suiteSeed(42L))
        assertTrue(BenchmarkImageRun.suiteSeed(0L) > 0L)
        assertTrue(BenchmarkImageRun.suiteSeed(-1L) > 0L)
    }

    @Test
    fun imageModelsAreTheOnlyCandidatesAndTheChipLocks() {
        val tags = listOf("TEXT_TO_IMAGE")
        val req = BenchmarkModalityGate.requirements(BenchmarkTask.IMAGE, 0)
        assertTrue(BenchmarkModalityGate.missing(tags, req).isEmpty())
        assertEquals("No image generation", BenchmarkModalityGate.disabledReason(listOf("TEXT_LLM"), req))
        assertEquals(setOf(org.bindx.runtime.common.ui.ModalityFilter.IMAGE_GEN), BenchmarkModalityGate.requiredFilters(BenchmarkTask.IMAGE, 0))
        assertEquals(BenchmarkTask.IMAGE, BenchmarkTask.fromName("IMAGE"))
    }

    @Test
    fun settingsAndImagePathRoundTrip() {
        val saved = SavedBenchmarkConfig(
            name = "Images",
            task = BenchmarkTask.IMAGE.name,
            settings = BenchmarkSettings(imageStepsAuto = false, imageSteps = 8, imageCfg = 2.5f, imageSeed = 7, imageNegative = "text"),
            prompts = listOf(BenchmarkImageRun.DEFAULT_PROMPT),
        )
        val back = SavedBenchmarkConfig.fromJson(JSONObject(saved.toJson().toString()))
        assertEquals(BenchmarkTask.IMAGE.name, back.task)
        assertEquals(false, back.settings.imageStepsAuto)
        assertEquals(8, back.settings.imageSteps)
        assertEquals(2.5f, back.settings.imageCfg, 0.01f)
        assertEquals(7L, back.settings.imageSeed)
        assertEquals("text", back.settings.imageNegative)
        val turn = TurnResult(prompt = "apple", response = "512", imagePath = "/tmp/img.png", ttftMs = 400, tokPerSec = 1.2, tokens = 4)
        assertEquals("/tmp/img.png", TurnResult.fromJson(turn.toJson()).imagePath)
    }

    @Test
    fun olderSavesLoadTheImageDefaults() {
        val back = SavedBenchmarkConfig.fromJson(JSONObject().put("name", "Old").put("task", "TEXT"))
        assertEquals(true, back.settings.imageStepsAuto)
        assertEquals(BenchmarkImageRun.DEFAULT_STEPS, back.settings.imageSteps)
        assertEquals(BenchmarkImageRun.DEFAULT_CFG, back.settings.imageCfg, 0.01f)
        assertEquals(BenchmarkImageRun.DEFAULT_SEED, back.settings.imageSeed)
    }

    @Test
    fun matrixAndCopyUseImageColumnsNotTokenColumns() {
        val result = BenchmarkCandidateResult(
            candidate = BenchmarkCandidate(sd),
            task = BenchmarkTask.IMAGE,
            isFinished = true,
            totalDurationMs = 3200,
            turns = listOf(TurnResult(prompt = "apple", response = "512x512", ttftMs = 500, tokPerSec = 1.3, tokens = 4, durationMs = 3200, imagePath = "/tmp/a.png")),
        )
        assertTrue(result.isImage)
        assertFalse(result.isSpeech)
        val columns = matrixColumnsFor(listOf(result), 1, false, false)
        val ids = columns.map { it.id }
        assertTrue(ids.containsAll(listOf("model", "steps", "step1", "stepss", "total", "peakram")))
        assertFalse(ids.any { it.startsWith("ttft") || it.startsWith("gen") || it == "rtf" || it == "accel" })
        assertEquals("4", columns.first { it.id == "steps" }.text(result))
        val header = BenchmarkSettingsHeader.items(BenchmarkSettings(), BenchmarkTask.IMAGE).map { it.text }
        assertTrue(header.containsAll(listOf("STEPS: AUTO", "CFG: AUTO", "SEED: 42")))
        val md = generateMarkdownSummary(listOf(result), listOf("apple"), false, task = BenchmarkTask.IMAGE)
        assertTrue(md.contains("**Turn 1 Prompt:**"))
        assertTrue(md.contains("| Steps |"))
        assertTrue(md.contains("Steps/s"))
        assertTrue(md.contains("1st Step"))
        assertFalse(md.contains("Gen t/s"))
        val about = BenchmarkAboutResults.text(ids.toSet(), setOf(BenchmarkTask.IMAGE))
        assertTrue(about.contains("Steps = denoising steps the model ran."))
        assertFalse(about.contains("turbo"))
        assertFalse(about.contains("LCM"))
    }

    @Test
    fun previewFileFollowsTheLatestStep() {
        val dir = java.io.File(System.getProperty("java.io.tmpdir"), "bx-preview-" + System.nanoTime())
        try {
            val first = writeBenchmarkPreview(dir, "turn", DiffusionPreview(1, 4, 8, 8, bytes = byteArrayOf(1, 2)))
            val second = writeBenchmarkPreview(dir, "turn", DiffusionPreview(2, 4, 8, 8, bytes = byteArrayOf(3, 4)))
            val firstPath = checkNotNull(first)
            val latest = checkNotNull(second)
            assertFalse(java.io.File(firstPath).exists())
            assertTrue(java.io.File(latest).readBytes().contentEquals(byteArrayOf(3, 4)))
            assertTrue(latest.contains("turn_2"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
