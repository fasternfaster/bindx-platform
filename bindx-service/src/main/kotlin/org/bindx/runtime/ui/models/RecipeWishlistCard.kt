package org.bindx.runtime.ui.models

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.ui.AppIconImage
import org.bindx.runtime.common.ui.CommonModalityBadge
import org.bindx.runtime.common.ui.CommonTierBadge
import org.bindx.runtime.common.ui.InfoTooltipDialog
import org.bindx.runtime.common.ui.modalityExplainer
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
    val groupedSummary = items.groupBy {
        Triple(it.packageName, it.requiredModality.trim().uppercase(), it.minTier.trim().uppercase())
    }
    val totalGroups = groupedSummary.size
    val metCount = groupedSummary.values.count { group -> group.all { it.status == WishlistStatus.MET } }
    val unmetCount = totalGroups - metCount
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
                        text = "Model Wishlist ($totalGroups)",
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
                    text = "Tap to view",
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
                            if (pkg == RecipeWishlistManager.USER_WISHLIST_PACKAGE) {
                                Icon(
                                    imageVector = Icons.Default.Star,
                                    contentDescription = RecipeWishlistManager.USER_WISHLIST_NAME,
                                    tint = Color(0xFF64B5F6),
                                    modifier = Modifier
                                        .padding(4.dp)
                                        .size(24.dp),
                                )
                            } else {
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
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RecipeWishlistDialog(
    title: String,
    items: List<RecipeWishlistEntity>,
    isManagerInstalled: Boolean,
    onSaveToWishlist: (RecipeWishlistEntity, String) -> Unit,
    onDismissItem: (RecipeWishlistEntity, String) -> Unit,
    onSearchModelInManager: (RecipeWishlistEntity, String) -> Unit,
    onOpenInManager: (List<RecipeWishlistEntity>) -> Unit,
    onDismissAll: (List<RecipeWishlistEntity>) -> Unit = {},
    onClose: () -> Unit,
) {
    var showLegendDialog by remember { mutableStateOf(false) }
    var pendingDismissAll by remember { mutableStateOf<Pair<String, List<RecipeWishlistEntity>>?>(null) }
    var activeHelpInfo by remember { mutableStateOf<Pair<String, String>?>(null) }

    androidx.activity.compose.BackHandler(onBack = onClose)
    Surface(
        color = Color(0xFF0E141B),
        modifier = Modifier.fillMaxSize(),
    ) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
            containerColor = Color(0xFF0E141B),
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = title.replace("Recipe", "Model", ignoreCase = true),
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF151C24)),
                    actions = {
                        IconButton(onClick = { showLegendDialog = true }) {
                            Icon(
                                imageVector = Icons.Default.Info,
                                contentDescription = "Action legend",
                                tint = Color(0xFF4FC3F7),
                            )
                        }
                        IconButton(onClick = onClose) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close",
                                tint = Color(0xFFB0BEC5),
                            )
                        }
                    },
                )
            },
            bottomBar = {
                val actionable = items.filter { it.status != WishlistStatus.MET }
                if (actionable.isNotEmpty()) {
                    Surface(
                        color = Color(0xFF151C24),
                        border = BorderStroke(1.dp, Color(0xFF233040)),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Button(
                                onClick = { onOpenInManager(actionable) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFF01875F),
                                    contentColor = Color.White,
                                ),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Search,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if (isManagerInstalled) {
                                        "Find All Missing in BindX Manager"
                                    } else {
                                        "Get BindX Manager to Download"
                                    },
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                )
                            }
                        }
                    }
                }
            },
        ) { innerPadding ->
            if (items.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "All model requirements are satisfied.",
                        color = Color(0xFFB0BEC5),
                        fontSize = 14.sp,
                    )
                }
            } else {
                val savedModelKeys = remember(items) {
                    items
                        .filter { it.packageName == RecipeWishlistManager.USER_WISHLIST_PACKAGE }
                        .map { saved ->
                            val label = RecipeWishlistManager.testedModelIdsOf(saved).firstOrNull().orEmpty().lowercase()
                            "${saved.requiredModality}:$label"
                        }
                        .toSet()
                }
                val byApp = remember(items) { items.groupBy { it.packageName } }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(horizontal = 16.dp),
                    contentPadding = PaddingValues(vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    byApp.forEach { (pkg, appItems) ->
                        item(key = "app-header-$pkg") {
                            val appName = appItems.firstOrNull()?.callingAppName ?: pkg
                            val groupedByCombo = appItems.groupBy {
                                it.requiredModality.trim().uppercase() to it.minTier.trim().uppercase()
                            }
                            val metGroups = groupedByCombo.values.filter { group ->
                                group.all { it.status == WishlistStatus.MET }
                            }
                            val metGroupCount = metGroups.size
                            val unmetGroupCount = groupedByCombo.size - metGroupCount

                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                // Requesting app shown ONCE at top of its section
                                Surface(
                                    color = Color(0xFF17202A),
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, Color(0xFF283546)),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (pkg == RecipeWishlistManager.USER_WISHLIST_PACKAGE) {
                                            Surface(
                                                color = Color(0xFF1E2D3D),
                                                shape = RoundedCornerShape(8.dp),
                                                modifier = Modifier.size(36.dp),
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Star,
                                                    contentDescription = RecipeWishlistManager.USER_WISHLIST_NAME,
                                                    tint = Color(0xFF64B5F6),
                                                    modifier = Modifier.padding(7.dp),
                                                )
                                            }
                                        } else {
                                            AppIconImage(
                                                packageName = pkg,
                                                modifier = Modifier
                                                    .size(36.dp)
                                                    .clip(RoundedCornerShape(8.dp)),
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = appName,
                                                color = Color.White,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 15.sp,
                                            )
                                            Text(
                                                text = "$unmetGroupCount missing • $metGroupCount met",
                                                color = Color(0xFF90A4AE),
                                                fontSize = 12.sp,
                                            )
                                        }
                                        TextButton(
                                            onClick = { pendingDismissAll = appName to appItems },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                        ) {
                                            Text(
                                                text = "Dismiss all",
                                                color = Color(0xFFEF9A9A),
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        }
                                    }
                                }

                                // Met requirements summary at the top
                                if (metGroups.isNotEmpty()) {
                                    Surface(
                                        color = Color(0xFF13261E),
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(1.dp, Color(0xFF2E7D32).copy(alpha = 0.6f)),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(12.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Icon(
                                                    imageVector = Icons.Default.CheckCircle,
                                                    contentDescription = null,
                                                    tint = Color(0xFF00E676),
                                                    modifier = Modifier.size(16.dp),
                                                )
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text(
                                                    text = "Already Satisfied",
                                                    color = Color(0xFFA5D6A7),
                                                    fontWeight = FontWeight.SemiBold,
                                                    fontSize = 12.sp,
                                                )
                                            }
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                metGroups.forEach { group ->
                                                    val met = group.first()
                                                    Row(
                                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                    ) {
                                                        CommonModalityBadge(modalityCode = met.requiredModality)
                                                        if (met.minTier.isNotBlank()) {
                                                            CommonTierBadge(tier = met.minTier)
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                // Compact grouped tables by modality + tier combo
                                groupedByCombo.forEach { (combo, groupItems) ->
                                    val (modality, tier) = combo
                                    val isComboMet = groupItems.all { it.status == WishlistStatus.MET }
                                    Surface(
                                        color = Color(0xFF161E28),
                                        shape = RoundedCornerShape(12.dp),
                                        border = BorderStroke(1.dp, Color(0xFF283546)),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(modifier = Modifier.padding(12.dp)) {
                                            // Group header with tappable modality & tier badges + status text
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                CommonModalityBadge(modalityCode = modality)
                                                if (tier.isNotBlank()) {
                                                    CommonTierBadge(tier = tier)
                                                }
                                                Spacer(modifier = Modifier.weight(1f))
                                                if (isComboMet) {
                                                    Icon(
                                                        imageVector = Icons.Default.CheckCircle,
                                                        contentDescription = "Met",
                                                        tint = Color(0xFF00E676),
                                                        modifier = Modifier.size(15.dp),
                                                    )
                                                    Text(
                                                        text = "Met",
                                                        color = Color(0xFF00E676),
                                                        fontSize = 11.5.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                    )
                                                } else {
                                                    Text(
                                                        text = "Needs one of these",
                                                        color = Color(0xFFB0BEC5),
                                                        fontSize = 11.5.sp,
                                                        fontWeight = FontWeight.Medium,
                                                    )
                                                }
                                            }

                                            Spacer(modifier = Modifier.height(8.dp))
                                            HorizontalDivider(color = Color(0xFF233040))

                                            val modelRows = remember(groupItems) {
                                                groupItems
                                                    .flatMap { item ->
                                                        val tested = RecipeWishlistManager.testedModelIdsOf(item)
                                                        val labels = if (tested.isNotEmpty()) tested else listOf("Any matching model")
                                                        labels.map { label -> label to item }
                                                    }
                                                    .distinctBy { it.first.lowercase() }
                                            }
                                            modelRows.forEachIndexed { idx, (modelLabel, item) ->
                                                if (idx > 0) {
                                                    HorizontalDivider(color = Color(0xFF1E2835))
                                                }
                                                val key = "${item.requiredModality}:${if (modelLabel == "Any matching model") "" else modelLabel.lowercase()}"
                                                val isSaved = item.packageName == RecipeWishlistManager.USER_WISHLIST_PACKAGE || key in savedModelKeys
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(vertical = 6.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Text(
                                                        text = modelLabel,
                                                        color = Color.White,
                                                        fontSize = 12.5.sp,
                                                        fontWeight = FontWeight.Medium,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f),
                                                    )
                                                    // 4 single-icon actions
                                                    IconButton(
                                                        onClick = { onSaveToWishlist(item, modelLabel) },
                                                        modifier = Modifier.size(32.dp),
                                                    ) {
                                                        Icon(
                                                            imageVector = if (isSaved) Icons.Default.BookmarkAdded else Icons.Default.BookmarkAdd,
                                                            contentDescription = if (isSaved) "Saved in wishlist" else "Save to wishlist",
                                                            tint = if (isSaved) Color(0xFF00E676) else Color(0xFF64B5F6),
                                                            modifier = Modifier.size(18.dp),
                                                        )
                                                    }
                                                    IconButton(
                                                        onClick = { onDismissItem(item, modelLabel) },
                                                        modifier = Modifier.size(32.dp),
                                                    ) {
                                                        Icon(
                                                            imageVector = Icons.Default.Close,
                                                            contentDescription = "Ignore",
                                                            tint = Color(0xFF90A4AE),
                                                            modifier = Modifier.size(18.dp),
                                                        )
                                                    }
                                                    IconButton(
                                                        onClick = { onSearchModelInManager(item, modelLabel) },
                                                        modifier = Modifier.size(32.dp),
                                                    ) {
                                                        Icon(
                                                            imageVector = Icons.Default.Search,
                                                            contentDescription = "Find in BindX Manager",
                                                            tint = Color(0xFF00E676),
                                                            modifier = Modifier.size(18.dp),
                                                        )
                                                    }
                                                    IconButton(
                                                        onClick = {
                                                            val (fallbackTitle, fallbackDesc) = modalityExplainer(item.requiredModality)
                                                            val body = if (item.purpose.isNotBlank()) {
                                                                item.purpose
                                                            } else {
                                                                fallbackDesc
                                                            }
                                                            activeHelpInfo = "$fallbackTitle - $modelLabel" to body
                                                        },
                                                        modifier = Modifier.size(32.dp),
                                                    ) {
                                                        Icon(
                                                            imageVector = Icons.AutoMirrored.Filled.HelpOutline,
                                                            contentDescription = "Explain unlocked feature",
                                                            tint = Color(0xFFFFD54F),
                                                            modifier = Modifier.size(18.dp),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showLegendDialog) {
        AlertDialog(
            onDismissRequest = { showLegendDialog = false },
            containerColor = Color(0xFF151E29),
            titleContentColor = Color.White,
            textContentColor = Color(0xFFCFD8DC),
            title = {
                Text(
                    text = "Action Icons Legend",
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val entries = listOf(
                        Triple(Icons.Default.BookmarkAdd, Color(0xFF64B5F6), "Save as an independent wishlist item"),
                        Triple(Icons.Default.Close, Color(0xFF90A4AE), "Ignore this model or requirement"),
                        Triple(Icons.Default.Search, Color(0xFF00E676), "Find this model in BindX Manager"),
                        Triple(Icons.AutoMirrored.Filled.HelpOutline, Color(0xFFFFD54F), "Explain what functionality this unlocks"),
                    )
                    entries.forEach { (icon, tint, label) ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = tint,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = label,
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                            )
                        }
                    }
                    Text(
                        text = "Tap any modality or tier badge to see what it means.",
                        color = Color(0xFF90A4AE),
                        fontSize = 12.sp,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showLegendDialog = false }) {
                    Text("Got It", color = Color(0xFF4FC3F7), fontWeight = FontWeight.Bold)
                }
            },
        )
    }

    pendingDismissAll?.let { (targetAppName, targetItems) ->
        AlertDialog(
            onDismissRequest = { pendingDismissAll = null },
            containerColor = Color(0xFF151E29),
            titleContentColor = Color.White,
            textContentColor = Color(0xFFCFD8DC),
            title = {
                Text(
                    text = "Dismiss all for $targetAppName?",
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp,
                )
            },
            text = {
                Text(
                    text = "This will dismiss all ${targetItems.size} requirement group${if (targetItems.size == 1) "" else "s"} for $targetAppName.",
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDismissAll = null
                        onDismissAll(targetItems)
                    },
                ) {
                    Text("Dismiss All", color = Color(0xFFEF9A9A), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDismissAll = null }) {
                    Text("Cancel", color = Color(0xFF90A4AE))
                }
            },
        )
    }

    activeHelpInfo?.let { (helpTitle, helpBody) ->
        InfoTooltipDialog(
            title = helpTitle,
            infoText = helpBody,
            onDismiss = { activeHelpInfo = null },
        )
    }
}
