package org.bindx.manager.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.bindx.manager.ModelManagerApp
import org.bindx.manager.cloud.SearchProviderAdapters
import org.bindx.manager.cloud.SearchProviderConfig
import org.bindx.manager.cloud.SearchProviderPreset
import org.bindx.runtime.common.ui.CompactSwitch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchProvidersSettingsCard(app: ModelManagerApp) {
    var expanded by remember { mutableStateOf(false) }
    val providers by app.searchProviderRepo.providers.collectAsState()
    val scope = rememberCoroutineScope()
    val httpClient = remember {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    var editingConfig by remember { mutableStateOf<SearchProviderConfig?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }
    var statusBanner by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var testingId by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<SearchProviderConfig?>(null) }

    val configuredCount = providers.count { it.enabled && app.searchProviderRepo.isConfigured(it) }

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Search Engine Tools (BYO Keys)",
                        fontWeight = FontWeight.Medium,
                        color = Color.White,
                        fontSize = 14.sp,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        if (configuredCount == 0) {
                            "Add Brave, Firecrawl, Parallel, SearXNG, Jina, Tavily, Exa, Serper, Kagi, or Perplexity keys"
                        } else {
                            "$configuredCount active provider${if (configuredCount == 1) "" else "s"} exposed to client apps"
                        },
                        fontSize = 11.sp,
                        color = if (configuredCount > 0) Color(0xFF81C784) else Color(0xFFAAAAAA),
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = if (expanded) "Collapse" else "Expand",
                    tint = Color(0xFFAAAAAA),
                )
            }

            if (expanded) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    "Keys stay encrypted in BindX Manager's Keystore vault and are brokered to Spoke Chat and SDK apps over BIND_CLOUD.",
                    fontSize = 11.sp,
                    color = Color(0xFF888888),
                )
                Spacer(modifier = Modifier.height(10.dp))

                statusBanner?.let { (isSuccess, msg) ->
                    Surface(
                        color = if (isSuccess) Color(0xFF163322) else Color(0xFF3E1E1E),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    ) {
                        Text(
                            msg,
                            color = if (isSuccess) Color(0xFF81C784) else Color(0xFFFF8A80),
                            fontSize = 11.sp,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }

                providers.forEach { cfg ->
                    val hasKey = app.searchProviderRepo.hasApiKey(cfg.id)
                    Surface(
                        color = Color(0xFF141414),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, Color(0xFF2B2B2B)),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        cfg.preset.label,
                                        color = Color.White,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 13.sp,
                                    )
                                    Text(
                                        buildString {
                                            if (cfg.preset.requiresApiKey) {
                                                append(if (hasKey) "Key saved" else "Key missing")
                                            } else {
                                                append(if (hasKey) "Auth saved" else "No key")
                                            }
                                            if (cfg.baseUrl.isNotBlank()) {
                                                append(" • ${cfg.baseUrl}")
                                            }
                                        },
                                        color = Color(0xFF999999),
                                        fontSize = 11.sp,
                                    )
                                }
                                CompactSwitch(
                                    checked = cfg.enabled,
                                    onCheckedChange = { app.searchProviderRepo.setEnabled(cfg.id, it) },
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (cfg.preset.supportsSearch) {
                                    CapabilityChip("Search")
                                }
                                if (cfg.preset.supportsExtract) {
                                    CapabilityChip("Extract")
                                }
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TextButton(
                                    enabled = testingId != cfg.id,
                                    onClick = {
                                        testingId = cfg.id
                                        statusBanner = null
                                        scope.launch {
                                            val result = withContext(Dispatchers.IO) {
                                                SearchProviderAdapters.testProvider(
                                                    config = cfg,
                                                    apiKey = app.searchProviderRepo.getApiKey(cfg.id).orEmpty(),
                                                    customHeaderValue = app.searchProviderRepo.getCustomHeaderValue(cfg.id).orEmpty(),
                                                    httpClient = httpClient,
                                                )
                                            }
                                            testingId = null
                                            statusBanner = result.fold(
                                                onSuccess = { true to it },
                                                onFailure = { false to (it.message ?: "Test failed.") },
                                            )
                                        }
                                    },
                                ) {
                                    if (testingId == cfg.id) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(14.dp),
                                            strokeWidth = 2.dp,
                                            color = Color(0xFF80D8FF),
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                    }
                                    Text("Test", fontSize = 12.sp, color = Color(0xFF80D8FF))
                                }
                                IconButton(
                                    onClick = {
                                        editingConfig = cfg
                                        showAddDialog = true
                                    },
                                ) {
                                    Icon(
                                        Icons.Filled.Edit,
                                        contentDescription = "Edit ${cfg.preset.label}",
                                        tint = Color(0xFFCCCCCC),
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                IconButton(onClick = { pendingDelete = cfg }) {
                                    Icon(
                                        Icons.Filled.Delete,
                                        contentDescription = "Remove ${cfg.preset.label}",
                                        tint = Color(0xFFFF8A80),
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                OutlinedButton(
                    onClick = {
                        editingConfig = null
                        showAddDialog = true
                    },
                    border = BorderStroke(1.dp, Color(0xFF3A3A3A)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF80D8FF)),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Add Search Provider", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }

    if (showAddDialog) {
        SearchProviderEditDialog(
            initial = editingConfig,
            existingPresetIds = providers.map { it.preset }.toSet(),
            hasExistingKey = editingConfig?.let { app.searchProviderRepo.hasApiKey(it.id) } ?: false,
            onDismiss = { showAddDialog = false },
            onSave = { config, apiKey, customHdrValue ->
                app.searchProviderRepo.saveProvider(
                    config = config,
                    apiKey = apiKey,
                    customHeaderValue = customHdrValue,
                )
                statusBanner = true to "Saved ${config.preset.label}."
                showAddDialog = false
            },
        )
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = Color(0xFF1E1E1E),
            title = { Text("Remove ${target.preset.label}?", color = Color.White, fontSize = 16.sp) },
            text = {
                Text(
                    "This deletes its stored API key from the Keystore vault.",
                    color = Color(0xFFCCCCCC),
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        app.searchProviderRepo.removeProvider(target.id)
                        pendingDelete = null
                    },
                ) {
                    Text("Remove", color = Color(0xFFFF8A80))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text("Cancel", color = Color(0xFFAAAAAA))
                }
            },
        )
    }
}

@Composable
private fun CapabilityChip(label: String) {
    Surface(
        color = Color(0xFF232C35),
        shape = RoundedCornerShape(6.dp),
    ) {
        Text(
            label,
            color = Color(0xFF80D8FF),
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun SearchProviderEditDialog(
    initial: SearchProviderConfig?,
    existingPresetIds: Set<SearchProviderPreset>,
    hasExistingKey: Boolean,
    onDismiss: () -> Unit,
    onSave: (SearchProviderConfig, apiKey: String?, customHeaderValue: String?) -> Unit,
) {
    val defaultPreset = initial?.preset
        ?: SearchProviderPreset.entries.firstOrNull { it !in existingPresetIds }
        ?: SearchProviderPreset.BRAVE

    var selectedPreset by remember { mutableStateOf(defaultPreset) }
    var presetMenuExpanded by remember { mutableStateOf(false) }
    var baseUrl by remember { mutableStateOf(initial?.baseUrl ?: defaultPreset.defaultBaseUrl) }
    var apiKey by remember { mutableStateOf("") }
    var customHeaderName by remember { mutableStateOf(initial?.customHeaderName ?: "") }
    var customHeaderValue by remember { mutableStateOf("") }
    var validationError by remember { mutableStateOf<String?>(null) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = Color.White,
        unfocusedTextColor = Color.White,
        focusedBorderColor = Color(0xFF80D8FF),
        unfocusedBorderColor = Color(0xFF444444),
        focusedLabelColor = Color(0xFF80D8FF),
        unfocusedLabelColor = Color(0xFFAAAAAA),
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1E1E1E),
        title = {
            Text(
                if (initial == null) "Add Search Provider" else "Edit ${initial.preset.label}",
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (initial == null) {
                    Box {
                        OutlinedButton(
                            onClick = { presetMenuExpanded = true },
                            border = BorderStroke(1.dp, Color(0xFF444444)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(selectedPreset.label, color = Color.White, modifier = Modifier.weight(1f))
                            Icon(Icons.Filled.ExpandMore, contentDescription = null, tint = Color(0xFFAAAAAA))
                        }
                        DropdownMenu(
                            expanded = presetMenuExpanded,
                            onDismissRequest = { presetMenuExpanded = false },
                        ) {
                            SearchProviderPreset.entries.forEach { preset ->
                                DropdownMenuItem(
                                    text = { Text(preset.label) },
                                    onClick = {
                                        selectedPreset = preset
                                        baseUrl = preset.defaultBaseUrl
                                        presetMenuExpanded = false
                                    },
                                )
                            }
                        }
                    }
                }

                if (selectedPreset.requiresBaseUrl) {
                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        label = { Text("Base URL (https:// or LAN http://)") },
                        placeholder = { Text("http://192.168.1.50:8080") },
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = {
                        Text(
                            if (hasExistingKey) {
                                "API Key (leave blank to keep saved)"
                            } else if (selectedPreset.requiresApiKey) {
                                "API Key (${selectedPreset.apiKeyHint})"
                            } else {
                                "Bearer Token (optional)"
                            },
                        )
                    },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )

                if (selectedPreset == SearchProviderPreset.SEARXNG) {
                    OutlinedTextField(
                        value = customHeaderName,
                        onValueChange = { customHeaderName = it },
                        label = { Text("Custom Auth Header Name (optional)") },
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (customHeaderName.isNotBlank()) {
                        OutlinedTextField(
                            value = customHeaderValue,
                            onValueChange = { customHeaderValue = it },
                            label = { Text("Custom Auth Header Value") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            colors = fieldColors,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                validationError?.let { err ->
                    Text(err, color = Color(0xFFFF8A80), fontSize = 11.sp)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val effectiveUrl = baseUrl.ifBlank { selectedPreset.defaultBaseUrl }.trim()
                    val urlErr = SearchProviderAdapters.validateSearchUrl(effectiveUrl)
                    if (urlErr != null) {
                        validationError = urlErr
                        return@Button
                    }
                    if (selectedPreset.requiresApiKey && apiKey.isBlank() && !hasExistingKey) {
                        validationError = "API key is required for ${selectedPreset.label}."
                        return@Button
                    }
                    val cfg = SearchProviderConfig(
                        id = initial?.id ?: selectedPreset.id,
                        preset = selectedPreset,
                        enabled = initial?.enabled ?: true,
                        baseUrl = effectiveUrl,
                        customHeaderName = customHeaderName.trim(),
                    )
                    onSave(
                        cfg,
                        apiKey.takeIf { it.isNotBlank() },
                        customHeaderValue.takeIf { it.isNotBlank() },
                    )
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF00B0FF),
                    contentColor = Color.Black,
                ),
            ) {
                Text("Save", fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = Color(0xFFAAAAAA))
            }
        },
    )
}
