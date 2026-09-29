package org.bindx.runtime.ui.models

import android.net.Uri
import java.net.URLDecoder
import org.bindx.core.Modality

/** Text / vision presets — Edge Gallery–class 512…32768; never hard-cap at weak sidecar 2048. */
private val TEXT_VISION_CONTEXT_PRESETS = listOf(512, 1024, 2048, 4096, 8192, 16384, 32768)

/** TTS / STT presets — chunked audio does not need huge context. */
private val AUDIO_CONTEXT_PRESETS = listOf(512, 1024, 2048)

/** Device-aware default CPU threads: half of cores, clamped to [2, 8]. */
fun defaultCpuThreads(): Int {
    val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
    return (cores / 2).coerceIn(2, 8)
}

/**
 * Modality-aware context slider presets.
 *
 * Sidecar `context_window` / `context_length` / `n_ctx` often defaults to 2048 when
 * missing — that must NOT become a hard max for TEXT_LLM / VISION. Those modalities
 * always expose 512…32768 (higher when metadata says so). TTS/STT stay on small presets.
 * Recommended remains sidecar value when present, else 4096 for LLM/VISION.
 *
 * @return steps for the slider and a recommended value (nearest preset).
 */
internal fun contextPresetsForModality(
    modality: String,
    metadataCtx: Int,
    hasSidecar: Boolean,
): Pair<List<Int>, Int> {
    val mod = modality.trim().uppercase()
    val isAudio = mod == Modality.TTS || mod == Modality.STT
    val isImage = mod == Modality.TEXT_TO_IMAGE
    val base =
        when {
            isAudio -> AUDIO_CONTEXT_PRESETS
            isImage -> listOf(77, 256, 512, 1024)
            else -> TEXT_VISION_CONTEXT_PRESETS // TEXT_LLM, VISION, unclassified → text presets
        }

    // Ceiling: always reach 32K for text/vision; honor higher metadata when present.
    val ceiling =
        when {
            isAudio -> maxOf(2048, metadataCtx.coerceAtLeast(0))
            isImage -> maxOf(1024, metadataCtx.coerceAtLeast(0))
            else -> maxOf(32768, metadataCtx.coerceAtLeast(0))
        }

    val steps = base.filter { it <= ceiling }.toMutableList()
    if (metadataCtx > 0 && metadataCtx !in steps && metadataCtx <= ceiling * 2) {
        // Include an exact metadata tick when it is a real (non-default-looking) value
        // or already above the weak 2048 filler.
        if (metadataCtx != 2048 || hasSidecar) {
            steps.add(metadataCtx)
            steps.sort()
        }
    }
    if (steps.isEmpty()) steps.add(ceiling.coerceAtLeast(512))

    val recommended =
        when {
            isAudio -> {
                // Prefer sidecar when it looks like a real audio ctx; else 512
                if (hasSidecar && metadataCtx in 256..2048) {
                    steps.minByOrNull { kotlin.math.abs(it - metadataCtx) } ?: 512
                } else {
                    steps.minByOrNull { kotlin.math.abs(it - 512) } ?: 512
                }
            }

            isImage -> {
                if (hasSidecar && metadataCtx > 0) {
                    steps.minByOrNull { kotlin.math.abs(it - metadataCtx) } ?: steps.first()
                } else {
                    steps.first()
                }
            }

            // TEXT_LLM / VISION: sidecar value if present (>0), else recommend 4096
            hasSidecar && metadataCtx > 0 -> {
                steps.minByOrNull { kotlin.math.abs(it - metadataCtx) } ?: steps.first()
            }

            else -> {
                steps.minByOrNull { kotlin.math.abs(it - 4096) } ?: 4096
            }
        }
    return steps to recommended
}

/** @deprecated Use [contextPresetsForModality]; kept for any call-site compatibility. */
private fun contextStepsForModel(modelMax: Int): List<Int> {
    val (steps, _) = contextPresetsForModality(Modality.TEXT_LLM, modelMax, hasSidecar = true)
    return steps
}

internal fun formatContextLabel(tokens: Int): String = when {
    tokens >= 1024 && tokens % 1024 == 0 -> "${tokens / 1024}K"
    tokens >= 1000 -> "${tokens / 1000}K"
    else -> tokens.toString()
}

internal fun expectedSidecarFileNames(fileUriString: String): List<String> {
    val raw =
        try {
            Uri.parse(fileUriString).lastPathSegment?.substringAfterLast(':')
                ?: fileUriString.substringAfterLast('/')
        } catch (_: Exception) {
            fileUriString.substringAfterLast('/')
        }.substringAfterLast('%').let {
            // Decode common %2F / encoded segments lightly
            try {
                URLDecoder.decode(it, Charsets.UTF_8.name())
            } catch (_: Exception) {
                it
            }
        }
    val name = raw.substringAfterLast('/')
    if (name.isBlank()) return emptyList()
    val base = name.substringBeforeLast('.', missingDelimiterValue = name)
    return listOf("$name.json", "$base.json").distinct()
}
