package org.bindx.runtime.ui.inspector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** SPOKE-03.9 - Inspector image Info fallback lines for attachment URI metadata. */
class InspectorAttachmentDetailLinesTest {
    @Test
    fun `file uri yields file name and uri lines`() {
        val lines =
            inspectorAttachmentDetailLines(
                imageUrl = "file:///data/user/0/org.bindx.runtime/cache/attachment_cache/req_abc.jpg",
                imageSpecs = "512 x 512 px JPEG - 48 KB",
            )
        assertTrue(lines.any { it == "File: req_abc.jpg" })
        assertTrue(lines.any { it.startsWith("Specs:") })
        assertTrue(lines.any { it.startsWith("URI: file://") })
    }

    @Test
    fun `data uri yields inline source`() {
        val lines = inspectorAttachmentDetailLines("data:image/png;base64,abc", "64 x 64 px PNG - 1 KB")
        assertEquals(listOf("Specs: 64 x 64 px PNG - 1 KB", "Source: inline data URI"), lines)
    }

    @Test
    fun `blank url yields empty when no specs`() {
        assertTrue(inspectorAttachmentDetailLines("", "").isEmpty())
    }
}
