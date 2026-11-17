package org.bindx.chat.tools

import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.bindx.chat.data.AttachmentItem
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.ui.components.ModelOption
import org.bindx.chat.viewmodel.InferenceTurnText
import org.bindx.chat.viewmodel.collectGeneratedImage
import org.bindx.client.InferenceEvent
import org.bindx.core.GeneratedImage
import org.bindx.core.Modality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PictureToolsTest {
    @Test
    fun pictureToolsStayOffUntilTheirSwitchesAndModelsAllowThem() {
        val on = SpokeToolSettings(master = true, generateImage = true, askPicture = true)
        assertEquals(listOf("clock", "calculator", "search_chat"), names(on, PictureAvailability()))
        val ready = PictureAvailability(imageModelInstalled = true, visionModelSelected = true)
        assertEquals(
            listOf("clock", "calculator", "search_chat", "generate_image", "ask_about_picture"),
            names(on, ready),
        )
        val seeing = ready.copy(centerSeesImages = true)
        assertEquals(
            listOf("clock", "calculator", "search_chat", "generate_image"),
            names(on, seeing),
        )
        assertFalse(SpokeToolSettings().generateImage)
        assertFalse(SpokeToolSettings().askPicture)
    }

    @Test
    fun availabilityFollowsTheInstalledImageModelAndTheSelectedVisionModel() {
        val text = model("qwen", Modality.TEXT_LLM)
        val image = model("img", Modality.TEXT_TO_IMAGE)
        val vision = model("see", Modality.VISION)
        val both = PictureTools.availability(listOf(text, image, vision), text, "see")
        assertTrue(both.imageModelInstalled)
        assertFalse(both.centerSeesImages)
        assertTrue(both.visionModelSelected)
        val linked = model("gemma", Modality.TEXT_LLM, modalitiesCsv = "TEXT_LLM,VISION")
        val hidden = PictureTools.availability(listOf(linked, image, vision), linked, "see")
        assertTrue(hidden.centerSeesImages)
        assertNull(PictureTools.visionModel(listOf(vision), selectedId = null))
        assertEquals("img", PictureTools.imageModel(listOf(text, image), selectedId = "missing")?.id)
    }

    @Test
    fun promptAndQuestionReadTheJsonField() {
        assertEquals("a red barn", PictureTools.promptOf("""{"prompt":"a red barn"}"""))
        assertEquals("a red barn", PictureTools.imageDescription("draw a red barn"))
        assertEquals("a red barn", PictureTools.imageDescription("create an image of a red barn"))
        val image = model("img", Modality.TEXT_TO_IMAGE)
        val drawn = PictureTools.imageRequest("draw a red barn", image, "s", null, null)
        assertEquals("a red barn", drawn.prompt)
        assertEquals(Modality.TEXT_TO_IMAGE, drawn.modality)
        assertEquals("what color", PictureTools.questionOf("""{"question":"what color"}"""))
        assertEquals("", PictureTools.promptOf("{}"))
        assertEquals("Generated an image for: a red barn", PictureTools.generatedResult("a red barn"))
        val see = model("see", Modality.VISION)
        val request = PictureTools.visionRequest("what color", see, "s", null, null)
        assertEquals(Modality.VISION, request.modality)
        assertEquals("see", request.preferredModelId)
        assertEquals("what color", request.prompt)
        assertEquals(PictureTools.ASK_SYSTEM, request.systemPrompt)
        assertFalse(request.allowWebApi)
    }

    @Test
    fun theLatestPictureSkipsAnythingBeforeTheAnchor() {
        val tree = ConversationTree()
        val earlier = tree.addRootMessage(
            sender = "USER",
            text = "old",
            attachments = listOf(AttachmentItem(name = "old.png", mimeType = "image/png", uriString = "file:///old.png")),
        )
        val anchor = tree.appendChild(earlier.id, "USER", "anchor", route = "Context Memory Anchor")
        val current = tree.appendChild(
            anchor.id,
            "USER",
            "now",
            attachments = listOf(AttachmentItem(name = "now.png", mimeType = "image/png", uriString = "file:///now.png")),
        )
        val drawn = tree.appendChild(current.id, "AI", "drawn")
        drawn.generatedImageUri = "file:///gen.png"
        val reply = tree.appendChild(drawn.id, "AI", "")
        reply.toolRounds = listOf(ToolRound("c1", "generate_image", "{}", "ok", false, "", imageUri = "file:///live.png"))

        assertEquals(
            listOf("file:///now.png", "file:///gen.png", "file:///live.png"),
            InferenceTurnText.sessionPictureUris(tree, reply.id),
        )
    }

    @Test
    fun aSavedImageWinsAndAFailureWithoutAFileIsTheError() = runBlocking {
        val saved = collectGeneratedImage(
            events = flow {
                emit(
                    InferenceEvent.ImageReady(
                        GeneratedImage(filePath = "/hub/a.png", width = 2, height = 2, byteSize = 4),
                    ),
                )
            },
            save = { "file:///spoke/a.png" },
        )
        assertEquals("file:///spoke/a.png", saved.uri)
        assertNull(saved.error)
        val failed = collectGeneratedImage(
            events = flow { emit(InferenceEvent.Error(500, "diffusion failed")) },
            save = { null },
        )
        assertNull(failed.uri)
        assertEquals("diffusion failed", failed.error)
    }

    private fun names(settings: SpokeToolSettings, pictures: PictureAvailability): List<String> =
        SpokeTools.offered(settings, templateSupportsTools = true, pictures).map { it.functionName }

    private fun model(id: String, modality: String, modalitiesCsv: String = "") = ModelOption(
        id = id,
        name = id,
        modality = modality,
        tier = "",
        sizeText = "",
        note = "",
        modalitiesCsv = modalitiesCsv,
    )
}
