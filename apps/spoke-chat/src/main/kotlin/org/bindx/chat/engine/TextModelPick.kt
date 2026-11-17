package org.bindx.chat.engine

import org.bindx.chat.ui.components.ModelOption

/**
 * The text engine is its catalog id. A Web API row and an on-device file can share a display name,
 * and the Web API id is a `webapi://` URI, so the name is not an identity.
 * A saved display name still selects a row when no catalog id matches that string.
 */
object TextModelPick {
    fun resolve(models: List<ModelOption>, key: String?): ModelOption? {
        if (key.isNullOrBlank()) return null
        models.find { it.id == key }?.let { return it }
        return models.find { it.name == key }
    }

    /** A known catalog id selects that row only. A leftover display name still marks every row with that name. */
    fun rowSelected(model: ModelOption, selectedId: String?, rows: List<ModelOption>): Boolean {
        if (selectedId.isNullOrBlank()) return false
        if (rows.any { it.id == selectedId }) return model.id == selectedId
        return model.name == selectedId
    }
}
