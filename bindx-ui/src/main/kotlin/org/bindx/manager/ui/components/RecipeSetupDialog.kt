package org.bindx.manager.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.manager.ui.model.CatalogModel

/** A recipe names one catalog model; anything else fails clearly (never a different model). */
object RecipeSetup {
    fun match(catalog: List<CatalogModel>, suggestedModelId: String): CatalogModel? = catalog.firstOrNull { it.id == suggestedModelId }

    fun missingText(suggestedModelId: String): String = if (suggestedModelId.isBlank()) "No model was suggested." else "'$suggestedModelId' is not in the model catalog."
}

@Composable
fun RecipeSetupDialog(
    callingApp: String,
    purpose: String,
    suggestedModelId: String,
    model: CatalogModel?,
    hasFolder: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (CatalogModel) -> Unit,
    matchedGroups: List<MatchedRecipeGroup> = emptyList(),
) {
    if (matchedGroups.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = onDismiss,
            containerColor = Color(0xFF161D26),
            title = {
                Text("$callingApp • Recommended Models", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 16.sp)
            },
            text = {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 400.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(matchedGroups, key = { "${it.request.packageName}:${it.request.groupId}" }) { group ->
                        Surface(
                            color = Color(0xFF1E2733),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, Color(0xFF2D3A4A)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(
                                    text = "${group.request.requiredModality} • Pick 1 from this group",
                                    color = Color(0xFF80D8FF),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                )
                                if (group.request.purpose.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(group.request.purpose, color = Color(0xFFCFD8DC), fontSize = 11.sp)
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                                if (group.candidates.isEmpty()) {
                                    Text(
                                        text = "No matching catalog model found for this filter.",
                                        color = Color(0xFFFF8A80),
                                        fontSize = 11.sp,
                                    )
                                } else {
                                    group.candidates.take(4).forEach { candidate ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = candidate.model.name,
                                                    color = Color.White,
                                                    fontWeight = FontWeight.SemiBold,
                                                    fontSize = 12.sp,
                                                )
                                                val tag = when {
                                                    candidate.isInstalled -> "Installed"
                                                    candidate.isTestedPriority -> "App Tested • ${candidate.model.sizeText}"
                                                    else -> "Compatible • ${candidate.model.sizeText}"
                                                }
                                                Text(
                                                    text = tag,
                                                    color = if (candidate.isInstalled) Color(0xFF00E676) else Color(0xFF90A4AE),
                                                    fontSize = 10.sp,
                                                )
                                            }
                                            if (!candidate.isInstalled) {
                                                Button(
                                                    onClick = { onConfirm(candidate.model) },
                                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7C4DFF)),
                                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                ) {
                                                    Text(if (hasFolder) "Download" else "Pick Folder", fontSize = 11.sp)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = onDismiss) { Text("Close", color = Color.White) }
            },
        )
        return
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            val titleText = if (callingApp.contains("Download", ignoreCase = true) ||
                callingApp.contains("Service", ignoreCase = true) ||
                callingApp.contains("Hub", ignoreCase = true) ||
                callingApp.contains("Daemon", ignoreCase = true)
            ) {
                "$callingApp Download"
            } else {
                "$callingApp Setup"
            }
            Text(titleText, fontWeight = FontWeight.Bold, color = Color.White)
        },
        text = {
            Column {
                Text("\"$callingApp\" needs a model for:", fontSize = 13.sp, color = Color(0xFFDDDDDD))
                Spacer(modifier = Modifier.height(4.dp))
                Text(purpose, fontSize = 12.sp, color = Color(0xFF00E676), fontWeight = FontWeight.Medium)
                Spacer(modifier = Modifier.height(12.dp))
                Surface(
                    color = Color(0xFF1E1E1E),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        if (model == null) {
                            Text(RecipeSetup.missingText(suggestedModelId), fontSize = 12.sp, color = Color(0xFFFF5252))
                        } else {
                            Text(model.name, fontWeight = FontWeight.Bold, color = Color.White, fontSize = 13.sp)
                            Text(model.sizeText, fontSize = 11.sp, color = Color(0xFFAAAAAA))
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (model == null) {
                TextButton(onClick = onDismiss) { Text("Close", color = Color.White) }
            } else {
                Button(
                    onClick = { onConfirm(model) },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7C4DFF)),
                ) {
                    Text(if (hasFolder) "Download & Continue" else "Select Folder First")
                }
            }
        },
        dismissButton = {
            if (model != null) TextButton(onClick = onDismiss) { Text("Cancel", color = Color.White) }
        },
    )
}
