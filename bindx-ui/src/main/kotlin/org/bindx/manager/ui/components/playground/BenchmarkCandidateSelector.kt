package org.bindx.manager.ui.components.playground

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.core.Modality
import org.bindx.manager.ui.model.PlaygroundModel
import org.bindx.runtime.common.ui.*

/**
 * Candidate item for comparative benchmark selection.
 * For TTS models, allows distinguishing individual voice embeddings on the same underlying model.
 */
data class BenchmarkCandidate(
    val model: PlaygroundModel,
    val voiceId: String? = null,
) {
    val uniqueKey: String get() = if (voiceId != null) "${model.id}::$voiceId" else model.id
    val displayLabel: String get() = if (voiceId != null) "${model.displayName} ($voiceId)" else model.displayName
}

/**
 * Multi-model candidate selector sheet/dialog for the Comparative Benchmark workspace.
 * Filters models by active modality and allows selecting 2 or more models.
 */
@Composable
fun BenchmarkCandidateSelector(
    availableModels: List<PlaygroundModel>,
    selectedCandidates: Set<BenchmarkCandidate>,
    onToggleCandidate: (BenchmarkCandidate) -> Unit,
    activeModality: String?,
    modifier: Modifier = Modifier,
) {
    val filtered = remember(availableModels, activeModality) {
        if (activeModality.isNullOrBlank()) availableModels
        else availableModels.filter { model ->
            ModalityTags.of(model.modality, model.modalitiesCsv).contains(activeModality)
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF181818)),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, Color(0xFF2C2C2C)),
        modifier = modifier.fillMaxWidth(),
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
                Text(
                    text = "Select Models to Compare (${selectedCandidates.size} selected)",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                )
                if (selectedCandidates.size < 2) {
                    Text(
                        text = "Pick ≥ 2 models",
                        color = Color(0xFFE5A93C),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            if (filtered.isEmpty()) {
                Text(
                    text = "No models installed for modality '$activeModality'.",
                    color = Color.Gray,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 240.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    filtered.forEach { model ->
                        // For TTS models with voices, allow picking specific voice embeddings
                        if (activeModality == Modality.TTS && model.voices.isNotEmpty()) {
                            model.voices.forEach { voice ->
                                val candidate = BenchmarkCandidate(model, voice)
                                val isSelected = selectedCandidates.any { it.uniqueKey == candidate.uniqueKey }
                                CandidateRow(
                                    label = candidate.displayLabel,
                                    subLabel = "${model.format} · ${model.sizeMb} MB",
                                    isSelected = isSelected,
                                    onClick = { onToggleCandidate(candidate) },
                                )
                            }
                        } else {
                            val candidate = BenchmarkCandidate(model, null)
                            val isSelected = selectedCandidates.any { it.uniqueKey == candidate.uniqueKey }
                            CandidateRow(
                                label = candidate.displayLabel,
                                subLabel = "${model.format} · ${model.sizeMb} MB",
                                isSelected = isSelected,
                                onClick = { onToggleCandidate(candidate) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CandidateRow(
    label: String,
    subLabel: String,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (isSelected) Color(0xFF1E3A2B) else Color(0xFF222222),
        border = BorderStroke(1.dp, if (isSelected) Color(0xFF00E676) else Color(0xFF333333)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subLabel,
                    fontSize = 10.5.sp,
                    color = Color.Gray,
                )
            }
            Checkbox(
                checked = isSelected,
                onCheckedChange = { onClick() },
                colors = CheckboxDefaults.colors(
                    checkedColor = Color(0xFF00E676),
                    uncheckedColor = Color.Gray,
                ),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
