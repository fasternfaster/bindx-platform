package org.bindx.manager.ui.data

import androidx.compose.ui.graphics.Color
import org.bindx.manager.ui.model.CatalogModel

object ModelCatalog {
    val default: List<CatalogModel> = listOf(
        CatalogModel(
            id = "qwen2.5-0.5b-instruct-q4_k_m",
            name = "Qwen 2.5 0.5B Instruct",
            taskTag = "Text Generation",
            taskColor = Color(0xFFF59E0B),
            modalityCode = "TEXT_LLM",
            tier = "NANO",
            sizeText = "398 MB",
            compatibilityBadge = "Runs smoothly on any phone",
            isFeatured = true,
            description = "Alibaba's ultra-efficient 0.5B assistant. Exceptional multilingual ability, coding, reasoning, and low memory consumption.",
            downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf"
        ),
        CatalogModel(
            id = "bk-sdm-tiny-lcm",
            name = "BK-SDM-Tiny LCM (Image Gen)",
            taskTag = "Text-to-Image Generation",
            taskColor = Color(0xFFEC4899),
            modalityCode = "TEXT_TO_IMAGE",
            tier = "SMALL",
            sizeText = "320 MB",
            compatibilityBadge = "Fast 2-4 step mobile diffusion",
            isFeatured = true,
            description = "Pruned 323M parameter Stable Diffusion with LCM distillation. Generates 512x512 images directly on-device in 2-4 steps.",
            downloadUrl = "https://huggingface.co/nota-ai/bk-sdm-tiny-lcm/resolve/main/unet/diffusion_pytorch_model.safetensors"
        ),
        CatalogModel(
            id = "ggml-tiny.en",
            name = "Whisper Tiny STT",
            taskTag = "Automatic Speech Recognition",
            taskColor = Color(0xFF3B82F6),
            modalityCode = "STT",
            tier = "NANO",
            sizeText = "75 MB",
            compatibilityBadge = "Instant on-device transcription",
            isFeatured = true,
            description = "Ultra-fast, private speech-to-text with zero cloud access. Transcribes voice notes near real-time.",
            downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.en.bin"
        ),
        CatalogModel(
            id = "piper-en-us-lessac",
            name = "Piper Voice en_US (TTS)",
            taskTag = "Text-to-Speech",
            taskColor = Color(0xFF10B981),
            modalityCode = "TTS",
            tier = "NANO",
            sizeText = "35 MB",
            compatibilityBadge = "Ultra-fast neural speech synthesis",
            isFeatured = true,
            description = "Natural sounding on-device neural voice. Reads responses out loud with zero internet connection.",
            downloadUrl = "https://huggingface.co/rhasspy/piper-voices/resolve/main/en/en_US/lessac/medium/en_US-lessac-medium.onnx"
        ),
        CatalogModel(
            id = "smollm2-360m-instruct",
            name = "SmolLM2 360M",
            taskTag = "Text Generation",
            taskColor = Color(0xFFF59E0B),
            modalityCode = "TEXT_LLM",
            tier = "NANO",
            sizeText = "258 MB",
            compatibilityBadge = "Runs smoothly on any phone",
            isFeatured = false,
            description = "Ultra-compact language model. Instant response, extremely low battery usage. Best for quick grammar fixes and short notes.",
            downloadUrl = "https://huggingface.co/matheusUema/SmolLM2-360M-Instruct-Q4_K_M-GGUF/resolve/main/smollm2-360m-instruct-q4_k_m.gguf"
        ),
        CatalogModel(
            id = "llama-3.2-1b-instruct",
            name = "Llama 3.2 1B",
            taskTag = "Text Generation",
            taskColor = Color(0xFFF59E0B),
            modalityCode = "TEXT_LLM",
            tier = "SMALL",
            sizeText = "770 MB",
            compatibilityBadge = "Recommended for everyday phones",
            isFeatured = false,
            description = "Meta's lightweight on-device assistant. Great for natural conversations and task planning.",
            downloadUrl = "https://huggingface.co/bartowski/Llama-3.2-1B-Instruct-GGUF/resolve/main/Llama-3.2-1B-Instruct-Q4_K_M.gguf"
        ),
        CatalogModel(
            id = "qwen2.5-1.5b-instruct",
            name = "Qwen2.5 1.5B",
            taskTag = "Text Generation",
            taskColor = Color(0xFFF59E0B),
            modalityCode = "TEXT_LLM",
            tier = "SMALL",
            sizeText = "1.04 GB",
            compatibilityBadge = "Recommended for everyday phones",
            isFeatured = false,
            description = "Balanced intelligent model with excellent reasoning, coding, and summarization abilities.",
            downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf"
        ),
        CatalogModel(
            id = "whisper-small-stt",
            name = "Whisper Small STT",
            taskTag = "Automatic Speech Recognition",
            taskColor = Color(0xFF3B82F6),
            modalityCode = "STT",
            tier = "SMALL",
            sizeText = "465 MB",
            compatibilityBadge = "Fast transcription on modern chips",
            isFeatured = false,
            description = "Transcribes meetings and voice notes into written text with zero internet access.",
            downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small.bin"
        )
    )
}
