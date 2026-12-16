package org.bindx.runtime.ui.apps

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.ui.AppIconImage
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.ui.components.ModalityChip

/**
 * Shared connected-app row used by ManageConnectedAppsScreen and AppsTabContent.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConnectedAppCard(
    appItem: AuthorizedApp,
    onManageApp: (AuthorizedApp) -> Unit,
    onRevokeApp: (AuthorizedApp) -> Unit,
    modifier: Modifier = Modifier,
    showEmptyModalitiesPlaceholder: Boolean = true,
    wishlistItems: List<org.bindx.runtime.data.db.RecipeWishlistEntity> = emptyList(),
    onOpenWishlist: (() -> Unit)? = null,
    isHighlighted: Boolean = false,
    onApproveApp: ((AuthorizedApp) -> Unit)? = null,
) {
    val isPending = appItem.isPendingApproval()
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (isHighlighted) Color(0xFF1E2D3D) else Color(0xFF1B232E),
        ),
        shape = RoundedCornerShape(12.dp),
        border =
            BorderStroke(
                if (isHighlighted) 2.dp else 1.dp,
                when {
                    isHighlighted -> Color(0xFF4FC3F7)
                    isPending -> Color(0xFFFFB74D)
                    appItem.isBlocked -> Color(0xFFFF5252)
                    else -> Color(0xFF2C3847)
                },
            ),
        modifier =
            modifier
                .fillMaxWidth()
                .clickable { onManageApp(appItem) },
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIconImage(packageName = appItem.packageName, modifier = Modifier.size(44.dp))
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = appItem.appName,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            fontSize = 15.sp,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = when {
                                isPending -> Color(0xFF3E2D12)
                                appItem.isBlocked -> Color(0xFF421D1D)
                                else -> Color(0xFF1B3828)
                            },
                        ) {
                            Text(
                                text = when {
                                    isPending -> "Pending Approval"
                                    appItem.isBlocked -> "Blocked"
                                    else -> "Authorized"
                                },
                                color = when {
                                    isPending -> Color(0xFFFFD54F)
                                    appItem.isBlocked -> Color(0xFFFF8A80)
                                    else -> Color(0xFF00E676)
                                },
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                        if (appItem.isWebApiClient()) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = Color(0xFF1A2F42),
                            ) {
                                Text(
                                    text = "Web API Client",
                                    color = Color(0xFF80D8FF),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = if (isPending) "Waiting for approval" else appItem.packageName,
                        fontSize = 11.sp,
                        color = Color(0xFF90A4AE),
                    )
                }
                if (isPending && onApproveApp != null) {
                    OutlinedButton(
                        onClick = { onApproveApp(appItem) },
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        border = BorderStroke(1.dp, Color(0xFF00E676).copy(alpha = 0.7f)),
                    ) {
                        Text("Approve", fontSize = 12.sp, color = Color(0xFF00E676), fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                }
                OutlinedButton(
                    onClick = { onRevokeApp(appItem) },
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    border = BorderStroke(1.dp, Color(0xFFFF5252).copy(alpha = 0.6f)),
                ) {
                    Text("Revoke", fontSize = 12.sp, color = Color(0xFFFF5252), fontWeight = FontWeight.SemiBold)
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = Color(0xFF253140))
            Spacer(modifier = Modifier.height(8.dp))

            Text("Allowed Modalities:", fontSize = 11.sp, color = Color(0xFFB0BEC5), fontWeight = FontWeight.Medium)
            Spacer(modifier = Modifier.height(4.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val mods = appItem.allowedModalities.split(",").filter { it.isNotBlank() }
                if (mods.isEmpty() && showEmptyModalitiesPlaceholder) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = Color(0xFF222222),
                    ) {
                        Text(
                            text = "None",
                            fontSize = 10.sp,
                            color = Color.Gray,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                } else {
                    for (mod in mods) {
                        ModalityChip(modality = mod.trim(), compact = true)
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Daily Quota: ${appItem.dailyQuotaLabel()}",
                    fontSize = 11.sp,
                    color = Color(0xFF90A4AE),
                )
                Text(
                    text = if (appItem.allowWebApi) "Web API Access: Allowed" else "Web API Access: Disabled",
                    fontSize = 11.sp,
                    color = if (appItem.allowWebApi) Color(0xFF80D8FF) else Color(0xFF78909C),
                )
            }

            if (wishlistItems.isNotEmpty() && onOpenWishlist != null) {
                Spacer(modifier = Modifier.height(8.dp))
                HorizontalDivider(color = Color(0xFF253140))
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "This app has missing requirements",
                        fontSize = 12.sp,
                        color = Color(0xFFFFD54F),
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = { onOpenWishlist() },
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        border = BorderStroke(1.dp, Color(0xFF4FC3F7).copy(alpha = 0.8f)),
                    ) {
                        Text(
                            text = "View",
                            fontSize = 12.sp,
                            color = Color(0xFF4FC3F7),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}
