package org.bindx.chat.ui.components

import org.bindx.chat.ui.theme.LocalSpokeColors

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.tools.MemoryChip
import org.bindx.chat.tools.MemoryUndo
import org.bindx.chat.tools.SpokeToolRunner
import org.bindx.chat.tools.ToolRound
import org.bindx.chat.tools.ToolRoundText
import org.json.JSONObject

internal data class PromotedGeneratedImage(
    val roundId: String,
    val uri: String,
    val caption: String,
)

internal data class MemoryWrittenCardModel(
    val roundId: String,
    val name: String,
    val fact: String,
    val isUpdate: Boolean,
    val chip: MemoryChip,
)

/**
 * Promotes `generate_image` outputs to render inline with the final answer in Default mode
 * when the Working/Worked disclosure is collapsed (`SPOKE-02.12.1`).
 */
internal fun promotedGeneratedImages(
    rounds: List<ToolRound>,
    collapseWork: Boolean,
    workOpen: Boolean,
    answerText: String,
    nodeGeneratedImageUri: String?,
    extraToolTitles: Map<String, String> = emptyMap(),
): List<PromotedGeneratedImage> {
    if (!collapseWork || workOpen) return emptyList()
    val seenUris = LinkedHashSet<String>()
    val result = mutableListOf<PromotedGeneratedImage>()
    for (round in rounds) {
        if (round.error || round.name != "generate_image") continue
        val caption = ToolRoundText.summary(round.name, round.arguments, extraToolTitles)
        for (rawUri in round.effectiveImageUris()) {
            val uri = rawUri.trim()
            if (uri.isBlank()) continue
            if (uri == nodeGeneratedImageUri) continue
            if (answerText.contains(uri)) continue
            if (seenUris.add(uri)) {
                result.add(PromotedGeneratedImage(roundId = round.id, uri = uri, caption = caption))
            }
        }
    }
    return result
}

/**
 * Surfaces visible "Memory Written" cards for saved/updated memories outside the collapsed
 * Working/Worked disclosure (`SPOKE-02.12.2`).
 */
internal fun promotedMemoryWrittenCards(rounds: List<ToolRound>): List<MemoryWrittenCardModel> {
    val result = mutableListOf<MemoryWrittenCardModel>()
    for (round in rounds) {
        if (round.error || round.memoryUndo.isBlank()) continue
        val obj = runCatching { JSONObject(round.memoryUndo) }.getOrNull() ?: continue
        if (obj.optString("kind") != "saved") continue
        val chip = MemoryUndo.chip(round.memoryUndo) ?: continue
        val name = obj.optString("name").ifBlank {
            SpokeToolRunner.stringField(round.arguments, "name").orEmpty()
        }
        val fact = SpokeToolRunner.stringField(round.arguments, "text").orEmpty()
        val isUpdate = obj.optBoolean("hadPrevious", false)
        result.add(
            MemoryWrittenCardModel(
                roundId = round.id,
                name = name,
                fact = fact,
                isUpdate = isUpdate,
                chip = chip,
            ),
        )
    }
    return result
}

@Composable
internal fun MemoryWrittenCard(
    model: MemoryWrittenCardModel,
    onUndo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spoke = LocalSpokeColors.current
    var expanded by remember(model.roundId) { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (spoke.isDark) Color(0xFF1A2421) else spoke.accentGreenContainer.copy(alpha = 0.6f),
        border = BorderStroke(1.dp, if (spoke.isDark) Color(0xFF2E5C4E) else spoke.accentGreen.copy(alpha = 0.4f)),
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
    ) {
        Column(
            modifier = Modifier
                .clickable { expanded = !expanded }
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Default.BookmarkAdded,
                        contentDescription = null,
                        tint = spoke.accentGreen,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Memory Written",
                        color = spoke.accentGreen,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (model.isUpdate) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = spoke.accentGreenContainer,
                        ) {
                            Text(
                                text = "Updated",
                                color = spoke.accentGreen,
                                fontSize = 10.sp,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                            )
                        }
                    }
                }
                Text(
                    text = model.chip.action,
                    color = if (model.chip.canUndo) spoke.accentBlue else spoke.textMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = if (model.chip.canUndo) {
                        Modifier
                            .clickable(role = Role.Button) { onUndo() }
                            .semantics { contentDescription = "Undo saved memory ${model.name}" }
                            .padding(start = 8.dp, top = 2.dp, bottom = 2.dp)
                    } else {
                        Modifier.padding(start = 8.dp)
                    },
                )
            }
            if (model.name.isNotBlank()) {
                Text(
                    text = model.name,
                    color = spoke.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            if (model.fact.isNotBlank()) {
                Text(
                    text = model.fact,
                    color = spoke.textSecondary,
                    fontSize = 12.sp,
                    maxLines = if (expanded) Int.MAX_VALUE else 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}
