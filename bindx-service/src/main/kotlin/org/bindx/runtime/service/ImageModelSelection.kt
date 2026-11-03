package org.bindx.runtime.service

import org.bindx.core.Modality
import org.bindx.runtime.data.db.LocalModelEntity

/**
 * Picks the text-to-image model for a request (IMG-01.7).
 *
 * A requested model ID must match an indexed text-to-image or image-edit model exactly. An unknown
 * ID is an error, never a quiet switch to another installed image model. With no ID, a QNN
 * text-to-image model is preferred, then any text-to-image model. An image-edit model is never
 * the default.
 */
object ImageModelSelection {
    data class Result(val model: LocalModelEntity?, val error: String?)

    fun select(models: List<LocalModelEntity>, preferredModelId: String?): Result {
        val textToImage = models.filter { it.modality == Modality.TEXT_TO_IMAGE }
        val edits = models.filter { it.modality == Modality.IMAGE_EDIT }
        val requested = preferredModelId?.takeIf { it.isNotBlank() }
        if (requested != null) {
            val match = (textToImage + edits).find { it.modelId == requested }
            if (match != null) return Result(match, null)
            val installed = textToImage.joinToString(", ") { it.modelId }.ifEmpty { "none" }
            return Result(null, "Image model '$requested' is not installed. Installed image models: $installed.")
        }
        val model = textToImage.find {
            it.modelId.contains("qnn", ignoreCase = true) ||
                it.fileUriString.contains("qnn", ignoreCase = true) ||
                it.fileUriString.endsWith(".bin", ignoreCase = true)
        } ?: textToImage.firstOrNull()
        return Result(model, if (model == null) "No text-to-image model found on device." else null)
    }
}
