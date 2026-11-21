package org.bindx.runtime.engine

import android.content.Context
import android.net.Uri
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * JVM unit tests for Piper JSON sidecar parsing / empty-map fail-loud behavior.
 * (ContentResolver SAF paths are covered by device/logcat verification.)
 */
class PiperTtsEngineConfigTest {
    private fun engine(): PiperTtsEngine {
        val context = mockk<Context>(relaxed = true)
        val onnx = mockk<OnnxEngine>(relaxed = true)
        return PiperTtsEngine(context, onnx)
    }

    @Test
    fun parseVoiceConfigJson_readsPhonemeMapAndAudio() {
        val json =
            """
            {
              "audio": { "sample_rate": 22050 },
              "inference": { "noise_scale": 0.333, "length_scale": 1.0, "noise_w": 0.8 },
              "phoneme_id_map": {
                "_": [0],
                "^": [1],
                "$": [2],
                " ": [3],
                "a": [10]
              }
            }
            """.trimIndent()

        val config = engine().parseVoiceConfigJson(json)
        assertEquals(22050, config.sampleRate)
        assertEquals(5, config.phonemeIdMap.size)
        assertEquals(10L, config.phonemeIdMap.getValue("a")[0])
    }

    @Test
    fun getOrLoadConfig_throwsWhenUriNullAndNoSidecar() {
        try {
            engine().getOrLoadConfig(null, "en_US-ryan-medium")
            fail("Expected MissingConfigException")
        } catch (e: PiperTtsEngine.MissingConfigException) {
            assertTrue(e.message!!.contains("phoneme_id_map"))
        }
    }

    @Test
    fun parseVoiceConfigJson_emptyMapDetected() {
        val json = """{ "audio": { "sample_rate": 22050 }, "phoneme_id_map": {} }"""
        val config = engine().parseVoiceConfigJson(json)
        assertTrue(config.phonemeIdMap.isEmpty())
    }

    @Test
    fun configCacheKey_includesUriToAvoidCrossVoiceMixup() {
        val uriA = mockk<Uri>()
        val uriB = mockk<Uri>()
        every { uriA.toString() } returns "file:///a/ryan.onnx"
        every { uriB.toString() } returns "file:///b/ryan.onnx"
        val a = PiperTtsEngine.configCacheKey("en_US-ryan-medium", uriA)
        val b = PiperTtsEngine.configCacheKey("en_US-ryan-medium", uriB)
        val c = PiperTtsEngine.configCacheKey("piper-en_US-lessac-low", null)
        assertTrue(a != b)
        assertTrue(a != c)
        assertTrue(a.contains("en_US-ryan-medium"))
        assertTrue(a.contains("file:///a/ryan.onnx"))
        assertTrue(c.startsWith("piper-en_US-lessac-low|"))
    }

    @Test
    fun sanitizeForSpeech_stripsMarkdownAndLeadingPunct() {
        val raw =
            """
            ?**Hello** world!

            ```kotlin
            println("nope")
            ```

            | a | b |
            |---|---|
            | 1 | 2 |

            - bullet
            # Heading
            """.trimIndent()
        val clean = PiperTtsEngine.sanitizeForSpeech(raw)
        assertFalse(clean.startsWith("?"))
        assertFalse(clean.contains("```"))
        assertFalse(clean.contains("**"))
        assertFalse(clean.contains("|"))
        assertFalse(clean.contains("#"))
        assertTrue(clean.contains("Hello"))
        assertTrue(clean.contains("world"))
        assertTrue(clean.contains("a, b."))
        assertTrue(clean.contains("1, 2."))
    }

    @Test
    fun sanitizeForSpeech_formatsMarkdownTableRowsRowByRow() {
        val raw =
            """
            | Col A | Col B |
            |---|---|
            | Row 1 Val A | Row 1 Val B |
            """.trimIndent()
        val clean = PiperTtsEngine.sanitizeForSpeech(raw)
        assertEquals("Col A, Col B. Row 1 Val A, Row 1 Val B.", clean)
    }

    @Test
    fun sanitizeForSpeech_separatesSubAndSupTagsWithSpacesAndStripsUnderlineTags() {
        assertEquals("min int", PiperTtsEngine.sanitizeForSpeech("min<sub>int</sub>"))
        assertEquals("a b c", PiperTtsEngine.sanitizeForSpeech("a  <sub> b </sub>  c"))
        assertEquals("x 2", PiperTtsEngine.sanitizeForSpeech("x<sup>2</sup>"))
        assertEquals("important", PiperTtsEngine.sanitizeForSpeech("<u>important</u>"))
    }

    @Test
    fun readAdjacentSidecarJsonRequiresBindxJsonEntryPointAndRefusesLegacyFallback() {
        val dir = createTempDirectory("piper-manifest").toFile()
        try {
            val onnx = File(dir, "voice.onnx").apply { writeBytes(byteArrayOf(1)) }
            val cfg = File(dir, "voice.onnx.json").apply {
                writeText("""{"audio":{"sample_rate":22050},"phoneme_id_map":{"a":[10]}}""")
            }
            val uri = mockk<Uri>()
            every { uri.scheme } returns "file"
            every { uri.path } returns onnx.absolutePath

            // Without bindx.json, voice.onnx.json next to voice.onnx must NOT be loaded via fallback
            assertNull(engine().readAdjacentSidecarJson(uri))

            // With canonical bindx.json declaring entry_points.config, the config loads directly
            File(dir, "bindx.json").writeText(
                """
                {
                  "manifest_version": 1,
                  "id": "piper-test",
                  "modality": "TTS",
                  "engine": "PIPER",
                  "entry_points": {
                    "model": "voice.onnx",
                    "config": "${cfg.name}"
                  }
                }
                """.trimIndent(),
            )
            val loaded = engine().readAdjacentSidecarJson(uri)
            assertNotNull(loaded)
            assertTrue(loaded!!.contains("phoneme_id_map"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
