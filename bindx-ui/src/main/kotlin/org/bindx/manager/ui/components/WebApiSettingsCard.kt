package org.bindx.manager.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.manager.ModelManagerApp
import org.bindx.manager.cloud.*
import org.bindx.runtime.common.ui.InfoTooltipDialog
import org.bindx.runtime.common.ui.ModelNameSearchField
import org.bindx.runtime.common.ui.ModelOriginCycle
import org.bindx.runtime.common.ui.ModelOriginCycleButton
import org.bindx.runtime.common.ui.formatFilterButtonSummary
import org.bindx.runtime.common.ui.formatModelListCount
import org.bindx.runtime.common.ui.matchesNameQuery
import org.bindx.runtime.common.ui.matchesOriginCycle
import org.bindx.runtime.common.ui.modelListIsNarrowed
import org.bindx.runtime.common.ui.showsOriginCycleButton
import org.bindx.runtime.common.ui.verticalScrollWithIndicator
import org.bindx.runtime.common.ui.webApiLivenessSucceeded

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebApiSettingsCard(
    app: ModelManagerApp,
    onNavigateToApiTab: () -> Unit = {},
) {
    var expanded by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val fetcher = remember { WebApiModelFetcher() }

    val endpoints by app.webApiRepo.endpoints.collectAsState()
    val registeredModels by app.webApiRepo.registeredModels.collectAsState()

    // Form state
    var editingEndpointId by remember { mutableStateOf<String?>(null) }
    var name by remember { mutableStateOf("") }
    var baseUrl by remember { mutableStateOf("") }
    var selectedProtocol by remember { mutableStateOf(ApiProtocol.OPENAI_CHAT) }
    var modelsPath by remember { mutableStateOf(ApiProtocol.OPENAI_CHAT.defaultModelsPath) }
    var apiKey by remember { mutableStateOf("") }

    // Loading & Discovery state
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var successMessage by remember { mutableStateOf<String?>(null) }
    var discoveredModels by remember { mutableStateOf<List<DiscoveredApiModel>>(emptyList()) }
    val selectedModelIds = remember { mutableStateListOf<String>() }
    var protocolDropdownExpanded by remember { mutableStateOf(false) }
    var showModelsModal by remember { mutableStateOf(false) }
    var discoverNameQuery by remember { mutableStateOf("") }
    var discoverOrigin by remember { mutableStateOf(ModelOriginCycle.ALL) }
    var discoverUp by remember { mutableStateOf(true) }
    var showModalityInfoDialog by remember { mutableStateOf(false) }
    var endpointLivenessMap by remember { mutableStateOf<Map<String, EndpointLiveness>>(emptyMap()) }
    var isRefreshingEndpoints by remember { mutableStateOf(false) }
    var selectedErrorEndpoint by remember { mutableStateOf<Pair<WebApiEndpoint, String>?>(null) }

    LaunchedEffect(endpoints, expanded) {
        if (!expanded || endpoints.isEmpty()) return@LaunchedEffect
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
            endpointLivenessMap = updated
            delay(20_000L)
        }
    }

    fun resetForm() {
        editingEndpointId = null
        name = ""
        baseUrl = ""
        selectedProtocol = ApiProtocol.OPENAI_CHAT
        modelsPath = ApiProtocol.OPENAI_CHAT.defaultModelsPath
        apiKey = ""
        errorMessage = null
        successMessage = null
        discoveredModels = emptyList()
        selectedModelIds.clear()
        discoverNameQuery = ""
        discoverOrigin = ModelOriginCycle.ALL
        discoverUp = true
        showModelsModal = false
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text("Add Web API Model", fontWeight = FontWeight.Medium, color = Color.White, fontSize = 14.sp)
                    Text("OpenAI, Anthropic, Gemini, Ollama & Tailnet endpoints", fontSize = 11.sp, color = Color(0xFFAAAAAA))
                }
                IconButton(onClick = { expanded = !expanded }) {
                    Icon(
                        if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = Color.White,
                    )
                }
            }

            if (expanded) {
                Spacer(modifier = Modifier.height(12.dp))

                // Existing Endpoints List
                if (endpoints.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Configured Endpoints", fontWeight = FontWeight.SemiBold, color = Color(0xFF00B0FF), fontSize = 12.sp)
                        IconButton(
                            onClick = {
                                scope.launch {
                                    isRefreshingEndpoints = true
                                    val updated = withContext(Dispatchers.IO) {
                                        endpoints.associate { ep ->
                                            ep.id to app.livenessChecker.getOrCheckLiveness(ep, force = true)
                                        }
                                    }
                                    endpointLivenessMap = updated
                                    isRefreshingEndpoints = false
                                }
                            },
                            modifier = Modifier.size(24.dp),
                        ) {
                            Icon(
                                Icons.Default.Refresh,
                                contentDescription = "Refresh connection status",
                                tint = if (isRefreshingEndpoints) Color(0xFF00B0FF) else Color.LightGray,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    endpoints.forEach { ep ->
                        val epModels = registeredModels.filter { it.endpointId == ep.id }
                        val liveness = endpointLivenessMap[ep.id] ?: app.livenessChecker.getCachedLiveness(ep.id)
                        val isConnected = liveness?.isAccessible == true
                        val statusColor = when {
                            liveness == null -> Color(0xFFFFB74D)
                            isConnected -> Color(0xFF00E676)
                            else -> Color(0xFFFF5252)
                        }
                        val statusText = when {
                            liveness == null -> "Checking..."
                            isConnected -> "Connected"
                            else -> "Disconnected"
                        }
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF252525)),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(ep.name, fontWeight = FontWeight.Bold, color = Color.White, fontSize = 13.sp)
                                    Text("${ep.baseUrl} (${ep.protocol.displayName})", color = Color(0xFFAAAAAA), fontSize = 11.sp)
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text("${epModels.size} models registered", color = Color(0xFF81C784), fontSize = 10.sp)
                                        Surface(
                                            shape = RoundedCornerShape(4.dp),
                                            color = statusColor.copy(alpha = 0.15f),
                                            border = androidx.compose.foundation.BorderStroke(1.dp, statusColor.copy(alpha = 0.5f)),
                                            modifier = if (!isConnected && liveness?.error != null) {
                                                Modifier.clickable { selectedErrorEndpoint = ep to liveness.error }
                                            } else {
                                                Modifier
                                            },
                                        ) {
                                            Text(
                                                text = statusText,
                                                color = statusColor,
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                            )
                                        }
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    IconButton(
                                        onClick = {
                                            editingEndpointId = ep.id
                                            name = ep.name
                                            baseUrl = ep.baseUrl
                                            selectedProtocol = ep.protocol
                                            modelsPath = ep.modelsPath
                                            apiKey = app.webApiRepo.getEndpointApiKey(ep.id) ?: ""
                                        },
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(Icons.Default.Edit, contentDescription = "Edit", tint = Color.LightGray, modifier = Modifier.size(18.dp))
                                    }
                                    IconButton(
                                        onClick = {
                                            app.webApiRepo.removeEndpoint(ep.id)
                                        },
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(Icons.Default.Delete, contentDescription = "Delete", tint = Color(0xFFFF5252), modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                    HorizontalDivider(color = Color(0xFF333333))
                    Spacer(modifier = Modifier.height(14.dp))
                }

                Text(
                    if (editingEndpointId != null) "Edit Endpoint" else "Register New Endpoint",
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    fontSize = 13.sp,
                )
                Spacer(modifier = Modifier.height(8.dp))

                // Friendly Name
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name (e.g. OpenRouter, Ollama PC)") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(8.dp))

                // Base URL
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("Base URL (e.g. https://openrouter.ai/api or http://100.64.0.5:11434)") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(8.dp))

                // Protocol Dropdown
                ExposedDropdownMenuBox(
                    expanded = protocolDropdownExpanded,
                    onExpandedChange = { protocolDropdownExpanded = !protocolDropdownExpanded },
                ) {
                    OutlinedTextField(
                        value = selectedProtocol.displayName,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("API Protocol") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = protocolDropdownExpanded) },
                        modifier = Modifier.menuAnchor().fillMaxWidth(),
                    )
                    ExposedDropdownMenu(
                        expanded = protocolDropdownExpanded,
                        onDismissRequest = { protocolDropdownExpanded = false },
                    ) {
                        ApiProtocol.values().forEach { proto ->
                            DropdownMenuItem(
                                text = { Text(proto.displayName) },
                                onClick = {
                                    selectedProtocol = proto
                                    modelsPath = proto.defaultModelsPath
                                    protocolDropdownExpanded = false
                                },
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))

                // Models Path Override
                OutlinedTextField(
                    value = modelsPath,
                    onValueChange = { modelsPath = it },
                    label = { Text("Models Path Override") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(8.dp))

                // API Key / Auth Token
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("API Key / Bearer Token (Optional for LAN)") },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(10.dp))

                // Load Models Button
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = {
                            errorMessage = null
                            successMessage = null
                            isLoading = true
                            scope.launch {
                                val res = fetcher.fetchModels(
                                    baseUrl = baseUrl,
                                    modelsPath = modelsPath,
                                    protocol = selectedProtocol,
                                    author = name.ifBlank { "External API" },
                                    apiKey = apiKey.takeIf { it.isNotBlank() },
                                    hfToken = app.vault.getHfToken(),
                                )
                                isLoading = false
                                when (res) {
                                    is WebApiModelFetcher.FetchResult.Success -> {
                                        discoveredModels = res.models
                                        discoverNameQuery = ""
                                        discoverOrigin = ModelOriginCycle.ALL
                                        discoverUp = true
                                        selectedModelIds.clear()
                                        selectedModelIds.addAll(res.models.map { it.id })
                                        successMessage = "Found ${res.models.size} models."
                                        showModelsModal = true
                                    }

                                    is WebApiModelFetcher.FetchResult.Error -> {
                                        discoverUp = false
                                        errorMessage = res.message
                                    }
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00B0FF)),
                        enabled = !isLoading && baseUrl.isNotBlank(),
                    ) {
                        if (isLoading) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        Text("Load models")
                    }

                    if (editingEndpointId != null) {
                        OutlinedButton(onClick = { resetForm() }) {
                            Text("Cancel")
                        }
                    }

                    if (discoveredModels.isNotEmpty()) {
                        OutlinedButton(onClick = { showModelsModal = true }) {
                            Text("View Models (${discoveredModels.size})")
                        }
                    }
                }

                if (errorMessage != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(errorMessage!!, color = Color(0xFFFF5252), fontSize = 12.sp)
                }
                if (successMessage != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(successMessage!!, color = Color(0xFF00E676), fontSize = 12.sp)
                }
            }
        }
    }

    // Modal Dialog for Discovered Models Selection
    if (showModelsModal && discoveredModels.isNotEmpty()) {
        val visibleModels = discoveredModels.filter { model ->
            matchesNameQuery("${model.displayName} ${model.id}", discoverNameQuery) &&
                matchesOriginCycle(
                    discoverOrigin,
                    isWebApi = true,
                    connected = webApiLivenessSucceeded(isAvailable = discoverUp, error = null),
                )
        }
        val originNarrowed = discoverOrigin != ModelOriginCycle.ALL
        val allSelected = visibleModels.isNotEmpty() && visibleModels.all { selectedModelIds.contains(it.id) }
        AlertDialog(
            onDismissRequest = { showModelsModal = false },
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                formatModelListCount(
                                    "Discovered Models",
                                    discoveredModels.size,
                                    visibleModels.size,
                                    discoverNameQuery,
                                    chipSelected = false,
                                    originNarrowed = originNarrowed,
                                ),
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                fontSize = 16.sp,
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                "ⓘ",
                                color = Color(0xFF00B0FF),
                                fontSize = 14.sp,
                                modifier = Modifier.clickable { showModalityInfoDialog = true },
                            )
                        }
                        Text("${discoveredModels.size} models found at endpoint", fontSize = 11.sp, color = Color(0xFFAAAAAA))
                    }
                    TextButton(
                        onClick = {
                            if (allSelected) {
                                visibleModels.forEach { selectedModelIds.remove(it.id) }
                            } else {
                                visibleModels.forEach { model ->
                                    if (!selectedModelIds.contains(model.id)) selectedModelIds.add(model.id)
                                }
                            }
                        },
                    ) {
                        Text(
                            if (allSelected) "Deselect All" else "Select All",
                            color = Color(0xFF00B0FF),
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.sp,
                        )
                    }
                }
            },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    ModelNameSearchField(
                        query = discoverNameQuery,
                        onQueryChange = { discoverNameQuery = it },
                    )
                    if (showsOriginCycleButton(discoveredModels.map { true })) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            val summaryNarrowed = modelListIsNarrowed(discoverNameQuery, chipSelected = false, originNarrowed)
                            Text(
                                text = formatFilterButtonSummary(
                                    discoveredModels.size,
                                    visibleModels.size,
                                    discoverNameQuery,
                                    chipSelected = false,
                                    originNarrowed = originNarrowed,
                                ),
                                color = if (summaryNarrowed) Color(0xFF00E5FF) else Color(0xFFB0BEC5),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            ModelOriginCycleButton(cycle = discoverOrigin, onCycle = { discoverOrigin = discoverOrigin.next() })
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    if (visibleModels.isEmpty()) {
                        Text("No models match.", color = Color(0xFF94A3B8), fontSize = 13.sp)
                    }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 340.dp)
                        .verticalScrollWithIndicator(rememberScrollState())
                        .padding(end = 8.dp),
                ) {
                    Column {
                        visibleModels.forEach { model ->
                            val isChecked = selectedModelIds.contains(model.id)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (isChecked) {
                                            selectedModelIds.remove(model.id)
                                        } else {
                                            selectedModelIds.add(model.id)
                                        }
                                    }
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = isChecked,
                                    onCheckedChange = { checked ->
                                        if (checked) {
                                            selectedModelIds.add(model.id)
                                        } else {
                                            selectedModelIds.remove(model.id)
                                        }
                                    },
                                    colors = CheckboxDefaults.colors(checkedColor = Color(0xFF00B0FF)),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        model.displayName,
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    val modalityStr = model.supportedModalities.joinToString(", ")
                                    val ctxStr = if (model.contextWindow >= 1024) "${model.contextWindow / 1024}k ctx" else "${model.contextWindow} ctx"
                                    Text(
                                        "$modalityStr • $ctxStr • ${model.modalitySource.name}",
                                        color = Color(0xFFAAAAAA),
                                        fontSize = 10.sp,
                                    )
                                }
                            }
                        }
                    }
                }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val endpointId = editingEndpointId ?: UUID.randomUUID().toString()
                        val endpoint = WebApiEndpoint(
                            id = endpointId,
                            name = name.ifBlank { "External API" },
                            baseUrl = baseUrl.trim(),
                            protocol = selectedProtocol,
                            modelsPath = modelsPath.trim(),
                            hasApiKey = apiKey.isNotBlank(),
                        )
                        app.webApiRepo.saveEndpoint(endpoint, apiKey.takeIf { it.isNotBlank() })

                        val selected = discoveredModels.filter { selectedModelIds.contains(it.id) }.map {
                            RegisteredApiModel(
                                endpointId = endpointId,
                                modelId = it.id,
                                displayName = it.displayName,
                                author = endpoint.name,
                                supportedModalities = it.supportedModalities,
                                modalitySource = it.modalitySource,
                                contextWindow = it.contextWindow,
                                maxOutputTokens = it.maxOutputTokens,
                                supportsReasoning = it.supportsReasoning,
                                supportsTopK = it.supportsTopK,
                                extraMetadata = it.extraMetadata,
                            )
                        }
                        app.webApiRepo.addModelsForEndpoint(endpointId, selected)
                        showModelsModal = false
                        resetForm()
                        onNavigateToApiTab()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E676), contentColor = Color.Black),
                    enabled = selectedModelIds.isNotEmpty(),
                ) {
                    Text("Add ${selectedModelIds.size} Models to API Tab", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showModelsModal = false }) {
                    Text("Cancel", color = Color(0xFFAAAAAA))
                }
            },
            containerColor = Color(0xFF222222),
        )
    }

    // Explanatory (i) Modality Info Dialog
    if (showModalityInfoDialog) {
        AlertDialog(
            onDismissRequest = { showModalityInfoDialog = false },
            title = {
                Text("Model Modalities & Sources", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 16.sp)
            },
            text = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .verticalScrollWithIndicator(rememberScrollState())
                        .padding(end = 8.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "BindX uses a 4-tier pipeline to discover model capabilities without sending active test inference tokens:",
                            color = Color(0xFFCCCCCC),
                            fontSize = 12.sp,
                        )

                        Column {
                            Text("1. API_SCHEMA", fontWeight = FontWeight.Bold, color = Color(0xFF00E676), fontSize = 12.sp)
                            Text(
                                "The upstream server explicitly declared capabilities (e.g. OpenRouter input_modalities, task: automatic-speech-recognition, or LM Studio type == 'vlm').",
                                color = Color(0xFFAAAAAA),
                                fontSize = 11.sp,
                            )
                        }

                        Column {
                            Text("2. HF_HUB (Dynamic Lookup)", fontWeight = FontWeight.Bold, color = Color(0xFF00B0FF), fontSize = 12.sp)
                            Text(
                                "Queried Hugging Face Hub dynamically to read the repository's pipeline_tag, architecture tags, and base_model config (e.g. any-to-any, vision, diffusers).",
                                color = Color(0xFFAAAAAA),
                                fontSize = 11.sp,
                            )
                        }

                        Column {
                            Text("3. DEFAULT_TEXT", fontWeight = FontWeight.Bold, color = Color(0xFFFFB74D), fontSize = 12.sp)
                            Text(
                                "Unrecognized custom checkpoints or air-gapped endpoints default strictly to Text to ensure unverified audio or vision frames are never passed accidentally.",
                                color = Color(0xFFAAAAAA),
                                fontSize = 11.sp,
                            )
                        }

                        Column {
                            Text("4. USER_OVERRIDE", fontWeight = FontWeight.Bold, color = Color(0xFFE040FB), fontSize = 12.sp)
                            Text(
                                "You can manually enable or disable Vision, STT, or TTS chips for any model in the Tuning Sheet.",
                                color = Color(0xFFAAAAAA),
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showModalityInfoDialog = false }) {
                    Text("Got it", color = Color(0xFF00B0FF))
                }
            },
            containerColor = Color(0xFF222222),
        )
    }

    if (selectedErrorEndpoint != null) {
        val (ep, err) = selectedErrorEndpoint!!
        InfoTooltipDialog(
            title = "${ep.name} Disconnected",
            infoText = "Failed to communicate with ${ep.baseUrl}:\n\n$err\n\nPlease verify that your server is running and accessible.",
            onDismiss = { selectedErrorEndpoint = null },
        )
    }
}
