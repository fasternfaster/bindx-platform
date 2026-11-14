package org.bindx.manager.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.bindx.manager.ModelManagerApp
import org.bindx.manager.cloud.RegisteredApiModel
import org.bindx.manager.cloud.WebApiEndpoint
import org.bindx.runtime.common.ui.lazyScrollPositionIndicator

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
) {
    val listState = rememberLazyListState()
    val endpointMap = remember(endpoints) { endpoints.associateBy { it.id } }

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
            items(registeredModels, key = { "${it.endpointId}_${it.modelId}" }) { model ->
                val endpoint = endpointMap[model.endpointId]
                ApiModelCatalogCard(
                    model = model,
                    endpoint = endpoint,
                    onOpenDetails = { onOpenDetails(model) },
                    onTestInPlayground = { onTestInPlayground(model) },
                    onTuneInHub = { onTuneInHub(model) },
                    onRemove = { app.webApiRepo.removeModel(model.endpointId, model.modelId) },
                )
            }
        }
    }
}
