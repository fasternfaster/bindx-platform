package org.bindx.runtime.common.ui

import androidx.compose.foundation.BorderStroke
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
 */
@Composable
fun FavoriteCardMark(tags: List<String>, modifier: Modifier = Modifier) {
    if (tags.isEmpty()) return
    if (tags.size == 1) {
        val tag = tags.first()
        Box(
            modifier = modifier
                .size(18.dp)
                .semantics { contentDescription = "Favorite, ${commonModalityFace(tag).first}" },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.Star,
                contentDescription = null,
                tint = FavoriteYellow,
                modifier = Modifier.size(18.dp),
            )
            Icon(
                painter = painterResource(commonModalityIcon(tag)),
                contentDescription = null,
                tint = Color(0xFF1A1A1A),
                modifier = Modifier.size(9.dp),
            )
        }
        return
    }
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = FavoriteYellow.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, FavoriteYellow),
        modifier = modifier.semantics { contentDescription = "Favorite" },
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
