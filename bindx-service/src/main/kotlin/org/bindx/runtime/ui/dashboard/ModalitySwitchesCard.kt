package org.bindx.runtime.ui.dashboard

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.ui.components.KillSwitchRow

@Composable
fun ModalitySwitchesCard(
    textEnabled: Boolean,
    audioEnabled: Boolean,
    visionEnabled: Boolean,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit,
    onTextEnabledChange: (Boolean) -> Unit,
    onAudioEnabledChange: (Boolean) -> Unit,
    onVisionEnabledChange: (Boolean) -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
        shape = RoundedCornerShape(12.dp),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Tune, contentDescription = null, tint = Color(0xFF00B0FF), modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Modality Switches & Policies", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 14.sp)
                }
                IconButton(onClick = onToggleExpand) {
                    Icon(
                        if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = Color.White,
                    )
                }
            }

            if (isExpanded) {
                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(color = Color(0xFF333333))
                Spacer(modifier = Modifier.height(12.dp))

                Text("Modality Switches:", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFCCCCCC))
                Spacer(modifier = Modifier.height(4.dp))
                KillSwitchRow("Chat & Text (Text Generation)", textEnabled, onTextEnabledChange)
                KillSwitchRow("Voice & Audio (Speech Recognition)", audioEnabled, onAudioEnabledChange)
                KillSwitchRow("Vision (Image Understanding)", visionEnabled, onVisionEnabledChange)
            }
        }
    }
}
