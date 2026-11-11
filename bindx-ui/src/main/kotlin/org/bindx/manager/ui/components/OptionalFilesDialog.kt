package org.bindx.manager.ui.components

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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.bindx.manager.marketplace.HubSearch
import org.bindx.manager.ui.model.OptionalFile
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

/**
 * Lets the user add catalog optional files, one at a time or all of them.
 * [installedPaths] are already in the model folder. They stay checked and are not downloaded again.
 * Leaving every other box unchecked confirms nothing.
 */
@Composable
fun OptionalFilesDialog(
    modelName: String,
    description: String,
    files: List<OptionalFile>,
    confirmLabel: String,
    installedPaths: Set<String> = emptySet(),
    onConfirm: (List<OptionalFile>) -> Unit,
    onDismiss: () -> Unit,
) {
    var checked by remember(files) { mutableStateOf(emptySet<String>()) }
    val chosen = files.filter { it.path in checked && it.path !in installedPaths }
    val bytes = chosen.sumOf { it.sizeBytes }
    val summary = if (chosen.isEmpty()) {
        "None selected"
    } else {
        buildString {
            append(chosen.size)
            append(" selected")
            if (bytes > 0L) {
                append(" · ")
                append(HubSearch.sizeText(bytes))
            }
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
                        "Optional files",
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
                if (description.isNotBlank()) {
                    Text(
                        description,
                        color = Color(0xFFB0BEC5),
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = {
                        checked = files.map { it.path }.filter { it !in installedPaths }.toSet()
                    }) {
                        Text("Select all", color = Color(0xFF00E676), fontSize = 12.sp)
                    }
                    TextButton(onClick = { checked = emptySet() }) {
                        Text("Clear", color = Color(0xFFAAAAAA), fontSize = 12.sp)
                    }
                    if (installedPaths.isNotEmpty()) {
                        Text(
                            "${installedPaths.size} already in this model",
                            color = Color(0xFF00E676),
                            fontSize = 11.sp,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                HorizontalDivider(color = Color(0xFF333333))
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScrollWithIndicator(rememberScrollState())
                        .padding(end = 8.dp),
                ) {
                    files.forEach { file ->
                        val installed = file.path in installedPaths
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = installed || file.path in checked,
                                onCheckedChange = { on ->
                                    if (installed) return@Checkbox
                                    checked = if (on) checked + file.path else checked - file.path
                                },
                                enabled = !installed,
                                colors = CheckboxDefaults.colors(
                                    checkedColor = Color(0xFF00E676),
                                    uncheckedColor = Color(0xFF888888),
                                    checkmarkColor = Color.Black,
                                    disabledCheckedColor = Color(0xFF00E676),
                                    disabledIndeterminateColor = Color(0xFF00E676),
                                ),
                            )
                            Text(
                                file.name,
                                color = Color.White,
                                fontSize = 13.sp,
                                modifier = Modifier.weight(1f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                HubSearch.sizeText(file.sizeBytes),
                                color = Color(0xFFAAAAAA),
                                fontSize = 12.sp,
                                modifier = Modifier.padding(start = 8.dp),
                            )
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
                        onClick = { onConfirm(chosen) },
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
