package org.bindx.manager.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.manager.ui.data.CatalogCuratedSet
import org.bindx.manager.ui.model.CatalogModel
import org.bindx.runtime.common.ui.ModelNameSearchField
import org.bindx.runtime.common.ui.formatModelListCount
import org.bindx.runtime.common.ui.matchesNameQuery
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

/**
 * Full-screen suite view for one curated set: badge heading, description, highlights, and every model as a catalog card
 * (its own `HF` button opens the Hugging Face model page externally).
 */
@Composable
fun CuratedSetDetailPanel(
    curatedSet: CatalogCuratedSet,
    deviceSoc: String,
    isFolderSelected: Boolean,
    installedModelIds: Set<String>,
    modifier: Modifier = Modifier,
    onBack: () -> Unit,
    onOpenModelDetails: ((CatalogModel) -> Unit)? = null,
    onDownloadSet: () -> Unit,
    onDownloadModel: (CatalogModel) -> Unit,
) {
    androidx.activity.compose.BackHandler(enabled = true, onBack = onBack)
    val theme = remember(curatedSet.id, curatedSet.badge) { resolveCuratedSetColors(curatedSet) }
    val totalSize = remember(curatedSet.models) { curatedSetTotalText(curatedSet.models) }
    val isComplete = remember(curatedSet.models, installedModelIds) { curatedSetIsComplete(curatedSet.models, installedModelIds) }
    var nameQuery by rememberSaveable(curatedSet.id) { mutableStateOf("") }
    val shownModels = curatedSet.models.filter { matchesNameQuery(it.name, nameQuery) }

    Column(
        modifier = modifier
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(vertical = 16.dp)
            .verticalScrollWithIndicator(rememberScrollState())
            .padding(horizontal = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, modifier = Modifier.size(28.dp)) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back to catalog",
                    tint = Color(0xFF64B5F6),
                    modifier = Modifier.size(18.dp),
                )
            }
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = theme.accent.copy(alpha = 0.18f),
                border = BorderStroke(1.dp, theme.border),
            ) {
                Text(
                    text = curatedSet.badge,
                    color = theme.accent,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            Text("Total: $totalSize", fontSize = 12.sp, color = Color(0xFFAAAAAA))
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (curatedSet.description.isNotBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                curatedSet.description,
                fontSize = 12.sp,
                color = Color(0xFFCBD5E1),
                lineHeight = 16.sp,
            )
        }

        if (curatedSet.highlights.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            curatedSet.highlights.forEach { highlight ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("•", color = theme.accent, fontSize = 11.sp, modifier = Modifier.width(14.dp))
                    Text(highlight, fontSize = 11.sp, color = Color(0xFF94A3B8), lineHeight = 14.sp)
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        HorizontalDivider(color = Color(0xFF333333))
        Spacer(modifier = Modifier.height(12.dp))

        Text(
            formatModelListCount("INCLUDED MODELS", curatedSet.models.size, shownModels.size, nameQuery),
            fontSize = 11.sp,
            color = Color(0xFFAAAAAA),
            fontWeight = FontWeight.SemiBold,
        )
        if (curatedSet.models.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            ModelNameSearchField(query = nameQuery, onQueryChange = { nameQuery = it })
        }

        if (shownModels.isEmpty() && nameQuery.isNotBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            Text("No models match.", color = Color(0xFF94A3B8), fontSize = 13.sp)
        }

        shownModels.forEach { model ->
            Spacer(modifier = Modifier.height(8.dp))
            ModelCatalogCard(
                model = model,
                isFolderSelected = isFolderSelected,
                deviceSoc = deviceSoc,
                isInstalled = model.id in installedModelIds,
                onOpenDetails = if (onOpenModelDetails != null) {
                    { onOpenModelDetails(model) }
                } else {
                    null
                },
                onDownload = { variant -> onDownloadModel(model.forDownload(variant)) },
            )
        }

        Spacer(modifier = Modifier.height(16.dp))
        CuratedSetDownloadAction(
            theme = theme,
            totalText = totalSize,
            isComplete = isComplete,
            isFolderSelected = isFolderSelected,
            onDownloadSet = onDownloadSet,
        )
    }
}
