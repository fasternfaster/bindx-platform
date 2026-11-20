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
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/**
 * Draft for an editable numeric value badge. Holds local edits until Done, focus loss, or badge re-tap.
 */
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

    /** Refreshes an untouched draft when an external slider updates the backing value. */
    fun noteExternal(current: String) {
        if (open && !dirty && draft != current) draft = current
    }

    /** Closes and returns the draft if the user modified it, or null otherwise. */
    fun finish(): String? {
        if (!open) return null
        val committed = if (dirty) draft else null
        open = false
        dirty = false
        return committed
    }

    fun discard() {
        open = false
        dirty = false
        closedFromField = false
    }

    fun closeSaving(): String? = finish()

    fun close() {
        discard()
    }

    fun takeBadgeTap(current: String): String? {
        if (closedFromField) {
            closedFromField = false
            return null
        }
        if (open) {
            return finish()
        }
        openWith(current)
        return null
    }
}

@Composable
fun rememberCommonExactEntry(): CommonExactEntry {
    val entry = remember { CommonExactEntry() }
    LaunchedEffect(entry.closedFromField) {
        if (entry.closedFromField) {
            delay(350)
            entry.closedFromField = false
        }
    }
    return entry
}

@Composable
fun CommonKnobExactField(
    entry: CommonExactEntry,
    current: String,
    label: String,
    accent: Color,
    decimal: Boolean = false,
    signed: Boolean = false,
    textColor: Color = Color.White,
    onCommit: (String) -> Unit,
) {
    LaunchedEffect(current) { entry.noteExternal(current) }
    if (!entry.open) return
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var gainedFocus by remember { mutableStateOf(false) }

    LaunchedEffect(entry.open) {
        delay(50)
        requester.requestFocus()
        keyboard?.show()
    }

    OutlinedTextField(
        value = entry.draft,
        onValueChange = { raw ->
            entry.edit(
                when {
                    decimal -> sanitizeDecimal(raw)
                    signed -> sanitizeSignedDigits(raw)
                    else -> sanitizeDigits(raw)
                },
            )
        },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            keyboardType = when {
                decimal -> KeyboardType.Decimal
                signed -> KeyboardType.Text
                else -> KeyboardType.Number
            },
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(
            onDone = {
                keyboard?.hide()
                entry.finish()?.let(onCommit)
            },
        ),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = accent,
            cursorColor = accent,
            focusedLabelColor = accent,
            focusedTextColor = textColor,
            unfocusedTextColor = textColor,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .focusRequester(requester)
            .onFocusChanged { state ->
                if (state.isFocused) {
                    gainedFocus = true
                } else if (gainedFocus && entry.open) {
                    entry.closedFromField = true
                    entry.finish()?.let(onCommit)
                }
            },
    )
}

fun sanitizeDigits(raw: String, maxDigits: Int = 7): String = raw.filter { it.isDigit() }.take(maxDigits)

/** Digits with one leading minus so negative sentinel budgets can be typed. */
fun sanitizeSignedDigits(raw: String, maxDigits: Int = 7): String {
    val digits = raw.filter { it.isDigit() }.take(maxDigits)
    return if (raw.trimStart().startsWith('-')) "-$digits" else digits
}

fun sanitizeDecimal(raw: String, maxDecimals: Int = 4): String {
    val cleaned = buildString {
        var dot = false
        for (ch in raw) {
            when {
                ch.isDigit() -> append(ch)

                ch == '.' && !dot -> {
                    dot = true
                    append(ch)
                }
            }
        }
    }
    val dotAt = cleaned.indexOf('.')
    if (dotAt < 0) return cleaned.take(6)
    val whole = cleaned.substring(0, dotAt).take(6)
    val frac = cleaned.substring(dotAt + 1).take(maxDecimals)
    return "$whole.$frac"
}

fun parseExactInt(raw: String, min: Int, max: Int): Int? {
    val value = raw.trim().toIntOrNull() ?: return null
    return value.coerceIn(min, max)
}

fun parseExactFloat(raw: String, min: Float, max: Float): Float? {
    val normalized = raw.trim().removeSuffix(".")
    val value = normalized.toFloatOrNull() ?: return null
    if (!value.isFinite()) return null
    return value.coerceIn(min, max)
}

/** Formats on-grid decimals to [gridDecimals] places while keeping finer user-entered precision. */
fun formatKnobDecimal(value: Float, gridDecimals: Int): String {
    val factor = 10.0.pow(gridDecimals.toDouble()).toFloat()
    val scaled = value * factor
    val nearest = scaled.roundToInt().toFloat()
    val onGrid = abs(scaled - nearest) < 0.2f
    if (onGrid) return String.format(Locale.US, "%.${gridDecimals}f", value)
    return String.format(Locale.US, "%.4f", value).trimEnd('0').trimEnd('.')
}
