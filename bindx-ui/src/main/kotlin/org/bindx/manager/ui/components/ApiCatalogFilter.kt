package org.bindx.manager.ui.components

import org.bindx.manager.cloud.EndpointLiveness
import org.bindx.manager.cloud.RegisteredApiModel
import org.bindx.runtime.common.ui.ModalityListState
import org.bindx.runtime.common.ui.ModalityTags
import org.bindx.runtime.common.ui.ModelListKeys
import org.bindx.runtime.common.ui.filterAndSortModels

/** A provider is live when its last check reached the endpoint and reported no error. */
fun apiEndpointIsLive(liveness: EndpointLiveness?): Boolean =
    liveness != null && liveness.isAccessible && liveness.error.isNullOrBlank()

fun apiModelListKeys(model: RegisteredApiModel, endpointName: String): ModelListKeys {
    val modalities = model.supportedModalities.joinToString(",")
    return ModelListKeys(
        tags = ModalityTags.of(modalities.substringBefore(",").ifBlank { "TEXT_LLM" }, modalities),
        name = model.displayName,
        format = "API",
        searchText = listOf(model.displayName, model.modelId, model.author, endpointName)
            .filter { it.isNotBlank() }
            .joinToString(" "),
    )
}

/**
 * API tab list. [liveOnly] drops every model whose provider is not currently connected.
 * Name, modality, and sort then follow [state].
 */
fun filterApiCatalog(
    models: List<RegisteredApiModel>,
    state: ModalityListState,
    liveOnly: Boolean,
    livenessOf: (String) -> EndpointLiveness?,
    endpointNameOf: (String) -> String,
): List<RegisteredApiModel> {
    val pool = if (liveOnly) models.filter { apiEndpointIsLive(livenessOf(it.endpointId)) } else models
    return filterAndSortModels(
        items = pool,
        state = state,
        keys = { model -> apiModelListKeys(model, endpointNameOf(model.endpointId)) },
    )
}
