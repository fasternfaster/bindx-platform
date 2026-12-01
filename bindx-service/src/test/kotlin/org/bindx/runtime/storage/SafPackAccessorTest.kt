package org.bindx.runtime.storage

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SafPackAccessorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `filesystem pack resolves manifest, streams, and directory listings`() {
        val packDir = tempFolder.newFolder("phonon-pack")
        File(packDir, "bindx-manifest.json").writeText("{\"engine\":\"PHONON\"}")
        val voicesDir = File(packDir, "voices").apply { mkdirs() }
        File(voicesDir, "alba.safetensors").writeText("weights")

        val accessor = SafPackAccessor.forDirectory(null, packDir)

        assertTrue(accessor.exists("bindx-manifest.json"))
        assertEquals("{\"engine\":\"PHONON\"}", accessor.readText("bindx-manifest.json"))
        assertNotNull(accessor.openInputStream("voices/alba.safetensors")?.use { it.readBytes() })

        val voices = accessor.listFiles("voices")
        assertEquals(1, voices.size)
        assertEquals("alba.safetensors", voices[0].name)
        assertEquals("voices/alba.safetensors", voices[0].relPath)
    }

    @Test
    fun `rejects parent traversal paths`() {
        val packDir = tempFolder.newFolder("phonon-pack-safe")
        val accessor = SafPackAccessor.forDirectory(null, packDir)

        assertNull(SafPackAccessor.normalizeRelPath("../secret.txt"))
        assertNull(accessor.resolveReadableFile("../secret.txt"))
        assertFalse(accessor.exists("../secret.txt"))
        assertTrue(accessor.listFiles("..").isEmpty())
    }
}
