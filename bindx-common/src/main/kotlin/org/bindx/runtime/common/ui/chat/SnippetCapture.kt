package org.bindx.runtime.common.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Texts of [SnippetCapture]. Pure so the states are unit-tested. */
object SnippetCaptureText {
    const val TITLE = "Snippet Capture (16 kHz Mono)"
    const val RECORD = "Record Snippet"

    fun button(isRecording: Boolean, elapsedSec: Int, maxSec: Int): String =
        if (isRecording) "Stop (${elapsedSec}s / ${maxSec}s)" else RECORD
}

/**
 * The STT Playground's snippet capture card: title row ([title], [headerTrailing] e.g. the Auto-transcribe
 * switch), the [LiveWaveform], Record/Stop with extra [actions] beside it, and a [footer]. Only the STT
 * Playground shows this card; chat composers show just the [LiveWaveform] while their mic records.
 */
@Composable
fun SnippetCapture(
    isRecording: Boolean,
    rmsLevel: Float,
    elapsedSec: Int,
    maxSec: Int,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = Color(0xFF00E676),
    title: String = SnippetCaptureText.TITLE,
    headerTrailing: (@Composable () -> Unit)? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF161B22)),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, Color(0xFF30363D)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    color = Color(0xFFAAAAAA),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f, fill = false),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                headerTrailing?.invoke()
            }
            LiveWaveform(
                rmsLevel = rmsLevel,
                isActive = isRecording,
                modifier = Modifier.fillMaxWidth().height(64.dp),
                color = accent,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onToggle,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isRecording) Color(0xFFEF4444) else accent,
                        contentColor = Color.Black,
                    ),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = if (isRecording) Icons.Default.Stop else Icons.Default.Mic,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = SnippetCaptureText.button(isRecording, elapsedSec, maxSec),
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                    )
                }
                actions?.invoke(this)
            }
            footer?.invoke()
        }
    }
}
