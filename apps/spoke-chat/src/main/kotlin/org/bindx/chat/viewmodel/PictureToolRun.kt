package org.bindx.chat.viewmodel

import kotlinx.coroutines.flow.Flow
import org.bindx.chat.tools.PictureTools
import org.bindx.client.InferenceEvent
import org.bindx.core.GeneratedImage
import org.bindx.core.InferenceStatus

internal data class CollectedImage(val uri: String?, val error: String?)

/**
 * One image-generation stream. A saved file wins. A failure with no file is the error text.
 */
internal suspend fun collectGeneratedImage(
    events: Flow<InferenceEvent>,
    save: suspend (GeneratedImage) -> String?,
    onProgress: (String) -> Unit = {},
    onStatus: (statusCode: Int, detailMessage: String) -> Unit = { _, _ -> },
): CollectedImage {
    var uri: String? = null
    var failed: String? = null
    events.collect { event ->
        when (event) {
            is InferenceEvent.DiffusionStep -> onProgress(GeneratedImageFiles.progressLabel(event.progress))
            is InferenceEvent.StatusUpdate -> {
                if (event.statusCode != InferenceStatus.WORKER_ALIVE) {
                    onStatus(event.statusCode, event.detailMessage)
                }
            }
            is InferenceEvent.ImageReady -> uri = save(event.image)
            is InferenceEvent.Error -> failed = event.message
            else -> Unit
        }
    }
    val saved = uri?.takeIf { it.isNotBlank() }
    if (saved != null) return CollectedImage(saved, error = null)
    return CollectedImage(uri = null, error = failed?.takeIf { it.isNotBlank() } ?: PictureTools.IMAGE_FAILED)
}
