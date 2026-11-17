package org.bindx.chat.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.tools.RememberedFact
import org.bindx.chat.tools.RememberedFactDraft
import org.bindx.chat.tools.SpokeToolSettings
import org.bindx.runtime.common.ui.CompactSwitch
import org.bindx.runtime.common.ui.rememberMultiLineEntry
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatSettingsSheet(
    showMetrics: Boolean,
    onShowMetricsChange: (Boolean) -> Unit,
    backgroundAnimations: Boolean,
    onBackgroundAnimationsChange: (Boolean) -> Unit,
    autoCompress: Boolean,
    onAutoCompressChange: (Boolean) -> Unit,
    systemPrompt: String,
    onSystemPromptChange: (String) -> Unit,
    warnCloudSpeechFallback: Boolean = true,
    onWarnCloudSpeechFallbackChange: (Boolean) -> Unit = {},
    toolSettings: SpokeToolSettings,
    onToolSettingsChange: (SpokeToolSettings) -> Unit,
    toolsSupported: Boolean = true,
    onReadRememberedFacts: () -> List<RememberedFact> = { emptyList() },
    onWriteRememberedFacts: (List<RememberedFactDraft>) -> Unit = {},
    onChooseWorkspace: () -> Unit = {},
    onClearWorkspace: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1E1E1E),
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp)
                .verticalScrollWithIndicator(rememberScrollState())
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Tune, contentDescription = null, tint = Color(0xFF64B5F6), modifier = Modifier.size(24.dp))
                Spacer(modifier = Modifier.width(10.dp))
                Text("Chat & Model Settings", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White)
            }

            HorizontalDivider(color = Color(0xFF333333))

            // 1. Performance Metrics Toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Show Performance Metrics", color = Color.White, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                    Text("Display response latency (ms/s) and generation speed (t/s) below responses.", color = Color.Gray, fontSize = 12.sp)
                }
                Spacer(modifier = Modifier.width(12.dp))
                CompactSwitch(
                    checked = showMetrics,
                    onCheckedChange = onShowMetricsChange,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Background animations",
                    color = Color.White,
                    fontWeight = FontWeight.Medium,
                    fontSize = 14.sp,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(12.dp))
                CompactSwitch(
                    checked = backgroundAnimations,
                    onCheckedChange = onBackgroundAnimationsChange,
                )
            }

            // 2. Auto Compress Context Toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Auto-Compress Context", color = Color.White, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                    Text("Automatically compacts historical turns into a memory anchor when approaching context limits.", color = Color.Gray, fontSize = 12.sp)
                }
                Spacer(modifier = Modifier.width(12.dp))
                CompactSwitch(
                    checked = autoCompress,
                    onCheckedChange = onAutoCompressChange,
                )
            }

            // 3. Privacy Warning for Cloud Speech Fallback
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Warn on Cloud Speech Fallback", color = Color.White, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                    Text("Prompt for privacy confirmation when audio recording/TTS falls back to device cloud services.", color = Color.Gray, fontSize = 12.sp)
                }
                Spacer(modifier = Modifier.width(12.dp))
                CompactSwitch(
                    checked = warnCloudSpeechFallback,
                    onCheckedChange = onWarnCloudSpeechFallbackChange,
                )
            }

            ToolsSettingsSection(
                settings = toolSettings,
                onSettingsChange = onToolSettingsChange,
                toolsSupported = toolsSupported,
                onReadRememberedFacts = onReadRememberedFacts,
                onWriteRememberedFacts = onWriteRememberedFacts,
                onChooseWorkspace = onChooseWorkspace,
                onClearWorkspace = onClearWorkspace,
            )

            // 4. Custom System Prompt
            Column(modifier = Modifier.fillMaxWidth()) {
                Text("Custom System Instructions", color = Color.White, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                Text("Persona and rules applied to every inference turn.", color = Color.Gray, fontSize = 12.sp)
                Spacer(modifier = Modifier.height(8.dp))
                val entry = rememberMultiLineEntry(
                    maxLines = 8,
                    minHeight = 90.dp,
                    maxHeight = 150.dp,
                    shape = OutlinedTextFieldDefaults.shape,
                    focusedBorderColor = Color(0xFF4285F4),
                    unfocusedBorderColor = Color(0xFF444444),
                )
                OutlinedTextField(
                    value = systemPrompt,
                    onValueChange = onSystemPromptChange,
                    modifier = Modifier.fillMaxWidth().then(entry.modifier),
                    interactionSource = entry.interactionSource,
                    maxLines = entry.fieldMaxLines,
                    placeholder = { Text("E.g. You are a helpful, concise AI assistant...") },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = Color.Transparent,
                        unfocusedBorderColor = Color.Transparent,
                    ),
                )
            }

            Spacer(modifier = Modifier.height(20.dp))
        }
    }
}
