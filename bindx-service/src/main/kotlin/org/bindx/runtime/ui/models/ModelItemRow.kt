package org.bindx.runtime.ui.models

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.core.Modality
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.ui.components.ModalityChipsRow

@Composable
fun ModelItemRow(
    model: LocalModelEntity,
    onRename: (LocalModelEntity) -> Unit,
    onTune: (LocalModelEntity) -> Unit,
    onDelete: (LocalModelEntity) -> Unit
) {
    val unclassified = !Modality.isUsable(model.modality)
    Card(
        colors = CardDefaults.cardColors(containerColor = if (unclassified) Color(0xFF2A2418) else Color(0xFF262626)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onTune(model) }
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                if (unclassified) Icons.Default.Warning else Icons.Default.Memory,
                contentDescription = null,
                tint = if (unclassified) Color(0xFFFFB74D) else Color(0xFF00B0FF)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = model.displayName,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        modifier = Modifier.weight(1f, fill = false),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = if (unclassified) Color(0xFF3E2723) else Color(0xFF1B3828),
                        modifier = Modifier.size(18.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                if (unclassified) Icons.Default.Warning else Icons.Default.Shield,
                                contentDescription = if (unclassified) "Needs classification" else "On-Device",
                                tint = if (unclassified) Color(0xFFFFB74D) else Color(0xFF81C784),
                                modifier = Modifier.size(11.dp)
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (unclassified) {
                        Text(
                            "Unclassified • unavailable",
                            fontSize = 11.sp,
                            color = Color(0xFFFFCC80),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    } else {
                        // Compact short labels; multi-chip when sidecar lists several / Any ↔ Any
                        ModalityChipsRow(
                            primaryModality = model.modality,
                            modalitiesCsv = model.modalitiesCsv.ifBlank { null },
                            compact = true
                        )
                        Text(
                            "• ${model.tier}",
                            fontSize = 11.sp,
                            color = Color(0xFFAAAAAA)
                        )
                    }
                        Text(
                            "• ${(model.sizeBytes / (1024 * 1024))} MB",
                            fontSize = 11.sp,
                            color = if (unclassified) Color(0xFFFFCC80) else Color(0xFFAAAAAA)
                        )
                        val optReport = org.bindx.runtime.engine.HardwareAssetMatrix.evaluate(
                            modelUriOrPath = model.fileUriString,
                            hasSidecar = model.hasSidecar,
                            modality = model.modality
                        )
                        Text(
                            "• ${optReport.badge}",
                            fontSize = 11.sp,
                            color = if (optReport.tier == org.bindx.runtime.engine.OptimizationTier.SUB_OPTIMAL_FALLBACK) Color(0xFFFFB74D) else Color(0xFF81C784)
                        )
                    }
                if (!model.hasSidecar) {
                    Text(
                        "No sidecar JSON — open tuning for details",
                        fontSize = 10.sp,
                        color = Color(0xFFFFB74D),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            IconButton(onClick = { onRename(model) }, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.Default.Edit,
                    contentDescription = "Rename Model Display Name",
                    tint = Color(0xFF00E676),
                    modifier = Modifier.size(16.dp)
                )
            }
            IconButton(onClick = { onTune(model) }, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.Default.Tune,
                    contentDescription = "Tune Model",
                    tint = Color(0xFF00B0FF),
                    modifier = Modifier.size(16.dp)
                )
            }
            IconButton(onClick = { onDelete(model) }, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = "Delete Model",
                    tint = Color(0xFFFF5252),
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}
