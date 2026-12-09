package org.bindx.chat.data

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import java.util.UUID
import org.json.JSONObject

data class InlineQuote(
    val id: String = UUID.randomUUID().toString().take(8),
    val text: String,
    val sourceNodeId: String? = null,
) {
    fun preview(maxChars: Int = 28): String {
        val normalized = text.replace(Regex("\\s+"), " ").trim()
        if (normalized.length <= maxChars) return normalized
        return normalized.take(maxChars.coerceAtLeast(1)).trimEnd() + "…"
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("text", text)
        if (!sourceNodeId.isNullOrBlank()) put("sourceNodeId", sourceNodeId)
    }

    companion object {
        fun fromJson(obj: JSONObject): InlineQuote = InlineQuote(
            id = obj.optString("id").ifBlank { UUID.randomUUID().toString().take(8) },
            text = obj.optString("text", ""),
            sourceNodeId = if (obj.isNull("sourceNodeId")) null else obj.optString("sourceNodeId").ifBlank { null },
        )
    }
}

data class ComposerQuote(
    val token: Char,
    val quote: InlineQuote,
)

sealed interface QuoteTextSegment {
    data class Text(val value: String) : QuoteTextSegment
    data class Quote(val quote: InlineQuote) : QuoteTextSegment
}

object InlineQuoteCodec {
    const val TOKEN_BASE: Int = 0xE100
    private val MARKER_REGEX = Regex("""\[\[quote:([A-Za-z0-9_-]+)\]\]""")

    fun marker(id: String): String = "[[quote:$id]]"

    fun insertQuote(
        field: TextFieldValue,
        existing: List<ComposerQuote>,
        quotedText: String,
        sourceNodeId: String? = null,
    ): Pair<TextFieldValue, List<ComposerQuote>> {
        val trimmed = quotedText.trim()
        if (trimmed.isEmpty()) return field to existing

        val usedTokens = existing.mapTo(HashSet()) { it.token }
        var code = TOKEN_BASE
        while (code.toChar() in usedTokens) {
            code++
        }
        val token = code.toChar()
        val quote = InlineQuote(text = trimmed, sourceNodeId = sourceNodeId)
        val entry = ComposerQuote(token = token, quote = quote)

        val text = field.text
        val start = field.selection.min.coerceIn(0, text.length)
        val end = field.selection.max.coerceIn(start, text.length)

        val needLeadingSpace = start > 0 && !text[start - 1].isWhitespace()
        val needTrailingSpace = end < text.length && !text[end].isWhitespace()
        val insert = buildString {
            if (needLeadingSpace) append(' ')
            append(token)
            if (needTrailingSpace) append(' ') else append(' ')
        }
        val updatedText = text.substring(0, start) + insert + text.substring(end)
        val newCursor = (start + insert.length).coerceIn(0, updatedText.length)
        val updatedField = TextFieldValue(
            text = updatedText,
            selection = TextRange(newCursor),
        )
        return updatedField to (existing + entry)
    }

    fun reconcileQuotes(newText: String, existing: List<ComposerQuote>): List<ComposerQuote> {
        if (existing.isEmpty()) return emptyList()
        return existing.filter { newText.indexOf(it.token) >= 0 }
    }

    fun removeQuote(
        field: TextFieldValue,
        existing: List<ComposerQuote>,
        quoteId: String,
    ): Pair<TextFieldValue, List<ComposerQuote>> {
        val target = existing.firstOrNull { it.quote.id == quoteId } ?: return field to existing
        val idx = field.text.indexOf(target.token)
        if (idx < 0) return field to existing.filterNot { it.quote.id == quoteId }
        val updatedText = field.text.removeRange(idx, idx + 1)
        val selStart = field.selection.start.let { if (it > idx) it - 1 else it }.coerceIn(0, updatedText.length)
        val selEnd = field.selection.end.let { if (it > idx) it - 1 else it }.coerceIn(0, updatedText.length)
        return TextFieldValue(updatedText, TextRange(selStart, selEnd)) to existing.filterNot { it.quote.id == quoteId }
    }

    fun toPersistedText(
        composerText: String,
        quotes: List<ComposerQuote>,
    ): Pair<String, List<InlineQuote>> {
        if (quotes.isEmpty()) return composerText to emptyList()
        val byToken = quotes.associateBy { it.token }
        val activeQuotes = mutableListOf<InlineQuote>()
        val sb = StringBuilder(composerText.length + quotes.size * 12)
        for (ch in composerText) {
            val match = byToken[ch]
            if (match != null) {
                activeQuotes.add(match.quote)
                sb.append(marker(match.quote.id))
            } else {
                sb.append(ch)
            }
        }
        return sb.toString() to activeQuotes
    }

    fun toComposerDraft(
        persistedText: String,
        quotes: List<InlineQuote>,
    ): Pair<String, List<ComposerQuote>> {
        if (quotes.isEmpty()) return persistedText to emptyList()
        val byId = quotes.associateBy { it.id }
        val composerQuotes = mutableListOf<ComposerQuote>()
        var nextCode = TOKEN_BASE
        val result = MARKER_REGEX.replace(persistedText) { match ->
            val id = match.groupValues[1]
            val quote = byId[id]
            if (quote != null) {
                val token = (nextCode++).toChar()
                composerQuotes.add(ComposerQuote(token = token, quote = quote))
                token.toString()
            } else {
                match.value
            }
        }
        return result to composerQuotes
    }

    fun expandForModel(
        persistedText: String,
        quotes: List<InlineQuote>,
    ): String {
        if (quotes.isEmpty()) return persistedText
        val byId = quotes.associateBy { it.id }
        return MARKER_REGEX.replace(persistedText) { match ->
            val id = match.groupValues[1]
            val quote = byId[id] ?: return@replace match.value
            val blockquote = quote.text.lines().joinToString("\n") { "> $it" }
            val startIdx = match.range.first
            val endIdx = match.range.last + 1
            val prefix = if (startIdx > 0 && persistedText[startIdx - 1] != '\n') "\n" else ""
            val suffix = if (endIdx < persistedText.length && persistedText[endIdx] != '\n') "\n" else ""
            "$prefix$blockquote$suffix"
        }
    }

    fun parseSegments(
        persistedText: String,
        quotes: List<InlineQuote>,
    ): List<QuoteTextSegment> {
        if (quotes.isEmpty()) {
            return if (persistedText.isEmpty()) emptyList() else listOf(QuoteTextSegment.Text(persistedText))
        }
        val byId = quotes.associateBy { it.id }
        val segments = mutableListOf<QuoteTextSegment>()
        var cursor = 0
        for (match in MARKER_REGEX.findAll(persistedText)) {
            val id = match.groupValues[1]
            val quote = byId[id] ?: continue
            if (match.range.first > cursor) {
                segments.add(QuoteTextSegment.Text(persistedText.substring(cursor, match.range.first)))
            }
            segments.add(QuoteTextSegment.Quote(quote))
            cursor = match.range.last + 1
        }
        if (cursor < persistedText.length) {
            segments.add(QuoteTextSegment.Text(persistedText.substring(cursor)))
        }
        return segments
    }

    fun composerVisualTransformation(quotes: List<ComposerQuote>): VisualTransformation {
        if (quotes.isEmpty()) return VisualTransformation.None
        val byToken = quotes.associateBy { it.token }
        return VisualTransformation { original ->
            val text = original.text
            val builder = AnnotatedString.Builder()
            val origToTrans = IntArray(text.length + 1)
            val transToOrigList = ArrayList<Int>(text.length + 16)

            for (i in text.indices) {
                origToTrans[i] = builder.length
                val ch = text[i]
                val entry = byToken[ch]
                if (entry != null) {
                    val pill = " ❝ ${entry.quote.preview(24)} ❞ "
                    val pillStart = builder.length
                    builder.pushStyle(
                        SpanStyle(
                            background = Color(0xFF1F3B5C),
                            color = Color(0xFF80D8FF),
                            fontWeight = FontWeight.Medium,
                        ),
                    )
                    builder.append(pill)
                    builder.pop()
                    val pillLen = builder.length - pillStart
                    for (k in 0 until pillLen) {
                        transToOrigList.add(if (k == 0) i else i + 1)
                    }
                } else {
                    builder.append(ch)
                    transToOrigList.add(i)
                }
            }
            origToTrans[text.length] = builder.length
            transToOrigList.add(text.length)

            val transformed = builder.toAnnotatedString()
            val transToOrig = transToOrigList.toIntArray()
            val maxOrig = text.length
            val maxTrans = transformed.length

            TransformedText(
                text = transformed,
                offsetMapping = object : OffsetMapping {
                    override fun originalToTransformed(offset: Int): Int =
                        origToTrans[offset.coerceIn(0, maxOrig)]

                    override fun transformedToOriginal(offset: Int): Int =
                        transToOrig[offset.coerceIn(0, maxTrans)]
                },
            )
        }
    }
}
