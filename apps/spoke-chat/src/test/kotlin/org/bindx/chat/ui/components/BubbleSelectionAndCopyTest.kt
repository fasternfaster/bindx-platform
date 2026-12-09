package org.bindx.chat.ui.components

import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.text.AnnotatedString
import org.bindx.runtime.common.ui.selection.ConversationalClipboardManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BubbleSelectionAndCopyTest {
    private class FakeClipboard : ClipboardManager {
        var lastWritten: AnnotatedString? = null
        override fun getText(): AnnotatedString? = lastWritten
        override fun setText(annotatedString: AnnotatedString) {
            lastWritten = annotatedString
        }
    }

    @Test
    fun `extractSelectedBubbleInfo parses ai, think, user, and untagged selections`() {
        val aiTagged = ConversationalClipboardManager.tagBubbleText("ai_n1", "Gemma", text = "Answer text")
        val aiInfo = extractSelectedBubbleInfo(aiTagged)
        assertEquals("n1", aiInfo.nodeId)
        assertTrue(aiInfo.isAssistant)
        assertEquals("Answer text", aiInfo.text)

        val thinkTagged = ConversationalClipboardManager.tagBubbleText("think_n2_live", "Thinking", text = "Thought")
        val thinkInfo = extractSelectedBubbleInfo(thinkTagged)
        assertEquals("n2", thinkInfo.nodeId)
        assertTrue(thinkInfo.isAssistant)

        val userTagged = ConversationalClipboardManager.tagBubbleText("user_n3", "User", text = "Question")
        val userInfo = extractSelectedBubbleInfo(userTagged)
        assertEquals("n3", userInfo.nodeId)
        assertFalse(userInfo.isAssistant)

        val untagged = extractSelectedBubbleInfo(AnnotatedString("Plain"))
        assertNull(untagged.nodeId)
        assertFalse(untagged.isAssistant)
        assertEquals("Plain", untagged.text)
    }

    @Test
    fun `InterceptingClipboardManager intercepts one-shot without writing to delegate`() {
        val delegate = FakeClipboard()
        val intercepting = InterceptingClipboardManager(delegate)

        var captured: AnnotatedString? = null
        intercepting.interceptNext { captured = it }
        intercepting.setText(AnnotatedString("Selected passage"))

        assertEquals("Selected passage", captured?.text)
        assertNull(delegate.lastWritten)

        intercepting.setText(AnnotatedString("Normal copy"))
        assertEquals("Normal copy", delegate.lastWritten?.text)
    }

    @Test
    fun `MarkdownCopyFormatter preserves markdown for formatted copy and strips for plain copy`() {
        val md = """
            # Heading
            > Quoted line
            Here is **bold** and *italic* with a [link](https://example.com).
            ```kotlin
            val x = 1
            ```
        """.trimIndent()

        val formatted = MarkdownCopyFormatter.toFormattedMarkdown(md)
        assertTrue(formatted.contains("# Heading"))
        assertTrue(formatted.contains("**bold**"))
        assertTrue(formatted.contains("```kotlin"))

        val plain = MarkdownCopyFormatter.toPlainText(md)
        assertFalse(plain.contains("# Heading"))
        assertFalse(plain.contains("**"))
        assertFalse(plain.contains("```"))
        assertTrue(plain.contains("Heading"))
        assertTrue(plain.contains("Quoted line"))
        assertTrue(plain.contains("Here is bold and italic with a link."))
        assertTrue(plain.contains("val x = 1"))
    }
}
