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

/** Unclassified-modality and missing-sidecar warnings. Hidden when neither applies. */
@Composable
internal fun ModelClassificationNotice(
    unclassified: Boolean,
    missingSidecar: Boolean,
) {
    if (!unclassified && !missingSidecar) return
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
            Text(
                buildString {
                    if (unclassified) {
                        append("This model is unavailable until you choose a modality below. ")
                    }
                    if (missingSidecar) {
                        append("No sidecar JSON was found next to the weights. If you downloaded files manually, add the matching .json (for example model.onnx.json beside model.onnx). BindX Manager will write this metadata automatically in a future update.")
                    }
                },
                fontSize = 12.sp,
                color = Color(0xFFFFE0B2),
                lineHeight = 16.sp,
            )
        }
    }
}

@Composable
internal fun ModelTuningPrivacyNote() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(horizontal = 4.dp),
    ) {
        Text(
            text = "🔒 Privacy: 100% On-Device. BindX operates without internet permission; inference executes locally and prompt data never leaves this device.",
            fontSize = 11.sp,
            color = Color(0xFF81C784),
            lineHeight = 15.sp,
        )
    }
}
