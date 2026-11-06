package org.bindx.manager.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.manager.ui.model.CatalogModel
import org.bindx.manager.ui.model.InstalledFileInfo

@Composable
fun InstalledModelsSection(
    installedFiles: List<InstalledFileInfo>,
    catalog: List<CatalogModel> = emptyList(),
    deviceSoc: String = org.bindx.runtime.engine.HardwareAssetMatrix.getSocModel(),
    onDelete: (InstalledFileInfo) -> Unit,
) {
    if (installedFiles.isEmpty()) {
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1A1A1A)),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, Color(0xFF333333)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("No models installed yet", color = Color(0xFFAAAAAA), fontSize = 13.sp)
                Text("Download a model to get started", color = Color(0xFF666666), fontSize = 11.sp)
            }
        }
        return
    }

    var expanded by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                "Installed Models (${installedFiles.size})",
                fontWeight = FontWeight.Bold,
                color = Color.White,
                fontSize = 15.sp,
            )
            IconButton(onClick = { expanded = !expanded }) {
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse installed models" else "Expand installed models",
                    tint = Color.White,
                )
            }
        }

        if (expanded) {
            installedFiles.forEach { file ->
                val model = catalog.firstOrNull { it.id == file.modelId }
                if (model != null) {
                    ModelCatalogCard(
                        model = model,
                        isFolderSelected = true,
                        deviceSoc = deviceSoc,
                        isInstalled = true,
                        onDelete = { onDelete(file) },
                        onDownload = {},
                    )
                } else {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF242424)),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    file.name,
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                )
                                Text("${file.sizeBytes / (1024 * 1024)} MB", color = Color(0xFF00E676), fontSize = 11.sp)
                            }
                            IconButton(onClick = { onDelete(file) }) {
                                Icon(Icons.Default.Delete, contentDescription = "Delete", tint = Color(0xFFFF5252))
                            }
                        }
                    }
                }
            }
        }
    }
}
