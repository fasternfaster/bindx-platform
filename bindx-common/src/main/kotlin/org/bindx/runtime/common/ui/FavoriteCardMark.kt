package org.bindx.runtime.common.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private val FavoriteYellow = Color(0xFFFFC107)

/** Modalities this model is the stored favorite for, limited to modalities the model has. */
fun favoriteModalitiesShown(stored: Iterable<String>, modality: String, modalitiesCsv: String): List<String> {
    val picked = stored.mapNotNull { ModalityTags.canonical(it) }.toSet()
    if (picked.isEmpty()) return emptyList()
    return ModalityTags.of(modality, modalitiesCsv).filter { it in picked }
}

fun favoriteModalitiesShown(storedCsv: String, modality: String, modalitiesCsv: String): List<String> = favoriteModalitiesShown(
    storedCsv.split(',', ';', '|'),
    modality,
    modalitiesCsv,
)

/**
 * Left of the model name (`AST-05.11`).
 * One modality: a star with that modality's icon inside. Several: a yellow badge with a yellow border.
 * Tapping shows a tooltip explaining what the favorite badge means.
 */
@Composable
fun FavoriteCardMark(tags: List<String>, modifier: Modifier = Modifier) {
    if (tags.isEmpty()) return
    var showDialog by remember { mutableStateOf(false) }

    if (tags.size == 1) {
        val tag = tags.first()
        Box(
            modifier = modifier
                .size(24.dp)
                .clickable { showDialog = true }
                .semantics { contentDescription = "Favorite, ${commonModalityFace(tag).first}" },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.Star,
                contentDescription = null,
                tint = FavoriteYellow,
                modifier = Modifier.size(24.dp),
            )
            Icon(
                painter = painterResource(commonModalityIcon(tag)),
                contentDescription = null,
                tint = Color(0xFF1A1A1A),
                modifier = Modifier.size(9.dp),
            )
        }
    } else {
        Surface(
            shape = RoundedCornerShape(4.dp),
            color = FavoriteYellow.copy(alpha = 0.16f),
            border = BorderStroke(1.dp, FavoriteYellow),
            modifier = modifier
                .clickable { showDialog = true }
                .semantics { contentDescription = "Favorite" },
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.padding(horizontal = 3.dp, vertical = 2.dp),
            ) {
                tags.forEach { tag ->
                    Icon(
                        painter = painterResource(commonModalityIcon(tag)),
                        contentDescription = commonModalityFace(tag).first,
                        tint = commonModalityColor(tag),
                        modifier = Modifier.size(11.dp),
                    )
                }
            }
        }
    }

    if (showDialog) {
        val modalityNames = tags.joinToString(", ") { commonModalityFace(it).first }
        InfoTooltipDialog(
            title = "Favorite Model",
            infoText = "This model is marked as the favorite for $modalityNames. Favorite models appear first in model lists and are preferred as the default choice for ${if (tags.size == 1) "that modality" else "those modalities"}. You can change favorites in the model's tuning sheet.",
            onDismiss = { showDialog = false },
        )
    }
}
