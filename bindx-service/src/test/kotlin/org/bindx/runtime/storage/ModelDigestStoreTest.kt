package org.bindx.runtime.storage

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelDigestStoreTest {
    @Test
    fun aDigestIsReusedUntilTheLengthChanges() {
        val dir = File(System.getProperty("java.io.tmpdir"), "bindx-digest-${System.nanoTime()}")
        dir.mkdirs()
        try {
            val store = ModelDigestStore(File(dir, "model-file-digests.json"))
            val sha = "ab".repeat(32)
            store.putFile("content://models/gemma.gguf", 100L, sha, failed = false)
            store.putModel("content://models/gemma.gguf", listOf("content://models/gemma.gguf"), settled = true)
            store.save()

            val loaded = ModelDigestStore(File(dir, "model-file-digests.json"))
            assertEquals(sha, loaded.reusable("content://models/gemma.gguf", 100L)?.sha256)
            assertNull(loaded.reusable("content://models/gemma.gguf", 101L))
            assertEquals(listOf(sha), loaded.modelDigests("content://models/gemma.gguf"))
            assertTrue(loaded.isSettled("content://models/gemma.gguf"))
            assertFalse(loaded.isSettled("content://models/other.gguf"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
