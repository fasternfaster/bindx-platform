package org.bindx.runtime.common.ui.report

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AiReportCategory(val wireValue: String, val label: String) {
    OFFENSIVE("offensive", "Offensive or inappropriate"),
    HARMFUL("harmful", "Harmful or unsafe"),
    INACCURATE("inaccurate", "Inaccurate or broken output"),
    OTHER("other", "Other"),
}

data class AiContentReportPayload(
    val appId: String,
    val appVersion: String,
    val modelId: String,
    val modality: String,
    val category: AiReportCategory,
    val note: String = "",
    val snippet: String = "",
) {
    fun toJsonString(): String {
        return buildString {
            append('{')
            append("\"appId\":\"").append(escapeJson(appId.trim().take(64))).append("\",")
            append("\"appVersion\":\"").append(escapeJson(appVersion.trim().take(32))).append("\",")
            append("\"modelId\":\"").append(escapeJson(modelId.trim().take(128))).append("\",")
            append("\"modality\":\"").append(escapeJson(modality.trim().take(32))).append("\",")
            append("\"category\":\"").append(category.wireValue).append("\",")
            append("\"note\":\"").append(escapeJson(note.trim().take(500))).append("\",")
            append("\"snippet\":\"").append(escapeJson(snippet.trim().take(800))).append("\"")
            append('}')
        }
    }

    private fun escapeJson(value: String): String = buildString(value.length) {
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) append(String.format("\\u%04x", ch.code)) else append(ch)
            }
        }
    }
}

object AiContentReportClient {
    const val DEFAULT_ENDPOINT = "https://www.bindx.dev/api/report"

    internal fun isAcceptedReportResponse(
        code: Int,
        contentType: String?,
        body: String,
    ): Boolean {
        if (code !in 200..299) return false
        val isJson = contentType?.lowercase()?.contains("application/json") == true
        if (!isJson) return false
        val compact = body.replace(Regex("\\s+"), "")
        return compact.contains("\"ok\":true")
    }

    suspend fun submit(
        payload: AiContentReportPayload,
        endpoint: String = DEFAULT_ENDPOINT,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                instanceFollowRedirects = false
                connectTimeout = 10_000
                readTimeout = 10_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
            }
            try {
                conn.outputStream.use { out ->
                    out.write(payload.toJsonString().toByteArray(Charsets.UTF_8))
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                if (!isAcceptedReportResponse(code, conn.contentType, body)) {
                    error("Report endpoint unavailable (HTTP $code)")
                }
            } finally {
                conn.disconnect()
            }
        }
    }
}

/**
 * Compact overflow (⋮) menu for generated AI outputs that opens an in-app Report content dialog.
 */
@Composable
fun AiContentReportOverflowButton(
    appId: String,
    appVersion: String,
    modelId: String,
    modality: String,
    responseSnippet: String,
    iconTint: Color,
    modifier: Modifier = Modifier,
    buttonSize: Dp = 28.dp,
    iconSize: Dp = 16.dp,
    extraItems: (@Composable (dismiss: () -> Unit) -> Unit)? = null,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    var showDialog by remember { mutableStateOf(false) }

    Box(modifier = modifier) {
        IconButton(
            onClick = { menuExpanded = true },
            modifier = Modifier.size(buttonSize),
        ) {
            Icon(
                imageVector = Icons.Default.MoreVert,
                contentDescription = "More options",
                tint = iconTint,
                modifier = Modifier.size(iconSize),
            )
        }
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
        ) {
            extraItems?.invoke { menuExpanded = false }
            DropdownMenuItem(
                text = { Text("Report content") },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Flag,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                onClick = {
                    menuExpanded = false
                    showDialog = true
                },
            )
        }
    }

    if (showDialog) {
        AiContentReportDialog(
            appId = appId,
            appVersion = appVersion,
            modelId = modelId,
            modality = modality,
            responseSnippet = responseSnippet,
            onDismiss = { showDialog = false },
        )
    }
}

@Composable
private fun AiContentReportDialog(
    appId: String,
    appVersion: String,
    modelId: String,
    modality: String,
    responseSnippet: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedCategory by remember { mutableStateOf(AiReportCategory.OFFENSIVE) }
    var note by remember { mutableStateOf("") }
    var includeSnippet by remember { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!submitting) onDismiss() },
        title = { Text("Report AI content") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Local models run on your device. Submitting sends this report to bindx.dev so catalog models can be reviewed; BindX itself stays offline.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(4.dp))
                AiReportCategory.entries.forEach { category ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !submitting) { selectedCategory = category }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = selectedCategory == category,
                            onClick = { if (!submitting) selectedCategory = category },
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = category.label,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                OutlinedTextField(
                    value = note,
                    onValueChange = { if (it.length <= 500) note = it },
                    label = { Text("Optional details") },
                    enabled = !submitting,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (responseSnippet.isNotBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !submitting) { includeSnippet = !includeSnippet }
                            .padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = includeSnippet,
                            onCheckedChange = { if (!submitting) includeSnippet = it },
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Include response snippet",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !submitting,
                onClick = {
                    submitting = true
                    val payload = AiContentReportPayload(
                        appId = appId,
                        appVersion = appVersion,
                        modelId = modelId,
                        modality = modality,
                        category = selectedCategory,
                        note = note,
                        snippet = if (includeSnippet) responseSnippet else "",
                    )
                    scope.launch {
                        val result = AiContentReportClient.submit(payload)
                        submitting = false
                        if (result.isSuccess) {
                            Toast.makeText(context, "Report submitted. Thank you.", Toast.LENGTH_SHORT).show()
                            onDismiss()
                        } else {
                            Toast.makeText(
                                context,
                                "Could not send report (${result.exceptionOrNull()?.message ?: "network error"})",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                },
            ) {
                Text(if (submitting) "Sending..." else "Submit")
            }
        },
        dismissButton = {
            TextButton(
                enabled = !submitting,
                onClick = onDismiss,
            ) {
                Text("Cancel")
            }
        },
    )
}
