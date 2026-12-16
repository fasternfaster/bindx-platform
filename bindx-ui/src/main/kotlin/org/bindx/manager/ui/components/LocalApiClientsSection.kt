package org.bindx.manager.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.manager.ModelManagerApp
import org.bindx.manager.server.HubClientConsentBridge
import org.bindx.manager.server.LocalApiClient
import org.bindx.manager.server.LocalApiClientStore
import org.bindx.manager.server.ProvisionedClientKey

/**
 * Named API Client provisioning form, duplicate-name Revoke/Renew prompt, and registered
 * client cards with Keystore-backed masked View / Copy controls (SEC-08.2).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LocalApiClientsSection(
    app: ModelManagerApp,
    baseUrl: String,
) {
    val context = LocalContext.current
    val store = app.localApiClientStore
    val clients by store.clients.collectAsState()

    var appNameInput by remember { mutableStateOf("") }
    val selectedModalities = remember { mutableStateListOf("TEXT_LLM") }
    var formError by remember { mutableStateOf<String?>(null) }

    var duplicateClient by remember { mutableStateOf<LocalApiClient?>(null) }
    var newlyProvisioned by remember { mutableStateOf<ProvisionedClientKey?>(null) }
    var revealedClientIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    Spacer(modifier = Modifier.height(12.dp))
    HorizontalDivider(color = Color(0xFF2B2B2B))
    Spacer(modifier = Modifier.height(12.dp))

    Text(
        text = "API Clients & Keys",
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        color = Color.White,
    )
    Spacer(modifier = Modifier.height(4.dp))
    Text(
        text = "Register a named client to mint a Keystore-encrypted API key and approve its modalities in BindX.",
        fontSize = 11.sp,
        color = Color(0xFFAAAAAA),
    )

    Spacer(modifier = Modifier.height(10.dp))

    // Add API Client Form
    OutlinedTextField(
        value = appNameInput,
        onValueChange = {
            appNameInput = it
            formError = null
        },
        label = { Text("App Name (e.g. Open WebUI, Continue)", fontSize = 11.sp) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )

    Spacer(modifier = Modifier.height(8.dp))
    Text("Requested Modalities", fontSize = 11.sp, color = Color(0xFFCCCCCC), fontWeight = FontWeight.Medium)
    Spacer(modifier = Modifier.height(4.dp))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        LocalApiClientStore.SUPPORTED_MODALITIES.forEach { mod ->
            val checked = mod in selectedModalities
            FilterChip(
                selected = checked,
                onClick = {
                    if (checked) {
                        selectedModalities.remove(mod)
                    } else {
                        selectedModalities.add(mod)
                    }
                    formError = null
                },
                label = { Text(mod, fontSize = 10.sp) },
            )
        }
    }

    formError?.let { err ->
        Spacer(modifier = Modifier.height(6.dp))
        Text(err, color = Color(0xFFFF6E6E), fontSize = 11.sp)
    }

    Spacer(modifier = Modifier.height(8.dp))
    Button(
        onClick = {
            val cleanName = appNameInput.trim()
            if (cleanName.isEmpty()) {
                formError = "Enter an App Name"
                return@Button
            }
            if (selectedModalities.isEmpty()) {
                formError = "Select at least one modality"
                return@Button
            }
            val existing = store.findActiveByAppName(cleanName)
            if (existing != null) {
                duplicateClient = existing
                return@Button
            }
            val provisioned = store.createClient(cleanName, selectedModalities.toList())
            newlyProvisioned = provisioned
            appNameInput = ""
            HubClientConsentBridge.launchConsent(context, provisioned.client)
        },
        colors = ButtonDefaults.buttonColors(
            containerColor = Color(0xFF00B0FF),
            contentColor = Color.Black,
        ),
        shape = RoundedCornerShape(8.dp),
    ) {
        Text("Add API Client", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }

    // Newly created / renewed key confirmation card with Copy Key & Copy URL
    newlyProvisioned?.let { provisioned ->
        Spacer(modifier = Modifier.height(10.dp))
        Surface(
            color = Color(0xFF102A20),
            shape = RoundedCornerShape(8.dp),
            border = BorderStroke(1.dp, Color(0xFF00E676).copy(alpha = 0.5f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(10.dp)) {
                Text(
                    text = if (provisioned.renewed) {
                        "API Key Renewed for ${provisioned.client.appName}"
                    } else {
                        "Client Created: ${provisioned.client.appName}"
                    },
                    color = Color(0xFF00E676),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = provisioned.apiKey,
                    color = Color.White,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { copyClientText(context, "API Key", provisioned.apiKey) },
                        border = BorderStroke(1.dp, Color(0xFF00E676).copy(alpha = 0.6f)),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Copy Key", fontSize = 11.sp)
                    }
                    OutlinedButton(
                        onClick = { copyClientText(context, "Server URL", baseUrl) },
                        border = BorderStroke(1.dp, Color(0xFF80D8FF).copy(alpha = 0.6f)),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Copy URL", fontSize = 11.sp)
                    }
                    TextButton(onClick = { newlyProvisioned = null }) {
                        Text("Dismiss", fontSize = 11.sp, color = Color(0xFFAAAAAA))
                    }
                }
            }
        }
    }

    // Registered Clients List
    if (clients.isNotEmpty()) {
        Spacer(modifier = Modifier.height(12.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            clients.forEach { client ->
                val isRevealed = client.id in revealedClientIds
                val fullKey = remember(client.id, client.keyPreview, isRevealed) {
                    if (isRevealed) store.getApiKey(client.id) else null
                }
                Surface(
                    color = Color(0xFF141414),
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, Color(0xFF2B2B2B)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(
                                    text = client.appName,
                                    color = Color.White,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Surface(
                                    color = Color(0xFF1A2F42),
                                    shape = RoundedCornerShape(4.dp),
                                ) {
                                    Text(
                                        text = "Web API Client",
                                        color = Color(0xFF80D8FF),
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                IconButton(
                                    onClick = {
                                        val renewed = store.renewClientKey(client.id)
                                        if (renewed != null) {
                                            newlyProvisioned = renewed
                                            Toast.makeText(
                                                context,
                                                "Renewed API key for ${client.appName}",
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        }
                                    },
                                    modifier = Modifier.size(30.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Refresh,
                                        contentDescription = "Renew Key",
                                        tint = Color(0xFF80D8FF),
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        store.revokeClient(client.id)
                                        HubClientConsentBridge.revokeClientInHub(context, client.virtualPackageName)
                                        revealedClientIds = revealedClientIds - client.id
                                    },
                                    modifier = Modifier.size(30.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Delete,
                                        contentDescription = "Revoke Client",
                                        tint = Color(0xFFFF6E6E),
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }

                        Text(
                            text = client.requestedModalities.joinToString(" • "),
                            fontSize = 10.sp,
                            color = Color(0xFF90A4AE),
                        )

                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFF1D1D1D), RoundedCornerShape(6.dp))
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = fullKey ?: client.keyPreview,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                color = if (isRevealed) Color(0xFF00E676) else Color(0xFFCCCCCC),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(end = 6.dp),
                            )
                            IconButton(
                                onClick = {
                                    revealedClientIds = if (isRevealed) {
                                        revealedClientIds - client.id
                                    } else {
                                        revealedClientIds + client.id
                                    }
                                },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    imageVector = if (isRevealed) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (isRevealed) "Hide Key" else "View Key",
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            IconButton(
                                onClick = {
                                    val key = store.getApiKey(client.id)
                                    if (key != null) {
                                        copyClientText(context, "${client.appName} API Key", key)
                                    }
                                },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ContentCopy,
                                    contentDescription = "Copy Key",
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(
                                onClick = { copyClientText(context, "Server URL", baseUrl) },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                            ) {
                                Text("Copy URL", fontSize = 11.sp, color = Color(0xFF80D8FF))
                            }
                            TextButton(
                                onClick = { HubClientConsentBridge.launchConsent(context, client) },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                            ) {
                                Text("BindX Consent", fontSize = 11.sp, color = Color(0xFFCCCCCC))
                            }
                        }
                    }
                }
            }
        }
    }

    // Duplicate App Name -> Revoke / Renew API Key dialog (SEC-08.2)
    duplicateClient?.let { existing ->
        AlertDialog(
            onDismissRequest = { duplicateClient = null },
            title = { Text("Client \"${existing.appName}\" Already Exists") },
            text = {
                Text(
                    "An API client with this name is already registered. You can renew its API key " +
                        "(immediately invalidating the previous key) or revoke the client.",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val renewed = store.renewClientKey(existing.id, selectedModalities.toList())
                        duplicateClient = null
                        if (renewed != null) {
                            newlyProvisioned = renewed
                            HubClientConsentBridge.launchConsent(context, renewed.client)
                        }
                    },
                ) {
                    Text("Renew Key")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = {
                            store.revokeClient(existing.id)
                            HubClientConsentBridge.revokeClientInHub(context, existing.virtualPackageName)
                            duplicateClient = null
                            Toast.makeText(context, "Revoked ${existing.appName}", Toast.LENGTH_SHORT).show()
                        },
                    ) {
                        Text("Revoke", color = Color(0xFFFF6E6E))
                    }
                    TextButton(onClick = { duplicateClient = null }) {
                        Text("Cancel")
                    }
                }
            },
        )
    }
}

private fun copyClientText(context: Context, label: String, value: String) {
    val cm = context.getSystemService(ClipboardManager::class.java) ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, value))
    Toast.makeText(context, "Copied $label", Toast.LENGTH_SHORT).show()
}
