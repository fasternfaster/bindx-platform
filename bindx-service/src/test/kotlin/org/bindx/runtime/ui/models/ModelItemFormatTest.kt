package org.bindx.runtime.ui.models

import org.bindx.runtime.R
import org.bindx.runtime.engine.OptimizationReport
import org.bindx.runtime.engine.OptimizationTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelItemFormatTest {
    @Test
    fun `detectModelFormat resolves known extensions correctly`() {
        assertEquals("GGUF", detectModelFormat("file:///storage/models/llama-3.2-1b.gguf"))
        assertEquals("LiteRT", detectModelFormat("file:///storage/models/gemma.litertlm"))
        assertEquals("LiteRT", detectModelFormat("file:///storage/models/mobilenet.tflite"))
        assertEquals("ONNX", detectModelFormat("file:///storage/models/model.onnx"))
        assertEquals("GGML", detectModelFormat("file:///storage/models/whisper-tiny.bin"))
        assertEquals("Safetensors", detectModelFormat("file:///storage/models/model.safetensors"))
        assertEquals("QNN", detectModelFormat("file:///storage/models/model.serialized.bin"))
        assertEquals("BIN", detectModelFormat("file:///storage/models/weights.bin"))
    }

    @Test
    fun `detectModelFormat treats Sherpa pack directories as ONNX`() {
        assertEquals(
            "ONNX",
            detectModelFormat(
                "file:///storage/models/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17-mobile",
                "STT",
            ),
        )
        assertEquals(
            "ONNX",
            detectModelFormat(
                "content://com.android.externalstorage.documents/tree/primary%3AModels/document/primary%3AModels%2Fsherpa-pack",
            ),
        )
        // Whisper batch .bin stays GGML
        assertEquals("GGML", detectModelFormat("file:///storage/models/whisper-tiny.bin", "STT"))
        // Header-detected Whisper (no "whisper" in the name, SAF-encoded URI) is still GGML (AST-02.2.5)
        assertEquals("GGML", detectModelFormat("content://x/document/primary%3AModels%2Fggml-tiny.en-q5_1.bin", "STT"))
    }

    @Test
    fun `detectModelFormat treats image diffusion and inpaint directories as QNN`() {
        assertEquals(
            "QNN",
            detectModelFormat(
                "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FLLM%20Models/document",
                "IMAGE_EDIT",
            ),
        )
        assertEquals(
            "QNN",
            detectModelFormat(
                "file:///storage/models/realvis51-inpaint-npu-8elite",
                "IMAGE_EDIT",
            ),
        )
        assertEquals(
            "QNN",
            detectModelFormat(
                "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FLLM%20Models/document",
                "TEXT_TO_IMAGE",
            ),
        )
    }

    @Test
    fun `detectModelFormat does not expose raw folder paths or URL schemes`() {
        val format = detectModelFormat("content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FLLM%20Models/document")
        assertEquals("BIN", format)
    }

    @Test
    fun `mapFormatToIcon maps formats to vector drawables`() {
        assertEquals(R.drawable.ic_fmt_gguf, mapFormatToIcon("GGUF"))
        assertEquals(R.drawable.ic_fmt_litert, mapFormatToIcon("LiteRT"))
        assertEquals(R.drawable.ic_fmt_litert, mapFormatToIcon("TFLITE"))
        assertEquals(R.drawable.ic_fmt_onnx, mapFormatToIcon("ONNX"))
        assertEquals(R.drawable.ic_fmt_safetensors, mapFormatToIcon("Safetensors"))
        assertEquals(R.drawable.ic_fmt_bin, mapFormatToIcon("BIN"))
        assertEquals(R.drawable.ic_fmt_bin, mapFormatToIcon("UNKNOWN"))
    }

    @Test
    fun `formatCompactHardwareTarget formats tiers and colors correctly`() {
        val fullyAccGpu =
            OptimizationReport(
                tier = OptimizationTier.FULLY_ACCELERATED,
                badge = "GPU Accelerated",
                userMessage = "Evaluated GPU",
                isNpuCapable = false,
                hasSidecar = true,
            )
        val (gpuBadge, _) = formatCompactHardwareTarget(fullyAccGpu)
        assertEquals("🟢 GPU", gpuBadge)

        val fullyAccNpu =
            OptimizationReport(
                tier = OptimizationTier.FULLY_ACCELERATED,
                badge = "NPU Accelerated",
                userMessage = "Evaluated NPU",
                isNpuCapable = true,
                hasSidecar = true,
            )
        val (npuBadge, _) = formatCompactHardwareTarget(fullyAccNpu)
        assertEquals("🟢 NPU", npuBadge)

        val fallback =
            OptimizationReport(
                tier = OptimizationTier.SUB_OPTIMAL_FALLBACK,
                badge = "CPU Fallback",
                userMessage = "Evaluated CPU",
                isNpuCapable = true,
                hasSidecar = false,
            )
        val (cpuBadge, _) = formatCompactHardwareTarget(fallback)
        assertEquals("🟡 CPU", cpuBadge)

        val native =
            OptimizationReport(
                tier = OptimizationTier.PLATFORM_NATIVE,
                badge = "Platform Native",
                userMessage = "Evaluated Native",
                isNpuCapable = false,
                hasSidecar = true,
            )
        val (nativeBadge, _) = formatCompactHardwareTarget(native)
        assertEquals("🟢 CPU", nativeBadge)
    }

    @Test
    fun `resolveTierLevel correctly maps tiers to 1-4 bar levels`() {
        assertEquals(1, resolveTierLevel("nano"))
        assertEquals(1, resolveTierLevel("tiny"))
        assertEquals(1, resolveTierLevel("micro"))
        assertEquals(2, resolveTierLevel("small"))
        assertEquals(3, resolveTierLevel("medium"))
        assertEquals(4, resolveTierLevel("large"))
        assertEquals(4, resolveTierLevel("xlarge"))
        assertEquals(4, resolveTierLevel("flagship"))
        assertEquals(2, resolveTierLevel("unknown"))
    }

    @Test
    fun `HardwareAssetMatrix evaluate respects activeBackend GPU for LiteRT model`() {
        val optReportGpu =
            org.bindx.runtime.engine.HardwareAssetMatrix.evaluate(
                modelUriOrPath = "file:///storage/models/gemma.litertlm",
                hasSidecar = true,
                socModel = "SM8650",
                activeBackend = "GPU",
            )
        val (gpuBadge, _) = formatCompactHardwareTarget(optReportGpu)
        assertEquals("🟢 GPU", gpuBadge)

        val optReportCpuFallback =
            org.bindx.runtime.engine.HardwareAssetMatrix.evaluate(
                modelUriOrPath = "file:///storage/models/gemma.litertlm",
                hasSidecar = true,
                socModel = "SM8650",
                activeBackend = "CPU",
                preference = org.bindx.runtime.engine.AccelerationPreference.PREFER_GPU,
            )
        val (cpuFallbackBadge, _) = formatCompactHardwareTarget(optReportCpuFallback)
        assertEquals("🟡 CPU", cpuFallbackBadge)

        val optReportCpuChosen =
            org.bindx.runtime.engine.HardwareAssetMatrix.evaluate(
                modelUriOrPath = "file:///storage/models/gemma.litertlm",
                hasSidecar = true,
                socModel = "SM8650",
                activeBackend = "CPU",
                preference = org.bindx.runtime.engine.AccelerationPreference.CPU_ONLY,
            )
        val (cpuChosenBadge, _) = formatCompactHardwareTarget(optReportCpuChosen)
        assertEquals("🟢 CPU", cpuChosenBadge)
        assertEquals(org.bindx.runtime.engine.OptimizationTier.PLATFORM_NATIVE, optReportCpuChosen.tier)
    }

    @Test
    fun `formatCompactHardwareTarget shows NPU never CPU for TEXT_TO_IMAGE`() {
        // IMG-01.2.2.1: SD 1.5 after cache clear / before first run.
        for (soc in listOf("SM8750", "TENSOR_G4")) {
            val report =
                org.bindx.runtime.engine.HardwareAssetMatrix.evaluate(
                    modelUriOrPath = "file:///storage/models/stable-diffusion-v1-5",
                    hasSidecar = true,
                    socModel = soc,
                    modality = "TEXT_TO_IMAGE",
                )
            val (chip, _) = formatCompactHardwareTarget(report)
            assertEquals("🟢 NPU", chip)
        }

        val npuOnly =
            OptimizationReport(
                tier = OptimizationTier.FULLY_ACCELERATED,
                badge = org.bindx.runtime.engine.HardwareAssetMatrix.NPU_ONLY_IMAGE_BADGE,
                userMessage = org.bindx.runtime.engine.HardwareAssetMatrix.NPU_ONLY_IMAGE_MESSAGE,
                isNpuCapable = true,
                hasSidecar = true,
            )
        val (npuOnlyChip, _) = formatCompactHardwareTarget(npuOnly)
        assertEquals("🟢 NPU", npuOnlyChip)
    }

    @Test
    fun `detectModelFormat resolves Web API URI to API format`() {
        assertEquals("API", detectModelFormat("webapi://endpoint-1/gpt-4o"))
    }

    @Test
    fun `resolveCloudBadge displays Red color and cross for inaccessible or unconfigured models`() {
        // Inaccessible when isAvailable is false
        val (badge1, color1) = resolveCloudBadge(isAvailable = false, classificationError = null)
        assertEquals("☁️❌ API", badge1)
        assertEquals(androidx.compose.ui.graphics.Color(0xFFFF5252), color1)

        // Inaccessible when classificationError is present
        val (badge2, color2) = resolveCloudBadge(isAvailable = true, classificationError = "API key not configured")
        assertEquals("☁️❌ API", badge2)
        assertEquals(androidx.compose.ui.graphics.Color(0xFFFF5252), color2)

        // Accessible when isAvailable is true and no error
        val (badge3, color3) = resolveCloudBadge(isAvailable = true, classificationError = null)
        assertEquals("☁️ API", badge3)
        assertEquals(androidx.compose.ui.graphics.Color(0xFF80D8FF), color3)
    }
}
