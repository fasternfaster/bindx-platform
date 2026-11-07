package org.bindx.runtime.common.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

class CommonExactEntry {
    var open by mutableStateOf(false)
    var draft by mutableStateOf("")
    var dirty by mutableStateOf(false)
    var closedFromField by mutableStateOf(false)

    fun openWith(current: String) {
        draft = current
        dirty = false
        open = true
        closedFromField = false
    }

    fun edit(raw: String) {
        draft = raw
        dirty = true
    }

    fun closeSaving(): String? {
        val keep = if (dirty) draft else null
        open = false
        return keep
    }

    fun close() {
        open = false
    }

    fun takeBadgeTap(current: String): String? {
        if (closedFromField) {
            closedFromField = false
            return null
        }
        if (open) {
            return closeSaving()
        }
        openWith(current)
        return null
    }
}

@Composable
fun rememberCommonExactEntry(): CommonExactEntry = remember { CommonExactEntry() }

@Composable
fun CommonKnobExactField(
    entry: CommonExactEntry,
    current: String,
    label: String,
    accent: Color,
    decimal: Boolean = false,
    onCommit: (String) -> Unit,
) {
    if (!entry.open) return
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    LaunchedEffect(entry.open) {
        delay(50)
        requester.requestFocus()
        keyboard?.show()
    }

    OutlinedTextField(
        value = entry.draft,
        onValueChange = { entry.edit(it) },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Number,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(
            onDone = {
                entry.closeSaving()?.let { onCommit(it) }
                keyboard?.hide()
            },
        ),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = accent,
            cursorColor = accent,
            focusedLabelColor = accent,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .focusRequester(requester)
            .onFocusChanged { state ->
                if (!state.isFocused && entry.open) {
                    entry.closedFromField = true
                    entry.closeSaving()?.let { onCommit(it) }
                }
            },
    )
}
