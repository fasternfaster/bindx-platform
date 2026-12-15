package org.bindx.runtime.engine

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhononTtsEngineTest {

    @Test
    fun safetensorsReader_parsesSingleTensor() {
        val tensorData = floatArrayOf(1.0f, -2.5f, 3.14f, 0.0f)
        val dataBytes = ByteBuffer.allocate(tensorData.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (v in tensorData) dataBytes.putFloat(v)
        val dataArray = dataBytes.array()

        val headerJson = """
            {
                "embedding": {
                    "dtype": "F32",
                    "shape": [1, 4],
                    "data_offsets": [0, ${dataArray.size}]
                },
                "__metadata__": { "format": "pt" }
            }
        """.trimIndent()

        val headerBytes = headerJson.toByteArray(Charsets.UTF_8)
        val headerLen = headerBytes.size.toLong()

        val baos = ByteArrayOutputStream()
        val lenBuf = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(headerLen)
        baos.write(lenBuf.array())
        baos.write(headerBytes)
        baos.write(dataArray)

        val safetensorBytes = baos.toByteArray()
        val tensor = SafetensorsReader.readFloatTensorFromBytes(safetensorBytes, "embedding")

        assertNotNull(tensor)
        assertEquals(4, tensor!!.size)
        assertEquals(1.0f, tensor[0], 1e-4f)
        assertEquals(-2.5f, tensor[1], 1e-4f)
        assertEquals(3.14f, tensor[2], 1e-4f)
        assertEquals(0.0f, tensor[3], 1e-4f)

        val realVoice = File("../models/phonon-31m-en/voices/narrator.safetensors")
        if (realVoice.exists()) {
            val realTensor = SafetensorsReader.readFloatTensor(realVoice)
            assertNotNull("Real narrator.safetensors failed to parse!", realTensor)
            assertEquals(64000, realTensor!!.size)
            println("Real narrator.safetensors parsed successfully: ${realTensor.size} floats, first=${realTensor[0]}")
        }
    }

    @Test
    fun bpeTokenizer_parsesJsonAndEncodes() {
        val tokenizerJson = """
            {
                "bos_token": "<s>",
                "eos_token": "</s>",
                "model": {
                    "type": "BPE",
                    "vocab": {
                        "<unk>": 0,
                        "<s>": 1,
                        "</s>": 2,
                        "h": 3,
                        "e": 4,
                        "l": 5,
                        "o": 6,
                        "he": 7,
                        "ll": 8,
                        "hello": 9
                    },
                    "merges": [
                        "h e",
                        "l l",
                        "he ll",
                        "hell o"
                    ]
                }
            }
        """.trimIndent()

        val tokenizer = PhononBpeTokenizer.fromJson(tokenizerJson)
        val tokens = tokenizer.encode("hello")
        assertTrue(tokens.isNotEmpty())
        // Phonon Flow-LM expects bare text tokens without BOS/EOS tokens
        assertTrue(tokens.none { it == 1L || it == 2L })
    }

    @Test
    fun metaspaceTokenizer_encodesUnigram() {
        val tokenizerJson = """
            {
                "bos_token": "<s>",
                "eos_token": "</s>",
                "model": {
                    "type": "Unigram",
                    "vocab": [
                        ["<unk>", 0.0],
                        ["\u2581", -1.0],
                        [".", -2.0],
                        ["\u2581Hello", -3.0],
                        ["\u2581world", -4.0]
                    ]
                }
            }
        """.trimIndent()

        val tokenizer = PhononBpeTokenizer.fromJson(tokenizerJson)
        val tokens = tokenizer.encode("Hello world.")
        assertEquals(3, tokens.size)
        assertEquals(3L, tokens[0])
        assertEquals(4L, tokens[1])
        assertEquals(2L, tokens[2])
    }

    @Test
    fun viterbiUnigram_prefersHigherLikelihoodOverGreedyLongestMatch() {
        // In greedy longest-match, at "d" it would pick "di" (length 2) then "um", yielding [di, um].
        // In Viterbi DP, it evaluates:
        // score("d") + score("ium") = -8.0 + -10.0 = -18.0
        // score("di") + score("um") = -8.0 + -11.0 = -19.0
        // Because -18.0 > -19.0, Viterbi picks "d" + "ium".
        val tokenizerJson = """
            {
                "bos_token": "<s>",
                "eos_token": "</s>",
                "model": {
                    "type": "Unigram",
                    "vocab": [
                        ["<unk>", 0.0],
                        ["\u2581", -1.0],
                        [".", -2.0],
                        ["\u2581Me", -7.0],
                        ["d", -8.0],
                        ["di", -8.0],
                        ["ium", -10.0],
                        ["um", -11.0]
                    ]
                }
            }
        """.trimIndent()

        val tokenizer = PhononBpeTokenizer.fromJson(tokenizerJson)
        val tokens = tokenizer.encode("medium.")
        // Expected: "\u2581Me" (3), "d" (4), "ium" (6), "." (2)
        assertEquals(4, tokens.size)
        assertEquals(3L, tokens[0]) // \u2581Me
        assertEquals(4L, tokens[1]) // d
        assertEquals(6L, tokens[2]) // ium (NOT di + um)
        assertEquals(2L, tokens[3]) // .
    }

    @Test
    fun isPhononModel_detectsFromModelId() {
        assertTrue(PhononTtsEngine.isPhononModel("phonon-31m-en", null))
        assertTrue(PhononTtsEngine.isPhononModel("phonon-40m", null))
        org.junit.Assert.assertFalse(PhononTtsEngine.isPhononModel("en_US-ryan-medium", null))
    }

    @Test
    fun phononEngine_synthesizesPcm() {
        val context = mockk<Context>(relaxed = true)
        val onnx = mockk<OnnxEngine>(relaxed = true)
        val engine = PhononTtsEngine(context, onnx)

        val tempDir = File.createTempFile("phonon_test", "dir")
        tempDir.delete()
        tempDir.mkdirs()

        try {
            val tokenizerFile = File(tempDir, "tokenizer.json")
            tokenizerFile.writeText(
                """
                {
                    "model": {
                        "vocab": { "<unk>": 0, "<s>": 1, "</s>": 2, "a": 3 },
                        "merges": []
                    }
                }
                """.trimIndent(),
            )

            val config = PhononTtsEngine.ManifestConfig(
                id = "phonon-31m-test",
                displayName = "Phonon 31M Test",
                sampleRate = 24000,
                flowLmRelPath = "flow_lm.onnx",
                mimiDecoderRelPath = "mimi_decoder.onnx",
                tokenizerRelPath = "tokenizer.json",
                defaultVoiceRelPath = null,
                voicesDirRelPath = null,
                modelDir = tempDir,
            )

            val pcm = engine.synthesizePcm("aaa", config, steps = 4)
            assertNotNull(pcm)
            assertTrue("Synthesized PCM should not be empty", pcm.isNotEmpty())

            // Second chunk reuses warm cache
            val pcm2 = engine.synthesizePcm("aaa", config, steps = 4)
            assertNotNull(pcm2)
            assertTrue(pcm2.isNotEmpty())

            // Reset warm state
            engine.resetWarmState()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun phononEngine_resolvesDifferentVoicePromptsAcrossCaseAndFormats() {
        val context = mockk<Context>(relaxed = true)
        val onnx = mockk<OnnxEngine>(relaxed = true)
        val engine = PhononTtsEngine(context, onnx)

        val tempDir = File.createTempFile("phonon_voices_test", "dir")
        tempDir.delete()
        tempDir.mkdirs()

        try {
            val voicesDir = File(tempDir, "voices").apply { mkdirs() }
            fun writeVoiceBin(file: File, fillVal: Float) {
                val buf = ByteBuffer.allocate(512 * 125 * 4).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until 512 * 125) buf.putFloat(fillVal)
                file.writeBytes(buf.array())
            }
            writeVoiceBin(File(voicesDir, "aria.safetensors"), 0.25f)
            writeVoiceBin(File(voicesDir, "Delia (US).bin"), 0.75f)
            writeVoiceBin(File(voicesDir, "default-voice.safetensors"), -0.5f)

            val config = PhononTtsEngine.ManifestConfig(
                id = "phonon-31m-en",
                displayName = "Phonon 31M English",
                sampleRate = 24000,
                flowLmRelPath = "flow_lm.onnx",
                mimiDecoderRelPath = "mimi_decoder.onnx",
                tokenizerRelPath = "tokenizer.json",
                defaultVoiceRelPath = "voices/default-voice.safetensors",
                voicesDirRelPath = "voices",
                modelDir = tempDir,
            )

            val getVoiceMethod = PhononTtsEngine::class.java.getDeclaredMethod(
                "getOrLoadVoicePrompt",
                PhononTtsEngine.ManifestConfig::class.java,
                String::class.java,
            ).apply { isAccessible = true }

            val ariaPrompt = getVoiceMethod.invoke(engine, config, "Aria (US)") as FloatArray
            val deliaPrompt = getVoiceMethod.invoke(engine, config, "Delia (US)") as FloatArray
            val defaultPrompt = getVoiceMethod.invoke(engine, config, "Default (US)") as FloatArray

            assertEquals(0.25f, ariaPrompt[0], 1e-4f)
            assertEquals(0.75f, deliaPrompt[0], 1e-4f)
            assertEquals(-0.5f, defaultPrompt[0], 1e-4f)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun embeddedVoices_parsesAndResolvesIndices() {
        val mockContext = mockk<Context>(relaxed = true)
        val mockOnnxEngine = mockk<OnnxEngine>(relaxed = true)
        val engine = PhononTtsEngine(mockContext, mockOnnxEngine)

        val manifestJson = org.json.JSONObject(
            """
            {
                "embedded_voices": [
                    { "id": "4SZHfMpw-p46Ywgs.ba7a5a45@300", "name": "Harper", "index": 0, "default": false },
                    { "id": "4rdlkbxRv4m3UQTW.ba7a5a45@300", "name": "Andrew", "index": 1, "default": true }
                ]
            }
            """.trimIndent()
        )
        val voices = engine.parseEmbeddedVoices(manifestJson)
        assertEquals(2, voices.size)
        assertEquals("Harper", voices[0].name)
        assertTrue(voices[1].isDefault)

        val config = PhononTtsEngine.ManifestConfig(
            id = "phonon-4.5m-en-9voices",
            displayName = "Phonon 4.5M",
            sampleRate = 24000,
            flowLmRelPath = "flow_lm.onnx",
            mimiDecoderRelPath = "mimi_decoder.onnx",
            tokenizerRelPath = "tokenizer.json",
            defaultVoiceRelPath = null,
            voicesDirRelPath = null,
            modelDir = File("."),
            eosThreshold = 4.0f,
            embeddedVoices = voices,
        )

        assertEquals(0L, engine.resolveEmbeddedVoiceIndex(config, "harper"))
        assertEquals(1L, engine.resolveEmbeddedVoiceIndex(config, "Andrew (US)"))
        assertEquals(1L, engine.resolveEmbeddedVoiceIndex(config, "4rdlkbxRv4m3UQTW.ba7a5a45@300"))
        assertEquals(1L, engine.resolveEmbeddedVoiceIndex(config, null))
        assertEquals(1L, engine.resolveEmbeddedVoiceIndex(config, "unknown"))

        val groupedNames = org.bindx.runtime.storage.ManifestPackGrouper.embeddedVoiceNamesFromManifest(manifestJson)
        assertEquals(listOf("Andrew", "Harper"), groupedNames)
    }
}
