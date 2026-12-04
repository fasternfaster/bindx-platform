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

    fun reconcile(
        existingCloud: List<LocalModelEntity>,
        result: CloudFetchResult,
    ): List<LocalModelEntity> = when (result) {
        is CloudFetchResult.Success -> result.models
        is CloudFetchResult.GatewayUninstalled -> emptyList()
        is CloudFetchResult.Unavailable -> existingCloud.map {
            it.copy(isAvailable = false, classificationError = result.reason)
        }
    }

    fun shouldClearWebApiResidency(
        activeWebApiModelId: String?,
        nextCloudModels: List<LocalModelEntity>,
    ): Boolean {
        if (activeWebApiModelId.isNullOrBlank()) return false
        return nextCloudModels.none {
            it.modelId == activeWebApiModelId && it.isAvailable && it.classificationError == null
        }
    }

    fun snapshotKey(models: List<LocalModelEntity>): List<List<String>> = models.map {
        listOf(it.modelId, it.isAvailable.toString(), it.classificationError.orEmpty(), it.displayName)
    }
}
