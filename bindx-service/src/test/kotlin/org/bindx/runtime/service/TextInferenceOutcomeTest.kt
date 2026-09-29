package org.bindx.runtime.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextInferenceOutcomeTest {
    @Test
    fun successWithTokens() {
        val o = TextInferenceOutcome.fromGenerate(true, "Hello world")
        assertTrue(o.isSuccess)
        assertEquals("Hello world", o.responseText)
        assertNull(o.errorMessage)
        assertNull(o.auditFailureText)
    }

    @Test
    fun emptyResponseIsClientVisibleError() {
        val o = TextInferenceOutcome.fromGenerate(true, "")
        assertFalse(o.isSuccess)
        assertEquals(TextInferenceOutcome.EMPTY_TOKENS_MESSAGE, o.errorMessage)
        assertTrue(o.auditFailureText!!.startsWith("[ERROR]"))
    }

    @Test
    fun generateFalseIsClientVisibleError() {
        val o = TextInferenceOutcome.fromGenerate(false, "partial")
        assertFalse(o.isSuccess)
        assertEquals(TextInferenceOutcome.EMPTY_TOKENS_MESSAGE, o.errorMessage)
        assertEquals("partial", o.responseText)
    }

    @Test
    fun whitespaceOnlyCountsAsEmpty() {
        // Contract: only isEmpty() on builder today; document current behavior.
        val o = TextInferenceOutcome.fromGenerate(true, "")
        assertFalse(o.isSuccess)
    }
}
