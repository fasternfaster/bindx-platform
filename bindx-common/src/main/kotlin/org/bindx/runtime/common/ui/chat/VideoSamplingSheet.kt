package org.bindx.runtime.common.ui.chat

import androidx.compose.foundation.background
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.core.FrameMemoryHelper
import org.bindx.runtime.common.attachment.VideoClipFrames
import org.bindx.runtime.common.attachment.VideoLatencyEstimator
import org.bindx.runtime.common.attachment.VideoSamplingConfig

/**
 * Interactive bottom sheet shown when a video clip's estimated processing time
 * exceeds the friction threshold (e.g. > 60s).
 *
 * Allows the user to select quick presets, adjust start/end time span, and
 * tweak the frame rate with real-time feedback on estimated latency and vision tokens.
 * Features a prominent Cancel button so the user can easily back out.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoSamplingSheet(
    videoName: String,
    durationMs: Long,
    maxVideoFrames: Int = FrameMemoryHelper.PROTOCOL_MAX_VIDEO_FRAMES,
    onApply: (VideoSamplingConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    val totalSeconds = (durationMs / 1000f).coerceAtLeast(1f)
    var timeRange by remember { mutableStateOf(0f..totalSeconds) }
    var fps by remember { mutableFloatStateOf(1.0f) }
    var activePreset by remember { mutableStateOf<VideoSamplingConfig.Preset?>(VideoSamplingConfig.Preset.BALANCED) }

    val startMs = (timeRange.start * 1000L).toLong()
    val endMs = (timeRange.endInclusive * 1000L).toLong()
    val currentConfig = remember(startMs, endMs, fps, maxVideoFrames) {
        VideoSamplingConfig(
            startMs = startMs,
            endMs = endMs,
            fps = fps,
            maxFrames = maxVideoFrames,
        )
    }

    val sampleTimes = remember(durationMs, currentConfig) {
        VideoClipFrames.sampleTimesUs(durationMs, currentConfig)
    }
    val frameCount = sampleTimes.size
    val estimatedSec = VideoLatencyEstimator.estimateLatencySeconds(frameCount)
    val estimatedTokens = VideoLatencyEstimator.estimateVisionTokens(frameCount)

    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val sheetBg = if (isLight) Color(0xFFF6F7F9) else Color(0xFF0F172A)
    val cardBg = if (isLight) Color.White else Color(0xFF1E293B)
    val borderCol = if (isLight) Color(0xFFD0D7DE) else Color(0xFF334155)
    val titleCol = if (isLight) Color(0xFF141820) else Color(0xFFF8FAFC)
    val sectionCol = if (isLight) Color(0xFF2B3440) else Color(0xFFCBD5E1)
    val mutedCol = if (isLight) Color(0xFF5A6675) else Color(0xFF94A3B8)
    val accentBlue = if (isLight) Color(0xFF1565C0) else Color(0xFF38BDF8)
    val accentAmber = if (isLight) Color(0xFF9A5B00) else Color(0xFFFBBF24)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = sheetBg,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = "Video Analysis Settings",
                        color = titleCol,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "$videoName • ${String.format(java.util.Locale.US, "%.1f", totalSeconds)}s duration",
                        color = mutedCol,
                        fontSize = 12.sp,
                    )
                }
            }

            // Real-time latency & token badge
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = cardBg,
                border = androidx.compose.foundation.BorderStroke(1.dp, borderCol),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceAround,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "Est. Latency",
                            color = mutedCol,
                            fontSize = 11.sp,
                        )
                        Text(
                            text = if (estimatedSec < 60f) "~${estimatedSec.toInt()}s" else "~${(estimatedSec / 60f).toInt()}m ${(estimatedSec % 60f).toInt()}s",
                            color = if (estimatedSec > 60f) accentAmber else accentBlue,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Box(modifier = Modifier.width(1.dp).height(24.dp).background(borderCol))
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "Frames",
                            color = mutedCol,
                            fontSize = 11.sp,
                        )
                        Text(
                            text = "$frameCount",
                            color = titleCol,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Box(modifier = Modifier.width(1.dp).height(24.dp).background(borderCol))
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "Vision Tokens",
                            color = mutedCol,
                            fontSize = 11.sp,
                        )
                        Text(
                            text = "~${estimatedTokens / 1000}k",
                            color = titleCol,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }

            // Preset Chips
            Text(
                text = "Preset Mode",
                color = sectionCol,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VideoSamplingConfig.Preset.values().forEach { preset ->
                    val isSelected = activePreset == preset
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (isSelected) Color(0xFF2563EB) else cardBg,
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            if (isSelected) Color(0xFF60A5FA) else borderCol,
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .clickable {
                                activePreset = preset
                                fps = preset.fps
                            },
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = preset.label,
                                color = if (isSelected) Color.White else titleCol,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "${preset.fps} fps",
                                color = if (isSelected) Color(0xFFBFDBFE) else mutedCol,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
            }

            // Time Range Trimmer
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Time Span to Analyze",
                        color = sectionCol,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "${String.format(java.util.Locale.US, "%.1f", timeRange.start)}s – ${String.format(java.util.Locale.US, "%.1f", timeRange.endInclusive)}s",
                        color = accentBlue,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                RangeSlider(
                    value = timeRange,
                    onValueChange = { range ->
                        timeRange = range
                        activePreset = null
                    },
                    valueRange = 0f..totalSeconds,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // Frame Rate Slider
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Sampling Rate",
                        color = sectionCol,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "${String.format(java.util.Locale.US, "%.2f", fps)} fps",
                        color = accentBlue,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                Slider(
                    value = fps,
                    onValueChange = {
                        fps = it
                        activePreset = null
                    },
                    valueRange = 0.25f..2.0f,
                    steps = 6,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Action Buttons: Cancel and Apply
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f).height(48.dp),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = mutedCol,
                    ),
                    border = androidx.compose.foundation.BorderStroke(1.dp, borderCol),
                ) {
                    Text(text = "Cancel", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
                Button(
                    onClick = { onApply(currentConfig) },
                    modifier = Modifier.weight(1.5f).height(48.dp),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF2563EB),
                    ),
                ) {
                    Text(text = "Attach & Analyze", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
