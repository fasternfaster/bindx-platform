package org.bindx.manager.ui.components.playground

import android.os.ParcelFileDescriptor
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.Locale
import kotlin.math.round
import kotlinx.coroutines.flow.catch
import org.bindx.core.GeneratedImage
import org.bindx.core.ImageGenerationParams

enum class ImageDimensionPreset(val label: String, val width: Int, val height: Int) {
    SQUARE_512("512 × 512", 512, 512),
    PORTRAIT_512_768("512 × 768", 512, 768),
    LANDSCAPE_768_512("768 × 512", 768, 512),
    SQUARE_768("768 × 768", 768, 768),
    SQUARE_1024("1024 × 1024", 1024, 1024),
}

object ImagePlaygroundDefaults {
    const val STEPS_MIN = 1
    const val STEPS_MAX = 100
    const val DEFAULT_STEPS = 15
    const val LCM_STEPS = 4
    const val SINGLE_STEP = 1

    const val CFG_MIN = 1.0f
    const val CFG_MAX = 15.0f
    const val DEFAULT_CFG = 7.5f
    const val DISTILLED_CFG = 1.0f

    const val DEFAULT_SEED = -1L
    const val DEFAULT_NEGATIVE_PROMPT = "blurry, low quality, distorted, bad anatomy"

    val SAMPLE_PROMPTS = listOf(
        "A serene Japanese mountain shrine at sunset, cherry blossoms drifting in golden hour light, cinematic composition, 8k",
        "Cyberpunk neon street alley in rainy Tokyo at night, reflective puddles, volumetric fog, detailed architecture",
        "Close-up portrait of an astronaut helmet reflecting a vibrant spiral galaxy, photorealistic, studio lighting",
        "Cozy isometric medieval alchemist workshop with glowing potions, warm candlelight, intricate wooden shelves, digital art",
        "Minimalist Scandinavian cabin beside a crystal clear alpine lake, morning mist, pine forest, architectural photography",
    )

    fun isSingleStepModel(modelId: String, displayName: String = ""): Boolean {
        val lower = "${modelId.lowercase(Locale.US)} ${displayName.lowercase(Locale.US)}"
        return lower.contains("sdxs") || lower.contains("turbo")
    }

    fun isLcmModel(modelId: String, displayName: String = ""): Boolean = "${modelId.lowercase(Locale.US)} ${displayName.lowercase(Locale.US)}".contains("lcm")

    fun defaultStepsForModel(modelId: String, displayName: String = ""): Int = when {
        isSingleStepModel(modelId, displayName) -> SINGLE_STEP
        isLcmModel(modelId, displayName) -> LCM_STEPS
        else -> DEFAULT_STEPS
    }

    fun defaultCfgForModel(modelId: String, displayName: String = ""): Float = when {
        isSingleStepModel(modelId, displayName) || isLcmModel(modelId, displayName) -> DISTILLED_CFG
        else -> DEFAULT_CFG
    }

    fun coerceSteps(steps: Int): Int = steps.coerceIn(STEPS_MIN, STEPS_MAX)

    fun coerceCfg(cfg: Float): Float = (round(cfg * 10f) / 10f).coerceIn(CFG_MIN, CFG_MAX)

    fun buildRequestParams(
        steps: Int,
        cfgScale: Float,
        seed: Long,
        negativePrompt: String,
        inspectAllSteps: Boolean = false,
    ): ImageGenerationParams = ImageGenerationParams(
        steps = coerceSteps(steps),
        cfgScale = coerceCfg(cfgScale),
        seed = if (seed > 0L) seed else -1L,
        negativePrompt = negativePrompt.trim().ifBlank { null },
        inspectAllSteps = inspectAllSteps,
        seedRandom = seed <= 0L,
    )

    fun formatSpecsLine(
        width: Int,
        height: Int,
        byteSize: Long,
        durationMs: Long,
        mimeType: String = GeneratedImage.MIME_PNG,
    ): String {
        val format = if (mimeType.contains("jpeg", ignoreCase = true) || mimeType.contains("jpg", ignoreCase = true)) "JPEG" else "PNG"
        val kb = (byteSize / 1024L).coerceAtLeast(1L)
        return if (durationMs > 0L) {
            String.format(Locale.US, "⏱️ %.1fs • %d×%d %s • %d KB", durationMs / 1000.0, width, height, format, kb)
        } else {
            String.format(Locale.US, "%d×%d %s • %d KB", width, height, format, kb)
        }
    }

    fun formatAppliedDetails(
        applied: ImageGenerationParams?,
        width: Int,
        height: Int,
        fallbackSteps: Int,
        fallbackCfg: Float,
        fallbackSeed: Long,
        fallbackNegative: String,
    ): List<String> = buildList {
        val steps = applied?.steps?.takeIf { it > 0 } ?: fallbackSteps
        val cfg = applied?.cfgScale?.takeIf { it > 0f } ?: fallbackCfg
        val seed = applied?.seed?.takeIf { it != 0L } ?: fallbackSeed
        val isRandom = applied?.seedRandom ?: (fallbackSeed <= 0L)
        val neg = applied?.negativePrompt ?: fallbackNegative.ifBlank { null }

        add("Steps: $steps")
        add(String.format(Locale.US, "CFG Scale: %.1f", cfg))
        add(
            if (seed <= 0L) {
                "Seed: Random (-1)"
            } else if (isRandom) {
                "Seed: $seed (random)"
            } else {
                "Seed: $seed"
            },
        )
        add("Dimensions: $width × $height")
        add("Negative Prompt: ${neg?.ifBlank { "(none)" } ?: "(none)"}")
        if (applied?.inspectAllSteps == true) {
            add("Inspect All Steps: ON")
        }
    }

    fun importGeneratedImageBytes(image: GeneratedImage): ByteArray? {
        val fd = image.imageFd
        return try {
            val input: InputStream? = when {
                fd != null -> ParcelFileDescriptor.AutoCloseInputStream(fd)
                image.filePath.isNotBlank() && File(image.filePath).canRead() -> FileInputStream(image.filePath)
                else -> null
            }
            input?.use { it.readBytes() }?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        } finally {
            try {
                fd?.close()
            } catch (_: Exception) {}
        }
    }
}
