package org.bindx.runtime.common.attachment

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageAttachmentPickerTest {
    private fun picks(n: Int) = (1..n).map { "img$it" }

    @Test
    fun threePicksFitAndStageInOrderWithoutNote() {
        val plan = ImageAttachmentPicker.plan(picks(3), alreadyStaged = 0)
        assertEquals(picks(3), plan.accepted)
        assertEquals(0, plan.skipped)
        assertNull(plan.message)
    }

    @Test
    fun twelvePicksStageTenAndExplainTheLimit() {
        val plan = ImageAttachmentPicker.plan(picks(12), alreadyStaged = 0)
        assertEquals(picks(10), plan.accepted)
        assertEquals(2, plan.skipped)
        val note = plan.message!!
        assertTrue(note, note.startsWith("Staged 10 of 10"))
        assertTrue(note, "Up to 10 attachments per turn." in note)
        assertTrue(note, "Skipped 2" in note)
    }

    @Test
    fun existingAttachmentsReduceTheRoom() {
        val plan = ImageAttachmentPicker.plan(picks(5), alreadyStaged = 8)
        assertEquals(listOf("img1", "img2"), plan.accepted)
        assertEquals(3, plan.skipped)
        assertTrue(plan.message!!.startsWith("Staged 10 of 10"))
    }

    @Test
    fun fullStripAcceptsNothingAndSaysSo() {
        val plan = ImageAttachmentPicker.plan(picks(1), alreadyStaged = 10)
        assertTrue(plan.accepted.isEmpty())
        assertEquals(1, plan.skipped)
        assertEquals("Up to 10 attachments per turn.", plan.message)
    }

    @Test
    fun exactlyFillingTheStripIsNotAnOverflow() {
        val plan = ImageAttachmentPicker.plan(picks(4), alreadyStaged = 6)
        assertEquals(4, plan.accepted.size)
        assertNull(plan.message)
    }

    @Test
    fun emptyPickIsANoOp() {
        val plan = ImageAttachmentPicker.plan(emptyList<String>(), alreadyStaged = 3)
        assertTrue(plan.accepted.isEmpty())
        assertNull(plan.message)
    }

    @Test
    fun customLimitIsHonoured() {
        val plan = ImageAttachmentPicker.plan(picks(5), alreadyStaged = 0, max = 4)
        assertEquals(4, plan.accepted.size)
        assertTrue(plan.message!!.startsWith("Staged 4 of 4"))
    }

    @Test
    fun capKeepsTenMaxEdgeFramesInsideThePixelBudget() {
        val edge = org.bindx.runtime.common.frame.RgbaFrame.MAX_PATCH_EDGE.toLong()
        val worst = edge * edge * 4 * ImageAttachmentHelper.MAX_ATTACHMENTS
        assertTrue(worst <= 42L * 1024 * 1024)
    }
}
