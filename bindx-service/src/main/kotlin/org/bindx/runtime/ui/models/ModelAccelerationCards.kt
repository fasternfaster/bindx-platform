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
import org.bindx.runtime.engine.LlamaGpuSupport

private data class AccelCardOption(
    val preference: AccelerationPreference,
    val title: String,
    val description: String,
)

private val ACCEL_OPTIONS =
    listOf(
        AccelCardOption(
            AccelerationPreference.AUTO,
            "Auto (Recommended)",
            "Adaptive cascade: selects Hexagon NPU for AOT models, Adreno GPU OpenCL for standard bundles, or CPU.",
        ),
        AccelCardOption(
            AccelerationPreference.PREFER_GPU,
            "Prefer GPU (Adreno OpenCL)",
            "Fastest for standard LiteRT bundles. Direct OpenCL shader execution.",
        ),
        AccelCardOption(
            AccelerationPreference.PREFER_NPU,
            "Prefer NPU (Qualcomm Hexagon)",
            "Highest power efficiency. If model lacks AOT QNN subgraphs, LiteRT falls back to runtime compiler plugin.",
        ),
        AccelCardOption(
            AccelerationPreference.CPU_ONLY,
            "CPU Only (NEON Vectorized)",
            "Bypasses all GPU/NPU drivers. Highest compatibility; prevents GPU thermal throttling.",
        ),
    )

private val ALL_ACCEL_PREFERENCES: Set<AccelerationPreference> =
    ACCEL_OPTIONS.map { it.preference }.toSet()

/**
 * ENG-16.2: accelerators the active format/runtime can actually select.
 * GGUF / llama.cpp: AUTO + CPU_ONLY, plus PREFER_GPU when [ggufGpuAvailable] (an OpenCL GPU
 * device was registered by the native build, see [LlamaGpuSupport]). No NPU: the Hexagon
 * backend is not built into libbindx_llama.
 * LiteRT (and other formats) keep the full card set.
 */
internal fun allowedAccelerationPreferences(
    format: String,
    ggufGpuAvailable: Boolean = false,
): Set<AccelerationPreference> = when (format.uppercase()) {
    "GGUF" ->
        if (ggufGpuAvailable) {
            setOf(AccelerationPreference.AUTO, AccelerationPreference.PREFER_GPU, AccelerationPreference.CPU_ONLY)
        } else {
            setOf(AccelerationPreference.AUTO, AccelerationPreference.CPU_ONLY)
        }

    else -> ALL_ACCEL_PREFERENCES
}

/** Clamp an invalid stored preference (e.g. NPU on GGUF) to AUTO. */
internal fun clampAccelerationForFormat(
    preference: AccelerationPreference,
    format: String,
    ggufGpuAvailable: Boolean = false,
): AccelerationPreference {
    val allowed = allowedAccelerationPreferences(format, ggufGpuAvailable)
    return if (preference in allowed) preference else AccelerationPreference.AUTO
}

/** UI reason when an option is shown but not selectable for [format], or null if allowed. */
internal fun unavailableAccelerationReason(
    preference: AccelerationPreference,
    format: String,
    ggufGpuAvailable: Boolean = false,
): String? {
    if (preference in allowedAccelerationPreferences(format, ggufGpuAvailable)) return null
    return when (format.uppercase()) {
        "GGUF" ->
            if (preference == AccelerationPreference.PREFER_NPU) {
                "Unavailable for GGUF - the Hexagon NPU backend is not built into llama.cpp here."
            } else {
                "Unavailable for GGUF - no Adreno OpenCL GPU found on this device (CPU only)."
            }

        else -> "Unavailable for this model format."
    }
}

/** Hardware acceleration radio cards, gated by model format (ENG-16.2). */
@Composable
internal fun ModelAccelerationCards(
    selected: AccelerationPreference,
    onSelected: (AccelerationPreference) -> Unit,
    modelFormat: String,
    ggufGpuAvailable: Boolean = false,
) {
    val help =
        when (modelFormat.uppercase()) {
            "GGUF" ->
                if (ggufGpuAvailable) {
                    "GGUF runs on llama.cpp: CPU, or Adreno GPU via OpenCL (${LlamaGpuSupport.deviceLabel()}). Auto = CPU. No NPU."
                } else {
                    "GGUF runs on CPU via llama.cpp - only Auto and CPU Only are selectable"
                }

            else -> "Choose execution target or let BindX pick the fastest"
        }
    Column {
        TuningKnobLabel(
            title = "Hardware acceleration",
            valueText =
                when (selected) {
                    AccelerationPreference.AUTO -> "Auto"
                    AccelerationPreference.PREFER_GPU -> "GPU"
                    AccelerationPreference.PREFER_NPU -> "NPU"
                    AccelerationPreference.CPU_ONLY -> "CPU Only"
                },
            help = help,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val allowedPreferences = allowedAccelerationPreferences(modelFormat, ggufGpuAvailable)
            ACCEL_OPTIONS.filter { it.preference in allowedPreferences }.forEach { option ->
                val isSelected = selected == option.preference
                val unavailableReason = unavailableAccelerationReason(option.preference, modelFormat, ggufGpuAvailable)
                val enabled = unavailableReason == null
                val titleColor =
                    when {
                        !enabled -> Color(0xFF616161)
                        isSelected -> Color(0xFF80D8FF)
                        else -> Color.White
                    }
                val descColor =
                    when {
                        !enabled -> Color(0xFF757575)
                        isSelected -> Color(0xFFB0BEC5)
                        else -> Color.Gray
                    }
                Card(
                    shape = RoundedCornerShape(10.dp),
                    colors =
                        CardDefaults.cardColors(
                            containerColor =
                                when {
                                    !enabled -> Color(0xFF1A1A1A)
                                    isSelected -> Color(0xFF1B2A32)
                                    else -> Color(0xFF252525)
                                },
                        ),
                    border =
                        BorderStroke(
                            1.dp,
                            when {
                                !enabled -> Color(0xFF2A2A2A)
                                isSelected -> Color(0xFF00B0FF)
                                else -> Color(0xFF37474F)
                            },
                        ),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .then(
                                if (enabled) {
                                    Modifier.clickable { onSelected(option.preference) }
                                } else {
                                    Modifier
                                },
                            ),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = isSelected,
                            onClick = { if (enabled) onSelected(option.preference) },
                            enabled = enabled,
                            colors =
                                RadioButtonDefaults.colors(
                                    selectedColor = Color(0xFF00B0FF),
                                    unselectedColor = Color.Gray,
                                    disabledSelectedColor = Color(0xFF455A64),
                                    disabledUnselectedColor = Color(0xFF424242),
                                ),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = option.title,
                                fontWeight = if (isSelected && enabled) FontWeight.Bold else FontWeight.SemiBold,
                                fontSize = 13.sp,
                                color = titleColor,
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = unavailableReason ?: option.description,
                                fontSize = 11.sp,
                                color = if (unavailableReason != null) Color(0xFFFFB74D) else descColor,
                                lineHeight = 14.sp,
                            )
                        }
                    }
                }
            }
        }
    }
}
