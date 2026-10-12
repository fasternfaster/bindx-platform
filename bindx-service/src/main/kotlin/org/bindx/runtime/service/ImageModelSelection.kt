package org.bindx.runtime.service

import org.bindx.core.Modality
import org.bindx.runtime.data.db.LocalModelEntity

/**
 * Picks the TEXT_TO_IMAGE model for a request (ENG-05.7).
 *
 * A requested model ID must match an indexed TEXT_TO_IMAGE model exactly. An unknown ID is an
 * error, never a quiet switch to another installed image model. With no ID, a QNN model is
 * preferred, then any image model.
 */
object ImageModelSelection {
    data class Result(val model: LocalModelEntity?, val error: String?)

    fun select(models: List<LocalModelEntity>, preferredModelId: String?): Result {
        val imageModels = models.filter { it.modality == Modality.TEXT_TO_IMAGE }
        val requested = preferredModelId?.takeIf { it.isNotBlank() }
        if (requested != null) {
            val match = imageModels.find { it.modelId == requested }
            if (match != null) return Result(match, null)
            val installed = imageModels.joinToString(", ") { it.modelId }.ifEmpty { "none" }
            return Result(null, "Image model '$requested' is not installed. Installed image models: $installed.")
        }
        val model = imageModels.find {
            it.modelId.contains("qnn", ignoreCase = true) ||
                it.fileUriString.contains("qnn", ignoreCase = true) ||
                it.fileUriString.endsWith(".bin", ignoreCase = true)
        } ?: imageModels.firstOrNull()
        return Result(model, if (model == null) "No text-to-image model found on device." else null)
    }
}
