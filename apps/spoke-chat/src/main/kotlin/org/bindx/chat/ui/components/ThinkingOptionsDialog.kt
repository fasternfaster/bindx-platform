package org.bindx.chat.ui.components

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.ui.statuschrome.ParkingModality

internal data class ThinkingTierOption(
    val id: String?, // null = Hub Default
    val label: String,
    val description: String,
)

private fun geminiMajorVersion(modelId: String): Int =
    Regex("""gemini-(\d+)""").find(modelId.lowercase())?.groupValues?.get(1)?.toIntOrNull() ?: 0

internal fun thinkingOptionsForModel(
    supportsXHigh: Boolean,
    supportedReasoningEfforts: List<String> = emptyList(),
): List<ThinkingTierOption> = buildList {
    add(ThinkingTierOption(null, "Default (Hub)", "Inherits the setting configured in Hub model tuning"))
    if (supportedReasoningEfforts.isNotEmpty()) {
        for (tier in supportedReasoningEfforts) {
            when (tier) {
                "off" -> add(ThinkingTierOption("off", "Off", "Direct responses without internal reasoning tokens"))
                "low" -> add(ThinkingTierOption("low", "Low", "Concise reasoning for straightforward tasks"))
                "med" -> add(ThinkingTierOption("med", "Medium", "Balanced reasoning for general problem solving"))
                "high" -> add(ThinkingTierOption("high", "High", "Deep, extensive reasoning for complex problems"))
                "xhigh" -> add(ThinkingTierOption("xhigh", "XHigh", "Maximum reasoning depth"))
            }
        }
        return@buildList
    }
    if (!supportsXHigh) {
        add(ThinkingTierOption("off", "Off", "Direct responses without internal reasoning tokens"))
    }
    add(ThinkingTierOption("low", "Low", "Concise reasoning for straightforward tasks"))
    add(ThinkingTierOption("med", "Medium", "Balanced reasoning for general problem solving"))
    add(ThinkingTierOption("high", "High", "Deep, extensive reasoning for complex problems"))
    if (supportsXHigh) {
        add(ThinkingTierOption("xhigh", "XHigh", "Maximum reasoning depth (Gemini 4+)"))
    }
}

@Composable
fun ThinkingOptionsDialog(
    context: Context,
    modelId: String,
    modelDisplayName: String,
    supportedReasoningEfforts: List<String> = emptyList(),
    onDismiss: () -> Unit,
) {
    val geminiMajor = remember(modelId) { geminiMajorVersion(modelId) }
    val usesThinkingLevel = geminiMajor >= 3
    val supportsXHigh = geminiMajor >= 4
    val options = remember(supportsXHigh, supportedReasoningEfforts) {
        thinkingOptionsForModel(supportsXHigh, supportedReasoningEfforts)
    }

    val prefs = remember(context) {
        context.getSharedPreferences("spoke_chat_prefs", Context.MODE_PRIVATE)
    }
    val prefKey = "thought_tier_$modelId"
    val savedTier = remember(modelId, supportedReasoningEfforts) {
        val raw = prefs.getString(prefKey, null)
        if (supportedReasoningEfforts.isNotEmpty() && raw != null && raw !in supportedReasoningEfforts) {
            val fallback = supportedReasoningEfforts.first()
            prefs.edit().putString(prefKey, fallback).apply()
            fallback
        } else {
            raw
        }
    }
    var selectedTier by remember(modelId, savedTier) {
        mutableStateOf(savedTier)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1E1E1E),
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Psychology,
                    contentDescription = null,
                    tint = ParkingModality.TEXT.tint,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(
                        text = "Thinking Options",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                    Text(
                        text = modelDisplayName,
                        fontSize = 12.sp,
                        color = Color(0xFF90A4AE),
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = if (usesThinkingLevel) {
                        "Select reasoning level (thinkingLevel) override for this model in Spoke Chat. Overridden values are audited in Inspector."
                    } else {
                        "Select reasoning effort override for this model in Spoke Chat. Overridden values are audited in Inspector."
                    },
                    fontSize = 12.sp,
                    color = Color(0xFFB0BEC5),
                    lineHeight = 16.sp,
                )
                Spacer(Modifier.height(4.dp))
                options.forEach { opt ->
                    val isSelected = selectedTier == opt.id
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (isSelected) Color(0xFF263238) else Color(0xFF161616),
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (isSelected) ParkingModality.TEXT.tint else Color(0xFF37474F),
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { selectedTier = opt.id },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = opt.label,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isSelected) Color.White else Color(0xFFECEFF1),
                                )
                                Text(
                                    text = opt.description,
                                    fontSize = 11.sp,
                                    color = Color(0xFF90A4AE),
                                    lineHeight = 14.sp,
                                )
                            }
                            if (isSelected) {
                                Spacer(Modifier.width(8.dp))
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Selected",
                                    tint = ParkingModality.TEXT.tint,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (selectedTier == null) {
                        prefs.edit().remove(prefKey).apply()
                    } else {
                        prefs.edit().putString(prefKey, selectedTier).apply()
                    }
                    onDismiss()
                },
            ) {
                Text("Save", color = ParkingModality.TEXT.tint, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = Color(0xFF90A4AE))
            }
        },
    )
}
