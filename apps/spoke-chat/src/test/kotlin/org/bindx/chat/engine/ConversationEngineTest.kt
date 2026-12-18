package org.bindx.chat.engine

import org.bindx.chat.data.ConversationTree
import org.bindx.chat.data.MessageNode
import org.bindx.chat.ui.components.ModelOption
import org.bindx.chat.viewmodel.InferenceTurnText
import org.bindx.core.Modality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationEngineTest {
    @Test
    fun catalogTagsSplitAllInOneFromTextAndTools() {
        val gemma = model("gemma", "Gemma 4 E4B", Modality.TEXT_LLM, "TEXT_LLM,VISION")
        val qwen = model("qwen", "Qwen 2.5 0.5B", Modality.TEXT_LLM, "TEXT_LLM")
        val whisper = model("whisper", "Whisper Tiny", Modality.STT, "STT")

        assertTrue(ConversationEngine.isAllInOne(gemma))
        assertTrue(ConversationEngine.seesImages(gemma))
        assertFalse(ConversationEngine.isTextOnly(gemma))
        assertTrue(ConversationEngine.isTextOnly(qwen))
        assertFalse(ConversationEngine.seesImages(qwen))
        assertFalse(ConversationEngine.isAllInOne(whisper))
        assertFalse(ConversationEngine.isTextOnly(whisper))
        assertEquals("Gemma 4 E4B", ConversationEngine.dropdownLabel(gemma))
        assertEquals("Qwen 2.5 0.5B", ConversationEngine.dropdownLabel(qwen))
        assertEquals("Gemma 4 E4B · Vision", ConversationEngine.visionBubbleHeading(gemma.name))
        assertEquals("Included modality", ConversationEngine.includedModalityDetail(0))
        assertEquals("Included modality • 8K ctx", ConversationEngine.includedModalityDetail(8192))
        // Seeing is not hearing: speech-in links only on a text model tagged STT.
        assertFalse(ConversationEngine.canLinkSpeechIn(gemma))
        assertFalse(ConversationEngine.canLinkSpeechIn(qwen))
        assertFalse(ConversationEngine.canLinkSpeechIn(whisper))
        val hears = model("gemma-a", "Gemma 4 E2B", Modality.TEXT_LLM, "TEXT_LLM,VISION,STT")
        assertTrue(ConversationEngine.canLinkSpeechIn(hears))
        assertEquals("Gemma 4 E2B \u00b7 Speech-in (audio\u00d73)", ConversationEngine.speechInHeading(hears.name, 3))
        assertFalse(ConversationEngine.canLinkSpeechOut(gemma))
        assertFalse(ConversationEngine.canSpeak(qwen))
        val omni = model("omni", "LFM3-Omni", Modality.TEXT_LLM, "TEXT_LLM,VISION,STT,TTS")
        val audio = model("audio", "LFM3-Audio", Modality.TEXT_LLM, "TEXT_LLM,STT,TTS")
        val piper = model("piper", "Piper Ryan", Modality.TTS, "TTS")
        assertTrue(ConversationEngine.canLinkSpeechOut(omni))
        assertTrue(ConversationEngine.canSpeak(omni))
        assertTrue(ConversationEngine.canSpeak(piper))
        assertFalse(ConversationEngine.canLinkSpeechOut(piper))
        val choices = ConversationEngine.speechOutChoices(listOf(qwen, piper, audio, omni), omni)
        assertEquals(listOf("omni", "piper", "audio"), choices.map { it.id })
        assertEquals(listOf("piper", "audio"), ConversationEngine.speechOutChoices(listOf(qwen, piper, audio), qwen).map { it.id })

        assertTrue(ConversationEngine.canHear(whisper))
        assertTrue(ConversationEngine.canHear(omni))
        assertTrue(ConversationEngine.canHear(audio))
        assertFalse(ConversationEngine.canHear(qwen))
        assertFalse(ConversationEngine.canHear(piper))
        val sttChoices = ConversationEngine.speechInChoices(listOf(qwen, whisper, audio, omni), omni)
        assertEquals(listOf("omni", "whisper", "audio"), sttChoices.map { it.id })
        assertEquals(listOf("whisper", "audio"), ConversationEngine.speechInChoices(listOf(qwen, whisper, audio), qwen).map { it.id })
    }

    @Test
    fun speechOutRelinksWhenTheTextModelReturnsToTheSameVoice() {
        val omni = model("omni", "LFM3-Omni", Modality.TEXT_LLM, "TEXT_LLM,VISION,STT,TTS")
        val gemma = model("gemma", "Gemma 4 E4B", Modality.TEXT_LLM, "TEXT_LLM,VISION")
        val audio = model("audio", "LFM3-Audio", Modality.TEXT_LLM, "TEXT_LLM,STT,TTS")
        val piper = model("piper", "Piper Ryan", Modality.TTS, "TTS")
        // Gemma cannot speak, so the link drops and the Omni id stays in the voice slot.
        assertFalse(ConversationEngine.linksSpeechOut(gemma, omni.id, alreadyLinked = true))
        // Coming back to Omni, both rows are that model, so they couple.
        assertTrue(ConversationEngine.linksSpeechOut(omni, omni.id, alreadyLinked = false))
        assertTrue(ConversationEngine.linksSpeechOut(omni, omni.name, alreadyLinked = false))
        // Piper stays a separate voice. An existing link still follows a text model that speaks.
        assertFalse(ConversationEngine.linksSpeechOut(omni, piper.id, alreadyLinked = false))
        assertFalse(ConversationEngine.linksSpeechOut(audio, omni.id, alreadyLinked = false))
        assertTrue(ConversationEngine.linksSpeechOut(audio, piper.id, alreadyLinked = true))
        assertFalse(ConversationEngine.linksSpeechOut(omni, null, alreadyLinked = false))
    }

    @Test
    fun photoPathDescribesEachImageWhenUnlinkedOrSeveral() {
        assertEquals(ConversationEngine.PhotoPath.NONE, ConversationEngine.photoPath(0, true, true))
        assertEquals(ConversationEngine.PhotoPath.NATIVE, ConversationEngine.photoPath(1, true, true))
        // Several pictures stay in one native pass when the chat model sees images.
        assertEquals(ConversationEngine.PhotoPath.NATIVE, ConversationEngine.photoPath(3, true, true))
        assertEquals(ConversationEngine.PhotoPath.NATIVE, ConversationEngine.photoPath(10, true, true))
        // A text-only chat model hands pictures to the separate vision model.
        assertEquals(ConversationEngine.PhotoPath.DESCRIBE_THEN_ANSWER, ConversationEngine.photoPath(3, true, false))
        assertEquals(ConversationEngine.PhotoPath.DESCRIBE_THEN_ANSWER, ConversationEngine.photoPath(1, false, true))
        assertEquals(ConversationEngine.PhotoPath.DESCRIBE_THEN_ANSWER, ConversationEngine.photoPath(1, true, false))
        assertTrue(ConversationEngine.canAddAttachment(9))
        assertFalse(ConversationEngine.canAddAttachment(10))
    }

    @Test
    fun splitNoticeNamesBothModelsAndTheLargerVisionFile() {
        val qwen = model("qwen", "Qwen 2.5 0.5B", Modality.TEXT_LLM, "TEXT_LLM").copy(sizeBytes = 500_000_000L)
        val gemma = model("gemma", "Gemma 4 E4B", Modality.TEXT_LLM, "TEXT_LLM,VISION").copy(sizeBytes = 3_000_000_000L)
        val notice = ConversationEngine.splitPairNotice(qwen, gemma)
        assertTrue(notice!!.contains("Qwen 2.5 0.5B answers"))
        assertTrue(notice.contains("Gemma 4 E4B describes pictures"))
        assertTrue(notice.contains("Gemma 4 E4B is larger"))
        assertEquals(null, ConversationEngine.splitPairNotice(gemma, gemma))
    }

    @Test
    fun photoTurnAddsDescribeInstructionAndDrawTurnDoesNot() {
        val base = "You are Spoke."
        val photo = ConversationEngine.systemText(base, describeImage = true)
        assertTrue(photo.contains(ConversationEngine.DESCRIBE_IMAGE_IN_THINKING))
        assertTrue(photo.contains("whole picture"))
        assertTrue(photo.contains("answer only the user's question"))
        assertEquals(base, ConversationEngine.systemText(base, describeImage = false))
    }

    @Test
    fun openThinkBlockKeepsTheParagraphAfterABlankLine() {
        val thought = "Here's a thinking process to arrive at the answer:\n\n" +
            "The vest is a Girl Scout vest with patches and a troop number."
        assertEquals(null, InferenceTurnText.tryEarlySalvageFromThinking(thought))
    }

    @Test
    fun answerMarkerStillLeavesTheThinkBlockEarly() {
        val thought = "Let me look at the picture carefully before I decide.\nAnswer: a green vest"
        val early = InferenceTurnText.tryEarlySalvageFromThinking(thought)
        assertEquals("a green vest", early?.second)
    }

    @Test
    fun nextPromptOmitsPriorTurnThinkingFromAssistantTranscript() {
        val tree = ConversationTree(sessionId = "s")
        val user = MessageNode(id = "u", sender = "USER", text = "what is this?")
        val ai = MessageNode(
            id = "a",
            sender = "AI",
            text = "A lamp.",
            parentId = "u",
            thinkingText = "The picture shows a brass lamp.",
        )
        val next = MessageNode(id = "u2", sender = "USER", text = "what color?", parentId = "a")
        val reply = MessageNode(id = "a2", sender = "AI", text = "", parentId = "u2")
        tree.nodes[user.id] = user
        tree.nodes[ai.id] = ai
        tree.nodes[next.id] = next
        tree.nodes[reply.id] = reply

        val prompt = InferenceTurnText.buildFullContextPrompt(tree, reply.id, "what color?", "")
        assertFalse(prompt.contains("The picture shows a brass lamp."))
        assertFalse(prompt.contains("Assistant thinking:"))
        assertTrue(prompt.contains("Assistant: A lamp."))
    }

    private fun model(id: String, name: String, modality: String, csv: String) = ModelOption(
        id = id,
        name = name,
        modality = modality,
        tier = "",
        sizeText = "",
        modalitiesCsv = csv,
    )

    @Test
    fun `a follow-up without a photo still sends earlier photos to a model that sees them`() {
        val engine = ConversationEngine
        assertEquals(ConversationEngine.PhotoPath.NATIVE, engine.photoPath(0, 3, true, true))
        assertEquals(ConversationEngine.PhotoPath.NONE, engine.photoPath(0, 0, true, true))
        // A describe-then-answer pair keeps earlier photos as the text of its earlier replies.
        assertEquals(ConversationEngine.PhotoPath.NONE, engine.photoPath(0, 3, true, false))
        assertEquals(ConversationEngine.PhotoPath.NONE, engine.photoPath(0, 3, false, true))
        assertEquals(ConversationEngine.PhotoPath.NATIVE, engine.photoPath(1, 4, true, true))
        assertEquals(ConversationEngine.PhotoPath.DESCRIBE_THEN_ANSWER, engine.photoPath(1, 4, true, false))
    }

    @Test
    fun `a turn with pictures gets room for the description and the answer`() {
        assertEquals(1024, ConversationEngine.maxTokensFor(sendsPictures = false))
        assertEquals(4096, ConversationEngine.maxTokensFor(sendsPictures = true))
    }

    @Test
    fun `the describe line tells the model which pictures are new`() {
        val text = ConversationEngine.systemText("Be brief.", describeImage = true, imageCount = 1, earlierImages = 3)
        assertTrue(text, text.contains("The first 3 pictures were attached earlier"))
        assertTrue(text, text.contains("Describe only the last 1"))
        assertEquals(
            ConversationEngine.systemText("Be brief.", describeImage = true, imageCount = 2),
            ConversationEngine.systemText("Be brief.", describeImage = true, imageCount = 2, earlierImages = 0),
        )
    }

    @Test
    fun preservePriorThinkingModeResolvesAutoOnOffAndRewrapsAcrossModelSwitches() {
        assertTrue(ConversationEngine.PreservePriorThinkingMode.AUTO.isEnabledFor(isCloudModel = true))
        assertFalse(ConversationEngine.PreservePriorThinkingMode.AUTO.isEnabledFor(isCloudModel = false))
        assertTrue(ConversationEngine.PreservePriorThinkingMode.ON.isEnabledFor(isCloudModel = false))
        assertFalse(ConversationEngine.PreservePriorThinkingMode.OFF.isEnabledFor(isCloudModel = true))

        val gemmaRaw = "<|channel>thought\nCheck color first.\n<channel|>"
        val forQwen = ConversationEngine.assistantTranscript(
            answer = "It is brass.",
            thinkingText = gemmaRaw,
            preservePriorThinking = true,
            targetModelId = "webapi://1/Qwen4-35B-A3B",
        )
        assertEquals("Assistant: <think>\nCheck color first.\n</think>\nIt is brass.\n\n", forQwen)

        val qwenRaw = "<think>\nCheck color first.\n</think>"
        val forGemma = ConversationEngine.assistantTranscript(
            answer = "It is brass.",
            thinkingText = qwenRaw,
            preservePriorThinking = true,
            targetModelId = "gemma-4-E4B",
        )
        assertEquals("Assistant: <|channel>thought\nCheck color first.\n<channel|>\nIt is brass.\n\n", forGemma)
    }

    @Test
    fun chatToolTranscriptIncludesReasoningContentOnlyWhenPreservePriorThinkingIsEnabled() {
        val tree = ConversationTree(sessionId = "s")
        val user = MessageNode(id = "u", sender = "USER", text = "hi")
        val ai = MessageNode(
            id = "a",
            sender = "AI",
            text = "Hello!",
            parentId = "u",
            thinkingText = "<think>Greet politely.</think>",
        )
        val next = MessageNode(id = "u2", sender = "USER", text = "follow up", parentId = "a")
        val reply = MessageNode(id = "a2", sender = "AI", text = "", parentId = "u2")
        tree.nodes[user.id] = user
        tree.nodes[ai.id] = ai
        tree.nodes[next.id] = next
        tree.nodes[reply.id] = reply

        val omitted = org.bindx.chat.tools.ChatToolTranscript.messagesJson(
            tree,
            reply.id,
            "follow up",
            "",
            preservePriorThinking = false,
        )
        assertFalse(omitted.contains("reasoning_content"))

        val preserved = org.bindx.chat.tools.ChatToolTranscript.messagesJson(
            tree,
            reply.id,
            "follow up",
            "",
            preservePriorThinking = true,
        )
        assertTrue(preserved.contains("\"reasoning_content\":\"Greet politely.\""))
    }
}
