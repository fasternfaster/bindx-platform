package org.bindx.manager.ui.components.playground

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Guidance notice text and its "Don't show again" choice (reopened from "(i) Notice" on the selector row). */
internal object BenchmarkGuidance {
    private const val PREFS_NAME = "bindx_benchmarks_store"
    private const val KEY_HIDDEN = "hide_benchmark_guidance"

    val BULLETS = listOf(
        "Models run one after another. Keep BindX open and the screen on until it finishes.",
        "SoC temps of 100 \u00B0C+ under sustained inference are normal. The phone throttles itself to stay safe; runs that hit it are flagged Throttled.",
        "The cooldown between models waits for temps to drop so results are comparable.",
        "Take the phone out of its case and put it on a hard, cool surface: not charging, out of the sun.",
        "Close other apps for steadier numbers.",
        "No need to run everything at once: add models to a saved benchmark later, and re-run single models with Re-run Selected.",
        "Battery use is high.",
        "Compare runs from the same phone, settings and conditions.",
    )

    fun isHidden(context: android.content.Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE).getBoolean(KEY_HIDDEN, false)

    fun setHidden(context: android.content.Context, hidden: Boolean) {
        context.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE).edit().putBoolean(KEY_HIDDEN, hidden).apply()
    }
}

/**
 * Guidance & thermal notice for the Benchmark workspace: short bullets, a dismiss button and "Don't show again".
 * Shown until dismissed with "Don't show again"; "(i) Notice" on the selector row reopens it.
 */
@Composable
fun BenchmarkPreRunGuidanceCard(
    visible: Boolean,
    onDismiss: (dontShowAgain: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var dontShowAgain by remember { mutableStateOf(false) }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
        modifier = modifier,
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E24)),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, Color(0xFFE5A93C).copy(alpha = 0.5f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.WarningAmber,
                            contentDescription = null,
                            tint = Color(0xFFE5A93C),
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "Benchmark Guidance & Thermal Notice",
                            color = Color(0xFFE5A93C),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    IconButton(
                        onClick = { onDismiss(dontShowAgain) },
                        modifier = Modifier.size(24.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Dismiss Guidance",
                            tint = Color.Gray,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    BenchmarkGuidance.BULLETS.forEach { line ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("\u2022", color = Color(0xFFE5A93C), fontSize = 11.sp, lineHeight = 15.sp, fontWeight = FontWeight.Bold)
                            Text(line, color = Color(0xFFCCCCCC), fontSize = 11.sp, lineHeight = 15.sp)
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.clickable { dontShowAgain = !dontShowAgain },
                    ) {
                        Checkbox(
                            checked = dontShowAgain,
                            onCheckedChange = { dontShowAgain = it },
                            colors = CheckboxDefaults.colors(
                                checkedColor = Color(0xFF00E676),
                                uncheckedColor = Color.Gray,
                            ),
                            modifier = Modifier.size(24.dp),
                        )
                        Text(
                            text = "Don't show again",
                            color = Color.LightGray,
                            fontSize = 11.sp,
                        )
                    }

                    TextButton(
                        onClick = { onDismiss(dontShowAgain) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    ) {
                        Text("Understood", color = Color(0xFF00E676), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
