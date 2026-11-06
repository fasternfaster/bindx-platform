package org.bindx.manager.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import org.bindx.manager.ui.data.CatalogCuratedSet
import org.bindx.manager.ui.model.CatalogModel
import org.bindx.runtime.common.ui.sizeTextToBytes
import org.bindx.runtime.engine.HardwareAssetMatrix

/** Total of a curated set's catalog sizes, e.g. "~2.53 GB". */
fun curatedSetTotalText(models: List<CatalogModel>): String {
    val bytes = models.sumOf { sizeTextToBytes(it.sizeText) }
    val gb = bytes / (1L shl 30).toDouble()
    return if (gb >= 1.0) String.format(Locale.US, "~%.2f GB", gb) else String.format(Locale.US, "~%d MB", bytes shr 20)
}

data class CuratedSetThemeColors(
    val accent: Color,
    val container: Color,
    val border: Color,
    val badgeContainer: Color,
    val badgeBorder: Color,
    val buttonContainer: Color,
    val buttonContent: Color,
)

fun resolveCuratedSetColors(set: CatalogCuratedSet): CuratedSetThemeColors = when {
    set.id == "curated_1" || set.badge.contains("QUICK", ignoreCase = true) -> CuratedSetThemeColors(
        accent = Color(0xFF00E676),
        container = Color(0xFF132418),
        border = Color(0xFF00E676),
        badgeContainer = Color(0xFF00E676).copy(alpha = 0.2f),
        badgeBorder = Color(0xFF00E676).copy(alpha = 0.5f),
        buttonContainer = Color(0xFF00E676),
        buttonContent = Color.Black,
    )

    set.id == "curated_2" || set.badge.contains("BALANCED", ignoreCase = true) -> CuratedSetThemeColors(
        accent = Color(0xFF38BDF8),
        container = Color(0xFF0B1F33),
        border = Color(0xFF38BDF8),
        badgeContainer = Color(0xFF38BDF8).copy(alpha = 0.2f),
        badgeBorder = Color(0xFF38BDF8).copy(alpha = 0.5f),
        buttonContainer = Color(0xFF38BDF8),
        buttonContent = Color.Black,
    )

    set.id == "curated_3" || set.badge.contains("FLAGSHIP", ignoreCase = true) -> CuratedSetThemeColors(
        accent = Color(0xFFB388FF),
        container = Color(0xFF1F1735),
        border = Color(0xFFB388FF),
        badgeContainer = Color(0xFFB388FF).copy(alpha = 0.2f),
        badgeBorder = Color(0xFFB388FF).copy(alpha = 0.6f),
        buttonContainer = Color(0xFFB388FF),
        buttonContent = Color(0xFF1F1735),
    )

    else -> CuratedSetThemeColors(
        accent = Color(0xFF818CF8),
        container = Color(0xFF1E1B4B),
        border = Color(0xFF818CF8),
        badgeContainer = Color(0xFF818CF8).copy(alpha = 0.2f),
        badgeBorder = Color(0xFF818CF8).copy(alpha = 0.5f),
        buttonContainer = Color(0xFF818CF8),
        buttonContent = Color.Black,
    )
}

/**
 * Curated model suite card; displays set badge, title, description, highlights,
 * model breakdown with compatibility/task tags, and a 1-tap queued download button.
 */
@Composable
fun CuratedSetCard(
    curatedSet: CatalogCuratedSet,
    deviceSoc: String = HardwareAssetMatrix.getSocModel(),
    isFolderSelected: Boolean = true,
    installedModelIds: Set<String> = emptySet(),
    onDownloadSet: () -> Unit,
    onDownloadModel: (CatalogModel) -> Unit = {},
) {
    val theme = remember(curatedSet.id, curatedSet.badge) { resolveCuratedSetColors(curatedSet) }
    val totalSize = remember(curatedSet.models) { curatedSetTotalText(curatedSet.models) }

    Card(
        colors = CardDefaults.cardColors(containerColor = theme.container),
        border = BorderStroke(1.dp, theme.border),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            // Header Row: Badge & Total Size
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = theme.badgeContainer,
                    border = BorderStroke(1.dp, theme.badgeBorder),
                ) {
                    Text(
                        curatedSet.badge,
                        color = theme.accent,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                Text("Total: $totalSize", color = theme.accent, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }

            Spacer(modifier = Modifier.height(10.dp))
            Text(curatedSet.title, fontWeight = FontWeight.Bold, color = Color.White, fontSize = 16.sp)

            if (curatedSet.description.isNotBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    curatedSet.description,
                    fontSize = 12.sp,
                    color = Color(0xFFCBD5E1),
                    lineHeight = 16.sp,
                )
            }

            if (curatedSet.highlights.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                curatedSet.highlights.forEach { h ->
                    Row(
                        verticalAlignment = Alignment.Top,
                        modifier = Modifier.padding(vertical = 1.dp),
                    ) {
                        Text("\u2022 ", color = theme.accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Text(h, fontSize = 12.sp, color = Color(0xFFE2E8F0))
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(color = theme.accent.copy(alpha = 0.25f), thickness = 1.dp)
            Spacer(modifier = Modifier.height(10.dp))

            Text(
                "INCLUDED MODELS (${curatedSet.models.size})",
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF94A3B8),
                letterSpacing = 0.8.sp,
            )
            Spacer(modifier = Modifier.height(6.dp))

            curatedSet.models.forEach { model ->
                val isCompatible = remember(model.targetSoc, deviceSoc) { model.isCompatibleWith(deviceSoc) }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("\u2022", color = theme.accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            model.name,
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = model.taskColor.copy(alpha = 0.2f),
                            border = BorderStroke(1.dp, model.taskColor.copy(alpha = 0.5f)),
                        ) {
                            Text(
                                model.taskTag,
                                color = model.taskColor,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                            )
                        }
                        if (!isCompatible) {
                            Spacer(modifier = Modifier.width(4.dp))
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = Color(0xFF3B1818),
                                border = BorderStroke(1.dp, Color(0xFFFF5252).copy(alpha = 0.6f)),
                            ) {
                                Text(
                                    "⚠️ ${model.targetSoc}",
                                    color = Color(0xFFFF8A80),
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                )
                            }
                        } else if (!model.targetSoc.isNullOrBlank()) {
                            Spacer(modifier = Modifier.width(4.dp))
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = Color(0xFF132A1F),
                                border = BorderStroke(1.dp, Color(0xFF00E676).copy(alpha = 0.5f)),
                            ) {
                                Text(
                                    "⚡ ${model.targetSoc}",
                                    color = Color(0xFF69F0AE),
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                )
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(model.sizeText, color = Color(0xFFAAAAAA), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        Spacer(modifier = Modifier.width(8.dp))
                        if (model.id in installedModelIds) {
                            Icon(
                                Icons.Default.Check,
                                contentDescription = "Installed",
                                tint = Color(0xFF00E676),
                                modifier = Modifier.size(16.dp),
                            )
                        } else {
                            IconButton(
                                onClick = { onDownloadModel(model) },
                                modifier = Modifier.size(24.dp),
                            ) {
                                Icon(
                                    Icons.Default.Download,
                                    contentDescription = "Download ${model.name}",
                                    tint = theme.accent,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            Button(
                onClick = onDownloadSet,
                colors = ButtonDefaults.buttonColors(
                    containerColor = theme.buttonContainer,
                    contentColor = theme.buttonContent,
                ),
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
            ) {
                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                val buttonText = if (isFolderSelected) {
                    "Download Entire Suite ($totalSize)"
                } else {
                    "Set Folder & Download Suite ($totalSize)"
                }
                Text(
                    buttonText,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
