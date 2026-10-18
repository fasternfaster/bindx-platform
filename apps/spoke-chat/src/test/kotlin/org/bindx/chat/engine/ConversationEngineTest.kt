package org.bindx.chat.engine

import org.bindx.chat.data.ConversationTree
import org.bindx.chat.data.MessageNode
import org.bindx.chat.ui.components.ModelOption
import org.bindx.chat.viewmodel.InferenceCoordinator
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
        assertTrue(ConversationEngine.canLinkSpeechIn(gemma))
        assertFalse(ConversationEngine.canLinkSpeechIn(qwen))
    }

    @Test
    fun photoPathDescribesEachImageWhenUnlinkedOrSeveral() {
        assertEquals(ConversationEngine.PhotoPath.NONE, ConversationEngine.photoPath(0, true, true))
        assertEquals(ConversationEngine.PhotoPath.LINKED_SINGLE, ConversationEngine.photoPath(1, true, true))
        assertEquals(ConversationEngine.PhotoPath.DESCRIBE_THEN_ANSWER, ConversationEngine.photoPath(3, true, true))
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
        assertEquals(null, InferenceCoordinator.tryEarlySalvageFromThinking(thought))
    }

    @Test
    fun answerMarkerStillLeavesTheThinkBlockEarly() {
        val thought = "Let me look at the picture carefully before I decide.\nAnswer: a green vest"
        val early = InferenceCoordinator.tryEarlySalvageFromThinking(thought)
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

        val prompt = InferenceCoordinator.buildFullContextPrompt(tree, reply.id, "what color?", "")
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
}
