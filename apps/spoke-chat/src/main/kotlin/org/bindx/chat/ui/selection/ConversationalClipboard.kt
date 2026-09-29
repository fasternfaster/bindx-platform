package org.bindx.chat.ui.selection

import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.text.AnnotatedString

/**
 * Custom Compose [ClipboardManager] that intercepts copied selections to provide
 * conversational speaker attribution when text spans across multiple chat bubbles (SPOKE-01.2.1).
 *
 * - Single-bubble selection: copies raw selected text without prepending speaker labels.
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

        // Determine how many distinct chat bubbles were included in this selection
        val distinctBubbleIds = annotations.map { it.item.substringBefore("||") }.distinct()

        // If only 1 bubble (or no tags) was selected, copy raw text with NO prepended labels
        if (distinctBubbleIds.size <= 1) {
            delegate.setText(annotatedString)
            return
        }

        // Multi-bubble selection: format each bubble chunk with speaker attribution
        val formatted = buildString {
            var lastBubbleId: String? = null
            for (range in annotations) {
                val parts = range.item.split("||", limit = 2)
                val bubbleId = parts[0]
                val speakerLabel = parts.getOrNull(1) ?: "Speaker"
                val chunk = annotatedString.text.substring(range.start, range.end).trim()
                if (chunk.isEmpty()) continue

                if (bubbleId != lastBubbleId) {
                    if (lastBubbleId != null) {
                        append("\n\n")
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
            text: CharSequence,
        ): AnnotatedString {
            val builder = AnnotatedString.Builder()
            builder.pushStringAnnotation(tag = TAG_BUBBLE_INFO, annotation = "$bubbleId||$speakerLabel")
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
