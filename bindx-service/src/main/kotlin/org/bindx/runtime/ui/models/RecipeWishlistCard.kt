package org.bindx.runtime.ui.models

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.ui.AppIconImage
import org.bindx.runtime.data.db.RecipeWishlistEntity
import org.bindx.runtime.data.db.WishlistStatus
import org.bindx.runtime.service.RecipeWishlistManager

@Composable
fun RecipeWishlistSummaryCard(
    items: List<RecipeWishlistEntity>,
    onOpenSheet: () -> Unit,
    modifier: Modifier = Modifier,
    onAppIconClick: (String) -> Unit = {},
) {
    if (items.isEmpty()) return
    val unmetCount = items.count { it.status == WishlistStatus.UNMET || it.status == WishlistStatus.WISHLISTED }
    val metCount = items.count { it.status == WishlistStatus.MET }
    val requestingApps = items.map { it.packageName }.distinct()
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1A2533)),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, Color(0xFF4285F4)),
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenSheet),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Star,
                    contentDescription = null,
                    tint = Color(0xFF64B5F6),
                    modifier = Modifier.size(24.dp),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Model Wishlist (${items.size})",
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        fontSize = 14.sp,
                    )
                    val subtitle = buildList {
                        if (unmetCount > 0) add("$unmetCount missing requirement${if (unmetCount == 1) "" else "s"}")
                        if (metCount > 0) add("$metCount recommended")
                    }.joinToString(" • ")
                    if (subtitle.isNotEmpty()) {
                        Text(
                            text = subtitle,
                            fontSize = 12.sp,
                            color = Color(0xFFB0BEC5),
                        )
                    }
                }
                Text(
                    text = "View",
                    fontSize = 12.sp,
                    color = Color(0xFF64B5F6),
                    fontWeight = FontWeight.SemiBold,
                )
            }
            if (requestingApps.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Apps:",
                        fontSize = 11.sp,
                        color = Color(0xFF90A4AE),
                    )
                    for (pkg in requestingApps) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFF121A24),
                            border = BorderStroke(1.dp, Color(0xFF2C3E55)),
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onAppIconClick(pkg) },
                        ) {
                            AppIconImage(
                                packageName = pkg,
                                modifier = Modifier
                                    .padding(4.dp)
                                    .size(24.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun RecipeWishlistDialog(
    title: String,
    items: List<RecipeWishlistEntity>,
    isManagerInstalled: Boolean,
    onSaveToWishlist: (RecipeWishlistEntity) -> Unit,
    onDismissItem: (RecipeWishlistEntity) -> Unit,
    onOpenInManager: (List<RecipeWishlistEntity>) -> Unit,
    onClose: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Color(0xFF161D26),
        title = {
            Text(title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        },
        text = {
            if (items.isEmpty()) {
                Text(
                    text = "No active wishlist items or unmet filters.",
                    color = Color(0xFFB0BEC5),
                    fontSize = 13.sp,
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(items, key = { "${it.packageName}:${it.groupId}" }) { item ->
                        val tested = RecipeWishlistManager.testedModelIdsOf(item)
                        Surface(
                            color = Color(0xFF1E2733),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, Color(0xFF2D3A4A)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = "${item.callingAppName} • ${item.requiredModality}",
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                        modifier = Modifier.weight(1f),
                                    )
                                    val badgeColor = when (item.status) {
                                        WishlistStatus.MET -> Color(0xFF00E676)
                                        WishlistStatus.WISHLISTED -> Color(0xFF64B5F6)
                                        else -> Color(0xFFFFB74D)
                                    }
                                    Text(
                                        text = item.status,
                                        color = badgeColor,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    IconButton(
                                        onClick = { onDismissItem(item) },
                                        modifier = Modifier.size(24.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "Dismiss",
                                            tint = Color(0xFF90A4AE),
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                                if (item.purpose.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = item.purpose,
                                        color = Color(0xFFCFD8DC),
                                        fontSize = 12.sp,
                                    )
                                }
                                val filterParts = buildList {
                                    if (item.minTier.isNotBlank()) add("minTier=${item.minTier}")
                                    if (item.minContext > 0) add("minCtx=${item.minContext}")
                                    if (item.family.isNotBlank()) add("family=${item.family}")
                                    if (item.maxSizeBytes > 0L) add("maxMB=${item.maxSizeBytes / (1024 * 1024)}")
                                }
                                if (filterParts.isNotEmpty()) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "Filters: ${filterParts.joinToString(", ")}",
                                        color = Color(0xFF90A4AE),
                                        fontSize = 11.sp,
                                    )
                                }
                                if (tested.isNotEmpty()) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "Tested models: ${tested.joinToString(", ")}",
                                        color = Color(0xFF80D8FF),
                                        fontSize = 11.sp,
                                    )
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                                ) {
                                    if (item.status == WishlistStatus.MET) {
                                        OutlinedButton(
                                            onClick = { onSaveToWishlist(item) },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.BookmarkAdd,
                                                contentDescription = null,
                                                modifier = Modifier.size(14.dp),
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("Wishlist", fontSize = 11.sp)
                                        }
                                    }
                                    Button(
                                        onClick = { onOpenInManager(listOf(item)) },
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1976D2)),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    ) {
                                        Text(
                                            text = if (isManagerInstalled) "Find in Manager" else "Get Manager",
                                            fontSize = 11.sp,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (items.size > 1) {
                Button(
                    onClick = { onOpenInManager(items) },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1976D2)),
                ) {
                    Text(if (isManagerInstalled) "Search All in Manager" else "Get Manager", fontSize = 12.sp)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onClose) {
                Text("Close", color = Color(0xFFB0BEC5))
            }
        },
    )
}
