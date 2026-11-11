package org.bindx.manager.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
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
) {
    fun submit() {
        onQueryChange(query.copy(search = draft.trim()))
    }
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Surface(
            shape = RoundedCornerShape(26.dp),
            color = Color(0xFF1E1E1E),
            border = BorderStroke(1.dp, Color(0xFF333333)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(start = 16.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextField(
                    value = draft,
                    onValueChange = onDraftChange,
                    placeholder = { Text("Search this modality", fontSize = 14.sp, color = Color(0xFF757575)) },
                    textStyle = TextStyle(fontSize = 14.sp, color = Color.White),
                    modifier = Modifier
                        .weight(1f)
                        .onPreviewKeyEvent { event ->
                            val enter = event.key == Key.Enter || event.key == Key.NumPadEnter
                            if (enter && event.type == KeyEventType.KeyUp) {
                                submit()
                                true
                            } else {
                                false
                            }
                        },
                    singleLine = true,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        disabledContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent,
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        cursorColor = Color(0xFF80D8FF),
                    ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submit() }),
                )
                CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                    IconButton(onClick = { submit() }, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Default.Search, contentDescription = "Search", tint = Color(0xFF80D8FF))
                    }
                }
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
            BrowseChip(
                label = "Compatible",
                selected = query.compatibleOnly,
                onClick = {
                    onQueryChange(query.copy(compatibleOnly = !query.compatibleOnly, search = draft.trim()))
                },
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        ChipRow {
            LiveSort.entries.forEach { sort ->
                BrowseChip(
                    label = sort.label,
                    selected = query.sort == sort,
                    onClick = { onQueryChange(query.copy(sort = sort, ascending = false)) },
                )
            }
        }
    }
}

/** The bottom of the live list: the scan line, or the button that asks for the next page. */
@Composable
fun LiveListFooter(
    isSearching: Boolean,
    hasMore: Boolean,
    onLoadMore: () -> Unit,
) {
    if (isSearching) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = Color(0xFF80D8FF))
            Spacer(modifier = Modifier.height(6.dp))
            Text("Scanning models...", color = Color(0xFFB0BEC5), fontSize = 13.sp)
        }
    } else if (hasMore) {
        Button(
            onClick = onLoadMore,
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            shape = RoundedCornerShape(8.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = Color(0xFF16384A),
                contentColor = Color(0xFF80D8FF),
            ),
        ) {
            Text("Load more", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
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
