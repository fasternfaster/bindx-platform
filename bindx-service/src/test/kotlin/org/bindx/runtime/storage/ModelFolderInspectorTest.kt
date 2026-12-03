package org.bindx.runtime.storage

import org.bindx.core.Modality
import org.bindx.runtime.ui.models.formatBytesCompact
import org.bindx.runtime.ui.models.formatContextCompact
import org.bindx.runtime.ui.models.humanizeEngineName
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelFolderInspectorTest {
    @Test
    fun `standalone gguf in shared root folder ignores unrelated files`() {
        val summary = ModelFolderInspector.classifyFolder(
            modelFileName = "gemma-4-E2B.gguf",
            modelSizeBytes = 1_500_000_000L,
            modality = Modality.VISION,
            hasSidecar = true,
            isSidecarRequired = false,
            pairedProjectorFileName = "mmproj-gemma-4-E2B.gguf",
            pairedProjectorSizeBytes = 320_000_000L,
            projectorInfo = WeightFileInspector.GgufInfo(
                modality = null,
                architecture = "clip",
                projectorType = "mlp",
                embeddingLength = 2048,
                projectionDim = 2048,
                hasAudioEncoder = true,
                hasVisionEncoder = true,
            ),
            pairedDraftFileName = null,
            pairedDraftSizeBytes = null,
            folderDisplayPath = "Internal Storage/LLM Models",
            isDedicatedFolder = false,
            folderFiles = listOf(
                FolderFileEntry("gemma-4-E2B.gguf", 1_500_000_000L),
                FolderFileEntry("mmproj-gemma-4-E2B.gguf", 320_000_000L),
                FolderFileEntry("gemma-4-E2B.json", 512L),
                FolderFileEntry("unrelated-other-model.gguf", 2_000_000_000L),
                FolderFileEntry("config.json", 200L),
            ),
            manifestJson = null,
            voiceCount = 0,
            voicesDirName = null,
            socModel = "SM8750",
        )

        assertFalse(summary.isDedicatedFolder)
        assertEquals(listOf("gemma-4-E2B.gguf", "mmproj-gemma-4-E2B.gguf", "gemma-4-E2B.json"), summary.assets.map { it.fileName })
        assertTrue(summary.otherFiles.isEmpty())
        val projector = summary.assets.first { it.category == AssetCategory.PROJECTOR }
        assertEquals(AssetLoadStatus.LOADED, projector.status)
        assertEquals("mlp", projector.detail)
        assertEquals(listOf(Modality.VISION, Modality.STT), projector.capabilityTags)
    }

    @Test
    fun `dedicated multimodal gguf folder classifies manifest projector draft configs and otherFiles`() {
        val manifest = JSONObject(
            """
            {
              "manifest_version": 1,
              "engine": "LLAMA_CPP",
              "entry_points": {
                "weights": "gemma-4-E4B.gguf",
                "mmproj": "mmproj-gemma-4.gguf",
                "draft": "mtp-gemma-4.gguf"
              }
            }
            """.trimIndent(),
        )
        val summary = ModelFolderInspector.classifyFolder(
            modelFileName = "gemma-4-E4B.gguf",
            modelSizeBytes = 2_800_000_000L,
            modality = Modality.VISION,
            hasSidecar = true,
            isSidecarRequired = false,
            pairedProjectorFileName = "mmproj-gemma-4.gguf",
            pairedProjectorSizeBytes = 400_000_000L,
            projectorInfo = WeightFileInspector.GgufInfo(
                modality = null,
                architecture = "clip",
                projectorType = "gemma4a",
                embeddingLength = 2560,
                projectionDim = 2560,
                hasAudioEncoder = true,
                hasVisionEncoder = true,
            ),
            pairedDraftFileName = "mtp-gemma-4.gguf",
            pairedDraftSizeBytes = 120_000_000L,
            folderDisplayPath = "Internal Storage/LLM Models/gemma-4-E4B",
            isDedicatedFolder = true,
            folderFiles = listOf(
                FolderFileEntry("gemma-4-E4B.gguf", 2_800_000_000L),
                FolderFileEntry("mmproj-gemma-4.gguf", 400_000_000L),
                FolderFileEntry("mtp-gemma-4.gguf", 120_000_000L),
                FolderFileEntry("bindx.json", 420L),
                FolderFileEntry("tokenizer.json", 4_500_000L),
                FolderFileEntry("config.json", 1_200L),
                FolderFileEntry("README.md", 3_000L),
            ),
            manifestJson = manifest,
            voiceCount = 0,
            voicesDirName = null,
            socModel = "SM8750",
        )

        assertTrue(summary.isDedicatedFolder)
        assertEquals("LLAMA_CPP", summary.manifestEngine)
        assertEquals(listOf("README.md"), summary.otherFiles)
        assertEquals(AssetLoadStatus.LOADED, summary.assets.first { it.category == AssetCategory.WEIGHTS }.status)
        assertEquals(AssetLoadStatus.LOADED, summary.assets.first { it.category == AssetCategory.DRAFT }.status)
        assertEquals(AssetLoadStatus.LOADED, summary.assets.first { it.fileName == "tokenizer.json" }.status)
        assertEquals(AssetLoadStatus.AVAILABLE, summary.assets.first { it.fileName == "config.json" }.status)
    }

    @Test
    fun `lfm3 omni pack marks matching soc graph loaded and other soc graph unused`() {
        val manifest = JSONObject(
            """
            {
              "manifest_version": 1,
              "engine": "LLAMA_CPP",
              "entry_points": {
                "weights": "lfm3-omni.gguf",
                "mmproj": "mmproj-lfm3.gguf",
                "tts_sm8750": "tts-sm8750.onnx",
                "tts_sm8750_context": "tts-sm8750.bin",
                "tts_sm8650": "tts-sm8650.onnx"
              }
            }
            """.trimIndent(),
        )
        val summary = ModelFolderInspector.classifyFolder(
            modelFileName = "lfm3-omni.gguf",
            modelSizeBytes = 1_200_000_000L,
            modality = Modality.VISION,
            hasSidecar = true,
            isSidecarRequired = false,
            pairedProjectorFileName = "mmproj-lfm3.gguf",
            pairedProjectorSizeBytes = 250_000_000L,
            projectorInfo = null,
            pairedDraftFileName = null,
            pairedDraftSizeBytes = null,
            folderDisplayPath = "Internal Storage/LLM Models/lfm3-omni",
            isDedicatedFolder = true,
            folderFiles = listOf(
                FolderFileEntry("lfm3-omni.gguf", 1_200_000_000L),
                FolderFileEntry("mmproj-lfm3.gguf", 250_000_000L),
                FolderFileEntry("bindx.json", 500L),
                FolderFileEntry("tts-sm8750.onnx", 15_000L),
                FolderFileEntry("tts-sm8750.bin", 45_000_000L),
                FolderFileEntry("tts-sm8650.onnx", 15_000L),
            ),
            manifestJson = manifest,
            voiceCount = 0,
            voicesDirName = null,
            socModel = "SM8750",
        )

        val sm8750Onnx = summary.assets.first { it.fileName == "tts-sm8750.onnx" }
        val sm8750Bin = summary.assets.first { it.fileName == "tts-sm8750.bin" }
        val sm8650Onnx = summary.assets.first { it.fileName == "tts-sm8650.onnx" }
        assertEquals(AssetLoadStatus.LOADED, sm8750Onnx.status)
        assertEquals(listOf(Modality.TTS), sm8750Onnx.capabilityTags)
        assertEquals(AssetLoadStatus.LOADED, sm8750Bin.status)
        assertEquals(listOf(Modality.TTS), sm8750Bin.capabilityTags)
        assertEquals(AssetLoadStatus.UNUSED, sm8650Onnx.status)
        assertEquals(listOf(Modality.TTS), sm8650Onnx.capabilityTags)
    }

    @Test
    fun `piper onnx tts reports loaded voice config or missing required config`() {
        val present = ModelFolderInspector.classifyFolder(
            modelFileName = "en_US-lessac-medium.onnx",
            modelSizeBytes = 63_000_000L,
            modality = Modality.TTS,
            hasSidecar = true,
            isSidecarRequired = false,
            pairedProjectorFileName = null,
            pairedProjectorSizeBytes = null,
            projectorInfo = null,
            pairedDraftFileName = null,
            pairedDraftSizeBytes = null,
            folderDisplayPath = "Internal Storage/LLM Models",
            isDedicatedFolder = false,
            folderFiles = listOf(
                FolderFileEntry("en_US-lessac-medium.onnx", 63_000_000L),
                FolderFileEntry("en_US-lessac-medium.onnx.json", 4_800L),
            ),
            manifestJson = null,
            voiceCount = 0,
            voicesDirName = null,
            socModel = "SM8750",
        )
        val presentSidecar = present.assets.firstOrNull { it.category == AssetCategory.SIDECAR }
        assertNotNull(presentSidecar)
        assertEquals("Voice Config", presentSidecar!!.roleLabel)
        assertEquals(AssetLoadStatus.LOADED, presentSidecar.status)

        val missing = ModelFolderInspector.classifyFolder(
            modelFileName = "en_US-lessac-medium.onnx",
            modelSizeBytes = 63_000_000L,
            modality = Modality.TTS,
            hasSidecar = false,
            isSidecarRequired = true,
            pairedProjectorFileName = null,
            pairedProjectorSizeBytes = null,
            projectorInfo = null,
            pairedDraftFileName = null,
            pairedDraftSizeBytes = null,
            folderDisplayPath = "Internal Storage/LLM Models",
            isDedicatedFolder = false,
            folderFiles = listOf(
                FolderFileEntry("en_US-lessac-medium.onnx", 63_000_000L),
            ),
            manifestJson = null,
            voiceCount = 0,
            voicesDirName = null,
            socModel = "SM8750",
        )
        val missingSidecar = missing.assets.firstOrNull { it.category == AssetCategory.SIDECAR }
        assertNotNull(missingSidecar)
        assertEquals("en_US-lessac-medium.onnx.json", missingSidecar!!.fileName)
        assertEquals(AssetLoadStatus.MISSING, missingSidecar.status)
    }

    @Test
    fun `voice pack summarizes into single VOICES item`() {
        val summary = ModelFolderInspector.classifyFolder(
            modelFileName = null,
            modelSizeBytes = 300_000_000L,
            modality = Modality.TTS,
            hasSidecar = true,
            isSidecarRequired = false,
            pairedProjectorFileName = null,
            pairedProjectorSizeBytes = null,
            projectorInfo = null,
            pairedDraftFileName = null,
            pairedDraftSizeBytes = null,
            folderDisplayPath = "Internal Storage/LLM Models/kokoro",
            isDedicatedFolder = true,
            folderFiles = listOf(
                FolderFileEntry("bindx.json", 400L),
            ),
            manifestJson = JSONObject("""{"manifest_version": 1, "engine": "PHONON_ONNX"}"""),
            voiceCount = 24,
            voicesDirName = "voices",
            socModel = "SM8750",
        )

        val voices = summary.assets.firstOrNull { it.category == AssetCategory.VOICES }
        assertNotNull(voices)
        assertEquals("24 voices", voices!!.fileName)
        assertEquals("voices/", voices.detail)
        assertEquals(AssetLoadStatus.LOADED, voices.status)
        assertEquals(listOf(Modality.TTS), voices.capabilityTags)
    }

    @Test
    fun `phonon default_voice resolves from nested path and is optional when voice pack exists`() {
        val manifest = JSONObject(
            """
            {
              "manifest_version": 1,
              "engine": "PHONON_ONNX",
              "voices_dir": "voices",
              "entry_points": {
                "flow_lm": "flow_lm.onnx",
                "mimi_decoder": "mimi_decoder.onnx",
                "tokenizer": "tokenizer.json",
                "default_voice": "voices/default-voice.safetensors"
              }
            }
            """.trimIndent(),
        )
        val present = ModelFolderInspector.classifyFolder(
            modelFileName = null,
            modelSizeBytes = 250_000_000L,
            modality = Modality.TTS,
            hasSidecar = true,
            isSidecarRequired = false,
            pairedProjectorFileName = null,
            pairedProjectorSizeBytes = null,
            projectorInfo = null,
            pairedDraftFileName = null,
            pairedDraftSizeBytes = null,
            folderDisplayPath = "Internal Storage/LLM Models/phonon",
            isDedicatedFolder = true,
            folderFiles = listOf(
                FolderFileEntry("bindx.json", 400L),
                FolderFileEntry("flow_lm.onnx", 150_000_000L),
                FolderFileEntry("mimi_decoder.onnx", 80_000_000L),
                FolderFileEntry("tokenizer.json", 500_000L),
                FolderFileEntry("voices/default-voice.safetensors", 256_000L),
            ),
            manifestJson = manifest,
            voiceCount = 8,
            voicesDirName = "voices",
            socModel = "SM8750",
        )

        val defaultVoice = present.assets.firstOrNull { it.roleLabel == "Default Voice" }
        assertNotNull(defaultVoice)
        assertEquals(AssetCategory.VOICES, defaultVoice!!.category)
        assertEquals(AssetLoadStatus.LOADED, defaultVoice.status)
        assertEquals(listOf(Modality.TTS), defaultVoice.capabilityTags)
        assertTrue(present.otherFiles.isEmpty())

        val absentWithVoices = ModelFolderInspector.classifyFolder(
            modelFileName = null,
            modelSizeBytes = 250_000_000L,
            modality = Modality.TTS,
            hasSidecar = true,
            isSidecarRequired = false,
            pairedProjectorFileName = null,
            pairedProjectorSizeBytes = null,
            projectorInfo = null,
            pairedDraftFileName = null,
            pairedDraftSizeBytes = null,
            folderDisplayPath = "Internal Storage/LLM Models/phonon",
            isDedicatedFolder = true,
            folderFiles = listOf(
                FolderFileEntry("bindx.json", 400L),
                FolderFileEntry("flow_lm.onnx", 150_000_000L),
                FolderFileEntry("mimi_decoder.onnx", 80_000_000L),
                FolderFileEntry("tokenizer.json", 500_000L),
            ),
            manifestJson = manifest,
            voiceCount = 8,
            voicesDirName = "voices",
            socModel = "SM8750",
        )
        assertTrue(absentWithVoices.assets.none { it.status == AssetLoadStatus.MISSING })
    }

    @Test
    fun `formatting helpers handle edge cases`() {
        assertEquals("Phonon ONNX", humanizeEngineName("PHONON_ONNX"))
        assertEquals("llama.cpp", humanizeEngineName("LLAMA_CPP"))

        assertEquals("0 B", formatBytesCompact(0L))
        assertEquals("512 B", formatBytesCompact(512L))
        assertEquals("10 KB", formatBytesCompact(10 * 1024L))
        assertEquals("64 MB", formatBytesCompact(64L * 1024L * 1024L))
        assertEquals("1.50 GB", formatBytesCompact((1.5 * 1024 * 1024 * 1024).toLong()))

        assertEquals("—", formatContextCompact(0))
        assertEquals("—", formatContextCompact(-1))
        assertEquals("512", formatContextCompact(512))
        assertEquals("4K", formatContextCompact(4096))
        assertEquals("32K", formatContextCompact(32768))
        assertEquals("2,500", formatContextCompact(2500))
    }
}
