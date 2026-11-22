package org.bindx.chat.routing

import org.bindx.core.ImageGenerationParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageGenTurnTest {
    @Test
    fun slashCommandsAreCurrentTurnOnly() {
        assertTrue(ImageGenTurn.isSlashCommand("/image a cat"))
        assertTrue(ImageGenTurn.isSlashCommand("/IMAGE sunset"))
        assertTrue(ImageGenTurn.isSlashCommand("/draw a tree"))
        assertTrue(ImageGenTurn.isSlashCommand("  /image"))
        assertFalse(ImageGenTurn.isSlashCommand("what color is the cat?"))
        assertFalse(ImageGenTurn.isSlashCommand("is that a picture of a cat?"))
        assertFalse(ImageGenTurn.isSlashCommand("please use /image next time"))
    }

    @Test
    fun stripSlashPrefixLeavesFollowUpUntouched() {
        assertEquals("a cat", ImageGenTurn.stripSlashPrefix("/image a cat"))
        assertEquals("a tree", ImageGenTurn.stripSlashPrefix("/draw a tree"))
        assertEquals("what color is the cat?", ImageGenTurn.stripSlashPrefix("what color is the cat?"))
    }

    @Test
    fun imageDescriptionDropsTheRequestAndKeepsThePicture() {
        assertEquals("a red barn", ImageGenTurn.imageDescription("draw a red barn"))
        assertEquals("a red barn", ImageGenTurn.imageDescription("Please draw me a red barn"))
        assertEquals("a red barn at dusk", ImageGenTurn.imageDescription("create an image of a red barn at dusk"))
        assertEquals("a red barn", ImageGenTurn.imageDescription("Create an image: a red barn"))
        assertEquals("a cat", ImageGenTurn.imageDescription("draw an image of a cat"))
        assertEquals("a cat", ImageGenTurn.imageDescription("draw a picture of a cat"))
        assertEquals("a cat", ImageGenTurn.imageDescription("draw create an image of a cat"))
        assertEquals("a drawing of a cat", ImageGenTurn.imageDescription("a drawing of a cat"))
        assertEquals("drawbridge at night", ImageGenTurn.imageDescription("drawbridge at night"))
        assertEquals("the sign says draw", ImageGenTurn.imageDescription("the sign says draw"))
        assertEquals("", ImageGenTurn.imageDescription("draw"))
        assertEquals("", ImageGenTurn.imageDescription("create an image"))
    }

    @Test
    fun parseSlashCommandExtractsInlineFlagsAndAliases() {
        val parsed = ImageGenTurn.parseSlashCommand(
            """/image a red sports car --steps 28 -c 6.5 --seed 42 --neg "blurry, people" --strength 0.75 --width 512 --height 512 --n 2""",
        )
        assertEquals("a red sports car", parsed.prompt)
        assertEquals(28, parsed.params?.steps)
        assertEquals(6.5f, parsed.params?.cfgScale)
        assertEquals(42L, parsed.params?.seed)
        assertEquals("blurry, people", parsed.params?.negativePrompt)
        assertEquals(0.75f, parsed.params?.strength)
        assertEquals(512, parsed.width)
        assertEquals(512, parsed.height)
        assertEquals(2, parsed.numOutputs)
        assertFalse(parsed.showHelp)
    }

    @Test
    fun parseSlashCommandSupportsShortAliasesAndMixedFlagOrder() {
        val parsed = ImageGenTurn.parseSlashCommand("/draw -s 16 -n 'text, watermark' sunset over mountains -c 5.0")
        assertEquals("sunset over mountains", parsed.prompt)
        assertEquals(16, parsed.params?.steps)
        assertEquals(5.0f, parsed.params?.cfgScale)
        assertEquals("text, watermark", parsed.params?.negativePrompt)
    }

    @Test
    fun parseSlashCommandWithoutFlagsLeavesParamsNull() {
        val parsed = ImageGenTurn.parseSlashCommand("/image draw a blue jay")
        assertEquals("a blue jay", parsed.prompt)
        assertEquals(null, parsed.params)
        assertFalse(parsed.showHelp)
    }

    @Test
    fun parseSlashCommandDetectsHelpFlag() {
        val parsed = ImageGenTurn.parseSlashCommand("/image --help")
        assertEquals("", parsed.prompt)
        assertTrue(parsed.showHelp)
    }

    @Test
    fun mergeParamsLetsInlineFlagsOverrideDraftSheet() {
        val draft = ImageGenerationParams(steps = 20, cfgScale = 7.5f, seed = 100L, negativePrompt = "blurry")
        val inline = ImageGenerationParams(steps = 35, negativePrompt = "people")
        val merged = ImageGenTurn.mergeParams(draft, inline)!!
        assertEquals(35, merged.steps)
        assertEquals(7.5f, merged.cfgScale)
        assertEquals(100L, merged.seed)
        assertEquals("people", merged.negativePrompt)
    }
}
