package org.bindx.manager.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.manager.cloud.ModalitySource
import org.bindx.manager.cloud.RegisteredApiModel
import org.bindx.manager.cloud.WebApiEndpoint
import org.bindx.runtime.common.ui.CommonModalityBadge
import org.bindx.runtime.common.ui.commonModalityColor
import org.bindx.runtime.common.ui.commonModalityIcon

/**
 * Renders an external Web API model card with visual parity to ModelCatalogCard:
 * - Author: Friendly API Name
 * - Model Name: Human-readable display title (with raw ID shown in detail/subtitle)
 * - Capabilities & Context: Modality chips (Text, Vision, STT, etc.) and resolved context window size
 * - Card Metadata Badges & Details: Pricing/Free Tier chips, deprecation warning, ownership, description
 * - Quick Actions: Test in Playground, Tune in Hub, Remove
 */
@Composable
fun ApiModelCatalogCard(
    model: RegisteredApiModel,
    endpoint: WebApiEndpoint?,
    onOpenDetails: () -> Unit,
    onTestInPlayground: () -> Unit,
    onTuneInHub: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showDeleteConfirm by remember { mutableStateOf(false) }

    val authorLabel = endpoint?.name ?: model.author
    val displayContext = when {
        model.contextWindow >= 1_000_000 -> "${model.contextWindow / 1_000_000}M"
        model.contextWindow >= 1000 -> "${model.contextWindow / 1000}k"
        else -> "${model.contextWindow}"
    }

    val isFreeTier = model.extraMetadata["is_free_tier"] == "true"
    val pricing = model.extraMetadata["pricing"]
    val expiration = model.extraMetadata["expiration_date"]
    val ownedBy = model.extraMetadata["owned_by"]
    val description = model.extraMetadata["description"]

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF242424)),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
            .fillMaxWidth()
            .clickable { onOpenDetails() },
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Line 1: Author (API Name) & Remote Cloud Badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = authorLabel,
                    color = Color(0xFFB0BEC5),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = Color(0xFF3E2723),
                    border = BorderStroke(1.dp, Color(0xFFFFB74D).copy(alpha = 0.5f)),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Cloud,
                            contentDescription = null,
                            tint = Color(0xFFFFB74D),
                            modifier = Modifier.size(11.dp),
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = "☁️ API",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFFFFB74D),
                        )
                    }
                }
            }

            // Line 2: Display Title & Modality Badges
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f, fill = false)) {
                    Text(
                        text = model.displayName,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (model.displayName != model.modelId) {
                        Text(
                            text = model.modelId,
                            color = Color(0xFF888888),
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val modalityList = model.supportedModalities.toList()
                    CommonModalityBadge(
                        modalityCode = modalityList.firstOrNull() ?: "TEXT",
                        modalitiesCsv = if (modalityList.size > 1) modalityList.drop(1).joinToString(",") else "",
                    )
                }
            }

            // Line 3: Format & Context Window
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = Color(0xFF2C323D),
                    border = BorderStroke(1.dp, Color(0xFF3F4756)),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = endpoint?.protocol?.displayName ?: "API",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color(0xFF80D8FF),
                        )
                    }
                }

                Text(
                    text = "• Context $displayContext",
                    fontSize = 11.sp,
                    color = Color(0xFFAAAAAA),
                )

                if (model.maxOutputTokens != null && model.maxOutputTokens > 0) {
                    Text(
                        text = "• Max Out ${model.maxOutputTokens}",
                        fontSize = 11.sp,
                        color = Color(0xFF888888),
                    )
                }
            }

            // Metadata Chips (Pricing, Free Tier, Expiration, Owned By)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (isFreeTier) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = Color(0xFF1B5E20),
                        border = BorderStroke(1.dp, Color(0xFF00E676).copy(alpha = 0.6f)),
                    ) {
                        Text(
                            text = "Free Tier",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF00E676),
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                        )
                    }
                } else if (!pricing.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = Color(0xFF263238),
                        border = BorderStroke(1.dp, Color(0xFF78909C)),
                    ) {
                        Text(
                            text = pricing,
                            fontSize = 10.sp,
                            color = Color(0xFFCFD8DC),
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                        )
                    }
                }

                if (!expiration.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = Color(0xFF4A148C),
                        border = BorderStroke(1.dp, Color(0xFFBA68C8)),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = null,
                                tint = Color(0xFFFFB74D),
                                modifier = Modifier.size(10.dp),
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(
                                text = "Exp: $expiration",
                                fontSize = 10.sp,
                                color = Color(0xFFE1BEE7),
                            )
                        }
                    }
                }

                if (!ownedBy.isNullOrBlank()) {
                    Text(
                        text = "Owner: $ownedBy",
                        fontSize = 10.sp,
                        color = Color(0xFF888888),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Description preview if available
            if (!description.isNullOrBlank()) {
                Text(
                    text = description,
                    fontSize = 11.sp,
                    color = Color(0xFF9E9E9E),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            HorizontalDivider(color = Color(0xFF333333))

            // Line 4: Action Buttons (Test in Playground, Tune in Hub, Remove)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onTestInPlayground,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00B0FF), contentColor = Color.Black),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp),
                    ) {
                        Icon(imageVector = Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Test", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }

                    OutlinedButton(
                        onClick = onTuneInHub,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF80D8FF)),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp),
                    ) {
                        Icon(imageVector = Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Tune", fontSize = 11.sp)
                    }
                }

                IconButton(
                    onClick = { showDeleteConfirm = true },
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Remove API Model",
                        tint = Color(0xFFFF5252),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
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
