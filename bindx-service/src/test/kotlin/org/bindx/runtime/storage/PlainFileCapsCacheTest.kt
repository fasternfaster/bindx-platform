package org.bindx.runtime.storage

import android.content.Context
import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.nio.file.Files
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.service.SttEngineResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlainFileCapsCacheTest {

    private fun fakePrefs(backing: MutableMap<String, Any?> = mutableMapOf()): SharedPreferences {
        val prefs = mockk<SharedPreferences>(relaxed = true)
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        every { prefs.edit() } returns editor
        every { prefs.contains(any()) } answers { backing.containsKey(firstArg()) }
        every { prefs.getString(any(), any()) } answers {
            (backing[firstArg()] as? String) ?: secondArg()
        }
        every { editor.putString(any(), any()) } answers {
            backing[firstArg()] = secondArg<String?>()
            editor
        }
        every { editor.clear() } answers {
            backing.clear()
            editor
        }
        return prefs
    }

    @Test
    fun ggufVisionCapsPersistsPlainFileResultInSharedPreferences() {
        val tempFile = Files.createTempFile("vision_caps_cache", ".gguf").toFile()
        try {
            // Invalid/empty GGUF header -> read() returns null, which should still be persisted
            tempFile.writeBytes(byteArrayOf(1, 2, 3, 4))
            val backing = mutableMapOf<String, Any?>()
            val prefs = fakePrefs(backing)
            val context = mockk<Context>()
            every { context.getSharedPreferences("gguf_vision_caps", Context.MODE_PRIVATE) } returns prefs

            // Seed persisted cache directly for a second unique path to verify SharedPreferences hit without reading file
            val cachedPath = File(tempFile.parentFile, "cached_vision_${System.nanoTime()}.gguf")
            cachedPath.writeBytes(byteArrayOf(1, 2, 3, 4))
            try {
                backing["file:${cachedPath.absolutePath}"] =
                    "${cachedPath.length()}|${cachedPath.lastModified()}|42,8,256,336"

                val geom = GgufVisionCaps.inspectUri(context, cachedPath.absolutePath)
                assertNotNull(geom)
                assertEquals(42, geom!!.patchPx)
                assertEquals(8, geom.minTokens)
                assertEquals(256, geom.maxTokens)
                assertEquals(336, geom.imageSize)

                // First-time plain file inspection also writes to SharedPreferences
                assertNull(GgufVisionCaps.inspectUri(context, tempFile.absolutePath))
                assertTrue(backing.containsKey("file:${tempFile.absolutePath}"))
            } finally {
                cachedPath.delete()
            }
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun sttEngineResolverSkipsCloudModelsAndCachesLocalDetection() {
        val backing = mutableMapOf<String, Any?>()
        val prefs = fakePrefs(backing)
        val context = mockk<Context>()
        every { context.getSharedPreferences("stt_engine_caps", Context.MODE_PRIVATE) } returns prefs

        val cloud = LocalModelEntity(
            modelId = "webapi://openai/whisper-1",
            displayName = "Whisper Cloud",
            modality = "STT",
            tier = "HIGH",
            contextWindow = 0,
            fileUriString = "webapi://openai/whisper-1",
            sizeBytes = 0L,
            isAvailable = true,
            isCloud = true,
        )
        assertNull(SttEngineResolver.detect(cloud, context))
        assertTrue("Cloud models must not populate STT cache", backing.isEmpty())

        val whisper = LocalModelEntity(
            modelId = "whisper-tiny-${System.nanoTime()}",
            displayName = "Whisper Tiny",
            modality = "STT",
            tier = "LOW",
            contextWindow = 0,
            fileUriString = "/sdcard/Documents/LLM Models/whisper-tiny.bin",
            sizeBytes = 75_000_000L,
            isAvailable = true,
        )
        val detected = SttEngineResolver.detect(whisper, context)
        assertNotNull(detected)
        val key = "${whisper.modelId}|${whisper.fileUriString}|${whisper.sizeBytes}"
        assertEquals("WHISPER", backing[key])
    }
}
