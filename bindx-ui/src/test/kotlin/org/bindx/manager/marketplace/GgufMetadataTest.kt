package org.bindx.manager.marketplace

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GgufMetadataTest {
    @Test
    fun mmprojBoolsSurviveAStringArrayBeforeThem() {
        val bytes = gguf(6) {
            kvString("general.architecture", "clip")
            kvString("general.type", "mmproj")
            kvStringArray("general.tags", listOf("omni", "audio", "speech"))
            kvBool("clip.has_vision_encoder", true)
            kvBool("clip.has_audio_encoder", true)
            kvBool("clip.has_gen_audio_encoder", true)
        }
        assertEquals(ProjectorHeader(vision = true, audio = true, genAudio = true), GgufMetadata.parse(bytes))
    }

    @Test
    fun aMissingEncoderKeyIsFalse() {
        val bytes = gguf(3) {
            kvString("general.architecture", "clip")
            kvBool("clip.has_vision_encoder", true)
            kvBool("clip.has_audio_encoder", false)
        }
        assertEquals(ProjectorHeader(vision = true, audio = false, genAudio = false), GgufMetadata.parse(bytes))
    }

    @Test
    fun aTextWeightIsNotAProjector() {
        val bytes = gguf(2) {
            kvString("general.architecture", "lfm3")
            kvString("general.type", "model")
        }
        assertNull(GgufMetadata.parse(bytes))
    }

    @Test
    fun aTextWeightHeaderIsReadBeforeTheVocabulary() {
        val bytes = gguf(6) {
            kvString("general.architecture", "lfm3")
            kvString("general.type", "model")
        }
        assertEquals(ModelHeader("lfm3", "model"), GgufMetadata.parseModel(bytes))
        assertTrue(GgufMetadata.isTextModel(GgufMetadata.parseModel(bytes)))
    }

    @Test
    fun fileKindAndArchitectureDecideText() {
        val imatrix = gguf(2) {
            kvString("general.architecture", "lfm3")
            kvString("general.type", "imatrix")
        }
        val bert = gguf(2) {
            kvString("general.architecture", "bert")
            kvString("general.type", "model")
        }
        val projector = gguf(2) {
            kvString("general.architecture", "clip")
            kvString("general.type", "mmproj")
        }
        val typeOnly = gguf(1) {
            kvString("general.type", "model")
        }
        assertFalse(GgufMetadata.isTextModel(GgufMetadata.parseModel(imatrix)))
        assertFalse(GgufMetadata.isTextModel(GgufMetadata.parseModel(bert)))
        assertFalse(GgufMetadata.isTextModel(GgufMetadata.parseModel(projector)))
        assertNull(GgufMetadata.parseModel(typeOnly))
    }

    @Test
    fun theHeaderClassifiesAWeightWithoutItsName() {
        assertEquals(
            WeightKind.TEXT_MODEL,
            GgufMetadata.classifyWeight(
                gguf(2) {
                    kvString("general.architecture", "deepseek4")
                    kvString("general.type", "model")
                },
            ),
        )
        assertEquals(
            WeightKind.TEXT_MODEL,
            GgufMetadata.classifyWeight(
                gguf(2) {
                    kvString("general.architecture", "aion")
                    kvString("general.type", "model")
                },
            ),
        )
        assertEquals(
            WeightKind.TEXT_MODEL,
            GgufMetadata.classifyWeight(
                gguf(2) {
                    kvString("general.architecture", "dory2")
                    kvString("general.type", "model")
                },
            ),
        )
        assertEquals(
            WeightKind.OTHER,
            GgufMetadata.classifyWeight(
                gguf(2) {
                    kvString("general.architecture", "dflash")
                    kvString("general.type", "model")
                },
            ),
        )
        val raon = GgufMetadata.inspectWeight(
            gguf(2) {
                kvString("general.architecture", "raon1nano")
                kvString("general.type", "model")
            },
        )
        assertEquals(WeightKind.OTHER, raon.kind)
        assertEquals("raon1nano", raon.architecture)
        assertTrue(raon.unsupportedArchitecture)
        assertEquals(
            WeightKind.OTHER,
            GgufMetadata.classifyWeight(
                gguf(1) {
                    kvString("general.architecture", "deepseek4-vision")
                },
            ),
        )
        assertEquals(
            WeightKind.OTHER,
            GgufMetadata.classifyWeight(
                gguf(4) {
                    kvString("general.architecture", "deepseek4-vision")
                },
            ),
        )
        assertEquals(
            WeightKind.OTHER,
            GgufMetadata.classifyWeight(
                gguf(1) {
                    kvString("general.architecture", "deepseek4-dspark")
                },
            ),
        )
        assertEquals(
            WeightKind.OTHER,
            GgufMetadata.classifyWeight(
                gguf(1) {
                    kvString("general.architecture", "deepseek4_mtp_support")
                },
            ),
        )
        assertEquals(
            WeightKind.OTHER,
            GgufMetadata.classifyWeight(
                gguf(1) {
                    kvString("general.architecture", "llama")
                },
            ),
        )
        assertEquals(
            WeightKind.UNKNOWN,
            GgufMetadata.classifyWeight(
                gguf(3) {
                    kvString("general.architecture", "llama")
                },
            ),
        )
        assertEquals(
            WeightKind.OTHER,
            GgufMetadata.classifyWeight(
                gguf(2) {
                    kvString("general.architecture", "lfm3")
                    kvString("general.type", "imatrix")
                },
            ),
        )
        assertEquals(
            WeightKind.OTHER,
            GgufMetadata.classifyWeight(
                gguf(1) {
                    kvString("general.type", "mmproj")
                },
            ),
        )
        assertEquals(WeightKind.OTHER, GgufMetadata.classifyWeight(gguf(0, tensors = 0)))
        assertEquals(WeightKind.UNKNOWN, GgufMetadata.classifyWeight(ByteArray(0)))
        assertEquals(WeightKind.UNKNOWN, GgufMetadata.classifyWeight(ByteArray(16)))
        val stopped = gguf(3) {
            kvString("general.architecture", "deepseek4")
            kvString("general.type", "model")
            kvOpenArray("tokenizer.ggml.tokens")
        }
        assertEquals(WeightKind.TEXT_MODEL, GgufMetadata.classifyWeight(stopped))
        assertNull(
            GgufMetadata.parseModel(
                gguf(1) {
                    kvString("general.architecture", "deepseek4-vision")
                },
            ),
        )
    }

    @Test
    fun aTextWeightAddsTextWithoutAnMmproj() {
        assertEquals(
            listOf("TEXT_LLM", "TTS"),
            GgufMetadata.fileModalities(
                weightPath = "LFM3-Omni-2B-heretic.i1-Q4_K_M.gguf",
                header = null,
                chatTemplate = """== "video" """,
                litert = null,
                fallback = listOf("TTS"),
                model = ModelHeader("lfm3", "model"),
            ),
        )
        assertEquals(
            listOf("TTS"),
            GgufMetadata.fileModalities(
                weightPath = "LFM3-Omni-2B-heretic.imatrix.gguf",
                header = null,
                chatTemplate = "",
                litert = null,
                fallback = listOf("TTS"),
                model = ModelHeader("lfm3", "imatrix"),
            ),
        )
    }

    @Test
    fun aReadWeightHeaderReplacesTheFilenameGuess() {
        val encoders = ProjectorHeader(vision = true, audio = false, genAudio = true)
        assertEquals(
            listOf("TEXT_LLM", "VISION", "TTS"),
            GgufMetadata.detailModalities(
                weightPath = "LFM3-Omni-2B-heretic.i1-Q4_K_M.gguf",
                header = encoders,
                chatTemplate = "",
                fallback = listOf("TTS"),
                model = ModelHeader("lfm3", "model"),
            ),
        )
        assertEquals(
            listOf("VISION", "TTS"),
            GgufMetadata.detailModalities(
                weightPath = "LFM3-Omni-2B-heretic.i1-Q4_K_M.gguf",
                header = encoders,
                chatTemplate = "",
                fallback = listOf("TEXT_LLM"),
                model = ModelHeader("clip", "mmproj"),
            ),
        )
    }

    @Test
    fun aShortBufferIsNotAHeader() {
        val bytes = gguf(4) {
            kvString("general.architecture", "clip")
        }
        assertNull(GgufMetadata.parse(bytes.copyOf(12)))
    }

    @Test
    fun videoComesFromTheChatTemplate() {
        val omni = """
            {%- elif content is mapping and content.get("type") == "video" -%}
            {{- "<|vision_start|><|video|><|vision_end|>" -}}
        """.trimIndent()
        assertTrue(GgufMetadata.seesVideo(omni))
        assertTrue(GgufMetadata.seesVideo("""<|video_pad|>"""))
        assertFalse(GgufMetadata.seesVideo("lfm3-omni audio speech"))
        assertFalse(GgufMetadata.seesVideo("""content.get("type") == "image" """))
    }

    @Test
    fun detailModalitiesUseTheHeaderAndTheTemplate() {
        val header = ProjectorHeader(vision = true, audio = true, genAudio = true)
        assertEquals(
            listOf("TEXT_LLM", "VISION", "VIDEO", "STT", "TTS"),
            GgufMetadata.detailModalities(
                weightPath = "LFM3-Omni-2B-Q4_K_M.gguf",
                header = header,
                chatTemplate = """<|video|>""",
                fallback = listOf("TEXT_LLM", "VISION"),
            ),
        )
        assertEquals(
            listOf("TEXT_LLM", "VISION"),
            GgufMetadata.detailModalities(
                weightPath = "llava-q4_k_m.gguf",
                header = ProjectorHeader(vision = true, audio = false, genAudio = false),
                chatTemplate = """type == "image" """,
                fallback = listOf("TEXT_LLM"),
            ),
        )
        assertEquals(
            listOf("TEXT_LLM", "STT", "TTS"),
            GgufMetadata.detailModalities(
                weightPath = "LFM3-Audio-2B-Q4_K_M.gguf",
                header = ProjectorHeader(vision = false, audio = true, genAudio = true),
                chatTemplate = "",
                fallback = listOf("TEXT_LLM", "VISION"),
            ),
        )
    }

    @Test
    fun lfm3AudioKeepsTextAndSpeechWhenTheSharedTemplateNamesVideo() {
        val shared = """
            {%- elif item is mapping and item.get("type") == "video" -%}
            {%- set _ns.result = _ns.result + "<|vision_start|><|video|><|vision_end|>" -%}
        """.trimIndent()
        assertTrue(GgufMetadata.seesVideo(shared))
        assertEquals(
            listOf("TEXT_LLM", "STT", "TTS"),
            GgufMetadata.detailModalities(
                weightPath = "LFM3-Audio-2B-Q4_K_M.gguf",
                header = ProjectorHeader(vision = false, audio = true, genAudio = true),
                chatTemplate = shared,
                fallback = listOf("TEXT_LLM", "VISION", "VIDEO"),
                model = ModelHeader("lfm3", "model"),
            ),
        )
        assertEquals(
            listOf("TEXT_LLM", "VISION", "VIDEO", "STT", "TTS"),
            GgufMetadata.detailModalities(
                weightPath = "LFM3-Omni-2B-Q4_K_M.gguf",
                header = ProjectorHeader(vision = true, audio = true, genAudio = true),
                chatTemplate = shared,
                fallback = listOf("TEXT_LLM"),
                model = ModelHeader("lfm3", "model"),
            ),
        )
    }

    @Test
    fun gemmaProjectorAddsTextVisionAndSpeechIn() {
        assertEquals(
            listOf("TEXT_LLM", "VISION", "VIDEO", "STT"),
            GgufMetadata.fileModalities(
                weightPath = "gemma-4-12b-it-Q4_K_M.gguf",
                header = ProjectorHeader(vision = true, audio = true, genAudio = false),
                chatTemplate = """content.get("type") == "video" """,
                litert = null,
                fallback = listOf("VISION"),
            ),
        )
    }

    @Test
    fun litertHeaderSuppliesTextAndVision() {
        val bytes = litertHeader("tf_lite_prefill_decode tf_lite_vision_encoder tf_lite_vision_adapter")
        val sections = LitertLmHeader.parse(bytes)
        assertEquals(LitertSections(text = true, vision = true, audio = false, video = false), sections)
        assertEquals(
            listOf("TEXT_LLM", "VISION"),
            GgufMetadata.fileModalities(
                weightPath = "Qwen2-VL-2B.litertlm",
                header = null,
                chatTemplate = "",
                litert = sections,
                fallback = listOf("VISION"),
            ),
        )
    }

    @Test
    fun litertAudioEncoderIsSpeechInAndNamesOutsideTheHeaderAreIgnored() {
        val bytes = litertHeader(
            "TF_LITE_PREFILL_DECODE tf_lite_audio_encoder_hw",
            extra = "tf_lite_vision_encoder",
        )
        assertEquals(
            LitertSections(text = true, vision = false, audio = true, video = false),
            LitertLmHeader.parse(bytes),
        )
    }

    @Test
    fun aLitertHeaderWithoutKnownSectionsKeepsThePipelineTags() {
        assertNull(LitertLmHeader.parse(litertHeader("tf_lite_vision_adapter")))
        assertNull(LitertLmHeader.parse(ByteArray(64)))
        assertEquals(
            listOf("VISION"),
            GgufMetadata.fileModalities(
                weightPath = "Qwen2-VL-2B.litertlm",
                header = null,
                chatTemplate = "",
                litert = null,
                fallback = listOf("VISION"),
            ),
        )
    }

    @Test
    fun aFailedHeaderKeepsThePipelineModalities() {
        assertEquals(
            listOf("TEXT_LLM", "VISION", "VIDEO"),
            GgufMetadata.detailModalities(
                weightPath = "model-q4_k_m.gguf",
                header = null,
                chatTemplate = """== "video" """,
                fallback = listOf("TEXT_LLM", "VISION"),
            ),
        )
        assertEquals(
            listOf("TEXT_LLM"),
            GgufMetadata.detailModalities(
                weightPath = "model-q4_k_m.gguf",
                header = null,
                chatTemplate = "",
                fallback = listOf("TEXT_LLM"),
            ),
        )
    }

    private class Writer {
        val out = ByteArrayOutputStream()

        fun u32(value: Int) {
            out.write(value and 0xFF)
            out.write((value ushr 8) and 0xFF)
            out.write((value ushr 16) and 0xFF)
            out.write((value ushr 24) and 0xFF)
        }

        fun u64(value: Long) {
            u32(value.toInt())
            u32((value ushr 32).toInt())
        }

        fun str(value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            u64(bytes.size.toLong())
            out.write(bytes)
        }

        fun kvString(key: String, value: String) {
            str(key)
            u32(8)
            str(value)
        }

        fun kvBool(key: String, value: Boolean) {
            str(key)
            u32(7)
            out.write(if (value) 1 else 0)
        }

        fun kvStringArray(key: String, values: List<String>) {
            str(key)
            u32(9)
            u32(8)
            u64(values.size.toLong())
            values.forEach { str(it) }
        }

        /** An array whose elements are not in the buffer. Skipping it cannot succeed. */
        fun kvOpenArray(key: String) {
            str(key)
            u32(9)
            u32(8)
            u64(100_000)
        }
    }

    private fun litertHeader(body: String, extra: String = ""): ByteArray {
        val payload = body.encodeToByteArray()
        val end = 32 + payload.size
        val out = ByteArrayOutputStream()
        fun u32(value: Int) {
            out.write(value and 0xFF)
            out.write((value ushr 8) and 0xFF)
            out.write((value ushr 16) and 0xFF)
            out.write((value ushr 24) and 0xFF)
        }
        fun u64(value: Long) {
            u32(value.toInt())
            u32((value ushr 32).toInt())
        }
        out.write("LITERTLM".encodeToByteArray())
        u32(1)
        u32(0)
        u32(0)
        u32(0)
        u64(end.toLong())
        out.write(payload)
        out.write(extra.encodeToByteArray())
        return out.toByteArray()
    }

    private fun gguf(kvCount: Int, tensors: Long = 1, fill: Writer.() -> Unit = {}): ByteArray {
        val writer = Writer()
        writer.u32(0x46554747)
        writer.u32(3)
        writer.u64(tensors)
        writer.u64(kvCount.toLong())
        writer.fill()
        return writer.out.toByteArray()
    }
}
