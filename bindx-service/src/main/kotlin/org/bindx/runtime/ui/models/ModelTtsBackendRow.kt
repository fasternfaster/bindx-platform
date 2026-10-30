package org.bindx.runtime.ui.models

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.storage.Lfm3DepthManifest

/** TTS graph for this model. Shown only when the folder declares one for this device. */
@Composable
internal fun ModelTtsBackendRow(
    selected: String,
    onSelected: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp),
    ) {
        Text(
            "TTS Model",
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(
                Lfm3DepthManifest.NPU to "NPU (preferred)",
                Lfm3DepthManifest.GGUF to "GGUF (CPU/GPU)",
            ).forEach { (backend, label) ->
                FilterChip(
                    selected = selected == backend,
                    onClick = { onSelected(backend) },
                    label = { Text(label, fontSize = 12.sp, maxLines = 1) },
                    modifier = Modifier.weight(1f),
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = Color(0xFF252525),
                        labelColor = Color.White,
                        selectedContainerColor = Color(0xFF1B2A32),
                        selectedLabelColor = Color(0xFF80D8FF),
                    ),
                )
            }
        }
    }
}
