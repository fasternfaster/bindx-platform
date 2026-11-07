package org.bindx.manager.ui.components

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.manager.ui.model.CatalogModel
import org.bindx.runtime.engine.HardwareAssetMatrix

/**
 * Hugging Face model page for a catalog download URL: `https://huggingface.co/<repo>/resolve/<rev>/<file>` becomes
 * `https://huggingface.co/<repo>`. Non-Hugging-Face URLs are returned unchanged.
 */
fun huggingFaceModelPage(downloadUrl: String): String {
    val url = downloadUrl.substringBefore('?')
    if (!url.contains("huggingface.co")) return downloadUrl
    val repo = url.substringAfter("huggingface.co/")
        .substringBefore("/resolve")
        .substringBefore("/blob")
        .trimEnd('/')
    return if (repo.isBlank()) downloadUrl else "https://huggingface.co/$repo"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelCatalogCard(
    model: CatalogModel,
    isFolderSelected: Boolean,
    deviceSoc: String = HardwareAssetMatrix.getSocModel(),
    isInstalled: Boolean = false,
    onDelete: (() -> Unit)? = null,
    onDownload: () -> Unit,
) {
    val canonicalDeviceSoc = remember(deviceSoc) { HardwareAssetMatrix.canonicalSocModel(deviceSoc) }
    val context = LocalContext.current
    val isCompatible = remember(model.targetSoc, deviceSoc) { model.isCompatibleWith(deviceSoc) }
    val socRec = remember(model.downloadUrl, model.modalityCode, deviceSoc) {
        HardwareAssetMatrix.preDownloadRecommendation(
            downloadUrlOrPath = model.downloadUrl,
            modality = model.modalityCode,
            socModel = deviceSoc,
        )
    }

    val matchingBenchmark = remember(model.benchmarks, deviceSoc, canonicalDeviceSoc) {
        model.benchmarks[deviceSoc] ?: model.benchmarks[canonicalDeviceSoc]
    }
    val fallbackBenchmark = remember(model.benchmarks, matchingBenchmark) {
        if (matchingBenchmark == null && model.benchmarks.isNotEmpty()) {
            model.benchmarks.entries.firstOrNull()
        } else {
            null
        }
    }
    val highlightedBenchmarkText = matchingBenchmark?.let { bm ->
        val devSuffix = if (bm.device.isNotBlank()) " (${bm.device})" else ""
        when {
            bm.tokensPerSec != null -> "⚡ ${bm.tokensPerSec} t/s on $canonicalDeviceSoc$devSuffix"
            bm.latencyMs != null -> "⚡ ${bm.latencyMs.toInt()} ms on $canonicalDeviceSoc$devSuffix"
            else -> null
        }
    }
    val secondaryBenchmarkText = fallbackBenchmark?.let { (soc, bm) ->
        when {
            bm.tokensPerSec != null -> "${bm.tokensPerSec} t/s ($soc)"
            bm.latencyMs != null -> "${bm.latencyMs.toInt()} ms ($soc)"
            else -> null
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF242424)),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        model.name,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        fontSize = 16.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = model.taskColor.copy(alpha = 0.18f),
                        border = BorderStroke(1.dp, model.taskColor.copy(alpha = 0.45f)),
                    ) {
                        Text(
                            text = model.taskTag,
                            color = model.taskColor,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                if (onDelete != null) {
                    IconButton(onClick = onDelete, modifier = Modifier.size(24.dp)) {
                        Icon(
                            Icons.Default.Delete,
                            contentDescription = "Delete ${model.name}",
                            tint = Color(0xFFFF5252),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                } else if (isInstalled) {
                    Icon(
                        Icons.Default.Check,
                        contentDescription = "Installed",
                        tint = Color(0xFF00E676),
                        modifier = Modifier.size(16.dp),
                    )
                } else {
                    IconButton(
                        onClick = onDownload,
                        enabled = isCompatible,
                        modifier = Modifier.size(24.dp),
                    ) {
                        Icon(
                            if (isFolderSelected) Icons.Default.Download else Icons.Default.Folder,
                            contentDescription = if (isCompatible) {
                                if (isFolderSelected) "Download ${model.name}" else "Set folder"
                            } else {
                                "Incompatible SoC"
                            },
                            tint = if (isCompatible) model.taskColor else Color(0xFF757575),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${model.sizeText} • Tier: ${model.tier}",
                    fontSize = 11.sp,
                    color = Color(0xFFAAAAAA),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Row(
                    modifier = Modifier.clickable {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(huggingFaceModelPage(model.downloadUrl))))
                        }
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("🤗", fontSize = 13.sp)
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("HF", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (!isCompatible) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = Color(0xFF3B1818),
                        border = BorderStroke(1.dp, Color(0xFFFF5252).copy(alpha = 0.8f)),
                    ) {
                        Text(
                            text = "⚠️ Incompatible SoC (Requires ${model.targetSoc})",
                            color = Color(0xFFFF8A80),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                } else if (!model.targetSoc.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = Color(0xFF132A1F),
                        border = BorderStroke(1.dp, Color(0xFF00E676).copy(alpha = 0.5f)),
                    ) {
                        Text(
                            text = "⚡ NPU Matched (${model.targetSoc})",
                            color = Color(0xFF69F0AE),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = Color(0xFF16291C),
                ) {
                    Text(
                        text = "● ${model.compatibilityBadge}",
                        color = Color(0xFF00E676),
                        fontSize = 10.sp,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = if (socRec.isNpuRecommended) Color(0xFF2A1B3D) else Color(0xFF1E293B),
                    border = BorderStroke(
                        1.dp,
                        if (socRec.isNpuRecommended) {
                            Color(0xFFB388FF).copy(alpha = 0.5f)
                        } else {
                            Color(0xFF64B5F6).copy(alpha = 0.4f)
                        },
                    ),
                ) {
                    Text(
                        text = socRec.badge,
                        color = if (socRec.isNpuRecommended) Color(0xFFD1C4E9) else Color(0xFF90CAF9),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }

            if (highlightedBenchmarkText != null || secondaryBenchmarkText != null) {
                Spacer(modifier = Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (highlightedBenchmarkText != null) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = Color(0xFF2E1A47),
                            border = BorderStroke(1.dp, Color(0xFFD500F9).copy(alpha = 0.6f)),
                        ) {
                            Text(
                                text = highlightedBenchmarkText,
                                color = Color(0xFFFF80AB),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    } else if (secondaryBenchmarkText != null) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = Color(0xFF1E293B),
                            border = BorderStroke(1.dp, Color(0xFF475569)),
                        ) {
                            Text(
                                text = "⚡ Tested: $secondaryBenchmarkText",
                                color = Color(0xFF94A3B8),
                                fontSize = 10.sp,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                model.description,
                fontSize = 12.sp,
                color = Color(0xFFCCCCCC),
                lineHeight = 16.sp,
            )
        }
    }
}
