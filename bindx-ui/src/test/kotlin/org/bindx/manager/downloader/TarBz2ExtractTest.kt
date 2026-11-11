package org.bindx.manager.downloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TarBz2ExtractTest {
    @Test
    fun stripsOneSharedDirectoryAndRejectsParentPaths() {
        assertEquals("pack/", TarBz2Extract.commonDirectoryPrefix(listOf("pack/a.onnx", "pack/sub/b.txt")))
        assertEquals("", TarBz2Extract.commonDirectoryPrefix(listOf("a.onnx", "pack/b.onnx")))
        assertEquals("encoder.int8.onnx", TarBz2Extract.safeRelativePath("pack/encoder.int8.onnx", "pack/"))
        assertEquals("test_wavs/0.wav", TarBz2Extract.safeRelativePath("pack/test_wavs/0.wav", "pack/"))
        assertNull(TarBz2Extract.safeRelativePath("pack/../nope.txt", "pack/"))
        assertNull(TarBz2Extract.safeRelativePath("../nope.txt", ""))
        assertNull(TarBz2Extract.safeRelativePath("C:/Windows/note.txt", ""))
    }
}
