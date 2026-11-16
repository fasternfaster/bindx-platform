package org.bindx.runtime.cloud

import org.bindx.runtime.common.WebApiModelIds
import org.bindx.runtime.data.db.LocalModelEntity

/**
 * Places Web API rows beside on-device rows.
 * Every Web API row is stored under its `webapi://` URI.
 * A URI already held by an on-device row, or by an earlier Web API row, is left out.
 */
object CloudCatalog {
    fun merge(
        local: List<LocalModelEntity>,
        cloud: List<LocalModelEntity>,
    ): List<LocalModelEntity> = local + place(local, cloud)

    fun place(
        local: List<LocalModelEntity>,
        cloud: List<LocalModelEntity>,
    ): List<LocalModelEntity> {
        val taken = local.map { it.modelId }.toMutableSet()
        return cloud.mapNotNull { model ->
            val id = WebApiModelIds.catalogId(model.fileUriString, model.modelId)
            if (!taken.add(id)) return@mapNotNull null
            if (id == model.modelId) model else model.copy(modelId = id)
        }
    }
}
