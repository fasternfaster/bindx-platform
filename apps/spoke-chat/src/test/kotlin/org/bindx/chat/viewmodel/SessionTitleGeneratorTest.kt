package org.bindx.chat.viewmodel

import org.bindx.chat.data.AttachmentItem
import org.bindx.chat.data.InlineQuote
import org.bindx.chat.ui.components.ModelOption
import org.bindx.core.Modality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionTitleGeneratorTest {

    private val localTextModel = ModelOption(
        id = "gemma-3-4b",
        name = "Gemma 3 4B",
        modality = Modality.TEXT_LLM,
        tier = "STANDARD",
        sizeText = "2.5 GB",
        isCloud = false,
        modalitiesCsv = "TEXT_LLM",
    )

    private val cloudVisionModel = ModelOption(
        id = "openai/gpt-4o-mini",
        name = "GPT-4o mini",
        modality = Modality.TEXT_LLM,
        tier = "PRO",
        sizeText = "Cloud",
        isCloud = true,
        modalitiesCsv = "TEXT_LLM,VISION",
    )

    private val localVisionModel = ModelOption(
        id = "qwen2-vl-2b",
        name = "Qwen2-VL 2B",
        modality = Modality.VISION,
        tier = "LITE",
        sizeText = "1.4 GB",
        isCloud = false,
        modalitiesCsv = "VISION",
    )

    @Test
    fun parseTitle_cleanJson() {
        assertEquals(
            "Fix login button on mobile",
            SessionTitleGenerator.parseTitle("""{"title": "Fix login button on mobile"}"""),
        )
    }

    @Test
    fun parseTitle_fencedJsonAndThinkBlock() {
        val raw = """
            <think>The user wants to debug a Postgres pool issue.</think>
            ```json
            {"title": "Postgres connection pool exhaustion"}
            ```
        """.trimIndent()
        assertEquals("Postgres connection pool exhaustion", SessionTitleGenerator.parseTitle(raw))
    }

    @Test
    fun parseTitle_stripsPrefixQuotesAndTrailingPunctuation() {
        assertEquals(
            "Debug error 502 on nginx",
            SessionTitleGenerator.parseTitle("""{"title": "Title: \"Debug error 502 on nginx.\""}"""),
        )
    }

    @Test
    fun parseTitle_preservesNonEnglishUnicode() {
        assertEquals(
            "Исправить кнопку входа на телефоне",
            SessionTitleGenerator.parseTitle("""{"title": "Исправить кнопку входа на телефоне"}"""),
        )
    }

    @Test
    fun parseTitle_rejectsEmptyPlaceholderOrInvalidOutput() {
        assertNull(SessionTitleGenerator.parseTitle(""))
        assertNull(SessionTitleGenerator.parseTitle("""{"title": ""}"""))
        assertNull(SessionTitleGenerator.parseTitle("""{"title": "..."}"""))
        assertNull(SessionTitleGenerator.parseTitle("""{"title": "New Chat"}"""))
        assertNull(SessionTitleGenerator.parseTitle("Sure! Here is a title without json."))
    }

    @Test
    fun parseTitle_capsOverlyLongTitles() {
        val longTitle = "A".repeat(120)
        val parsed = SessionTitleGenerator.parseTitle("""{"title": "$longTitle"}""")
        assertNotNull(parsed)
        assertEquals(SessionTitleGenerator.MAX_TITLE_CHARS, parsed!!.length)
    }

    @Test
    fun buildNamingInput_textPromptTruncatesLongPaste() {
        val huge = "x".repeat(SessionTitleGenerator.MAX_INPUT_CHARS + 200)
        val input = SessionTitleGenerator.buildNamingInput(huge, emptyList(), emptyList())
        assertNotNull(input)
        assertEquals(SessionTitleGenerator.MAX_INPUT_CHARS, input!!.prompt.length)
        assertNull(input.imageUri)
    }

    @Test
    fun buildNamingInput_pictureOnlyRequestsVisionFrame() {
        val pic = AttachmentItem(
            name = "receipt.jpg",
            mimeType = "image/jpeg",
            uriString = "content://media/123",
        )
        val input = SessionTitleGenerator.buildNamingInput("   ", listOf(pic), emptyList())
        assertNotNull(input)
        assertEquals("content://media/123", input!!.imageUri)
        assertTrue(input.prompt.contains("receipt.jpg"))
    }

    @Test
    fun buildNamingInput_textWithPictureUsesTextOnlyForSpeed() {
        val pic = AttachmentItem(
            name = "diagram.png",
            mimeType = "image/png",
            uriString = "content://media/456",
        )
        val input = SessionTitleGenerator.buildNamingInput("Explain this architecture", listOf(pic), emptyList())
        assertNotNull(input)
        assertNull(input!!.imageUri)
        assertTrue(input.prompt.contains("Explain this architecture"))
        assertTrue(input.prompt.contains("diagram.png"))
    }

    @Test
    fun buildNamingInput_documentOnlyUsesFilenameAndSnippet() {
        val doc = AttachmentItem(
            name = "crash_log.txt",
            mimeType = "text/plain",
            extractedText = "Fatal signal 11 (SIGSEGV) at 0x0000",
        )
        val input = SessionTitleGenerator.buildNamingInput("", listOf(doc), emptyList())
        assertNotNull(input)
        assertNull(input!!.imageUri)
        assertTrue(input.prompt.contains("crash_log.txt"))
        assertTrue(input.prompt.contains("SIGSEGV"))
    }

    @Test
    fun buildNamingInput_expandsInlineQuotes() {
        val quote = InlineQuote(id = "q1", text = "OutOfMemoryError in WorkerTextTurn")
        val input = SessionTitleGenerator.buildNamingInput(
            rawPrompt = "How do I fix [[quote:q1]]",
            attachments = emptyList(),
            quotes = listOf(quote),
        )
        assertNotNull(input)
        assertTrue(input!!.prompt.contains("OutOfMemoryError"))
    }

    @Test
    fun buildNamingInput_emptyMessageReturnsNull() {
        assertNull(SessionTitleGenerator.buildNamingInput("   ", emptyList(), emptyList()))
    }

    @Test
    fun buildRequest_usesFastOneShotAuditedSettings() {
        val req = SessionTitleGenerator.buildRequest(
            prompt = "Fix login button",
            model = localTextModel,
            withVisionFrame = false,
        )
        assertNull("Must be one-shot so it does not pollute chat KV", req.sessionId)
        assertFalse("Must write Inspector audit row (never skip audit)", req.silent)
        assertTrue("writesInspectorRow() must be true", req.writesInspectorRow())
        assertEquals(Modality.TEXT_LLM, req.modality)
        assertEquals(localTextModel.id, req.preferredModelId)
        assertFalse(req.allowWebApi)
        assertEquals(0, req.maxThoughtTokens)
        assertEquals(SessionTitleGenerator.MAX_OUTPUT_TOKENS, req.textParams?.maxTokens)
        assertEquals(SessionTitleGenerator.TEMPERATURE, req.textParams?.temperature)
        assertEquals("off", req.textParams?.thoughtTier)
        assertNull(req.toolsJson)
        assertNull(req.chatMessagesJson)
    }

    @Test
    fun selectModel_prefersVisionCapableTextModelThenFallbackVisionSlot() {
        val models = listOf(localTextModel, cloudVisionModel, localVisionModel)

        val (pickedCloud, cloudVision) = SessionTitleGenerator.selectModel(
            wantsVision = true,
            currentModelName = cloudVisionModel.name,
            availableModels = models,
            selectedVisionModelId = localVisionModel.id,
        )!!
        assertEquals(cloudVisionModel.id, pickedCloud.id)
        assertTrue(cloudVision)

        val (pickedSlot, slotVision) = SessionTitleGenerator.selectModel(
            wantsVision = true,
            currentModelName = localTextModel.name,
            availableModels = models,
            selectedVisionModelId = localVisionModel.id,
        )!!
        assertEquals(localVisionModel.id, pickedSlot.id)
        assertTrue(slotVision)

        val (pickedText, textVision) = SessionTitleGenerator.selectModel(
            wantsVision = false,
            currentModelName = localTextModel.name,
            availableModels = models,
            selectedVisionModelId = localVisionModel.id,
        )!!
        assertEquals(localTextModel.id, pickedText.id)
        assertFalse(textVision)
    }
}
