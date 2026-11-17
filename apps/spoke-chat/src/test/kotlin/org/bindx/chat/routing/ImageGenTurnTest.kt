package org.bindx.chat.routing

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
}
