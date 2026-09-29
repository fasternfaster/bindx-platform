package org.bindx.runtime.ui.models

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.core.Modality
import org.bindx.runtime.ui.components.ModalityChip

internal val MODEL_MODALITY_OPTIONS = listOf(
    Modality.TEXT_LLM to "Text Generation (LLM)",
    Modality.TEXT_TO_IMAGE to "Image Generation (Diffusion)",
    Modality.VISION to "Vision & Image Analysis",
    Modality.TTS to "Text-to-Speech (TTS)",
    Modality.STT to "Speech-to-Text (STT)",
)

/** Modality editor = dropdown only (no chip above — avoids 3× "Text Generation"). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModelModalityField(
    selectedModality: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onModalitySelected: (String) -> Unit,
) {
    Column {
        Text("Modality", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        Spacer(modifier = Modifier.height(6.dp))
        ExposedDropdownMenuBox(
            expanded = expanded,
            onExpandedChange = onExpandedChange,
        ) {
            OutlinedTextField(
                value = MODEL_MODALITY_OPTIONS.find { it.first == selectedModality }?.second
                    ?: "Select a classification",
                onValueChange = {},
                readOnly = true,
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                modifier = Modifier
                    .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                    .fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = Color(0xFF00B0FF),
                    unfocusedBorderColor = Color(0xFF555555),
                ),
            )
            ExposedDropdownMenu(
                expanded = expanded,
                onDismissRequest = { onExpandedChange(false) },
            ) {
                MODEL_MODALITY_OPTIONS.forEach { (code, label) ->
                    DropdownMenuItem(
                        text = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                ModalityChip(modality = code, compact = true)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(label)
                            }
                        },
                        onClick = {
                            onModalitySelected(code)
                            onExpandedChange(false)
                        },
                    )
                }
            }
        }
    }
}
