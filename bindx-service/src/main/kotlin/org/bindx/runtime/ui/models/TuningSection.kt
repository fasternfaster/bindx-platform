package org.bindx.runtime.ui.models

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal enum class TuningSheetSection {
    CORE,
    SAMPLING,
    HARDWARE,
}

/** Sections for this model, in sheet order. Hardware is always present because the RAM card is. */
internal fun tuningSheetSections(
    textLikeSampling: Boolean,
    textToImage: Boolean,
    tts: Boolean,
): List<TuningSheetSection> {
    val core = textLikeSampling || textToImage || tts
    val sampling = textLikeSampling
    return when {
        core && sampling -> listOf(
            TuningSheetSection.CORE,
            TuningSheetSection.SAMPLING,
            TuningSheetSection.HARDWARE,
        )

        core -> listOf(TuningSheetSection.CORE, TuningSheetSection.HARDWARE)

        else -> listOf(TuningSheetSection.HARDWARE)
    }
}

/** Local models and blank protocols keep Top-K; OpenAI Chat and Responses do not accept top_k. */
internal fun apiProtocolSupportsTopK(apiProtocol: String): Boolean =
    apiProtocol != "OPENAI_CHAT" && apiProtocol != "OPENAI_RESPONSES"

internal fun tuningSectionTitle(section: TuningSheetSection): String = when (section) {
    TuningSheetSection.CORE -> "Core Generation"
    TuningSheetSection.SAMPLING -> "Sampling Parameters"
    TuningSheetSection.HARDWARE -> "Hardware & Memory"
}

internal fun tuningSectionExpandedByDefault(section: TuningSheetSection): Boolean = when (section) {
    TuningSheetSection.CORE -> true
    TuningSheetSection.SAMPLING -> false
    TuningSheetSection.HARDWARE -> true
}

@Composable
internal fun TuningSection(
    title: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    content: @Composable () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onExpandedChange(!expanded) }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                title,
                color = Color(0xFF80D8FF),
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
            )
            Icon(
                if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = if (expanded) "Collapse $title" else "Expand $title",
                tint = Color(0xFF80D8FF),
                modifier = Modifier.size(20.dp),
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                content()
            }
        }
    }
}
