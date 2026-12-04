package org.bindx.runtime.ui.dashboard.tabs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.ui.BindXAboutCard
import org.bindx.runtime.common.ui.CompactSwitch
import org.bindx.runtime.common.ui.lazyScrollPositionIndicator
import org.bindx.runtime.engine.KeepWarm
import org.bindx.runtime.engine.LiteRtAccelAffordance
import org.bindx.runtime.privacy.ConsentPrefs
import org.bindx.runtime.ui.dashboard.ModalitySwitchesCard
import org.bindx.runtime.ui.models.ModelTuningPrefs

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsTabContent(
    textEnabled: Boolean,
    audioEnabled: Boolean,
    visionEnabled: Boolean,
    isSwitchesExpanded: Boolean,
    onToggleSwitchesExpand: () -> Unit,
    onTextEnabledChange: (Boolean) -> Unit,
    onAudioEnabledChange: (Boolean) -> Unit,
    onVisionEnabledChange: (Boolean) -> Unit,
    modelCount: Int,
    configuredFolderCount: Int,
    appCount: Int,
    auditRetentionDays: Int,
    toolRetentionDays: Int,
    keepUserVoice: Boolean,
    onAuditRetentionDaysChange: (Int) -> Unit,
    onToolRetentionDaysChange: (Int) -> Unit,
    onKeepUserVoiceChange: (Boolean) -> Unit,
    defaultConsentDurationHours: Int,
    onDefaultConsentDurationHoursChange: (Int) -> Unit,
    gpuMarginMb: Int,
    onGpuMarginMbChange: (Int) -> Unit,
    keepWarm: KeepWarm,
    onKeepWarmChange: (KeepWarm) -> Unit,
    globalSystemPrompt: String = "",
    globalSystemPromptMode: ModelTuningPrefs.SystemPromptOverrideMode = ModelTuningPrefs.SystemPromptOverrideMode.PREPEND,
    globalSystemPromptImportant: Boolean = false,
    onGlobalSystemPromptChange: (String) -> Unit = {},
    onGlobalSystemPromptModeChange: (ModelTuningPrefs.SystemPromptOverrideMode) -> Unit = {},
    onGlobalSystemPromptImportantChange: (Boolean) -> Unit = {},
    globalVisionTokenBudget: Int = ModelTuningPrefs.DEFAULT_VISION_TOKEN_BUDGET,
    globalVisionMaxEdge: Int = ModelTuningPrefs.DEFAULT_VISION_MAX_EDGE,
    onGlobalVisionTokenBudgetChange: (Int) -> Unit = {},
    onGlobalVisionMaxEdgeChange: (Int) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxSize()
            .lazyScrollPositionIndicator(listState)
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(vertical = 16.dp),
    ) {
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF16291C)),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, Color(0xFF1B5E20)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Default.Security,
                        contentDescription = "Privacy Shield",
                        tint = Color(0xFF00E676),
                        modifier = Modifier.size(32.dp),
                    )
                    Spacer(modifier = Modifier.width(14.dp))
                    Column {
                        Text(
                            "Privacy First & Local Runtime",
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF00E676),
                            fontSize = 15.sp,
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            "On-device models run locally inside the BindX service, which intentionally omits android.permission.INTERNET so the daemon cannot open network sockets. Optional Web API models route separately through BindX Manager.",
                            fontSize = 12.sp,
                            color = Color(0xFFDDDDDD),
                            lineHeight = 16.sp,
                        )
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1A2330)),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, Color(0xFF2C3E50)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Storage,
                            contentDescription = null,
                            tint = Color(0xFF80D8FF),
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            "Audit Retention",
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            fontSize = 14.sp,
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        "BindX keeps text, routes, and assistant TTS for debugging. Spoke Chat keeps text only and regenerates TTS — it never stores your mic audio.",
                        fontSize = 12.sp,
                        color = Color(0xFFB0BEC5),
                        lineHeight = 16.sp,
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        if (auditRetentionDays <= 0) {
                            "Keep audit forever"
                        } else {
                            "Keep audit for $auditRetentionDays days"
                        },
                        fontSize = 12.sp,
                        color = Color(0xFF80D8FF),
                        fontWeight = FontWeight.Medium,
                    )
                    Slider(
                        value = auditRetentionDays.toFloat().coerceIn(0f, 90f),
                        onValueChange = { onAuditRetentionDaysChange(it.toInt()) },
                        valueRange = 0f..90f,
                        steps = 17,
                        colors = SliderDefaults.colors(
                            thumbColor = Color(0xFF80D8FF),
                            activeTrackColor = Color(0xFF80D8FF),
                        ),
                    )
                    Text(
                        "0 = forever · prunes Room logs and expired TTS WAV cache",
                        fontSize = 10.sp,
                        color = Color(0xFF78909C),
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        when {
                            toolRetentionDays <= 0 -> "Keep tool calls forever"
                            toolRetentionDays == 1 -> "Keep tool calls for 1 day"
                            else -> "Keep tool calls for $toolRetentionDays days"
                        },
                        fontSize = 12.sp,
                        color = Color(0xFF80D8FF),
                        fontWeight = FontWeight.Medium,
                    )
                    Slider(
                        value = toolRetentionDays.toFloat().coerceIn(0f, 30f),
                        onValueChange = { onToolRetentionDaysChange(it.toInt()) },
                        valueRange = 0f..30f,
                        steps = 29,
                        colors = SliderDefaults.colors(
                            thumbColor = Color(0xFF80D8FF),
                            activeTrackColor = Color(0xFF80D8FF),
                        ),
                    )
                    Text(
                        "0 = forever · tool-call rows only. Default is 1 day.",
                        fontSize = 10.sp,
                        color = Color(0xFF78909C),
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    HorizontalDivider(color = Color(0xFF2C3E50))
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Keep user voice",
                                fontSize = 13.sp,
                                color = Color.White,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                "When off, BindX does not retain mic/STT audio payloads (default).",
                                fontSize = 11.sp,
                                color = Color(0xFF78909C),
                                lineHeight = 14.sp,
                            )
                        }
                        CompactSwitch(
                            checked = keepUserVoice,
                            onCheckedChange = onKeepUserVoiceChange,
                        )
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1A2330)),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, Color(0xFF2C3E50)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Security,
                            contentDescription = null,
                            tint = Color(0xFF00E676),
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            "Default Consent Duration",
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            fontSize = 14.sp,
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        "Pre-selects the grant length on new app authorization prompts. Change anytime; existing grants are unchanged.",
                        fontSize = 12.sp,
                        color = Color(0xFFB0BEC5),
                        lineHeight = 16.sp,
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ConsentPrefs.OPTIONS.forEach { hours ->
                            val selected = defaultConsentDurationHours == hours
                            FilterChip(
                                selected = selected,
                                onClick = { onDefaultConsentDurationHoursChange(hours) },
                                label = {
                                    Text(
                                        ConsentPrefs.shortLabelFor(hours),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                },
                                colors = settingsChipColors(),
                                border = settingsChipBorder(selected),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        ConsentPrefs.descriptionFor(defaultConsentDurationHours),
                        fontSize = 11.sp,
                        color = Color(0xFF78909C),
                    )
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1A2330)),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, Color(0xFF2C3E50)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Memory,
                            contentDescription = null,
                            tint = Color(0xFF80D8FF),
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            "Keep Models Warm",
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            fontSize = 14.sp,
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        "How long a model stays loaded after the last request. Loading takes 10-30 s; a loaded model uses RAM but no battery. Android can always take the memory back.",
                        fontSize = 12.sp,
                        color = Color(0xFFB0BEC5),
                        lineHeight = 16.sp,
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    KeepWarm.entries.chunked(3).forEach { row ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            row.forEach { option ->
                                val selected = keepWarm == option
                                FilterChip(
                                    selected = selected,
                                    onClick = { onKeepWarmChange(option) },
                                    label = {
                                        Text(option.label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                    },
                                    colors = settingsChipColors(),
                                    border = settingsChipBorder(selected),
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(keepWarm.description, fontSize = 11.sp, color = Color(0xFF78909C))
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1A2330)),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, Color(0xFF2C3E50)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Bolt,
                            contentDescription = null,
                            tint = Color(0xFF80D8FF),
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            "GPU Memory Headroom (LiteRT)",
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            fontSize = 14.sp,
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        "GPU and NPU are attempted unless Android reports low memory. Weight-file size does not skip the GPU. These presets are recorded and are not a skip threshold.",
                        fontSize = 12.sp,
                        color = Color(0xFFB0BEC5),
                        lineHeight = 16.sp,
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LiteRtAccelAffordance.MARGIN_OPTIONS.forEach { mb ->
                            val selected = gpuMarginMb == mb
                            FilterChip(
                                selected = selected,
                                onClick = { onGpuMarginMbChange(mb) },
                                label = {
                                    Text(
                                        if (mb == 0) "0 MB (Direct)" else "$mb MB",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                },
                                colors = settingsChipColors(),
                                border = settingsChipBorder(selected),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        when (gpuMarginMb) {
                            0 -> "Direct: Attempts GPU allocation whenever system is not in low memory. Relies on OS memory reclamation."
                            100 -> "100 MB: Balanced default. Accommodates vision models on devices with ~2.8 GB available RAM."
                            250 -> "250 MB: Moderate buffer for concurrent background services."
                            else -> "500 MB: Conservative buffer to avoid displacing background applications."
                        },
                        fontSize = 11.sp,
                        color = Color(0xFF78909C),
                    )
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1A2330)),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, Color(0xFF2C3E50)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.AdminPanelSettings,
                            contentDescription = null,
                            tint = Color(0xFF80D8FF),
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            "Global System Prompt",
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            fontSize = 14.sp,
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        "Applies across all on-device and Web API text/multimodal models under AST-06.1 precedence.",
                        fontSize = 12.sp,
                        color = Color(0xFFB0BEC5),
                        lineHeight = 16.sp,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = globalSystemPrompt,
                        onValueChange = onGlobalSystemPromptChange,
                        placeholder = {
                            Text(
                                "Optional global instructions or privacy preamble…",
                                fontSize = 12.sp,
                                color = Color(0xFF78909C),
                            )
                        },
                        minLines = 2,
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = Color(0xFF80D8FF),
                            unfocusedBorderColor = Color(0xFF37474F),
                            cursorColor = Color(0xFF80D8FF),
                        ),
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(
                            ModelTuningPrefs.SystemPromptOverrideMode.PREPEND to "Prepend",
                            ModelTuningPrefs.SystemPromptOverrideMode.REPLACE to "Replace",
                        ).forEach { (mode, label) ->
                            val selected = globalSystemPromptMode == mode
                            FilterChip(
                                selected = selected,
                                onClick = { onGlobalSystemPromptModeChange(mode) },
                                label = {
                                    Text(
                                        label,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                },
                                colors = settingsChipColors(),
                                border = settingsChipBorder(selected),
                            )
                        }
                    }
                    Text(
                        if (globalSystemPromptMode == ModelTuningPrefs.SystemPromptOverrideMode.PREPEND) {
                            "Prepend: adds these instructions ahead of the calling app's system prompt."
                        } else {
                            "Replace: discards the calling app's system prompt and sends only this prompt."
                        },
                        fontSize = 11.sp,
                        color = Color(0xFF78909C),
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    HorizontalDivider(color = Color(0xFF2C3E50))
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Important! (Override apps)",
                                fontSize = 13.sp,
                                color = Color.White,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                if (globalSystemPromptImportant) {
                                    "Enforced on every request; calling apps receive an Important! override acknowledgement."
                                } else {
                                    "Used only when a calling app sends no system prompt."
                                },
                                fontSize = 11.sp,
                                color = Color(0xFF78909C),
                                lineHeight = 14.sp,
                            )
                        }
                        CompactSwitch(
                            checked = globalSystemPromptImportant,
                            onCheckedChange = onGlobalSystemPromptImportantChange,
                        )
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1A2330)),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, Color(0xFF2C3E50)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Image,
                            contentDescription = null,
                            tint = Color(0xFF80D8FF),
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            "Vision Defaults",
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            fontSize = 14.sp,
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        "Platform defaults for vision models. Dynamic token budgets clamp to each weight file's metadata range; fixed-edge and Web API models use Max Long Edge unless overridden per model or app.",
                        fontSize = 12.sp,
                        color = Color(0xFFB0BEC5),
                        lineHeight = 16.sp,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        "Default Vision Token Budget",
                        fontSize = 12.sp,
                        color = Color(0xFF80D8FF),
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ModelTuningPrefs.VISION_TOKEN_BUDGET_PRESETS.forEach { preset ->
                            val selected = globalVisionTokenBudget == preset
                            FilterChip(
                                selected = selected,
                                onClick = { onGlobalVisionTokenBudgetChange(preset) },
                                label = { Text("$preset", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) },
                                colors = settingsChipColors(),
                                border = settingsChipBorder(selected),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        "Default Max Long Edge",
                        fontSize = 12.sp,
                        color = Color(0xFF80D8FF),
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ModelTuningPrefs.VISION_EDGE_PRESETS.forEach { preset ->
                            val selected = globalVisionMaxEdge == preset
                            FilterChip(
                                selected = selected,
                                onClick = { onGlobalVisionMaxEdgeChange(preset) },
                                label = { Text("${preset}px", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) },
                                colors = settingsChipColors(),
                                border = settingsChipBorder(selected),
                            )
                        }
                    }
                }
            }
        }

        item {
            ModalitySwitchesCard(
                textEnabled = textEnabled,
                audioEnabled = audioEnabled,
                visionEnabled = visionEnabled,
                isExpanded = isSwitchesExpanded,
                onToggleExpand = onToggleSwitchesExpand,
                onTextEnabledChange = onTextEnabledChange,
                onAudioEnabledChange = onAudioEnabledChange,
                onVisionEnabledChange = onVisionEnabledChange,
            )
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, Color(0xFF2C2C2C)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = null,
                            tint = Color(0xFF80D8FF),
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            "System & Daemon Diagnostics",
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            fontSize = 14.sp,
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    HorizontalDivider(color = Color(0xFF333333))
                    Spacer(modifier = Modifier.height(12.dp))
                    DiagnosticRow("Daemon Service", "Running (Foreground Service)")
                    Spacer(modifier = Modifier.height(8.dp))
                    DiagnosticRow("IPC Interface", "AIDL (org.bindx.runtime)")
                    Spacer(modifier = Modifier.height(8.dp))
                    DiagnosticRow("Installed Models", "$modelCount")
                    Spacer(modifier = Modifier.height(8.dp))
                    DiagnosticRow("Monitored Directories", "$configuredFolderCount")
                    Spacer(modifier = Modifier.height(8.dp))
                    DiagnosticRow("Connected Applications", "$appCount")
                    Spacer(modifier = Modifier.height(8.dp))
                    DiagnosticRow("Network Access", "None (No INTERNET permission)")
                }
            }
        }

        item {
            BindXAboutCard(
                containerColor = Color(0xFF1E1E1E),
                border = BorderStroke(1.dp, Color(0xFF2C2C2C)),
            )
        }
    }
}

@Composable
private fun DiagnosticRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, fontSize = 12.sp, color = Color(0xFF9E9E9E))
        Text(text = value, fontSize = 12.sp, color = Color.White, fontWeight = FontWeight.Medium)
    }
}

/** Colours of the settings option chips (consent duration, keep warm, GPU margin). */
@Composable
private fun settingsChipColors() = FilterChipDefaults.filterChipColors(
    selectedContainerColor = Color(0xFF1B3828),
    selectedLabelColor = Color(0xFF00E676),
    containerColor = Color(0xFF24303F),
    labelColor = Color(0xFFB0BEC5),
)

@Composable
private fun settingsChipBorder(selected: Boolean) = FilterChipDefaults.filterChipBorder(
    enabled = true,
    selected = selected,
    borderColor = Color(0xFF37474F),
    selectedBorderColor = Color(0xFF00E676),
)
