package org.bindx.runtime.ui.models

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.engine.AccelerationPreference

private val ACCEL_OPTIONS = listOf(
    Triple(
        AccelerationPreference.AUTO,
        "Auto (Recommended)",
        "Adaptive cascade: selects Hexagon NPU for AOT models, Adreno GPU OpenCL for standard bundles, or CPU.",
    ),
    Triple(
        AccelerationPreference.PREFER_GPU,
        "Prefer GPU (Adreno OpenCL)",
        "Fastest for standard LiteRT bundles. Direct OpenCL shader execution.",
    ),
    Triple(
        AccelerationPreference.PREFER_NPU,
        "Prefer NPU (Qualcomm Hexagon)",
        "Highest power efficiency. If model lacks AOT QNN subgraphs, LiteRT falls back to runtime compiler plugin.",
    ),
    Triple(
        AccelerationPreference.CPU_ONLY,
        "CPU Only (NEON Vectorized)",
        "Bypasses all GPU/NPU drivers. Highest compatibility; prevents GPU thermal throttling.",
    ),
)

/** Hardware acceleration radio cards. */
@Composable
internal fun ModelAccelerationCards(
    selected: AccelerationPreference,
    onSelected: (AccelerationPreference) -> Unit,
) {
    Column {
        TuningKnobLabel(
            title = "Hardware acceleration",
            valueText = when (selected) {
                AccelerationPreference.AUTO -> "Auto"
                AccelerationPreference.PREFER_GPU -> "GPU"
                AccelerationPreference.PREFER_NPU -> "NPU"
                AccelerationPreference.CPU_ONLY -> "CPU Only"
            },
            help = "Choose execution target or let BindX pick the fastest",
        )
        Spacer(modifier = Modifier.height(8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ACCEL_OPTIONS.forEach { (option, title, desc) ->
                val isSelected = selected == option
                Card(
                    shape = RoundedCornerShape(10.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isSelected) Color(0xFF1B2A32) else Color(0xFF252525),
                    ),
                    border = BorderStroke(
                        1.dp,
                        if (isSelected) Color(0xFF00B0FF) else Color(0xFF37474F),
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelected(option) },
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = isSelected,
                            onClick = { onSelected(option) },
                            colors = RadioButtonDefaults.colors(
                                selectedColor = Color(0xFF00B0FF),
                                unselectedColor = Color.Gray,
                            ),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = title,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                                fontSize = 13.sp,
                                color = if (isSelected) Color(0xFF80D8FF) else Color.White,
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = desc,
                                fontSize = 11.sp,
                                color = if (isSelected) Color(0xFFB0BEC5) else Color.Gray,
                                lineHeight = 14.sp,
                            )
                        }
                    }
                }
            }
        }
    }
}
