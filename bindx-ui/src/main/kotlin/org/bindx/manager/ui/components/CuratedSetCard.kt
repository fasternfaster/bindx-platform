package org.bindx.manager.ui.components

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import org.bindx.manager.R
import org.bindx.manager.ui.data.CatalogCuratedSet
import org.bindx.manager.ui.model.CatalogModel
import org.bindx.runtime.common.ui.CommonModalityBadge
import org.bindx.runtime.common.ui.formatModelListCount
import org.bindx.runtime.common.ui.sizeTextToBytes
import org.bindx.runtime.engine.HardwareAssetMatrix

/** True when every model in the set is already installed, so the card shows `Suite Downloaded` instead of a download button. */
fun curatedSetIsComplete(models: List<CatalogModel>, installedModelIds: Set<String>): Boolean = models.all { it.id in installedModelIds }

/**
 * Full-width suite action: the queued download button, or `Suite Downloaded` once every model in the set is installed.
 * Used by the full-screen suite view.
 */
@Composable
fun CuratedSetDownloadAction(
    theme: CuratedSetThemeColors,
    totalText: String,
    isComplete: Boolean,
    isFolderSelected: Boolean,
    onDownloadSet: () -> Unit,
) {
    if (isComplete) {
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = theme.buttonContainer.copy(alpha = 0.18f),
            border = BorderStroke(1.dp, theme.border),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Check, contentDescription = "Suite downloaded", tint = theme.accent, modifier = Modifier.size(15.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Suite Downloaded", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = theme.accent)
            }
        }
    } else {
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
                "Download Entire Suite ($totalText)"
            } else {
                "Set Folder & Download Suite ($totalText)"
            }
            Text(buttonText, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        }
    }
}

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

    set.id == "curated_liquidai" || set.badge.contains("LIQUID", ignoreCase = true) -> CuratedSetThemeColors(
        accent = Color(0xFF2DD4BF),
        container = Color(0xFF0B2524),
        border = Color(0xFF2DD4BF),
        badgeContainer = Color(0xFF2DD4BF).copy(alpha = 0.2f),
        badgeBorder = Color(0xFF2DD4BF).copy(alpha = 0.5f),
        buttonContainer = Color(0xFF2DD4BF),
        buttonContent = Color.Black,
    )

    set.id == "curated_gemma" || set.badge.contains("GEMMA", ignoreCase = true) -> CuratedSetThemeColors(
        accent = Color(0xFF60A5FA),
        container = Color(0xFF101D38),
        border = Color(0xFF60A5FA),
        badgeContainer = Color(0xFF60A5FA).copy(alpha = 0.2f),
        badgeBorder = Color(0xFF60A5FA).copy(alpha = 0.5f),
        buttonContainer = Color(0xFF60A5FA),
        buttonContent = Color.Black,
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

/** Suite badge with optional brand logo (Gemma, Liquid AI). */
@Composable
fun CuratedSetBadge(
    curatedSet: CatalogCuratedSet,
    theme: CuratedSetThemeColors,
    modifier: Modifier = Modifier,
) {
    val logoRes = when {
        curatedSet.id == "curated_gemma" || curatedSet.badge.contains("GEMMA", ignoreCase = true) -> R.drawable.ic_logo_gemma
        curatedSet.id == "curated_liquidai" || curatedSet.badge.contains("LIQUID", ignoreCase = true) -> R.drawable.ic_logo_liquid_ai
        else -> null
    }
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = theme.badgeContainer,
        border = BorderStroke(1.dp, theme.badgeBorder),
        modifier = modifier,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            if (logoRes != null) {
                Icon(
                    painter = painterResource(id = logoRes),
                    contentDescription = null,
                    tint = theme.accent,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
            }
            Text(
                curatedSet.badge,
                color = theme.accent,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CuratedSetHeaderDownloadAction(
    theme: CuratedSetThemeColors,
    totalText: String,
    isComplete: Boolean,
    isFolderSelected: Boolean,
    onDownloadSet: () -> Unit,
) {
    if (isComplete) {
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = theme.buttonContainer.copy(alpha = 0.18f),
            border = BorderStroke(1.dp, theme.border),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Default.Check,
                    contentDescription = "Suite downloaded",
                    tint = theme.accent,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    "Downloaded",
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                    color = theme.accent,
                    maxLines = 1,
                )
            }
        }
    } else {
        Surface(
            onClick = onDownloadSet,
            shape = RoundedCornerShape(8.dp),
            color = theme.buttonContainer,
            contentColor = theme.buttonContent,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Default.Download,
                    contentDescription = if (isFolderSelected) {
                        "Download entire suite ($totalText)"
                    } else {
                        "Set folder and download suite ($totalText)"
                    },
                    modifier = Modifier.size(14.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    totalText,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Curated model suite card in the horizontally scrolling `Get Started` row; the header shows the badge and compact
 * download action, followed by a concise summary, model count, and per-model lines with compatibility markers.
 * Tapping the card opens the full-screen suite view with the full description and highlights.
 */
@Composable
fun CuratedSetCard(
    curatedSet: CatalogCuratedSet,
    deviceSoc: String = HardwareAssetMatrix.getSocModel(),
    isFolderSelected: Boolean = true,
    installedModelIds: Set<String> = emptySet(),
    modifier: Modifier = Modifier,
    onClick: () -> Unit = {},
    onDownloadSet: () -> Unit = {},
    onDownloadModel: (CatalogModel) -> Unit = {},
) {
    val theme = remember(curatedSet.id, curatedSet.badge) { resolveCuratedSetColors(curatedSet) }
    val totalSize = remember(curatedSet.models) { curatedSetTotalText(curatedSet.models) }
    val isComplete = remember(curatedSet.models, installedModelIds) { curatedSetIsComplete(curatedSet.models, installedModelIds) }

    Card(
        colors = CardDefaults.cardColors(containerColor = theme.container),
        border = BorderStroke(1.dp, theme.border),
        shape = RoundedCornerShape(14.dp),
        modifier = modifier.clickable { onClick() },
    ) {
        Column(modifier = Modifier.padding(14.dp).fillMaxWidth()) {
            // Header Row: Badge & Download Action
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                CuratedSetBadge(
                    curatedSet = curatedSet,
                    theme = theme,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(modifier = Modifier.width(8.dp))
                CuratedSetHeaderDownloadAction(
                    theme = theme,
                    totalText = totalSize,
                    isComplete = isComplete,
                    isFolderSelected = isFolderSelected,
                    onDownloadSet = onDownloadSet,
                )
            }

            if (curatedSet.cardSummary.isNotBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    curatedSet.cardSummary,
                    fontSize = 12.sp,
                    color = Color(0xFFCBD5E1),
                    lineHeight = 16.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
            Text(
                formatModelListCount("INCLUDED MODELS", curatedSet.models.size, curatedSet.models.size),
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
                        CommonModalityBadge(
                            modalityCode = model.modalityCode,
                            taskTag = model.taskTag,
                            taskColor = model.taskColor,
                            modalitiesCsv = model.modalitiesCsv,
                            compact = true,
                        )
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
                        if (!isCompatible) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("\u26A0\uFE0F", color = Color(0xFFFF8A80), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        } else if (!model.targetSoc.isNullOrBlank()) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("\u26A1", color = Color(0xFF69F0AE), fontSize = 11.sp, fontWeight = FontWeight.Bold)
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
        }
    }
}
