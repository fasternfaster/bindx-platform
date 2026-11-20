package org.bindx.manager.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import org.bindx.runtime.common.ui.CommonFormatBadge
import org.bindx.runtime.common.ui.CommonModalityBadge
import org.bindx.runtime.common.ui.ToolCallCapability
import org.bindx.runtime.common.ui.FavoriteCardMark
import org.bindx.runtime.common.ui.InfoTooltipDialog

/**
 * Renders an external Web API model card with visual parity to ModelCatalogCard:
 * - Author: Friendly API Name
 * - Model Name: Human-readable display title (with raw ID shown in detail/subtitle)
 * - Capabilities & Context: Modality chips (Text, Vision, STT, etc.) and resolved context window size
 * - Card Metadata Badges & Details: Pricing/Free Tier chips, deprecation warning, ownership, description
 */
@Composable
fun ApiModelCatalogCard(
    model: RegisteredApiModel,
    endpoint: WebApiEndpoint?,
    onOpenDetails: () -> Unit,
    modifier: Modifier = Modifier,
    liveness: org.bindx.manager.cloud.EndpointLiveness? = null,
    favoriteTags: List<String> = emptyList(),
) {
    val authorLabel = endpoint?.name ?: model.author
    val isChecking = liveness == null
    val isDisconnected = liveness != null && (!liveness.isAccessible || liveness.error != null)
    val badgeText = when {
        isDisconnected -> "☁️❌ API"
        isChecking -> "☁️⏳ API"
        else -> "☁️ API"
    }
    val badgeColor = when {
        isDisconnected -> Color(0xFFFF5252)
        isChecking -> Color(0xFFFFB74D)
        else -> Color(0xFF80D8FF)
    }
    val badgeBg = when {
        isDisconnected -> Color(0xFFFF5252).copy(alpha = 0.15f)
        isChecking -> Color(0xFFFFB74D).copy(alpha = 0.15f)
        else -> Color(0xFF1E2836)
    }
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
    var showApiExplainer by remember { mutableStateOf(false) }

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF242424)),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
            .fillMaxWidth()
            .clickable { onOpenDetails() },
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // Line 1: Author (API Name) & Owner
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
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (!ownedBy.isNullOrBlank()) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = ownedBy,
                        fontSize = 11.sp,
                        color = Color(0xFF888888),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Line 2: Display Title & Modality Badges
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (favoriteTags.isNotEmpty()) {
                        FavoriteCardMark(favoriteTags)
                        Spacer(modifier = Modifier.width(6.dp))
                    }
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
                        callsTools = endpoint != null && ToolCallCapability.showsIcon(
                            ToolCallCapability.fact(
                                "API",
                                "",
                                webApi = true,
                                protocol = endpoint.protocol.name,
                                ggufSupportsTools = null,
                            ),
                        ),
                    )
                }
            }

            // Line 3: Format & Context Window with API Tag
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f, fill = false),
                ) {
                    CommonFormatBadge(formatLabel = endpoint?.protocol?.displayName ?: "API")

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

                // 3rd row right: Interactive Cloud API target chip
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = badgeBg,
                    border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.5f)),
                    modifier = Modifier.clickable { showApiExplainer = true },
                ) {
                    Text(
                        text = badgeText,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = badgeColor,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }

            // Metadata Chips (Pricing, Free Tier, Expiration)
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
        }
    }

    if (showApiExplainer) {
        val epName = endpoint?.name ?: model.author
        val title = when {
            isDisconnected -> "Web API Disconnected"
            isChecking -> "Checking Connectivity"
            else -> "Web API Model"
        }
        val infoText = when {
            isDisconnected -> {
                val err = liveness?.error?.takeIf { it.isNotBlank() } ?: "Endpoint server is unreachable or timed out."
                "Failed to communicate with $epName:\n\n$err\n\nPlease check that the endpoint URL is correct and the server is running."
            }

            isChecking -> {
                "Connectivity check in progress for $epName. Verifying endpoint reachability and model availability..."
            }

            else -> {
                "This model is hosted remotely and accessed over $epName (${endpoint?.protocol?.displayName ?: "API"}). All prompt requests and token streams pass securely through the Model Manager gateway without giving internet permissions to the core BindX daemon."
            }
        }
        InfoTooltipDialog(
            title = title,
            infoText = infoText,
            onDismiss = { showApiExplainer = false },
        )
    }
}
