package org.bindx.runtime.ui.models

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Compatibility-mode card. Hidden when [badge] is null. */
@Composable
internal fun ModelCompatibilityNotice(
    badge: String?,
    message: String?,
) {
    if (badge == null || message == null) return
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF2A2418)),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, Color(0xFFFFB74D).copy(alpha = 0.5f)),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Default.Warning,
                contentDescription = null,
                tint = Color(0xFFFFB74D),
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column {
                Text(
                    text = "$badge • Compatibility Mode",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFFFFCC80),
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = message,
                    fontSize = 11.sp,
                    color = Color(0xFFFFE0B2),
                )
            }
        }
    }
}

/**
 * Values BindX needs that neither a sidecar JSON nor the model file supplied (Lev 2026-10-28: the sidecar is
 * optional; warn only about what is actually missing). Modality has its own "unclassified" warning.
 * - Text / vision models need a context window (GGUF headers carry `<arch>.context_length`).
 * - An ONNX voice (Piper) needs its `<model>.onnx.json` voice config.
 */
internal fun missingRequiredMetadata(
    hasSidecar: Boolean,
    modality: String,
    modalitiesCsv: String,
    contextWindow: Int,
    fileUriString: String,
): List<String> {
    if (hasSidecar) return emptyList()
    val cleanUri = fileUriString.lowercase().trimEnd('/')
    val isLiteRt = cleanUri.endsWith(".litertlm") || cleanUri.endsWith(".tflite")
    if (isLiteRt) return emptyList()
    val tags = org.bindx.runtime.common.ui.ModalityTags.of(modality, modalitiesCsv)
    val missing = mutableListOf<String>()
    if (("TEXT_LLM" in tags || "VISION" in tags) && contextWindow <= 0) missing += "context window"
    if ("TTS" in tags && cleanUri.endsWith(".onnx")) missing += "voice config (.onnx.json)"
    return missing
}

/** Unclassified-modality and missing-metadata warnings. Hidden when neither applies. */
@Composable
internal fun ModelClassificationNotice(
    unclassified: Boolean,
    missingValues: List<String>,
    onGenerateSidecar: (() -> Unit)? = null,
) {
    if (!unclassified && missingValues.isEmpty()) return
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF2A2418)),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, Color(0xFFFFA000).copy(alpha = 0.5f)),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                Icons.Default.Warning,
                contentDescription = null,
                tint = Color(0xFFFFB74D),
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    buildString {
                        if (unclassified) {
                            append("This model is unavailable until you choose a modality below. ")
                        }
                        if (missingValues.isNotEmpty()) {
                            append("Missing ${missingValues.joinToString(" and ")}: not in the model file and no sidecar JSON next to it. Add the matching .json (for example model.onnx.json beside model.onnx).")
                        }
                    },
                    fontSize = 12.sp,
                    color = Color(0xFFFFE0B2),
                    lineHeight = 16.sp,
                )
                if (onGenerateSidecar != null) {
                    androidx.compose.foundation.layout.Spacer(modifier = Modifier.height(8.dp))
                    androidx.compose.material3.OutlinedButton(
                        onClick = onGenerateSidecar,
                        shape = RoundedCornerShape(8.dp),
                        colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(
                            contentColor = Color(0xFFFFCC80),
                        ),
                        border = BorderStroke(1.dp, Color(0xFFFFB74D)),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text("Generate Sidecar JSON", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ModelTuningPrivacyNote() {
    org.bindx.runtime.common.ui.InfoTextLink(
        label = "100% On-Device Privacy Guaranteed",
        title = "Zero-Internet Architecture & Privacy",
        infoText = "BindX operates strictly without internet permissions. All AI model weights, token processing, neural inference, and prompt caching execute 100% locally on your device hardware (NPU/GPU/CPU). No text, audio, image, or telemetry data is ever transmitted externally.",
        color = Color(0xFF81C784),
        modifier = Modifier.padding(horizontal = 4.dp),
    )
}
