package org.bindx.manager.ui.components

import android.app.ActivityManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.bindx.manager.marketplace.HubSearch
import org.bindx.manager.marketplace.HuggingFaceMarketplace
import org.bindx.manager.ui.model.ModelVariant
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

@Composable
fun DownloadManifestDialog(
    modelName: String,
    repoId: String,
    variant: ModelVariant,
    confirmLabel: String,
    onConfirm: (ModelVariant) -> Unit,
    onDismiss: () -> Unit,
) {
    val userEdited = remember(variant.downloadUrl, variant.quant) { mutableStateOf(false) }
    var rows by remember(variant.downloadUrl, variant.quant) { mutableStateOf(HubSearch.initialManifest(variant)) }
    var loading by remember(repoId, variant.downloadUrl) { mutableStateOf(repoId.isNotBlank()) }
    var confident by remember(variant.downloadUrl, variant.quant) { mutableStateOf(true) }
    val manualMode = variant.downloadUrl.isBlank() && variant.packageFiles.isEmpty()

    LaunchedEffect(repoId, variant.downloadUrl, variant.quant) {
        if (repoId.isBlank()) {
            loading = false
            return@LaunchedEffect
        }
        val files = HuggingFaceMarketplace.fetchRepoFiles(repoId)
        val maps = linkedMapOf<String, List<String>>()
        for (file in files) {
            val leaf = file.path.substringAfterLast('/').lowercase()
            if (leaf == "model.safetensors.index.json" || leaf == "pytorch_model.bin.index.json") {
                val names = HuggingFaceMarketplace.fetchWeightMap(repoId, file.path)
                if (names.isNotEmpty()) maps[file.path] = names
            }
        }
        if (!userEdited.value) {
            val (draft, ok) = HubSearch.manifestDraft(variant, files, maps)
            rows = draft
            confident = ok
        }
        loading = false
    }

    val context = LocalContext.current
    val ramBytes = remember {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        manager?.getMemoryInfo(info)
        info.totalMem
    }
    val chosen = rows.filter { it.checked }
    val bytes = chosen.sumOf { it.sizeBytes }
    val overRam = HubSearch.overDeviceRam(bytes, ramBytes)
    val summary = buildString {
        append(chosen.size)
        append(if (chosen.size == 1) " file" else " files")
        if (bytes > 0L) {
            append(" · ")
            append(HubSearch.sizeText(bytes))
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Color(0xFF1E1E1E),
            border = BorderStroke(1.dp, Color(0xFF333333)),
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .padding(horizontal = 8.dp, vertical = 8.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxSize().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Download Package Manifest",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                    )
                    TextButton(onClick = onDismiss) {
                        Text("Cancel", color = Color(0xFFAAAAAA), fontSize = 13.sp)
                    }
                }
                Text(
                    modelName,
                    color = Color(0xFF90CAF9),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xFF2A2315),
                    border = BorderStroke(1.dp, Color(0xFFFFB74D).copy(alpha = 0.5f)),
                ) {
                    Text(
                        "This model is unverified and may not work in BindX.",
                        color = Color(0xFFFFCC80),
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier.padding(10.dp),
                    )
                }
                if (overRam) {
                    Text(
                        "These files are ${HubSearch.sizeText(bytes)}, larger than this phone's ${HubSearch.sizeText(ramBytes)} of RAM. That can still be all right in some cases.",
                        color = Color(0xFFFFB74D),
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                    )
                }
                Text(
                    if (manualMode) {
                        "No model package was detected automatically. Select the files you want to download from this repository."
                    } else {
                        "These are the files for ${variant.quant}. Uncheck a file to leave it out, or check another file from the repository."
                    },
                    color = Color(0xFFB0BEC5),
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                )
                if (!confident && !loading) {
                    Text(
                        "Some parts of this quant look missing.",
                        color = Color(0xFFFFB74D),
                        fontSize = 11.sp,
                    )
                }
                if (loading) {
                    Text("Reading the repository…", color = Color(0xFFAAAAAA), fontSize = 11.sp)
                }
                HorizontalDivider(color = Color(0xFF333333))
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScrollWithIndicator(rememberScrollState())
                        .padding(end = 8.dp),
                ) {
                    if (!loading && rows.isEmpty()) {
                        Text(
                            "No files found in this repository.",
                            color = Color(0xFFAAAAAA),
                            fontSize = 12.sp,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                    rows.forEach { row ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = row.checked,
                                onCheckedChange = { checked ->
                                    userEdited.value = true
                                    rows = rows.map { item ->
                                        if (item.path == row.path) item.copy(checked = checked) else item
                                    }
                                },
                                colors = CheckboxDefaults.colors(
                                    checkedColor = Color(0xFF00E676),
                                    uncheckedColor = Color(0xFF888888),
                                    checkmarkColor = Color.Black,
                                ),
                            )
                            ManifestFileLabel(
                                path = row.path,
                                modifier = Modifier.weight(1f),
                                nameColor = Color.White,
                                nameSize = 12.sp,
                            )
                            if (row.sizeBytes > 0L) {
                                Text(
                                    HubSearch.sizeText(row.sizeBytes),
                                    color = Color(0xFFAAAAAA),
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(start = 8.dp),
                                )
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(summary, color = Color(0xFFAAAAAA), fontSize = 11.sp)
                    Button(
                        onClick = { onConfirm(HubSearch.applyManifest(variant, repoId, rows)) },
                        enabled = chosen.isNotEmpty(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF00E676),
                            contentColor = Color.Black,
                        ),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Text(confirmLabel, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ManifestFileLabel(
    path: String,
    modifier: Modifier = Modifier,
    nameColor: Color = Color.White,
    nameSize: TextUnit = 12.sp,
    bullet: Boolean = false,
    nameMaxLines: Int = Int.MAX_VALUE,
) {
    val (name, folder) = HubSearch.fileNameAndFolder(path)
    Column(modifier = modifier) {
        Text(
            text = if (bullet) "• $name" else name,
            color = nameColor,
            fontSize = nameSize,
            maxLines = nameMaxLines,
            overflow = TextOverflow.Ellipsis,
        )
        if (folder != null) {
            Text(
                text = folder,
                color = Color(0xFF78909C),
                fontSize = 10.sp,
                lineHeight = 12.sp,
                modifier = if (bullet) Modifier.padding(start = 10.dp) else Modifier,
            )
        }
    }
}
