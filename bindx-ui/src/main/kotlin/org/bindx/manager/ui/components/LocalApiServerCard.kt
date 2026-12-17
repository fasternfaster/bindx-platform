package org.bindx.manager.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.manager.ModelManagerApp
import org.bindx.manager.server.BindScope
import org.bindx.manager.server.LocalApiServerConfig
import org.bindx.manager.server.LocalApiServerPrefs
import org.bindx.manager.server.LocalApiServerService
import org.bindx.manager.server.LocalApiServerStateHolder
import org.bindx.manager.server.NetworkAddressResolver
import org.bindx.runtime.common.ui.CompactSwitch
import org.bindx.runtime.common.ui.InfoIconButton

/**
 * BindX Manager Settings card for controlling the Local & LAN OpenAI-Compatible API Server (SEC-08.1).
 */
@Composable
fun LocalApiServerCard(
    app: ModelManagerApp,
    expandNonce: Int = 0,
    extraContent: @Composable ColumnScope.() -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember(context) { LocalApiServerPrefs(context) }
    var config by remember { mutableStateOf(prefs.loadConfig()) }
    var portInput by remember { mutableStateOf(config.port.toString()) }
    var expanded by remember { mutableStateOf(expandNonce > 0) }
    LaunchedEffect(expandNonce) {
        if (expandNonce > 0) {
            expanded = true
        }
    }

    val status by LocalApiServerStateHolder.status.collectAsState()
    val recentRequests by LocalApiServerStateHolder.recentRequests.collectAsState()
    val previewHost = remember(config.bindScope, status.running, status.hostDisplay) {
        if (status.running) status.hostDisplay else NetworkAddressResolver.getDisplayHostForScope(config.bindScope)
    }
    val displayScheme = if (status.running) {
        status.scheme
    } else if (config.useHttps) {
        "https"
    } else {
        "http"
    }
    val displayPort = if (status.running) status.port else config.port
    val displayBaseUrl = "$displayScheme://$previewHost:$displayPort"
    val endpointsTooltipText = remember(displayBaseUrl) {
        buildString {
            appendLine("Base URL (paste into OpenAI-compatible apps):")
            appendLine(displayBaseUrl)
            appendLine()
            appendLine("Most apps automatically append /v1/... to the base URL.")
            appendLine()
            appendLine("Modality Endpoints:")
            appendLine("• Models: GET $displayBaseUrl/v1/models")
            appendLine("• Text & Vision (Chat): POST $displayBaseUrl/v1/chat/completions")
            appendLine("• Text & Vision (Responses): POST $displayBaseUrl/v1/responses")
            appendLine("• Speech-to-Text (STT): POST $displayBaseUrl/v1/audio/transcriptions")
            appendLine("• Text-to-Speech (TTS): POST $displayBaseUrl/v1/audio/speech")
            appendLine("• Image Generation: POST $displayBaseUrl/v1/images/generations")
            appendLine("• Health Check: GET $displayBaseUrl/health")
            appendLine()
            append("All /v1/* endpoints require Authorization: Bearer <API Key> and the matching modality grant in BindX.")
        }
    }

    fun saveAndApply(updated: LocalApiServerConfig) {
        config = updated
        prefs.saveConfig(updated)
    }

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
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Local OpenAI API Server",
                            fontWeight = FontWeight.Medium,
                            color = Color.White,
                            fontSize = 14.sp,
                        )
                        Surface(
                            color = if (status.running) Color(0xFF0E3A24) else Color(0xFF2B2B2B),
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Text(
                                text = if (status.running) "Running" else "Off",
                                color = if (status.running) Color(0xFF00E676) else Color(0xFFAAAAAA),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = if (status.running) {
                            "$displayBaseUrl • ${status.activeClientCount} active"
                        } else {
                            "Expose on-device BindX models over OpenAI HTTP(S) from Manager."
                        },
                        fontSize = 11.sp,
                        color = if (status.running) Color(0xFF80D8FF) else Color(0xFFAAAAAA),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse" else "Expand",
                    tint = Color(0xFFAAAAAA),
                )
            }

            // Prominent Start/Stop + Copy URL bar always visible when running or expanded
            if (status.running || expanded) {
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF141414), RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = displayBaseUrl,
                        color = Color(0xFF80D8FF),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(end = 4.dp),
                    )
                    InfoIconButton(
                        title = "OpenAI API Endpoints",
                        infoText = endpointsTooltipText,
                        iconTint = Color(0xFF80D8FF),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    OutlinedButton(
                        onClick = { copyToClipboard(context, "BindX OpenAI API URL", displayBaseUrl) },
                        border = BorderStroke(1.dp, Color(0xFF333333)),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.height(32.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = "Copy URL",
                            tint = Color.White,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Copy URL", fontSize = 11.sp, color = Color.White)
                    }
                }
            }

            if (expanded) {
                Spacer(modifier = Modifier.height(12.dp))

                // Start / Stop button
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        onClick = {
                            if (status.running) {
                                LocalApiServerService.stop(context)
                            } else {
                                val parsedPort = portInput.toIntOrNull()
                                    ?.coerceIn(LocalApiServerConfig.MIN_PORT, LocalApiServerConfig.MAX_PORT)
                                    ?: LocalApiServerConfig.DEFAULT_PORT
                                portInput = parsedPort.toString()
                                saveAndApply(config.copy(port = parsedPort))
                                LocalApiServerService.start(context)
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (status.running) Color(0xFFD32F2F) else Color(0xFF00B0FF),
                            contentColor = if (status.running) Color.White else Color.Black,
                        ),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Text(
                            text = if (status.running) "Stop Server" else "Start Server",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    if (status.running) {
                        Text(
                            text = "Stop server to change bind or port.",
                            fontSize = 11.sp,
                            color = Color(0xFF888888),
                        )
                    }
                }

                status.error?.let { err ->
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = err,
                        color = Color(0xFFFF6E6E),
                        fontSize = 11.sp,
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(color = Color(0xFF2B2B2B))
                Spacer(modifier = Modifier.height(12.dp))

                // Bind Scope selector
                Text("Bind Scope", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = Color.White)
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BindScope.entries.forEach { scopeOption ->
                        val selected = config.bindScope == scopeOption
                        FilterChip(
                            selected = selected,
                            enabled = !status.running,
                            onClick = {
                                val nextHttps = if (scopeOption == BindScope.LAN) true else config.useHttps
                                saveAndApply(config.copy(bindScope = scopeOption, useHttps = nextHttps))
                            },
                            label = {
                                Text(
                                    text = if (scopeOption == BindScope.LOOPBACK) "Loopback (127.0.0.1)" else "LAN (0.0.0.0)",
                                    fontSize = 11.sp,
                                )
                            },
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Port input
                OutlinedTextField(
                    value = portInput,
                    onValueChange = { raw ->
                        val digits = raw.filter { it.isDigit() }.take(5)
                        portInput = digits
                        digits.toIntOrNull()?.let { p ->
                            if (p in LocalApiServerConfig.MIN_PORT..LocalApiServerConfig.MAX_PORT) {
                                saveAndApply(config.copy(port = p))
                            }
                        }
                    },
                    enabled = !status.running,
                    label = { Text("Port (1024–65535)", fontSize = 11.sp) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(modifier = Modifier.height(10.dp))

                // HTTPS / TLS toggle
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("HTTPS / TLS", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = Color.White)
                        Text(
                            text = if (config.bindScope == BindScope.LAN) {
                                "Recommended for LAN / Tailnet using a locally generated self-signed certificate."
                            } else {
                                "Optional on loopback; uses a locally generated self-signed X.509 certificate."
                            },
                            fontSize = 11.sp,
                            color = Color(0xFFAAAAAA),
                        )
                    }
                    CompactSwitch(
                        checked = config.useHttps,
                        enabled = !status.running,
                        onCheckedChange = { saveAndApply(config.copy(useHttps = it)) },
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Optional Wake Lock toggle
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Keep CPU Awake", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = Color.White)
                        Text(
                            text = "Holds a partial wake lock while the server is running for reliable LAN access.",
                            fontSize = 11.sp,
                            color = Color(0xFFAAAAAA),
                        )
                    }
                    CompactSwitch(
                        checked = config.keepWakeLock,
                        enabled = !status.running,
                        onCheckedChange = { saveAndApply(config.copy(keepWakeLock = it)) },
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Opt-in Audit-Only Upstream Web API Proxy toggle (SEC-08.3)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = "Proxy External Web APIs (Auditing Only)",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color.White,
                        )
                        Text(
                            text = "Off by default (on-device models only). Centralized BindX auditing is the sole intended use case—proxying external Web APIs through this device otherwise adds unnecessary latency and processing overhead.",
                            fontSize = 11.sp,
                            color = Color(0xFFAAAAAA),
                        )
                    }
                    CompactSwitch(
                        checked = config.allowUpstreamWebApiProxy,
                        onCheckedChange = { saveAndApply(config.copy(allowUpstreamWebApiProxy = it)) },
                    )
                }

                // TLS Fingerprint + .crt Export
                if (config.useHttps) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Surface(
                        color = Color(0xFF141414),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(
                                text = "Self-Signed TLS Certificate",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                            )
                            status.certFingerprintSha256?.let { fp ->
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "SHA-256: $fp",
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = Color(0xFFAAAAAA),
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        val certFile = withContext(Dispatchers.IO) {
                                            runCatching { LocalApiServerService.exportCertFile(context, app) }.getOrNull()
                                        }
                                        if (certFile != null) {
                                            shareCertFile(context, certFile)
                                        } else {
                                            Toast.makeText(context, "Failed to export TLS certificate", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                },
                                border = BorderStroke(1.dp, Color(0xFF333333)),
                                shape = RoundedCornerShape(8.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Share,
                                    contentDescription = "Export .crt",
                                    tint = Color.White,
                                    modifier = Modifier.size(14.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Export .crt Certificate", fontSize = 11.sp, color = Color.White)
                            }
                        }
                    }
                }

                LocalApiClientsSection(app = app, baseUrl = displayBaseUrl)

                // Live Recent Requests Log
                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(color = Color(0xFF2B2B2B))
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Recent Requests (${recentRequests.size})",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                    if (recentRequests.isNotEmpty()) {
                        TextButton(
                            onClick = { LocalApiServerStateHolder.clearRecentRequests() },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text("Clear", fontSize = 11.sp, color = Color(0xFFAAAAAA))
                        }
                    }
                }
                if (recentRequests.isEmpty()) {
                    Text(
                        text = "No requests received yet.",
                        fontSize = 11.sp,
                        color = Color(0xFF888888),
                    )
                } else {
                    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        recentRequests.take(10).forEach { entry ->
                            val isInFlight = entry.statusCode == 0
                            val statusBg = when {
                                isInFlight -> Color(0xFF1A2F42)
                                entry.statusCode in 200..299 -> Color(0xFF0E3A24)
                                entry.statusCode in 400..499 -> Color(0xFF3E2D12)
                                else -> Color(0xFF421D1D)
                            }
                            val statusFg = when {
                                isInFlight -> Color(0xFF80D8FF)
                                entry.statusCode in 200..299 -> Color(0xFF00E676)
                                entry.statusCode in 400..499 -> Color(0xFFFFD54F)
                                else -> Color(0xFFFF8A80)
                            }
                            val statusText = if (isInFlight) "LIVE" else entry.statusCode.toString()
                            val sizeLabel = when {
                                entry.bodyBytes >= 1024 -> " • %.1fKB".format(entry.bodyBytes / 1024.0)
                                entry.bodyBytes > 0 -> " • ${entry.bodyBytes}B"
                                else -> ""
                            }
                            Surface(
                                color = Color(0xFF141414),
                                shape = RoundedCornerShape(6.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(modifier = Modifier.padding(8.dp)) {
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
                                            Surface(color = statusBg, shape = RoundedCornerShape(4.dp)) {
                                                Text(
                                                    text = statusText,
                                                    color = statusFg,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                                )
                                            }
                                            Text(
                                                text = "${entry.method} ${entry.path}",
                                                color = Color.White,
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 11.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Text(
                                            text = if (isInFlight) {
                                                "${timeFmt.format(Date(entry.timestampMs))}$sizeLabel"
                                            } else {
                                                "${timeFmt.format(Date(entry.timestampMs))}$sizeLabel • ${entry.durationMs}ms"
                                            },
                                            color = Color(0xFF888888),
                                            fontSize = 10.sp,
                                        )
                                    }
                                    entry.detail?.takeIf { it.isNotBlank() }?.let { d ->
                                        Spacer(modifier = Modifier.height(3.dp))
                                        Text(
                                            text = d,
                                            color = if (entry.statusCode >= 400) Color(0xFFFF8A80) else Color(0xFF80D8FF),
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                extraContent()
            }
        }
    }
}

private fun copyToClipboard(context: Context, label: String, value: String) {
    val cm = context.getSystemService(ClipboardManager::class.java) ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, value))
    Toast.makeText(context, "Copied $label", Toast.LENGTH_SHORT).show()
}

private fun shareCertFile(context: Context, certFile: java.io.File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", certFile)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "application/x-x509-ca-cert"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, "BindX Local API Server TLS Certificate")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "Export BindX TLS Certificate (.crt)"))
}
