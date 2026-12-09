package org.bindx.chat.data

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.bindx.chat.viewmodel.InferenceTurnText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InlineQuoteTest {
    @Test
    fun `insert multiple quotes, type around, reconcile, and remove`() {
        val initial = TextFieldValue("Hello world", TextRange(5))
        val (f1, q1) = InlineQuoteCodec.insertQuote(initial, emptyList(), "First passage", "ai_1")
        assertEquals(1, q1.size)
        assertTrue(f1.text.contains(q1[0].token))

        val endCursor = f1.copy(selection = TextRange(f1.text.length))
        val (f2, q2) = InlineQuoteCodec.insertQuote(endCursor, q1, "Second passage", "ai_2")
        assertEquals(2, q2.size)
        assertTrue(q2[0].token != q2[1].token)

        val (removedField, remaining) = InlineQuoteCodec.removeQuote(f2, q2, q1[0].quote.id)
        assertEquals(1, remaining.size)
        assertEquals(q2[1].quote.id, remaining[0].quote.id)
        assertEquals(1, InlineQuoteCodec.reconcileQuotes(removedField.text, q2).size)
    }

    @Test
    fun `persisted text round-trips to composer draft and MessageNode json`() {
        val (f1, q1) = InlineQuoteCodec.insertQuote(
            TextFieldValue("Explain ", TextRange(8)),
            emptyList(),
            "Quantum entanglement is non-local.",
            "ai_42",
        )
        val finalDraft = f1.copy(text = f1.text + "please")
        val (persisted, quotes) = InlineQuoteCodec.toPersistedText(finalDraft.text, q1)
        assertTrue(persisted.contains("[[quote:${quotes[0].id}]]"))
        assertTrue(persisted.endsWith("please"))

        val node = MessageNode(sender = "USER", text = persisted, quotes = quotes)
        val restored = MessageNode.fromJson(node.toJson())
        assertEquals(1, restored.quotes.size)
        assertEquals("Quantum entanglement is non-local.", restored.quotes[0].text)
        assertEquals("ai_42", restored.quotes[0].sourceNodeId)

        val (draftText, draftQuotes) = InlineQuoteCodec.toComposerDraft(restored.text, restored.quotes)
        assertEquals(1, draftQuotes.size)
        assertTrue(draftText.contains(draftQuotes[0].token))
    }

    @Test
    fun `expandForModel and parseSegments handle quotes cleanly`() {
        val quote = InlineQuote(id = "q1", text = "Line A\nLine B", sourceNodeId = "ai_1")
        val persisted = "Check [[quote:q1]] and compare."

        val expanded = InlineQuoteCodec.expandForModel(persisted, listOf(quote))
        assertTrue(expanded.contains("> Line A\n> Line B"))
        assertTrue(expanded.contains("Check"))
        assertTrue(expanded.contains("and compare."))

        val segments = InlineQuoteCodec.parseSegments(persisted, listOf(quote))
        assertEquals(3, segments.size)
        assertEquals(QuoteTextSegment.Text("Check "), segments[0])
        assertEquals(QuoteTextSegment.Quote(quote), segments[1])
        assertEquals(QuoteTextSegment.Text(" and compare."), segments[2])

        val tree = ConversationTree()
        val u1 = tree.addRootMessage("USER", persisted, quotes = listOf(quote))
        val ai1 = tree.appendChild(u1.id, "AI", "")
        val prompt = InferenceTurnText.buildFullContextPrompt(
            conversationTree = tree,
            aiNodeId = ai1.id,
            currentPrompt = persisted,
            customSystemPrompt = "",
        )
        assertTrue(prompt.contains("> Line A\n> Line B"))
    }

    @Test
    fun `composerVisualTransformation offset mapping stays within bounds for all offsets`() {
        val (field, quotes) = InlineQuoteCodec.insertQuote(
            TextFieldValue("Start end", TextRange(5)),
            emptyList(),
            "Some quoted text that is longer than 24 chars",
        )
        val vt = InlineQuoteCodec.composerVisualTransformation(quotes)
        val transformed = vt.filter(AnnotatedString(field.text))
        val origLen = field.text.length
        val transLen = transformed.text.length

        for (i in 0..origLen) {
            val mapped = transformed.offsetMapping.originalToTransformed(i)
            assertTrue("mapped=$mapped out of 0..$transLen", mapped in 0..transLen)
        }
        for (j in 0..transLen) {
            val mapped = transformed.offsetMapping.transformedToOriginal(j)
            assertTrue("mapped=$mapped out of 0..$origLen", mapped in 0..origLen)
        }
    }
}
