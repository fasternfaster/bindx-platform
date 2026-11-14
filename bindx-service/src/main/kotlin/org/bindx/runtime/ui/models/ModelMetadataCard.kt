package org.bindx.runtime.ui.models

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.core.Modality

/** Weight file, modality chips, tier, sidecar, and native context window. */
@Composable
internal fun ModelMetadataCard(
    modelId: String,
    modality: String,
    modalitiesCsv: String,
    tier: String,
    sizeBytes: Long,
    filePath: String,
    hasSidecar: Boolean,
    sidecarNames: List<String>,
    contextWindow: Int,
    isSidecarRequired: Boolean = false,
    isCloud: Boolean = false,
    providerName: String = "",
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF252525)),
        shape = RoundedCornerShape(10.dp),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Model Specifications & Metadata", fontWeight = FontWeight.Bold, color = Color(0xFF80D8FF), fontSize = 12.sp)
            Text("• Model ID: $modelId", fontSize = 11.sp, color = Color.White)
            if (isCloud) {
                Text("• Type: Cloud Web API", fontSize = 11.sp, color = Color(0xFF80D8FF))
                if (providerName.isNotBlank()) {
                    Text("• Provider: $providerName", fontSize = 11.sp, color = Color(0xFFB0BEC5))
                }
            }
            // Lev 2026-10-28 20:30: the input -> modality -> output graphic sits at the top of the tuning sheet.
            if (!Modality.isUsable(modality) && modalitiesCsv.isBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("• Modality: ", fontSize = 11.sp, color = Color(0xFFB0BEC5))
                    Text("Unclassified", fontSize = 11.sp, color = Color(0xFFFFCC80))
                }
            }
            Text("• Tier: $tier", fontSize = 11.sp, color = Color(0xFFB0BEC5))
            if (!isCloud) {
                Text(
                    "• Weights Size: ${sizeBytes / (1024 * 1024)} MB ($sizeBytes bytes)",
                    fontSize = 11.sp,
                    color = Color(0xFFB0BEC5),
                )
                Text(
                    "• Model file: $filePath",
                    fontSize = 10.sp,
                    color = Color(0xFF78909C),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (hasSidecar && sidecarNames.isNotEmpty()) {
                    Text(
                        "• Sidecar JSON: Present (${sidecarNames.joinToString(", ")})",
                        fontSize = 11.sp,
                        color = Color(0xFF81C784),
                    )
                } else if (!hasSidecar) {
                    if (isSidecarRequired) {
                        Text(
                            "• Sidecar JSON: Required (Missing beside weights)",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFFFF7043),
                        )
                    } else {
                        Text(
                            "• Sidecar JSON: Optional (None detected beside weights)",
                            fontSize = 11.sp,
                            color = Color(0xFF90A4AE),
                        )
                    }
                }
            }
            Text(
                "• Native context window: $contextWindow tokens",
                fontSize = 11.sp,
                color = Color(0xFFB0BEC5),
            )
        }
    }
}
