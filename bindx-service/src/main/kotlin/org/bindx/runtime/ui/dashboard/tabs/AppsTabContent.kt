package org.bindx.runtime.ui.dashboard.tabs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.ui.lazyScrollPositionIndicator
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.ui.apps.ConnectedAppCard

@Composable
fun AppsTabContent(
    apps: List<AuthorizedApp>,
    onManageApp: (AuthorizedApp) -> Unit,
    onRevokeApp: (AuthorizedApp) -> Unit,
    modifier: Modifier = Modifier,
    wishlistItemsByPackage: Map<String, List<org.bindx.runtime.data.db.RecipeWishlistEntity>> = emptyMap(),
    onOpenAppWishlist: (AuthorizedApp) -> Unit = {},
    highlightedPackage: String? = null,
    onApproveApp: (AuthorizedApp) -> Unit = {},
) {
    val listState = rememberLazyListState()
    LazyColumn(
        state = listState,
        modifier =
            modifier
                .fillMaxSize()
                .lazyScrollPositionIndicator(listState)
                .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(vertical = 16.dp),
    ) {
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1B232E)),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, Color(0xFF2C3847)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Default.Security,
                        contentDescription = null,
                        tint = Color(0xFF00E676),
                        modifier = Modifier.size(26.dp),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Connected Applications (${apps.size})",
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            fontSize = 14.sp,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "Control which client apps access on-device LLM, Vision, and Voice services. You retain full authority to block apps, set token quotas, or allow cloud fallback.",
                            fontSize = 12.sp,
                            color = Color(0xFFB0BEC5),
                            lineHeight = 16.sp,
                        )
                    }
                }
            }
        }

        if (apps.isEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Apps,
                            contentDescription = null,
                            tint = Color(0xFF555555),
                            modifier = Modifier.size(48.dp),
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "No Connected Apps Yet",
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            fontSize = 15.sp,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "When client applications (like Spoke Chat or Notes) connect via AIDL, a system consent prompt will request your authorization. Connected apps will appear here.",
                            fontSize = 12.sp,
                            color = Color(0xFF888888),
                            lineHeight = 16.sp,
                        )
                    }
                }
            }
        } else {
            items(
                apps,
                key = { "${it.packageName}:${it.certHash}" },
            ) { appItem ->
                ConnectedAppCard(
                    appItem = appItem,
                    onManageApp = onManageApp,
                    onRevokeApp = onRevokeApp,
                    showEmptyModalitiesPlaceholder = true,
                    wishlistItems = wishlistItemsByPackage[appItem.packageName].orEmpty(),
                    onOpenWishlist = { onOpenAppWishlist(appItem) },
                    isHighlighted = highlightedPackage == appItem.packageName,
                    onApproveApp = onApproveApp,
                )
            }
        }
    }
}
