package org.bindx.manager.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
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
) {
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
