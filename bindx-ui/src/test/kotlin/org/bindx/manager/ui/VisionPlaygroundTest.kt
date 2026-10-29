package org.bindx.manager.ui

import org.bindx.core.FrameMemoryHelper
import org.bindx.core.Modality
import org.bindx.manager.ui.components.PlaygroundTelemetry
import org.bindx.manager.ui.components.playground.ChatRole
import org.bindx.manager.ui.components.playground.PlaygroundChatMessage
import org.bindx.manager.ui.components.playground.VisionPlaygroundDefaults
import org.bindx.manager.ui.components.playground.applyStreamingTokenUpdate
import org.bindx.manager.ui.components.playground.estimatePlaygroundContextTokens
import org.bindx.manager.ui.components.playground.parseThoughtTags
import org.bindx.manager.ui.components.playground.stripThoughtTagsFromDescription
import org.bindx.manager.ui.model.ModalityClassifier
import org.bindx.runtime.common.attachment.ImageAttachmentHelper
import org.bindx.runtime.common.attachment.ImageAttachmentMeta
import org.bindx.runtime.common.frame.RgbaFrame
import org.bindx.runtime.common.frame.RgbaImage
import org.bindx.runtime.common.stats.TokenCounts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VisionPlaygroundTest {

    @Test
    fun testEffectivePromptDefaultsAndOverrides() {
        assertEquals(
            VisionPlaygroundDefaults.DEFAULT_VISION_PROMPT,
            VisionPlaygroundDefaults.effectivePrompt("", 1),
        )
        assertEquals(
            "Describe each attached image and compare what they show.",
            VisionPlaygroundDefaults.effectivePrompt("   ", 3),
        )
        assertEquals(
            "What is written on the receipt?",
            VisionPlaygroundDefaults.effectivePrompt("  What is written on the receipt? ", 2),
        )
    }

    @Test
    fun testFrameBudgetGuardAcceptsTenAndRefusesEleven() {
        fun img() = RgbaImage(java.nio.ByteBuffer.allocateDirect(4), 1, 1, FrameMemoryHelper.FORMAT_RGBA_8888)
        assertNull(VisionPlaygroundDefaults.frameBudgetProblem(List(10) { img() }))
        val problem = VisionPlaygroundDefaults.frameBudgetProblem(List(11) { img() })
        assertNotNull(problem)
        assertTrue(problem!!.contains("Too many frames"))
    }

    @Test
    fun testFrameBudgetGuardRefusesOversizeTotal() {
        // Five 10 MiB RGBA frames are 50 MiB, over the 42 MiB request budget.
        val pixels = java.nio.ByteBuffer.allocateDirect(2048 * 1280 * 4)
        fun big() = RgbaImage(pixels, 2048, 1280, FrameMemoryHelper.FORMAT_RGBA_8888)
        assertNotNull(VisionPlaygroundDefaults.frameBudgetProblem(List(5) { big() }))
        assertNull(VisionPlaygroundDefaults.frameBudgetProblem(List(4) { big() }))
    }

    @Test
    fun testLiveTokensUseTheLargerOfPiecesAndContextDelta() {
        assertEquals(5, TokenCounts.liveRateTokens(pieces = 5, contextGenerated = 0))
        assertEquals(8, TokenCounts.liveRateTokens(pieces = 5, contextGenerated = 8))
    }

    @Test
    fun testBuildVisionTurnPromptIncludesAttachmentSummaryInHistory() {
        val att1 = ImageAttachmentMeta(
            name = "chart.png",
            mimeType = "image/png",
            uriString = "file:///tmp/chart.png",
            sizeBytes = 24_576L,
        )
        val history = listOf(
            PlaygroundChatMessage(
                role = ChatRole.USER,
                text = "What does this chart show?",
                attachments = listOf(att1),
            ),
            PlaygroundChatMessage(
                role = ChatRole.ASSISTANT,
                text = "It shows Q3 token throughput rising by 40%.",
            ),
        )

        val turnPrompt = VisionPlaygroundDefaults.buildVisionTurnPrompt(
            history = history,
            currentPrompt = "Which month had the highest peak?",
            attachmentCount = 0,
        )

        assertTrue(turnPrompt.contains("User: [Attached 1 image(s)] What does this chart show?"))
        assertTrue(turnPrompt.contains("Assistant: It shows Q3 token throughput rising by 40%."))
        assertTrue(turnPrompt.endsWith("User: Which month had the highest peak?"))
    }

    @Test
    fun testSupportsVisionDetectionForVisionAndMultimodalModels() {
        assertTrue(ModalityClassifier.supportsVision("minicpm-v-2_6.gguf"))
        assertTrue(ModalityClassifier.supportsVision("llava-v1.6-vicuna.gguf"))
        assertTrue(ModalityClassifier.supportsVision("qwen2.5-vl-3b-instruct.gguf"))
        assertTrue(ModalityClassifier.supportsVision("gemma-4-e2b-it.litertlm", Modality.TEXT_LLM, "TEXT_LLM,VISION"))
        assertTrue(ModalityClassifier.supportsVision("omni-model.gguf", Modality.TEXT_LLM, "MULTIMODAL"))
        assertFalse(ModalityClassifier.supportsVision("smollm2-135m-instruct.gguf", Modality.TEXT_LLM, "TEXT_LLM"))
        assertFalse(ModalityClassifier.supportsVision("whisper-tiny.bin", Modality.STT, "STT"))
    }

    @Test
    fun textModelsThatSpeakGetASpeechEntry() {
        assertTrue(ModalityClassifier.speaksAsSecondaryModality(Modality.TEXT_LLM, "TEXT_LLM,STT,TTS"))
        assertFalse(ModalityClassifier.speaksAsSecondaryModality(Modality.TTS, "TTS"))
        assertFalse(ModalityClassifier.speaksAsSecondaryModality(Modality.TEXT_LLM, "TEXT_LLM,VISION"))
        assertFalse(ModalityClassifier.speaksAsSecondaryModality(Modality.TEXT_LLM, null))
    }

    @Test
    fun testSharedImageAttachmentHelperGuidAndCapacityRules() {
        val rawWithUuid = "550e8400-e29b-41d4-a716-446655440000_receipt_photo.jpg"
        assertEquals("receipt_photo.jpg", ImageAttachmentHelper.cleanDisplayName(rawWithUuid))
        assertTrue(ImageAttachmentHelper.isGuidName("550e8400-e29b-41d4-a716-446655440000.jpg"))
        assertFalse(ImageAttachmentHelper.isGuidName("receipt_photo.jpg"))

        assertTrue(ImageAttachmentHelper.canAddAttachment(0))
        assertTrue(ImageAttachmentHelper.canAddAttachment(9))
        assertFalse(ImageAttachmentHelper.canAddAttachment(10))
    }

    @Test
    fun testSharedRgbaFrameSizingAndOrientation() {
        val (w, h) = RgbaFrame.fittedSize(4000, 3000, 1024, 1024)
        assertEquals(1024, w)
        assertEquals(768, h)

        val orient = RgbaFrame.orientationOf(6)
        assertEquals(90, orient.degrees)
        assertFalse(orient.flipHorizontal)
    }

    @Test
    fun testVisionMessageCarriesAttachmentsAndTelemetry() {
        val attachments = listOf(
            ImageAttachmentMeta(name = "page1.jpg", mimeType = "image/jpeg", uriString = "file:///tmp/page1.jpg"),
            ImageAttachmentMeta(name = "page2.jpg", mimeType = "image/jpeg", uriString = "file:///tmp/page2.jpg"),
        )
        val userMsg = PlaygroundChatMessage(
            role = ChatRole.USER,
            text = "Compare both pages.",
            attachments = attachments,
        )
        assertEquals(2, userMsg.attachments.size)
        assertEquals("page1.jpg", userMsg.attachments[0].name)

        val telemetry = PlaygroundTelemetry(
            ttftMs = 410L,
            tokPerSec = 28.4,
            totalTokens = 95,
            durationMs = 3345L,
            peakRssMb = 1120L,
            isRunning = false,
            contextTokens = 620,
        )
        val assistantMsg = PlaygroundChatMessage(
            role = ChatRole.ASSISTANT,
            text = "Page 1 covers the introduction while Page 2 contains the summary table.",
            thinkingText = "Image 1 (page1.jpg): Intro text\nImage 2 (page2.jpg): Summary table",
            telemetry = telemetry,
        )
        assertEquals(410L, assistantMsg.telemetry?.ttftMs)
        assertEquals(95, assistantMsg.telemetry?.totalTokens)
        assertEquals(620, assistantMsg.telemetry?.contextTokens)
        assertTrue(assistantMsg.thinkingText!!.contains("page1.jpg"))
    }

    @Test
    fun testStripThoughtTagsFromPerImageDescriptionRemovesAllThinkTags() {
        val rawSingle = "<think>Scanning image layout and OCR regions.</think>A blue test card reading BX-VIS-101."
        assertEquals(
            "A blue test card reading BX-VIS-101.",
            stripThoughtTagsFromDescription(rawSingle, isStreaming = false),
        )

        val rawMulti = "<think>First thought</think>Line one. <thinking>Second thought</thinking>Line two."
        val strippedMulti = stripThoughtTagsFromDescription(rawMulti, isStreaming = false)
        assertFalse(strippedMulti.contains("<think"))
        assertFalse(strippedMulti.contains("</think"))
        assertTrue(strippedMulti.contains("Line one."))
        assertTrue(strippedMulti.contains("Line two."))
    }

    @Test
    fun testParseThoughtTagsHandlesMultipleBlocksAndSalvagesUnclosedSynthesis() {
        val multiBlock = "<think>Step 1 analysis</think>\n<think>Step 2 comparison</think>\nBoth images show test cards."
        val parsedMulti = parseThoughtTags(multiBlock, isStreaming = false)
        assertEquals("Step 1 analysis\n\nStep 2 comparison", parsedMulti.thinking)
        assertEquals("Both images show test cards.", parsedMulti.answer)
        assertFalse(parsedMulti.isStillThinking)

        // Unclosed <think> with explicit Final Answer marker salvages answer even during streaming
        val unclosedWithMarker = "<think>Comparing the three cards carefully.\nFinal Answer: Card 1 is purple, Card 2 is green, and Card 3 is purple."
        val parsedStreamingSalvage = parseThoughtTags(unclosedWithMarker, isStreaming = true)
        assertEquals("Comparing the three cards carefully.", parsedStreamingSalvage.thinking)
        assertEquals("Card 1 is purple, Card 2 is green, and Card 3 is purple.", parsedStreamingSalvage.answer)
        assertFalse(parsedStreamingSalvage.isStillThinking)

        // Unclosed <think> without closing tag at completion salvages the final paragraph as the answer
        val unclosedAtComplete = "<think>Evaluating visual differences between the three images.\n\nAll three images are synthetic BindX test cards with sequential codes."
        val parsedCompleteSalvage = parseThoughtTags(unclosedAtComplete, isStreaming = false)
        assertEquals("Evaluating visual differences between the three images.", parsedCompleteSalvage.thinking)
        assertEquals("All three images are synthetic BindX test cards with sequential codes.", parsedCompleteSalvage.answer)
    }

    @Test
    fun testMultiImageStreamingMergesPerImageDescriptionsWithSynthesisThinking() {
        val messages = mutableListOf(
            PlaygroundChatMessage(role = ChatRole.ASSISTANT, text = "", isStreaming = true),
        )
        val perImageDescriptions = "Image 1: Blue card #1\nImage 2: Green card #2\nImage 3: Blue card #3"
        val telemetry = PlaygroundTelemetry(totalTokens = 42, isRunning = true, contextTokens = 840)

        // While synthesis is inside <think>, both per-image descriptions AND live synthesis thinking are preserved
        applyStreamingTokenUpdate(
            messages = messages,
            assistantIdx = 0,
            rawAccumulated = "<think>Comparing all 3 cards...",
            telemetry = telemetry,
            overrideThinking = perImageDescriptions,
        )
        assertTrue(messages[0].thinkingText!!.contains("Image 1: Blue card #1"))
        assertTrue(messages[0].thinkingText!!.contains("Comparing all 3 cards..."))

        // Once </think> closes and answer tokens arrive, answer populates in the chat bubble
        applyStreamingTokenUpdate(
            messages = messages,
            assistantIdx = 0,
            rawAccumulated = "<think>Comparing all 3 cards...</think>Cards 1 and 3 share a blue background, while Card 2 is green.",
            telemetry = telemetry,
            overrideThinking = perImageDescriptions,
        )
        assertEquals("Cards 1 and 3 share a blue background, while Card 2 is green.", messages[0].text)
        assertTrue(messages[0].thinkingText!!.contains("Image 3: Blue card #3"))
    }

    @Test
    fun testEstimatePlaygroundContextTokensIncludesTextAndAttachments() {
        val att = ImageAttachmentMeta(name = "sample.jpg", mimeType = "image/jpeg", uriString = "file:///tmp/s.jpg")
        val msgs = listOf(
            PlaygroundChatMessage(role = ChatRole.USER, text = "Compare these images", attachments = listOf(att, att)),
            PlaygroundChatMessage(role = ChatRole.ASSISTANT, text = "Both images show sample cards."),
        )
        val estimated = estimatePlaygroundContextTokens(msgs)
        assertTrue(estimated >= 512)
    }
}
