package org.bindx.manager.marketplace

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModalityCompatibilityTest {
    private val soc = "SM8750"

    @Test
    fun textKeepsLlamaCppQuantAndGenericLitert() {
        val qwen = rec(
            "Qwen/Qwen2.5-0.5B-Instruct-GGUF",
            arch = "qwen2",
            files = listOf("qwen2.5-0.5b-instruct-q4_k_m.gguf"),
        )
        assertEquals("gguf qwen2", ModalityCompatibility.acceptReason(ModalityCompatibility.TEXT, qwen, soc))
        assertNull(ModalityCompatibility.acceptReason(ModalityCompatibility.VISION, qwen, soc))

        val litert = rec("litert-community/Qwen3-0.6B", files = listOf("Qwen3-0.6B.litertlm"))
        assertEquals("litertlm", ModalityCompatibility.acceptReason(ModalityCompatibility.TEXT, litert, soc))
    }

    @Test
    fun textDropsUnknownArchEmbeddingsAndForeignChips() {
        val unknown = rec("acme/custom", arch = "qwen3.8", files = listOf("model-q4_k_m.gguf"))
        assertNull(ModalityCompatibility.acceptReason(ModalityCompatibility.TEXT, unknown, soc))

        val bert = rec("acme/bert", arch = "bert", files = listOf("model-f16.gguf"))
        assertNull(ModalityCompatibility.acceptReason(ModalityCompatibility.TEXT, bert, soc))

        val noArch = rec("acme/gsq", files = listOf("model-q4_k_m.gguf"))
        assertNull(ModalityCompatibility.acceptReason(ModalityCompatibility.TEXT, noArch, soc))

        val mediatek = rec("acme/mtk", files = listOf("model.mediatek.mt6993.litertlm"))
        assertNull(ModalityCompatibility.acceptReason(ModalityCompatibility.TEXT, mediatek, soc))

        val otherSoc = rec("acme/bin", files = listOf("model-sm8550.serialized.bin"))
        assertNull(ModalityCompatibility.acceptReason(ModalityCompatibility.TEXT, otherSoc, soc))
        val thisSoc = rec("acme/bin", files = listOf("model-sm8750.serialized.bin"))
        assertEquals("qnn SM8750", ModalityCompatibility.acceptReason(ModalityCompatibility.TEXT, thisSoc, soc))
    }

    @Test
    fun visionNeedsAProjectorOrAVisionLitertBundle() {
        val paired = rec(
            "acme/vl",
            pipeline = "image-text-to-text",
            arch = "qwen2vl",
            files = listOf("model-q4_k_m.gguf", "mmproj-model-f16.gguf"),
        )
        assertEquals("mmproj qwen2vl", ModalityCompatibility.acceptReason(ModalityCompatibility.VISION, paired, soc))

        val clipOnly = rec("acme/clip", arch = "clip", files = listOf("mmproj-f16.gguf", "weights-q4_k.gguf"))
        assertNull(ModalityCompatibility.acceptReason(ModalityCompatibility.VISION, clipOnly, soc))

        val litert = rec(
            "litert-community/Qwen2-VL-2B",
            pipeline = "image-text-to-text",
            files = listOf("Qwen2-VL-2B.litertlm"),
        )
        assertEquals("litertlm vision", ModalityCompatibility.acceptReason(ModalityCompatibility.VISION, litert, soc))
    }

    @Test
    fun speechKeepsWhisperGgmlAndSherpaPacks() {
        val whisper = rec("ggerganov/whisper.cpp", files = listOf("ggml-tiny.en.bin", "README.md"))
        assertEquals("whisper ggml", ModalityCompatibility.acceptReason(ModalityCompatibility.STT, whisper, soc))

        val ggufWhisper = rec("acme/whisper-gguf", files = listOf("ggml-tiny.en.gguf"))
        assertNull(ModalityCompatibility.acceptReason(ModalityCompatibility.STT, ggufWhisper, soc))

        val sherpa = rec(
            "acme/sherpa",
            files = listOf("encoder.int8.onnx", "decoder.onnx", "joiner.onnx", "tokens.txt"),
        )
        assertEquals("sherpa", ModalityCompatibility.acceptReason(ModalityCompatibility.STT, sherpa, soc))

        val split = rec(
            "acme/split",
            files = listOf("a/encoder.onnx", "b/decoder.onnx", "b/joiner.onnx", "b/tokens.txt"),
        )
        assertNull(ModalityCompatibility.acceptReason(ModalityCompatibility.STT, split, soc))
    }

    @Test
    fun speechOutKeepsPiperAndLfm3Omni() {
        val piper = rec("rhasspy/piper-voices", files = listOf("en/en_US-lessac-medium.onnx", "en/en_US-lessac-medium.onnx.json"))
        assertEquals("piper", ModalityCompatibility.acceptReason(ModalityCompatibility.TTS, piper, soc))

        val ggufPiper = rec("acme/piper-gguf", arch = "piper", files = listOf("voice-q8_0.gguf"))
        assertNull(ModalityCompatibility.acceptReason(ModalityCompatibility.TTS, ggufPiper, soc))

        val omni = rec(
            "LiquidAI/LFM3-Omni-2B-GGUF",
            arch = "lfm3",
            files = listOf("LFM3-Omni-2B-Q4_K_M.gguf", "mmproj-LFM3-Omni-2B-F16.gguf"),
        )
        assertEquals("lfm3 speech-out", ModalityCompatibility.acceptReason(ModalityCompatibility.TTS, omni, soc))

        val textOnly = rec("LiquidAI/LFM3-1.7B-GGUF", arch = "lfm3", files = listOf("LFM3-1.7B-Q4_K_M.gguf"))
        assertNull(ModalityCompatibility.acceptReason(ModalityCompatibility.TTS, textOnly, soc))
        assertEquals("gguf lfm3", ModalityCompatibility.acceptReason(ModalityCompatibility.TEXT, textOnly, soc))

        val phonon = rec("acme/phonon", files = listOf("flow_lm.onnx", "mimi_decoder.onnx"))
        assertEquals("phonon", ModalityCompatibility.acceptReason(ModalityCompatibility.TTS, phonon, soc))
        val phononGguf = rec("gradium/phonon-40m-en", files = listOf("model.q8.gguf", "model.safetensors"))
        assertNull(ModalityCompatibility.acceptReason(ModalityCompatibility.TTS, phononGguf, soc))

        val qnnVoice = rec("acme/tts", files = listOf("tts-sm8750.onnx", "tts-sm8750.bin"))
        assertEquals("qnn tts sm8750", ModalityCompatibility.acceptReason(ModalityCompatibility.TTS, qnnVoice, soc))
        assertNull(ModalityCompatibility.acceptReason(ModalityCompatibility.TTS, qnnVoice, "SM8550"))
    }

    @Test
    fun imageRowsMatchOnlyAChipsetPackAndAreNotQueried() {
        assertTrue(ModalityCompatibility.queries(ModalityCompatibility.TEXT_TO_IMAGE).isEmpty())
        assertTrue(ModalityCompatibility.queries(ModalityCompatibility.IMAGE_EDIT).isEmpty())

        val zip = rec("huangyu94/ZImageTurbo-QNN-SM8750", files = listOf("ZImageTurbo_A16W8_SM8750_qnn2.48.zip"))
        assertNull(ModalityCompatibility.acceptReason(ModalityCompatibility.TEXT_TO_IMAGE, zip, soc))

        val diffusion = rec(
            "acme/sd15-qnn-sm8750",
            files = listOf("bindx.json", "text_encoder.bin", "unet.bin", "vae.bin"),
        )
        assertEquals("qnn diffusion", ModalityCompatibility.acceptReason(ModalityCompatibility.TEXT_TO_IMAGE, diffusion, soc))
        assertNull(ModalityCompatibility.acceptReason(ModalityCompatibility.TEXT_TO_IMAGE, diffusion, "SM8550"))

        val inpaint = rec(
            "acme/inpaint-sm8750",
            files = listOf(
                "kind.txt",
                "text_encoder_npu/model.onnx",
                "vae_encoder_npu/model.onnx",
                "unet/model.onnx",
                "vae_decoder_npu/model.onnx",
            ),
        )
        assertEquals("inpaint", ModalityCompatibility.acceptReason(ModalityCompatibility.IMAGE_EDIT, inpaint, soc))
    }

    @Test
    fun readyRowsHaveTheTriedQueries() {
        assertEquals(2, ModalityCompatibility.queries(ModalityCompatibility.TEXT).size)
        assertEquals("text-generation", ModalityCompatibility.queries(ModalityCompatibility.TEXT)[0].pipelineTag)
        assertEquals(listOf("gguf"), ModalityCompatibility.queries(ModalityCompatibility.TEXT)[0].filters)
        assertEquals(listOf("whisper.cpp"), ModalityCompatibility.queries(ModalityCompatibility.STT)[0].filters)
        assertEquals(listOf("sherpa-onnx"), ModalityCompatibility.queries(ModalityCompatibility.STT)[1].filters)
        assertEquals("LFM3", ModalityCompatibility.queries(ModalityCompatibility.TTS)[1].search)
    }

    @Test
    fun recordReadsArchitectureAndSiblings() {
        val json = JSONObject(
            """
            {"id":"Qwen/Qwen2.5-0.5B-Instruct-GGUF","pipeline_tag":"text-generation",
             "tags":["gguf"],"gguf":{"architecture":"qwen2"},
             "siblings":[{"rfilename":"qwen2.5-0.5b-instruct-q4_k_m.gguf"}]}
            """.trimIndent(),
        )
        val record = ModalityCompatibility.recordFromJson(json)
        assertEquals("qwen2", record.architecture)
        assertEquals("gguf qwen2", ModalityCompatibility.acceptReason(ModalityCompatibility.TEXT, record, soc))
    }

    private fun rec(
        id: String,
        pipeline: String = "",
        arch: String? = null,
        files: List<String>,
    ) = HubModelRecord(repoId = id, pipelineTag = pipeline, architecture = arch, files = files)
}
