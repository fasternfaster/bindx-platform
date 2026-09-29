package org.bindx.manager.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.manager.marketplace.MarketplaceModel
import org.bindx.manager.ui.model.CatalogModel

@Composable
fun MarketplaceSearchSection(
    query: String,
    onQueryChange: (String) -> Unit,
    isSearching: Boolean,
    results: List<MarketplaceModel>,
    onSearch: () -> Unit,
    onDownloadLiveModel: (MarketplaceModel) -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, Color(0xFF333333)),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text("Live Hugging Face Search (3M+ models)", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 14.sp)
            Spacer(modifier = Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    placeholder = { Text("Search 3M+ models (e.g. qwen, phi-3, deepseek)...", fontSize = 13.sp) },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = onSearch,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF59E0B), contentColor = Color.Black),
                ) {
                    Icon(Icons.Default.Search, contentDescription = "Search", tint = Color.Black)
                }
            }
            if (isSearching) {
                Spacer(modifier = Modifier.height(8.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = Color(0xFFF59E0B))
            }
        }
    }

    if (results.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            results.forEach { liveModel ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF222222)),
                    border = BorderStroke(1.dp, Color(0xFF333333)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(liveModel.name, fontWeight = FontWeight.Bold, color = Color.White, fontSize = 15.sp)
                                Text("by ${liveModel.author}", fontSize = 11.sp, color = Color(0xFF888888))
                            }
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = Color(0xFFF59E0B).copy(alpha = 0.18f),
                                border = BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.45f)),
                            ) {
                                Text(
                                    "Text Generation",
                                    color = Color(0xFFF59E0B),
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                "⚡ ${liveModel.downloads} downloads • ❤️ ${liveModel.likes} • ${liveModel.estimatedSizeText}",
                                fontSize = 11.sp,
                                color = Color(0xFF00E676),
                            )
                            Button(
                                onClick = { onDownloadLiveModel(liveModel) },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7C4DFF)),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text("Download", fontSize = 11.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}
