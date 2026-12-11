package org.bindx.runtime.ui.models

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
 * GGUF / llama.cpp: AUTO + CPU_ONLY + PREFER_NPU (Hexagon HTP, compiled into libbindx_llama),
 * plus PREFER_GPU when [ggufGpuAvailable] (an OpenCL GPU device was registered, see [LlamaGpuSupport]).
 * LiteRT (and other formats) keep the full card set.
 */
internal fun allowedAccelerationPreferences(
    format: String,
    ggufGpuAvailable: Boolean = false,
): Set<AccelerationPreference> = when (format.uppercase()) {
    "GGUF" ->
        if (ggufGpuAvailable) {
            setOf(
                AccelerationPreference.AUTO,
                AccelerationPreference.PREFER_GPU,
                AccelerationPreference.PREFER_NPU,
                AccelerationPreference.CPU_ONLY,
            )
        } else {
            setOf(
                AccelerationPreference.AUTO,
                AccelerationPreference.PREFER_NPU,
                AccelerationPreference.CPU_ONLY,
            )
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
            "Unavailable for GGUF - no Adreno OpenCL GPU found on this device (CPU or Hexagon NPU)."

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
                    "GGUF runs on llama.cpp: CPU, Adreno GPU via OpenCL (${LlamaGpuSupport.deviceLabel()}), or Hexagon HMX. Auto = CPU."
                } else {
                    "GGUF runs on llama.cpp: CPU or Hexagon HMX. Auto = CPU. No Adreno OpenCL GPU on this device."
                }

            else -> "Choose execution target or let BindX pick the fastest"
        }
    Column {
        CompactTuningLabel(
            title = "Text acceleration",
            infoText = help,
        )
        Spacer(modifier = Modifier.height(6.dp))
        val allowedPreferences = allowedAccelerationPreferences(modelFormat, ggufGpuAvailable)
        val options = ACCEL_OPTIONS.filter { it.preference in allowedPreferences }.map { opt ->
            val shortLabel = when (opt.preference) {
                AccelerationPreference.AUTO -> "Auto"
                AccelerationPreference.PREFER_GPU -> "GPU"
                AccelerationPreference.PREFER_NPU -> "NPU"
                AccelerationPreference.CPU_ONLY -> "CPU"
            }
            Triple(opt.preference, shortLabel, unavailableAccelerationReason(opt.preference, modelFormat, ggufGpuAvailable) == null)
        }
        SegmentedOptionBar(
            options = options,
            selected = selected,
            onSelected = onSelected,
        )
    }
}

@Composable
internal fun CompactTuningLabel(
    title: String,
    infoText: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
        )
        Spacer(modifier = Modifier.width(4.dp))
        org.bindx.runtime.common.ui.InfoIconButton(
            title = title,
            infoText = infoText,
        )
    }
}

@Composable
internal fun ModelVisionAccelerationRow(
    selected: AccelerationPreference,
    onSelected: (AccelerationPreference) -> Unit,
    modelFormat: String,
    ggufGpuAvailable: Boolean = false,
) {
    val isGguf = modelFormat.equals("GGUF", ignoreCase = true)
    val help = if (isGguf) {
        if (ggufGpuAvailable) {
            "Vision encoder (mmproj) backend. Auto selects CPU (fast and never stalls the UI). GPU (OpenCL) uses low-priority chunked dispatches to avoid UI freezes."
        } else {
            "Vision encoder (mmproj) backend. Auto and CPU run on CPU (no Adreno OpenCL GPU available)."
        }
    } else {
        "Vision encoder backend inside LiteRT-LM. Auto follows the Text backend."
    }
    val options = if (isGguf) {
        buildList {
            add(Triple(AccelerationPreference.AUTO, "Auto", true))
            add(Triple(AccelerationPreference.PREFER_GPU, "GPU", ggufGpuAvailable))
            add(Triple(AccelerationPreference.CPU_ONLY, "CPU", true))
        }
    } else {
        allowedAccelerationPreferences(modelFormat, ggufGpuAvailable).map { pref ->
            val label = when (pref) {
                AccelerationPreference.AUTO -> "Auto"
                AccelerationPreference.PREFER_GPU -> "GPU"
                AccelerationPreference.PREFER_NPU -> "NPU"
                AccelerationPreference.CPU_ONLY -> "CPU"
            }
            Triple(pref, label, unavailableAccelerationReason(pref, modelFormat, ggufGpuAvailable) == null)
        }
    }
    Column(modifier = Modifier.padding(top = 8.dp)) {
        CompactTuningLabel(
            title = "Vision acceleration",
            infoText = help,
        )
        Spacer(modifier = Modifier.height(6.dp))
        SegmentedOptionBar(
            options = options,
            selected = selected,
            onSelected = onSelected,
        )
    }
}

@Composable
internal fun <T> SegmentedOptionBar(
    options: List<Triple<T, String, Boolean>>,
    selected: T,
    onSelected: (T) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF1A1F24), RoundedCornerShape(10.dp))
            .border(1.dp, Color(0xFF37474F), RoundedCornerShape(10.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        options.forEach { (value, label, enabled) ->
            val isSelected = selected == value
            Box(
                modifier = Modifier
                    .weight(1f)
                    .background(
                        color = if (isSelected) Color(0xFF16384A) else Color.Transparent,
                        shape = RoundedCornerShape(7.dp),
                    )
                    .then(if (enabled) Modifier.clickable { onSelected(value) } else Modifier)
                    .padding(vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    color = when {
                        !enabled -> Color(0xFF616161)
                        isSelected -> Color(0xFF80D8FF)
                        else -> Color(0xFFB0BEC5)
                    },
                    fontSize = 12.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
    }
}
