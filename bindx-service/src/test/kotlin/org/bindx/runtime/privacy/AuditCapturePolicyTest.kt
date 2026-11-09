package org.bindx.runtime.privacy

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuditCapturePolicyTest {
    @Test
    fun firstRunMonitorsAppsAlreadyAuthorizedOrAlreadyAudited() {
        val known = setOf("org.bindx.chat", "org.example.old")
        assertEquals(known, resolveEnabled(seeded = false, stored = emptySet(), knownPackages = known))
    }

    @Test
    fun laterRunKeepsTheStoredSetIncludingNone() {
        assertEquals(
            emptySet<String>(),
            resolveEnabled(seeded = true, stored = emptySet(), knownPackages = setOf("org.bindx.chat")),
        )
        assertEquals(
            setOf("org.bindx.notes"),
            resolveEnabled(seeded = true, stored = setOf("org.bindx.notes"), knownPackages = setOf("org.bindx.chat")),
        )
    }

    @Test
    fun discardKeepsFilesOutsideInspectorDirs() {
        val root = File("build/audit-capture-test").apply { mkdirs() }
        val ownedDir = File(root, "tts_audio").apply { mkdirs() }
        val owned = File(ownedDir, "tts_turn.wav").apply { writeText("wav") }
        val outside = File(root, "generated.png").apply { writeText("png") }
        try {
            assertTrue(isInspectorOwnedFile(listOf(ownedDir), owned))
            assertFalse(isInspectorOwnedFile(listOf(ownedDir), outside))
        } finally {
            owned.delete()
            outside.delete()
            ownedDir.delete()
            root.delete()
        }
    }
}
