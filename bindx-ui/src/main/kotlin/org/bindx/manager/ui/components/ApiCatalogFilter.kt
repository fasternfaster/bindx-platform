package org.bindx.manager.ui.components

import org.bindx.manager.cloud.EndpointLiveness
import org.bindx.manager.cloud.RegisteredApiModel
import org.bindx.runtime.common.ui.ModalityListState
import org.bindx.runtime.common.ui.ModalityTags
import org.bindx.runtime.common.ui.ModelListKeys
import org.bindx.runtime.common.ui.ToolCallCapability
import org.bindx.runtime.common.ui.filterAndSortModels

/** A provider is live when its last check reached the endpoint and reported no error. */
fun apiEndpointIsLive(liveness: EndpointLiveness?): Boolean =
    liveness != null && liveness.isAccessible && liveness.error.isNullOrBlank()

fun apiModelListKeys(
    model: RegisteredApiModel,
    endpointName: String,
    connected: Boolean = false,
    protocol: String = "",
): ModelListKeys {
    val modalities = model.supportedModalities.joinToString(",")
    return ModelListKeys(
        tags = ModalityTags.of(modalities.substringBefore(",").ifBlank { "TEXT_LLM" }, modalities),
        name = model.displayName,
        format = "API",
        searchText = listOf(model.displayName, model.modelId, model.author, endpointName)
            .filter { it.isNotBlank() }
            .joinToString(" "),
        isWebApi = true,
        webApiConnected = connected,
        canCallTools = ToolCallCapability.asNullable(
            ToolCallCapability.fact("API", "", webApi = true, protocol = protocol, ggufSupportsTools = null),
        ),
    )
}

/**
 * API tab list. Name, chips, origin, and sort follow [state].
 * [livenessOf] is the connected rule: the latest check succeeded with no error.
 * The caller counts [models] before this filter, so `M` is not shrunk by the cycle.
 */
fun filterApiCatalog(
    models: List<RegisteredApiModel>,
    state: ModalityListState,
    livenessOf: (String) -> EndpointLiveness?,
    endpointNameOf: (String) -> String,
    endpointProtocolOf: (String) -> String = { "" },
): List<RegisteredApiModel> = filterAndSortModels(
    items = models,
    state = state,
    keys = { model ->
        apiModelListKeys(
            model,
            endpointNameOf(model.endpointId),
            apiEndpointIsLive(livenessOf(model.endpointId)),
            endpointProtocolOf(model.endpointId),
        )
    },
)
