package org.bindx.manager.ui.components.playground

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.manager.ui.components.PlaygroundTelemetry
import org.bindx.runtime.common.stats.TurnMetrics
import org.bindx.runtime.common.stats.TurnPhase

private val CHIP_LABEL = Color(0xFF78909C)
private val CHIP_VALUE = Color(0xFFE0E0E0)
private val ACCENT = Color(0xFF00E676)

/**
 * The Metrics panel for chat turns: the last turn's numbers the bubbles do not already show, or the
 * session's averages. The copy button in the session strip carries every field as JSON.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlaygroundMetricsPanel(telemetry: PlaygroundTelemetry, modifier: Modifier = Modifier) {
    var turns by remember { mutableStateOf(emptyList<TurnMetrics>()) }
    LaunchedEffect(telemetry.sessionTurns) { telemetry.sessionTurns?.let { turns = it } }
    var showSession by remember { mutableStateOf(false) }
    val session = PlaygroundSessionStats.of(turns)

    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ScopeToggle("Last turn", selected = !showSession) { showSession = false }
            ScopeToggle(if (session != null) "Session (${session.turnCount})" else "Session", selected = showSession) { showSession = true }
            telemetry.phase?.let { Text(text = phaseLabel(it), fontSize = 11.sp, color = ACCENT) }
        }
        val chips = if (showSession) {
            session?.chips().orEmpty()
        } else {
            telemetry.metrics?.let { PlaygroundSessionStats.turnChips(it) }.orEmpty()
        }
        if (chips.isEmpty()) {
            Text(
                text = if (telemetry.isRunning) "Numbers appear when the turn finishes" else "No finished turns yet",
                fontSize = 11.sp,
                color = CHIP_LABEL,
            )
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (chip in chips) MetricChip(chip)
            }
        }
    }
}

private fun phaseLabel(phase: TurnPhase): String = when (phase) {
    TurnPhase.LOAD -> "Loading"
    TurnPhase.READ -> "Reading"
    TurnPhase.GENERATE -> "Generating"
}

@Composable
private fun ScopeToggle(text: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) Color(0xFF1B3828) else Color(0xFF212121),
        border = BorderStroke(1.dp, if (selected) ACCENT else Color(0xFF333333)),
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Text(
            text = text,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            color = if (selected) ACCENT else Color(0xFFCCCCCC),
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun MetricChip(chip: PlaygroundMetricChip) {
    Surface(shape = RoundedCornerShape(6.dp), color = Color(0xFF212121), border = BorderStroke(1.dp, Color(0xFF2A2A2A))) {
        Row(modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(text = chip.label, fontSize = 10.sp, color = Color(chip.labelArgb), fontWeight = FontWeight.Medium)
            Text(text = chip.value, fontSize = 10.sp, color = CHIP_VALUE, fontFamily = FontFamily.Monospace)
        }
    }
}
