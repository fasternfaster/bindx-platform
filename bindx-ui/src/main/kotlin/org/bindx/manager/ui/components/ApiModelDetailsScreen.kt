package org.bindx.manager.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.manager.cloud.RegisteredApiModel
import org.bindx.manager.cloud.WebApiEndpoint
import org.bindx.runtime.common.ui.CommonModalityBadge
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

/**
 * Details sheet for a registered external Web API model.
 * Displays upstream details, endpoint base URL, context limits, pricing, deprecation, and actions.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ApiModelDetailsScreen(
    model: RegisteredApiModel,
    endpoint: WebApiEndpoint?,
    onBack: () -> Unit,
    onTestInPlayground: () -> Unit,
    onTuneInHub: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(enabled = true, onBack = onBack)
    var showDeleteConfirm by remember { mutableStateOf(false) }

    val authorLabel = endpoint?.name ?: model.author
    val isFreeTier = model.extraMetadata["is_free_tier"] == "true"
    val pricing = model.extraMetadata["pricing"]
    val expiration = model.extraMetadata["expiration_date"]
    val ownedBy = model.extraMetadata["owned_by"]
    val description = model.extraMetadata["description"]

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScrollWithIndicator(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Top navigation bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = Color.White,
                )
            }

            Surface(
                shape = RoundedCornerShape(4.dp),
                color = Color(0xFF3E2723),
                border = BorderStroke(1.dp, Color(0xFFFFB74D).copy(alpha = 0.5f)),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Cloud,
                        contentDescription = null,
                        tint = Color(0xFFFFB74D),
                        modifier = Modifier.size(13.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "☁️ External Web API",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFFFB74D),
                    )
                }
            }
        }

        // Header
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = authorLabel,
                color = Color(0xFFB0BEC5),
                fontSize = 13.sp,
            )
            Text(
                text = model.displayName,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
            Text(
                text = "Model ID: ${model.modelId}",
                fontSize = 12.sp,
                color = Color(0xFF888888),
            )
        }

        // Capabilities & Modality Section
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Capabilities & Modalities",
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    fontSize = 13.sp,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val modalityList = model.supportedModalities.toList()
                    CommonModalityBadge(
                        modalityCode = modalityList.firstOrNull() ?: "TEXT",
                        modalitiesCsv = if (modalityList.size > 1) modalityList.drop(1).joinToString(",") else "",
                    )
                    Text(
                        text = "Source: ${model.modalitySource.name}",
                        fontSize = 11.sp,
                        color = Color(0xFF80D8FF),
                    )
                }
            }
        }

        // Endpoint & Specs
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Endpoint & Protocol Specs",
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    fontSize = 13.sp,
                )

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Protocol", color = Color(0xFFAAAAAA), fontSize = 12.sp)
                    Text(endpoint?.protocol?.displayName ?: "API", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }

                if (endpoint != null) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Base URL", color = Color(0xFFAAAAAA), fontSize = 12.sp)
                        Text(endpoint.baseUrl, color = Color(0xFF80D8FF), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Context Window", color = Color(0xFFAAAAAA), fontSize = 12.sp)
                    Text("${model.contextWindow} tokens", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }

                if (model.maxOutputTokens != null && model.maxOutputTokens > 0) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Max Output Limit", color = Color(0xFFAAAAAA), fontSize = 12.sp)
                        Text("${model.maxOutputTokens} tokens", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Reasoning / Thinking", color = Color(0xFFAAAAAA), fontSize = 12.sp)
                    Text(if (model.supportsReasoning) "Supported" else "Not Supported", color = if (model.supportsReasoning) Color(0xFF00E676) else Color(0xFF888888), fontSize = 12.sp)
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Top-K Sampling", color = Color(0xFFAAAAAA), fontSize = 12.sp)
                    Text(if (model.supportsTopK) "Supported" else "Hidden (Protocol default)", color = Color.White, fontSize = 12.sp)
                }
            }
        }

        // Upstream Metadata & Description
        if (!description.isNullOrBlank() || !pricing.isNullOrBlank() || isFreeTier || !expiration.isNullOrBlank() || !ownedBy.isNullOrBlank()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Upstream Metadata",
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        fontSize = 13.sp,
                    )

                    if (isFreeTier) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = Color(0xFF1B5E20),
                            border = BorderStroke(1.dp, Color(0xFF00E676).copy(alpha = 0.6f)),
                        ) {
                            Text(
                                text = "Free Tier Eligible",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF00E676),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    } else if (!pricing.isNullOrBlank()) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Pricing", color = Color(0xFFAAAAAA), fontSize = 12.sp)
                            Text(pricing, color = Color(0xFFCFD8DC), fontSize = 12.sp)
                        }
                    }

                    if (!expiration.isNullOrBlank()) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Expiration / Deprecation", color = Color(0xFFAAAAAA), fontSize = 12.sp)
                            Text(expiration, color = Color(0xFFFFB74D), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }
                    }

                    if (!ownedBy.isNullOrBlank()) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Upstream Owner", color = Color(0xFFAAAAAA), fontSize = 12.sp)
                            Text(ownedBy, color = Color.White, fontSize = 12.sp)
                        }
                    }

                    if (!description.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = description,
                            color = Color(0xFFCCCCCC),
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                        )
                    }
                }
            }
        }

        // Action Buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = onTestInPlayground,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00B0FF), contentColor = Color.Black),
                modifier = Modifier.weight(1f),
            ) {
                Icon(imageVector = Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Test in Playground", fontWeight = FontWeight.Bold)
            }

            OutlinedButton(
                onClick = onTuneInHub,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF80D8FF)),
                modifier = Modifier.weight(1f),
            ) {
                Icon(imageVector = Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Tune in Hub")
            }
        }

        Button(
            onClick = { showDeleteConfirm = true },
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF331B1B), contentColor = Color(0xFFFF5252)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(imageVector = Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("Remove Model from BindX", fontWeight = FontWeight.Bold)
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Remove API Model?", color = Color.White, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Remove \"${model.displayName}\" from BindX? You can re-add it from Settings at any time.",
                    color = Color(0xFFCCCCCC),
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteConfirm = false
                        onRemove()
                        onBack()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF5252), contentColor = Color.White),
                ) {
                    Text("Remove", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text("Cancel", color = Color(0xFFAAAAAA))
                }
            },
            containerColor = Color(0xFF222222),
        )
    }
}
