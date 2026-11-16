package org.bindx.chat.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.tools.SpokeTool
import org.bindx.chat.tools.SpokeToolSettings
import org.bindx.chat.tools.SpokeTools
import org.bindx.runtime.common.ui.CompactSwitch

/**
 * Tools block in Chat & Model Settings. Each tool is a name, an info icon, and a switch.
 * The row has no subtitle. The info icon holds what the tool does.
 */
@Composable
internal fun ToolsSettingsSection(
    settings: SpokeToolSettings,
    onSettingsChange: (SpokeToolSettings) -> Unit,
    toolsSupported: Boolean,
) {
    var infoTitle by remember { mutableStateOf<String?>(null) }
    var infoBody by remember { mutableStateOf("") }
    var roundsText by remember(settings.maxRounds) { mutableStateOf(settings.maxRounds.toString()) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Tools",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                modifier = Modifier.weight(1f),
            )
            CompactSwitch(
                checked = settings.master,
                onCheckedChange = { onSettingsChange(settings.copy(master = it)) },
                enabled = toolsSupported,
            )
        }
        if (!toolsSupported) {
            Text(SpokeTools.UNSUPPORTED_REASON, color = Color(0xFFFFB74D), fontSize = 12.sp)
        }
        RoundsRow(
            roundsText = roundsText,
            enabled = toolsSupported,
            onInfo = {
                infoTitle = "Max tool rounds"
                infoBody = SpokeTools.ROUNDS_INFO
            },
            onRoundsText = { digits ->
                roundsText = digits
                val parsed = digits.toIntOrNull() ?: return@RoundsRow
                onSettingsChange(settings.copy(maxRounds = SpokeTools.clampRounds(parsed)))
            },
        )
        SpokeTools.PHASE_1.forEach { tool ->
            ToolRow(
                tool = tool,
                checked = SpokeTools.enabled(settings, tool.id),
                enabled = toolsSupported,
                onCheckedChange = { onSettingsChange(SpokeTools.withEnabled(settings, tool.id, it)) },
                onInfo = {
                    infoTitle = tool.title
                    infoBody = tool.infoBody()
                },
            )
        }
    }

    val title = infoTitle
    if (title != null) {
        AlertDialog(
            onDismissRequest = { infoTitle = null },
            containerColor = Color(0xFF2A2A2A),
            title = { Text(title, color = Color.White, fontWeight = FontWeight.Medium) },
            text = { Text(infoBody, color = Color(0xFFDDDDDD), fontSize = 14.sp) },
            confirmButton = {
                TextButton(onClick = { infoTitle = null }) {
                    Text("Close", color = Color(0xFF64B5F6))
                }
            },
        )
    }
}

@Composable
private fun RoundsRow(
    roundsText: String,
    enabled: Boolean,
    onInfo: () -> Unit,
    onRoundsText: (String) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "Max tool rounds",
            color = Color.White,
            fontWeight = FontWeight.Medium,
            fontSize = 14.sp,
            modifier = Modifier.weight(1f),
        )
        InfoIcon(contentDescription = "About max tool rounds", onClick = onInfo)
        Spacer(modifier = Modifier.width(8.dp))
        OutlinedTextField(
            value = roundsText,
            onValueChange = { raw -> onRoundsText(raw.filter { it.isDigit() }.take(2)) },
            enabled = enabled,
            singleLine = true,
            textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.width(72.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                disabledTextColor = Color(0xFF9E9E9E),
                focusedBorderColor = Color(0xFF4285F4),
                unfocusedBorderColor = Color(0xFF444444),
                disabledBorderColor = Color(0xFF333333),
                cursorColor = Color.White,
            ),
        )
    }
}

@Composable
private fun ToolRow(
    tool: SpokeTool,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onInfo: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            tool.title,
            color = Color.White,
            fontWeight = FontWeight.Medium,
            fontSize = 14.sp,
            modifier = Modifier.weight(1f),
        )
        InfoIcon(contentDescription = "About ${tool.title}", onClick = onInfo)
        Spacer(modifier = Modifier.width(4.dp))
        CompactSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
        )
    }
}

@Composable
private fun InfoIcon(contentDescription: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(32.dp)) {
        Icon(
            Icons.Filled.Info,
            contentDescription = contentDescription,
            tint = Color(0xFF64B5F6),
            modifier = Modifier.size(18.dp),
        )
    }
}
