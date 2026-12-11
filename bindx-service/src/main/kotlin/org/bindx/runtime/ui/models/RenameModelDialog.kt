package org.bindx.runtime.ui.models

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.LocalModelEntity

@Composable
fun RenameModelDialog(
    app: BindXApplication,
    model: LocalModelEntity,
    coroutineScope: CoroutineScope,
    onDismiss: () -> Unit,
) {
    var newNameText by remember(model.modelId) { mutableStateOf(model.displayName) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Edit, contentDescription = null, tint = Color(0xFF00E676))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Rename Model Display Name", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Set a friendly display name for this model. This is for display purposes only; all underlying metadata is preserved.",
                    fontSize = 12.sp,
                    color = Color(0xFFB0BEC5),
                )
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xFF252525),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text("Original Model ID:", fontSize = 10.sp, color = Color.Gray)
                        Text(model.modelId, fontSize = 12.sp, color = Color(0xFF80D8FF), fontWeight = FontWeight.SemiBold)
                    }
                }
                OutlinedTextField(
                    value = newNameText,
                    onValueChange = { newNameText = it },
                    label = { Text("Display Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color(0xFF00E676),
                        focusedLabelColor = Color(0xFF00E676),
                        cursorColor = Color(0xFF00E676),
                    ),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val nameToSave = newNameText.trim().ifBlank { model.modelId }
                    // The dialog and the shade read ai_hub_model_display_names. A folder rescan
                    // rebuilds the catalog from bindx_model_display_names, so both must match.
                    for (prefsName in listOf("ai_hub_model_display_names", "bindx_model_display_names")) {
                        app.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
                            .edit()
                            .putString("name_${model.modelId}", nameToSave)
                            .apply()
                    }
                    coroutineScope.launch(Dispatchers.IO) {
                        app.database.localModelDao().updateDisplayName(model.modelId, nameToSave)
                    }
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E676), contentColor = Color.Black),
            ) {
                Text("Save", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = Color.Gray)
            }
        },
        containerColor = Color(0xFF1E1E1E),
    )
}
