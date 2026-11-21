package org.bindx.chat.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.tools.MemoryUndo
import org.bindx.chat.tools.ToolApproval
import org.bindx.chat.tools.ToolRound
import org.bindx.chat.tools.ToolRoundText
import org.bindx.runtime.common.stats.TurnPhases

/** Amber mark on a reply that called a tool which leaves the phone. */
@Composable
internal fun WebLeftChip() {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = Color(0xFF3E2714),
        border = BorderStroke(0.5.dp, Color(0xFFFF9800)),
        modifier = Modifier.semantics { contentDescription = "This reply left the phone" },
    ) {
        Text(
            text = "Web",
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            color = Color(0xFFFFB74D),
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
        )
    }
}

/** Collapsed tool row above the answer. Expanded state stays on this bubble. */
@Composable
internal fun ToolRoundBlock(
    round: ToolRound,
    showRead: Boolean = false,
    showMetrics: Boolean = false,
    extraToolTitles: Map<String, String> = emptyMap(),
    onUndoMemory: (() -> Unit)? = null,
) {
    if (round.preface.isNotBlank()) {
        Text(
            text = round.preface,
            color = Color(0xFFE0E0E0),
            fontSize = 14.sp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 6.dp),
        )
    }
    var expanded by remember(round.id) { mutableStateOf(false) }
    val mark = ToolRoundText.statusMark(round.name, round.result, round.error)
    val denied = ToolApproval.isDenial(round.result)
    val chip = MemoryUndo.chip(round.memoryUndo)
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (expanded) "Hide tool result" else "Show tool result",
                tint = Color(0xFF90A4AE),
                modifier = Modifier.width(16.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = ToolRoundText.title(round.name, extraToolTitles),
                color = Color(0xFFB0BEC5),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = ToolRoundText.summary(round.name, round.arguments, extraToolTitles),
                color = Color(0xFF90A4AE),
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (mark != null) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = mark,
                    color = when {
                        denied -> Color(0xFFFFB74D)
                        round.error -> Color(0xFFFF8A80)
                        else -> Color(0xFF81C784)
                    },
                    fontSize = 12.sp,
                )
            }
        }
        if (chip != null) {
            Row(
                modifier = Modifier.padding(start = 22.dp, top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = chip.lead, color = Color(0xFFB0BEC5), fontSize = 12.sp)
                Text(
                    text = chip.action,
                    color = if (chip.canUndo) Color(0xFF64B5F6) else Color(0xFF90A4AE),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = if (chip.canUndo && onUndoMemory != null) {
                        Modifier
                            .clickable { onUndoMemory() }
                            .semantics { contentDescription = "Undo ${chip.lead}" }
                    } else {
                        Modifier
                    },
                )
            }
        }
        if (expanded) {
            if (round.arguments.isNotBlank()) {
                Text(
                    text = round.arguments,
                    color = Color(0xFFB0BEC5),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(start = 22.dp, top = 4.dp),
                )
            }
            Text(
                text = round.result,
                color = if (round.error) Color(0xFFFF8A80) else Color(0xFFE0E0E0),
                fontSize = 13.sp,
                modifier = Modifier.padding(start = 22.dp, top = 4.dp),
            )
        }
        if (round.debugImageUri.isNotBlank() || round.imageUri.isNotBlank()) {
            Column(
                modifier = Modifier.padding(start = 22.dp, top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (round.debugImageUri.isNotBlank()) {
                    ImagePreviewCard(
                        alt = "Click target",
                        url = round.debugImageUri,
                    )
                }
                if (round.imageUri.isNotBlank()) {
                    ImagePreviewCard(
                        alt = ToolRoundText.summary(round.name, round.arguments, extraToolTitles),
                        url = round.imageUri,
                    )
                }
            }
        }
        if (showMetrics && showRead) {
            TurnPhases.readFinishedLabel(round.promptTokens, round.prefillMs)?.let { line ->
                Text(
                    text = line,
                    fontSize = 11.sp,
                    color = Color(0xFF78909C),
                    modifier = Modifier.padding(start = 22.dp, top = 2.dp),
                )
            }
        }
        if (showMetrics && (round.genMs > 0L || round.loadMs > 0L)) {
            Text(
                text = TurnPhases.finishedLabel(
                    round.loadMs,
                    round.loadMs + round.genMs,
                    round.tokensPerSec,
                    lead = if (round.apiTimings) "TTFT" else "Load",
                ),
                fontSize = 11.sp,
                color = Color(0xFF78909C),
                modifier = Modifier.padding(start = 22.dp, top = 2.dp),
            )
        }
    }
}
