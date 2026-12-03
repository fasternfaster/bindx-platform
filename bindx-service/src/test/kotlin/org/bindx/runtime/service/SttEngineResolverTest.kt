package org.bindx.runtime.service

import java.io.File
import java.nio.file.Files
import org.bindx.core.Modality
import org.bindx.runtime.data.db.LocalModelEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SttEngineResolverTest {
    private fun stt(id: String, uri: String) = LocalModelEntity(
        modelId = id,
        displayName = id,
        modality = Modality.STT,
        tier = "NANO",
        contextWindow = 0,
        fileUriString = uri,
        sizeBytes = 1L,
        isAvailable = true,
    )

    private fun writeSherpaManifest(dir: File, id: String = "sherpa-pack") {
        File(dir, "encoder.onnx").writeBytes(byteArrayOf(1))
        File(dir, "decoder.onnx").writeBytes(byteArrayOf(1))
        File(dir, "joiner.onnx").writeBytes(byteArrayOf(1))
        File(dir, "tokens.txt").writeText("a 0\n")
        File(dir, "bindx.json").writeText(
            """
            {
              "manifest_version": 1,
              "id": "$id",
              "modality": "STT",
              "engine": "SHERPA_ONNX",
              "entry_points": {
                "encoder": "encoder.onnx",
                "decoder": "decoder.onnx",
                "joiner": "joiner.onnx",
                "tokens": "tokens.txt"
              }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun modeComesFromCanonicalBindxJsonAndBatchWeightExtension() {
        val pack = Files.createTempDirectory("pack").toFile()
        writeSherpaManifest(pack)
        assertEquals("streaming", SttEngineResolver.detect(stt("a", pack.absolutePath))?.sttMode)
        assertEquals("batch", SttEngineResolver.detect(stt("b", "file:///m/model.bin"))?.sttMode)
        pack.deleteRecursively()
    }

    @Test
    fun tokensTxtWithoutBindxJsonGivesNoMode() {
        val legacyOnly = Files.createTempDirectory("legacy-tokens").toFile()
        File(legacyOnly, "tokens.txt").writeText("a 0\n")
        File(legacyOnly, "encoder.onnx").writeBytes(byteArrayOf(1))
        assertNull(SttEngineResolver.detect(stt("sherpa-zipformer-streaming", legacyOnly.absolutePath)))
        legacyOnly.deleteRecursively()
    }

    @Test
    fun resolveUsesCanonicalManifestAndFailsWhenFilesDoNotSay() {
        val pack = Files.createTempDirectory("pack-resolve").toFile()
        writeSherpaManifest(pack)
        assertEquals(SttEngineType.SHERPA, SttEngineResolver.resolve(stt("plain", pack.absolutePath)))
        assertEquals(SttEngineType.WHISPER, SttEngineResolver.resolve(stt("plain", "file:///m/model.bin")))
        assertEquals(SttEngineType.WHISPER, SttEngineResolver.resolve(null))
        val empty = Files.createTempDirectory("empty-resolve").toFile()
        val error = assertThrows(IllegalStateException::class.java) {
            SttEngineResolver.resolve(stt("sherpa-zipformer-streaming", empty.absolutePath))
        }
        assertTrue(error.message!!.contains("sherpa-zipformer-streaming"))
        assertTrue(error.message!!.contains("files do not say streaming or batch"))
        pack.deleteRecursively()
        empty.deleteRecursively()
    }

    // ---- STT-05.2: a pack that declares a streaming audio encoder is classified, not "files do not say" ----

    private fun kv(key: String, type: Int, value: ByteArray): ByteArray {
        val kb = key.toByteArray(Charsets.UTF_8)
        val out = java.io.ByteArrayOutputStream()
        out.write(le8(kb.size.toLong()))
        out.write(kb)
        out.write(le4(type))
        out.write(value)
        return out.toByteArray()
    }

    private fun str(v: String): ByteArray {
        val b = v.toByteArray(Charsets.UTF_8)
        return le8(b.size.toLong()) + b
    }

    private fun le4(v: Int) = java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(v).array()

    private fun le8(v: Long) = java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN).putLong(v).array()

    private fun gguf(vararg entries: Pair<String, Pair<Int, ByteArray>>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(byteArrayOf(0x47, 0x47, 0x55, 0x46))
        out.write(le4(3))
        out.write(le8(0))
        out.write(le8(entries.size.toLong()))
        entries.forEach { (k, tv) -> out.write(kv(k, tv.first, tv.second)) }
        return out.toByteArray()
    }

    private fun omniPack(audio: Boolean): File {
        val dir = File(Files.createTempDirectory("resolver-omni-").toFile(), "pack")
        dir.mkdirs()
        val tags = java.io.ByteArrayOutputStream().apply {
            write(le4(8))
            write(le8(1))
            write(str("lfm3-omni"))
        }.toByteArray()
        File(dir, "LFM3-Omni-2B-Q4_K_M.gguf").writeBytes(
            gguf(
                "general.architecture" to (8 to str("lfm3")),
                "general.tags" to (9 to tags),
            ),
        )
        File(dir, "mmproj-LFM3-Omni-2B-Q8_0.gguf").writeBytes(
            gguf("clip.has_audio_encoder" to (7 to byteArrayOf(if (audio) 1 else 0))),
        )
        return dir
    }

    @Test
    fun aPackWithAStreamingEncoderIsClassifiedStreaming() {
        val dir = omniPack(audio = true)
        val type = SttEngineResolver.detect(stt("plain", dir.absolutePath))
        assertEquals(SttEngineType.LLAMA_LIVE, type)
        assertEquals("streaming", type!!.sttMode)
    }

    @Test
    fun aProjectorThatOnlyHearsIsStillUnclassified() {
        assertNull(SttEngineResolver.detect(stt("plain", omniPack(audio = false).absolutePath)))
    }

    @Test
    fun aSherpaFolderBesideALivePackStaysSherpa() {
        val dir = omniPack(audio = true)
        writeSherpaManifest(dir)
        assertEquals(SttEngineType.SHERPA, SttEngineResolver.detect(stt("plain", dir.absolutePath)))
    }

    @Test
    fun ggmlMagicInGgufFileResolvesToWhisperBatch() {
        val dir = Files.createTempDirectory("whisper-ggml-magic").toFile()
        try {
            val whisperFile = File(dir, "whisper-small-stt.gguf").apply {
                writeBytes(byteArrayOf(0x6c, 0x6d, 0x67, 0x67, 0x00, 0x00, 0x00, 0x00))
            }
            val ggufFile = File(dir, "plain-llm.gguf").apply {
                writeBytes(byteArrayOf(0x47, 0x47, 0x55, 0x46, 0x03, 0x00, 0x00, 0x00))
            }

            val detectedWhisper = SttEngineResolver.detect(stt("whisper-small-stt", whisperFile.absolutePath))
            assertEquals(SttEngineType.WHISPER, detectedWhisper)
            assertEquals("batch", detectedWhisper?.sttMode)

            assertNull(SttEngineResolver.detect(stt("plain-llm", ggufFile.absolutePath)))
        } finally {
            dir.deleteRecursively()
        }
    }
}
