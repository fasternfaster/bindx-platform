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
}
