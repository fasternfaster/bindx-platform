package org.bindx.runtime.ui.models

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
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
            .padding(top = 8.dp),
    ) {
        CompactTuningLabel(
            title = "TTS acceleration",
            infoText = "Selects whether speech-out uses Auto (NPU when available, otherwise GGUF), the Qualcomm Hexagon NPU depthformer graph, or the GGUF mmproj graph.",
        )
        Spacer(modifier = Modifier.height(6.dp))
        SegmentedOptionBar(
            options = listOf(
                Triple("", "Auto", true),
                Triple(Lfm3DepthManifest.NPU, "NPU", true),
                Triple(Lfm3DepthManifest.GGUF, "GGUF", true),
            ),
            selected = selected,
            onSelected = onSelected,
        )
    }
}
