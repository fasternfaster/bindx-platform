package org.bindx.runtime.common.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.ui.markdown.CommonMarkdownRenderer

/**
 * Common Assistant Response Bubble shared across Spoke Chat, BindX Inspector,
 * and Model Manager Playground.
 *
 * Full support for `<think>` tag reasoning disclosures, markdown rendering,
 * live generation spinners, turn performance metrics, and copy actions.
 */
@Composable
fun AssistantMessageBubble(
    text: String,
    modelName: String,
    modifier: Modifier = Modifier,
    thinkingText: String? = null,
    isGenerating: Boolean = false,
    isStillThinking: Boolean = false,
    isError: Boolean = false,
    ttftMs: Long = 0L,
    tokensPerSec: Double = 0.0,
    totalTokens: Int = 0,
    durationMs: Long = 0L,
    modalityIcon: ImageVector = Icons.AutoMirrored.Filled.Chat,
    modalityTint: Color = Color(0xFFF59E0B),
    onCopy: (() -> Unit)? = null,
    reportAppId: String? = null,
    reportModality: String = "TEXT_LLM",
    /**
     * Metrics in the action row, left of the copy button, such as the phase timers. It takes the row's free
     * width and wraps there. Runs in its own scope so a ticking clock redraws only itself.
     */
    captionSlot: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(end = 16.dp, top = 2.dp, bottom = 2.dp),
    ) {
        // Header: Modality circle + Model name
        DisableSelection {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(bottom = 4.dp, start = 2.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color(0xFF1A1F26),
                    modifier = Modifier.size(18.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = modalityIcon,
                            contentDescription = null,
                            tint = modalityTint,
                            modifier = Modifier.size(11.dp),
                        )
                    }
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = modelName.ifBlank { "Assistant" },
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color(0xFF90A4AE),
                )
            }
        }

        // Thinking Process Bubble (DeepSeek / Reasoning models)
        if (!thinkingText.isNullOrBlank()) {
            ThinkingBubble(
                thinkingText = thinkingText,
                isStillThinking = isStillThinking,
                initiallyExpanded = isStillThinking,
            )
        }

        // Main Assistant Answer Surface
        if (text.isNotBlank() || (isGenerating && thinkingText.isNullOrBlank())) {
            Surface(
                shape = RoundedCornerShape(
                    topStart = 4.dp,
                    topEnd = 16.dp,
                    bottomStart = 16.dp,
                    bottomEnd = 16.dp,
                ),
                color = if (isError) Color(0xFF2D1B1B) else Color(0xFF212121),
                border = if (isError) BorderStroke(1.dp, Color(0xFFEF5350).copy(alpha = 0.5f)) else null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    if (isGenerating && text.isBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(vertical = 4.dp),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = Color(0xFF00E676),
                            )
                            Text(
                                text = "Generating response...",
                                color = Color(0xFFB0BEC5),
                                fontSize = 13.sp,
                            )
                        }
                    } else {
                        CommonMarkdownRenderer(
                            markdown = text,
                            baseTextColor = if (isError) Color(0xFFFF8A80) else Color.White,
                            fontSize = 14.sp,
                        )
                    }
                }
            }
        }

        // Performance metrics and action strip
        val hasMetrics = tokensPerSec > 0 || ttftMs > 0 || totalTokens > 0
        if (hasMetrics || text.isNotBlank() || captionSlot != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, start = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (hasMetrics || captionSlot != null) {
                    Column(modifier = Modifier.weight(1f)) {
                        if (hasMetrics) {
                            Text(
                                text = buildString {
                                    if (ttftMs > 0) append(String.format(java.util.Locale.US, "%.2fs TTFT • ", ttftMs / 1000.0))
                                    if (tokensPerSec > 0) append(String.format(java.util.Locale.US, "%.1f t/s • ", tokensPerSec))
                                    if (totalTokens > 0) append("$totalTokens tok • ")
                                    if (durationMs > 0) append(String.format(java.util.Locale.US, "%.2fs", durationMs / 1000.0))
                                }.removeSuffix(" • "),
                                fontSize = 11.sp,
                                color = Color(0xFF78909C),
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                        captionSlot?.invoke()
                    }
                } else {
                    Spacer(modifier = Modifier.weight(1f))
                }

                if (text.isNotBlank() && !isGenerating) {
                    IconButton(
                        onClick = {
                            if (onCopy != null) {
                                onCopy()
                            } else {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                val clip = ClipData.newPlainText("AI Response", text)
                                clipboard.setPrimaryClip(clip)
                                Toast.makeText(context, "Copied response to clipboard", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.size(24.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = "Copy",
                            tint = Color(0xFF78909C),
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    if (reportAppId != null) {
                        val reportAppVersion = remember(context) {
                            runCatching {
                                context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0"
                            }.getOrDefault("1.0")
                        }
                        org.bindx.runtime.common.ui.report.AiContentReportOverflowButton(
                            appId = reportAppId,
                            appVersion = reportAppVersion,
                            modelId = modelName,
                            modality = reportModality,
                            responseSnippet = text,
                            iconTint = Color(0xFF78909C),
                            buttonSize = 24.dp,
                            iconSize = 14.dp,
                        )
                    }
                }
            }
        }
    }
}
