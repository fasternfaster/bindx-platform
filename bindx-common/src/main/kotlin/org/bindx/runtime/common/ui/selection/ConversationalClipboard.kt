package org.bindx.runtime.common.ui.selection

import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.text.AnnotatedString

/**
 * Custom Compose [ClipboardManager] for BindX Inspector that provides
 * conversational speaker attribution when text is copied across turns (SPOKE-01.2.1, INSP-05).
 *
 * - Single-bubble selection: copies raw text without prepending speaker labels.
 * - Multi-bubble selection: injects "User:\n<text>\n\n<Model Name>:\n<text>" into the clipboard.
 */
class ConversationalClipboardManager(
    private val delegate: ClipboardManager,
) : ClipboardManager {

    override fun getText(): AnnotatedString? = delegate.getText()

    override fun hasText(): Boolean = delegate.hasText()

    override fun setText(annotatedString: AnnotatedString) {
        val annotations = annotatedString.getStringAnnotations(TAG_BUBBLE_INFO, 0, annotatedString.length)
            .sortedBy { it.start }

        val distinctBubbleIds = annotations.map { it.item.substringBefore("||") }.distinct()

        // Single bubble (or untagged text): copy raw text with NO prepended labels
        if (distinctBubbleIds.size <= 1) {
            delegate.setText(annotatedString)
            return
        }

        val distinctSessionIds = annotations.mapNotNull {
            val parts = it.item.split("||")
            if (parts.size >= 3) parts[2].takeIf { s -> s.isNotBlank() } else null
        }.distinct()

        val isCrossSession = distinctSessionIds.size > 1

        // Multi-bubble selection: format each bubble chunk with speaker (and optional session) attribution
        val formatted = buildString {
            var lastSessionId: String? = null
            var lastBubbleId: String? = null

            for (range in annotations) {
                val parts = range.item.split("||")
                val bubbleId = parts[0]
                val speakerLabel = parts.getOrNull(1) ?: "Speaker"
                val sessionId = parts.getOrNull(2)
                val sessionHeader = parts.getOrNull(3) ?: sessionId

                val start = range.start.coerceIn(0, annotatedString.text.length)
                val end = range.end.coerceIn(start, annotatedString.text.length)
                val chunk = annotatedString.text.substring(start, end).trim()
                if (chunk.isEmpty()) continue

                if (isCrossSession && !sessionId.isNullOrBlank() && sessionId != lastSessionId) {
                    if (lastSessionId != null) {
                        append("\n\n")
                    }
                    append("$sessionHeader:\n")
                    lastSessionId = sessionId
                    lastBubbleId = null
                }

                if (bubbleId != lastBubbleId) {
                    if (lastBubbleId != null) {
                        append("\n\n")
                    } else if (isCrossSession && !sessionId.isNullOrBlank()) {
                        append("\n")
                    }
                    append("$speakerLabel:\n")
                    lastBubbleId = bubbleId
                } else {
                    append(" ")
                }
                append(chunk)
            }
        }

        if (formatted.isNotBlank()) {
            delegate.setText(AnnotatedString(formatted))
        } else {
            delegate.setText(annotatedString)
        }
    }

    companion object {
        const val TAG_BUBBLE_INFO = "bubble_info"

        fun tagBubbleText(
            bubbleId: String,
            speakerLabel: String,
            sessionId: String? = null,
            sessionHeader: String? = null,
            text: CharSequence,
        ): AnnotatedString {
            val builder = AnnotatedString.Builder()
            val tagPayload = if (!sessionId.isNullOrBlank()) {
                "$bubbleId||$speakerLabel||$sessionId||${sessionHeader ?: sessionId}"
            } else {
                "$bubbleId||$speakerLabel"
            }
            builder.pushStringAnnotation(tag = TAG_BUBBLE_INFO, annotation = tagPayload)
            if (text is AnnotatedString) {
                builder.append(text)
            } else {
                builder.append(text.toString())
            }
            builder.pop()
            return builder.toAnnotatedString()
        }
    }
}
