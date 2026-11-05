package org.bindx.manager.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.manager.ui.model.CatalogModel
import org.bindx.runtime.engine.HardwareAssetMatrix

@Composable
fun ModelCatalogCard(
    model: CatalogModel,
    isFolderSelected: Boolean,
    onDownload: () -> Unit,
) {
    val socRec = remember(model.downloadUrl, model.modalityCode) {
        HardwareAssetMatrix.preDownloadRecommendation(
            downloadUrlOrPath = model.downloadUrl,
            modality = model.modalityCode,
        )
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF242424)),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(model.name, fontWeight = FontWeight.Bold, color = Color.White, fontSize = 16.sp)
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = model.taskColor.copy(alpha = 0.18f),
                            border = BorderStroke(1.dp, model.taskColor.copy(alpha = 0.45f)),
                        ) {
                            Text(
                                text = model.taskTag,
                                color = model.taskColor,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "${model.sizeText} • Tier: ${model.tier}",
                        fontSize = 11.sp,
                        color = Color(0xFFAAAAAA),
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = Color(0xFF16291C),
                        ) {
                            Text(
                                text = "● ${model.compatibilityBadge}",
                                color = Color(0xFF00E676),
                                fontSize = 10.sp,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = if (socRec.isNpuRecommended) Color(0xFF2A1B3D) else Color(0xFF1E293B),
                            border = BorderStroke(
                                1.dp,
                                if (socRec.isNpuRecommended) Color(0xFFB388FF).copy(alpha = 0.5f) else Color(0xFF64B5F6).copy(alpha = 0.4f),
                            ),
                        ) {
                            Text(
                                text = socRec.badge,
                                color = if (socRec.isNpuRecommended) Color(0xFFD1C4E9) else Color(0xFF90CAF9),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                Button(
                    onClick = onDownload,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7C4DFF)),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (isFolderSelected) "Download" else "Set Folder", fontSize = 12.sp)
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                model.description,
                fontSize = 12.sp,
                color = Color(0xFFCCCCCC),
                lineHeight = 16.sp,
            )
        }
    }
}
