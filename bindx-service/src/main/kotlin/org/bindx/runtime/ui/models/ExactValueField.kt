package org.bindx.runtime.ui.models

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import org.bindx.runtime.common.ui.CommonExactEntry
import org.bindx.runtime.common.ui.CommonKnobExactField
import org.bindx.runtime.common.ui.rememberCommonExactEntry

internal typealias ExactEntry = CommonExactEntry

@Composable
internal fun rememberExactEntry(): ExactEntry = rememberCommonExactEntry()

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
) = CommonKnobExactField(
    entry = entry,
    current = current,
    label = label,
    accent = accent,
    decimal = decimal,
    signed = signed,
    textColor = Color.White,
    onCommit = onCommit,
)

internal fun sanitizeDigits(raw: String, maxDigits: Int = 7): String = org.bindx.runtime.common.ui.sanitizeDigits(raw, maxDigits)

/** Digits, with one leading minus so a thinking budget can be typed as -1. */
internal fun sanitizeSignedDigits(raw: String, maxDigits: Int = 7): String = org.bindx.runtime.common.ui.sanitizeSignedDigits(raw, maxDigits)

internal fun sanitizeDecimal(raw: String, maxDecimals: Int = 4): String = org.bindx.runtime.common.ui.sanitizeDecimal(raw, maxDecimals)

internal fun parseExactInt(raw: String, min: Int, max: Int): Int? = org.bindx.runtime.common.ui.parseExactInt(raw, min, max)

internal fun parseExactFloat(raw: String, min: Float, max: Float): Float? = org.bindx.runtime.common.ui.parseExactFloat(raw, min, max)

/** On-grid values keep [gridDecimals] places. Anything else shows the extra digits. */
internal fun formatKnobDecimal(value: Float, gridDecimals: Int): String = org.bindx.runtime.common.ui.formatKnobDecimal(value, gridDecimals)
