package org.bindx.runtime.service

import org.bindx.runtime.data.db.LocalModelEntity

/**
 * Picks the model for a text-path request (TEXT_LLM, VISION, ...).
 *
 * A requested model ID must match an installed model exactly. An unknown ID is refused,
 * never quietly swapped for another installed model. With no ID, the first installed model is used.
 */
object TextModelSelection {
    data class Result(val model: LocalModelEntity?, val error: String?)

    fun select(models: List<LocalModelEntity>, preferredModelId: String?): Result {
        val requested = preferredModelId?.takeIf { it.isNotBlank() }
            ?: return Result(models.firstOrNull(), null)
        val match = models.find { it.modelId == requested }
        return if (match != null) Result(match, null) else Result(null, "Model '$requested' is not installed.")
    }
}
