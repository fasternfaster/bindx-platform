package org.bindx.runtime.ui.inspector

import java.util.Locale

/**
 * Inspector text guards (INSP-01.2.6, SPEC_INSPECTOR).
 *
 * An audit row with an inline image data: URI carries the whole PNG as `![prompt](data:image/png;base64,…)`
 * (≈0.6–0.9 MB of text). Laying that out in a Compose `Text` (Raw view, the global Raw filter,
 * transcript copy) blocks the main thread in StaticLayout and ANRs the Hub. Everything that
 * renders audit text *as text* must go through [inspectorSafeText].
 */

/** Ceiling for a single Inspector text block; beyond this the tail is elided. */
internal const val INSPECTOR_TEXT_MAX_CHARS = 32_000

/** Inline `data:` payloads shorter than this are left intact (tiny icons, test fixtures). */
internal const val INLINE_DATA_MIN_PAYLOAD_CHARS = 256

/** Redacts inline base64 payloads and caps length so the result is always cheap to lay out. */
internal fun inspectorSafeText(text: String, maxChars: Int = INSPECTOR_TEXT_MAX_CHARS): String = capInspectorText(redactInlineDataPayloads(text), maxChars)

/** True when [text] holds at least one inline base64 `data:` payload worth redacting. */
internal fun hasInlineDataPayload(text: String?): Boolean = text != null && text.contains(";base64,") && redactInlineDataPayloads(text) != text

/**
 * Replaces every `data:<mime>;base64,<payload>` whose payload is at least [minPayloadChars]
 * long with `data:<mime>;base64,…[≈N KB base64 omitted]`. Linear scan, no regex backtracking.
 * MIME-style 64/76-column line breaks inside the payload are treated as part of it.
 */
internal fun redactInlineDataPayloads(
    text: String,
    minPayloadChars: Int = INLINE_DATA_MIN_PAYLOAD_CHARS,
): String {
    if (!text.contains(";base64,")) return text
    val out = StringBuilder()
    var i = 0
    var changed = false
    while (i < text.length) {
        val dataAt = text.indexOf("data:", i)
        if (dataAt < 0) break
        val markerAt = text.indexOf(";base64,", dataAt)
        val mimeOk = markerAt > dataAt + 5 && markerAt - dataAt <= 5 + 100 &&
            (dataAt + 5 until markerAt).none {
                val c = text[it]
                c.isWhitespace() || c == '(' || c == ')' || c == '"'
            }
        if (!mimeOk) {
            out.append(text, i, dataAt + 5)
            i = dataAt + 5
            continue
        }
        val payloadStart = markerAt + ";base64,".length
        val payloadEnd = scanBase64Payload(text, payloadStart)
        val payloadLen = payloadEnd - payloadStart
        if (payloadLen < minPayloadChars) {
            out.append(text, i, payloadEnd)
            i = payloadEnd
            continue
        }
        out.append(text, i, payloadStart)
        out.append("…[≈").append(formatDecodedSize(payloadLen)).append(" base64 omitted]")
        i = payloadEnd
        changed = true
    }
    if (!changed) return text
    if (i < text.length) out.append(text, i, text.length)
    return out.toString()
}

/** Truncates [text] to [maxChars] (never splitting a surrogate pair) with a visible elision note. */
internal fun capInspectorText(text: String, maxChars: Int = INSPECTOR_TEXT_MAX_CHARS): String {
    if (text.length <= maxChars) return text
    var cut = maxChars
    if (cut > 0 && Character.isHighSurrogate(text[cut - 1])) cut--
    val omitted = text.length - cut
    return text.substring(0, cut) + "\n\n…[$omitted more chars not shown in Inspector]"
}

private fun isBase64Char(c: Char): Boolean = c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '+' || c == '/' || c == '=' || c == '-' || c == '_'

private fun scanBase64Payload(text: String, start: Int): Int {
    var end = start
    var lineLen = 0
    while (end < text.length) {
        val c = text[end]
        if (isBase64Char(c)) {
            end++
            lineLen++
            continue
        }
        // android.util.Base64.DEFAULT / MIME wrap at 76 (or 64) columns; only then is a newline payload.
        val nl = when {
            c == '\n' -> 1
            c == '\r' && end + 1 < text.length && text[end + 1] == '\n' -> 2
            else -> 0
        }
        if (nl > 0 && (lineLen == 76 || lineLen == 64) && end + nl < text.length && isBase64Char(text[end + nl])) {
            end += nl
            lineLen = 0
            continue
        }
        break
    }
    return end
}

private fun formatDecodedSize(base64Chars: Int): String {
    val bytes = base64Chars.toLong() * 3 / 4
    return if (bytes >= 1024 * 1024) {
        String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    } else {
        "${(bytes / 1024).coerceAtLeast(1)} KB"
    }
}
