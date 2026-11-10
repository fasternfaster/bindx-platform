package org.bindx.manager.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.manager.marketplace.HubSearch
import org.bindx.manager.marketplace.LiveQuery
import org.bindx.manager.marketplace.LiveSort

@Composable
fun MarketplaceSearchSection(
    query: LiveQuery,
    draft: String,
    onDraftChange: (String) -> Unit,
    onQueryChange: (LiveQuery) -> Unit,
    isSearching: Boolean,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = draft,
                onValueChange = onDraftChange,
                placeholder = { Text("Search this modality", fontSize = 13.sp) },
                modifier = Modifier.weight(1f),
                singleLine = true,
            )
            Spacer(modifier = Modifier.width(8.dp))
            TextButton(onClick = { onQueryChange(query.copy(search = draft.trim())) }) {
                Icon(Icons.Default.Search, contentDescription = "Search", tint = Color(0xFF80D8FF))
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        ChipRow {
            HubSearch.formatsFor(query.modality).forEach { format ->
                BrowseChip(
                    label = format.label,
                    selected = query.format == format,
                    onClick = { onQueryChange(query.copy(format = format, search = draft.trim())) },
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        ChipRow {
            LiveSort.entries.forEach { sort ->
                BrowseChip(
                    label = sort.label,
                    selected = query.sort == sort,
                    onClick = { onQueryChange(query.copy(sort = sort)) },
                )
            }
            BrowseChip(
                label = if (query.ascending) "↑" else "↓",
                selected = true,
                onClick = { onQueryChange(query.copy(ascending = !query.ascending)) },
            )
        }
        if (isSearching) {
            Spacer(modifier = Modifier.height(8.dp))
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = Color(0xFF80D8FF))
        }
    }
}

@Composable
private fun ChipRow(content: @Composable () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        content()
    }
}

@Composable
private fun BrowseChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, fontSize = 12.sp) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = Color(0xFF16384A),
            selectedLabelColor = Color(0xFF80D8FF),
            containerColor = Color(0xFF1E1E1E),
            labelColor = Color(0xFFB0BEC5),
        ),
    )
}
