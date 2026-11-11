package org.bindx.manager.downloader

import androidx.documentfile.provider.FakeDocumentFile
import org.junit.Assert.assertEquals
import org.junit.Test

class FinishedDownloadsTest {
    @Test
    fun aFinishedFolderCountsAndAPartialDoesNot() {
        val root = FakeDocumentFile("models", true)
        val joe = FakeDocumentFile("piper-en-us-joe", true)
        joe.children.add(FakeDocumentFile("en_US-joe-medium.onnx", false, lengthBytes = 63_221_984L))
        joe.children.add(FakeDocumentFile("bindx.json", false, lengthBytes = 120L))
        val partial = FakeDocumentFile("piper-en-us-lessac", true)
        partial.children.add(FakeDocumentFile("en_US-lessac-medium.onnx.partial", false, lengthBytes = 100L))
        root.children.add(joe)
        root.children.add(partial)

        assertEquals(setOf("piper-en-us-joe"), finishedCatalogDownloadIds(root, listOf("piper-en-us-joe", "piper-en-us-lessac")))
    }
}
