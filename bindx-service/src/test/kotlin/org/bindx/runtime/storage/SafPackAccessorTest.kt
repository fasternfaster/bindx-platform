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

    @Test
    fun `voiceNamesFromAccessor respects manifest voices_dir and ignores dotfiles`() {
        val packDir = tempFolder.newFolder("phonon-custom-voices")
        File(packDir, "bindx.json").writeText("""{"manifest_version":1,"voices_dir":"custom_voices"}""")
        val voicesDir = File(packDir, "custom_voices").apply { mkdirs() }
        File(voicesDir, "alba.safetensors").writeText("weights")
        File(voicesDir, "marius.bin").writeText("weights")
        File(voicesDir, ".hidden.safetensors").writeText("ignore")
        File(voicesDir, "readme.txt").writeText("ignore")

        val accessor = SafPackAccessor.forDirectory(null, packDir)
        val voices = ManifestPackGrouper.voiceNamesFromAccessor(accessor)

        assertTrue(voices.any { it.contains("Alba", ignoreCase = true) })
        assertTrue(voices.any { it.contains("Marius", ignoreCase = true) })
        assertEquals(2, voices.size)
    }
}
