package org.bindx.runtime.ui.models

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
 * Draft for the blue value badge. The number stays local until Done, focus loss, or a second tap.
 * A focus-loss close sets [closedFromField] so that same tap does not reopen the box.
 */
internal class ExactEntry {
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

    /** Slider moved. Keep a typed draft. Refresh an untouched one. */
    fun noteExternal(current: String) {
        if (open && !dirty && draft != current) draft = current
    }

    /** Close. Returns the draft only when the user changed it. */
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

    /**
     * Badge tap. Null means opened, swallowed after focus loss, or closed without an edit.
     * A returned string is a dirty draft to apply.
     */
    fun takeBadgeTap(current: String): String? {
        if (closedFromField) {
            closedFromField = false
            return null
        }
        if (!open) {
            openWith(current)
            return null
        }
        return finish()
    }
}

@Composable
internal fun rememberExactEntry(): ExactEntry {
    val entry = remember { ExactEntry() }
    LaunchedEffect(entry.closedFromField) {
        if (entry.closedFromField) {
            delay(350)
            entry.closedFromField = false
        }
    }
    return entry
}

/** Inline exact-number box. Hidden until the badge opens [entry]. */
@Composable
internal fun KnobExactField(
    entry: ExactEntry,
    current: String,
    label: String,
    accent: Color,
    decimal: Boolean,
    signed: Boolean = false,
    onCommit: (String) -> Unit,
) {
    LaunchedEffect(current) { entry.noteExternal(current) }
    if (!entry.open) return
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var gainedFocus by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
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
        singleLine = true,
        label = { Text(label) },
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
                val text = entry.finish()
                if (text != null) onCommit(text)
            },
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .focusRequester(focusRequester)
            .onFocusChanged { state ->
                if (state.isFocused) {
                    gainedFocus = true
                } else if (gainedFocus && entry.open) {
                    entry.closedFromField = true
                    val text = entry.finish()
                    if (text != null) onCommit(text)
                }
            },
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = accent,
            focusedLabelColor = accent,
            cursorColor = accent,
            focusedTextColor = Color.White,
            unfocusedTextColor = Color.White,
        ),
    )
}

internal fun sanitizeDigits(raw: String, maxDigits: Int = 7): String =
    raw.filter { it.isDigit() }.take(maxDigits)

/** Digits, with one leading minus so a thinking budget can be typed as -1. */
internal fun sanitizeSignedDigits(raw: String, maxDigits: Int = 7): String {
    val digits = raw.filter { it.isDigit() }.take(maxDigits)
    return if (raw.trimStart().startsWith('-')) "-$digits" else digits
}

internal fun sanitizeDecimal(raw: String, maxDecimals: Int = 4): String {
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

internal fun parseExactInt(raw: String, min: Int, max: Int): Int? {
    val value = raw.trim().toIntOrNull() ?: return null
    return value.coerceIn(min, max)
}

internal fun parseExactFloat(raw: String, min: Float, max: Float): Float? {
    val normalized = raw.trim().removeSuffix(".")
    val value = normalized.toFloatOrNull() ?: return null
    if (!value.isFinite()) return null
    return value.coerceIn(min, max)
}

/** On-grid values keep [gridDecimals] places. Anything else shows the extra digits. */
internal fun formatKnobDecimal(value: Float, gridDecimals: Int): String {
    val factor = 10.0.pow(gridDecimals.toDouble()).toFloat()
    val scaled = value * factor
    val nearest = scaled.roundToInt().toFloat()
    val onGrid = abs(scaled - nearest) < 0.2f
    if (onGrid) return String.format(Locale.US, "%.${gridDecimals}f", value)
    return String.format(Locale.US, "%.4f", value).trimEnd('0').trimEnd('.')
}
