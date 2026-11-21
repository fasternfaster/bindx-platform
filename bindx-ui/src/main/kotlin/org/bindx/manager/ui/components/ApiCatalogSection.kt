package org.bindx.manager.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.bindx.client.DiscoveredModel
import org.bindx.manager.ModelManagerApp
import org.bindx.manager.cloud.EndpointLiveness
import org.bindx.manager.cloud.RegisteredApiModel
import org.bindx.manager.cloud.WebApiEndpoint
import org.bindx.runtime.common.WebApiModelIds
import org.bindx.runtime.common.ui.InfoIconButton
import org.bindx.runtime.common.ui.favoriteModalitiesShown
import org.bindx.runtime.common.ui.ModalityFilterBar
import org.bindx.runtime.common.ui.formatModelListCount
import org.bindx.runtime.common.ui.availableModalityFiltersOf
import org.bindx.runtime.common.ui.lazyScrollPositionIndicator
import org.bindx.runtime.common.ui.rememberModalityListState

/**
 * 5th "API" Tab section displaying all registered external Web API models.
 */
@Composable
fun ApiCatalogSection(
    app: ModelManagerApp,
    endpoints: List<WebApiEndpoint>,
    registeredModels: List<RegisteredApiModel>,
    onOpenDetails: (RegisteredApiModel) -> Unit,
    onTestInPlayground: (RegisteredApiModel) -> Unit,
    onTuneInHub: (RegisteredApiModel) -> Unit,
    modifier: Modifier = Modifier,
    daemonModels: List<DiscoveredModel> = emptyList(),
) {
    val listState = rememberLazyListState()
    val filterState = rememberModalityListState(apiOnly = true)
    val endpointMap = remember(endpoints) { endpoints.associateBy { it.id } }
    var livenessMap by remember { mutableStateOf<Map<String, EndpointLiveness>>(emptyMap()) }
    val livenessOf: (String) -> EndpointLiveness? = { id ->
        livenessMap[id] ?: app.livenessChecker.getCachedLiveness(id)
    }
    val endpointNameOf: (String) -> String = { id -> endpointMap[id]?.name.orEmpty() }
    val endpointProtocolOf: (String) -> String = { id -> endpointMap[id]?.protocol?.name.orEmpty() }
    val modelCount = registeredModels.size
    val shown = filterApiCatalog(registeredModels, filterState, livenessOf, endpointNameOf, endpointProtocolOf)
    val keyed = remember(registeredModels, endpoints, livenessMap) {
        registeredModels.map {
            apiModelListKeys(
                it,
                endpointNameOf(it.endpointId),
                apiEndpointIsLive(livenessOf(it.endpointId)),
                endpointProtocolOf(it.endpointId),
            )
        }
    }
    val available = remember(keyed) { availableModalityFiltersOf(keyed) }

    LaunchedEffect(endpoints) {
        if (endpoints.isEmpty()) return@LaunchedEffect
        var isFirstCheck = true
        while (isActive) {
            val updated = withContext(Dispatchers.IO) {
                endpoints.associate { ep ->
                    val cached = app.livenessChecker.getCachedLiveness(ep.id)
                    val forceCheck = isFirstCheck && (cached == null || !cached.isAccessible)
                    ep.id to app.livenessChecker.getOrCheckLiveness(ep, force = forceCheck)
                }
            }
            isFirstCheck = false
            livenessMap = updated
            delay(20_000L)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
                .lazyScrollPositionIndicator(listState),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "api-list-header") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = formatModelListCount(
                                "API Models",
                                modelCount,
                                shown.size,
                                filterState.nameQuery,
                                filterState.hasNarrowingChip(),
                                filterState.isOriginNarrowed(),
                            ),
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f),
                        )
                        InfoIconButton(
                            title = "API Models",
                            infoText = API_MODELS_INFO,
                        )
                    }
                    ModalityFilterBar(
                        state = filterState,
                        available = available,
                        modelCount = modelCount,
                        shownCount = shown.size,
                        originNarrowed = filterState.isOriginNarrowed(),
                        minModels = 1,
                        keyedModels = keyed,
                    )
                }
            }
            if (shown.isEmpty()) {
                item(key = "api-list-empty") {
                    Text(
                        text = "No models match.",
                        color = Color(0xFF94A3B8),
                        fontSize = 13.sp,
                    )
                }
            }
            items(shown, key = { "${it.endpointId}_${it.modelId}" }) { model ->
                val endpoint = endpointMap[model.endpointId]
                val liveness = endpoint?.let { livenessMap[it.id] ?: app.livenessChecker.getCachedLiveness(it.id) }
                ApiModelCatalogCard(
                    model = model,
                    endpoint = endpoint,
                    liveness = liveness,
                    favoriteTags = apiFavoriteTags(daemonModels, model),
                    onOpenDetails = { onOpenDetails(model) },
                )
            }
        }
    }
}

internal fun apiFavoriteTags(daemonModels: List<DiscoveredModel>, model: RegisteredApiModel): List<String> {
    val row = daemonModels.firstOrNull { dm ->
        WebApiModelIds.endpointId(dm.id) == model.endpointId &&
            WebApiModelIds.providerModelId(dm.id).equals(model.modelId, ignoreCase = true)
    } ?: return emptyList()
    return favoriteModalitiesShown(row.favoriteModalities, row.modality, row.modalitiesCsv)
}

private const val API_MODELS_INFO =
    "Models from the Web API providers you added in Settings. A blue cloud means that provider is connected. " +
        "A red cloud means it is disconnected.\n\n" +
        "Search finds a model by name, id, or provider. Filters and sort work the same way as the other model lists.\n\n" +
        "The origin button cycles All, Local, API, and API up. All shows local and Web API models, including a disconnected Web API model. " +
        "Local hides Web API models. API shows only Web API models, including disconnected ones. " +
        "API up shows only Web API models whose latest check succeeded with no error."
