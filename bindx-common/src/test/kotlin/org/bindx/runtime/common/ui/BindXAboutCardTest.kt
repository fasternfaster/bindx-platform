package org.bindx.runtime.common.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BindXAboutCardTest {
    @Test
    fun embeddedLegalDocsHaveExpectedTitlesAndContent() {
        assertEquals("Privacy policy", BINDX_PRIVACY_POLICY.title)
        assertTrue(BINDX_PRIVACY_POLICY.metadata.contains("29 Nov 2026"))
        assertTrue(BINDX_PRIVACY_POLICY.sections.isNotEmpty())

        assertEquals("Terms of use", BINDX_TERMS_OF_USE.title)
        assertTrue(BINDX_TERMS_OF_USE.metadata.contains("25 Nov 2026"))
        assertTrue(BINDX_TERMS_OF_USE.sections.isNotEmpty())

        assertEquals("Disclaimer", BINDX_DISCLAIMER.title)
        assertTrue(BINDX_DISCLAIMER.metadata.contains("25 Nov 2026"))
        assertTrue(BINDX_DISCLAIMER.sections.isNotEmpty())
    }

    @Test
    fun formatVersionLabelFormatsNameAndCode() {
        assertEquals("Version 1.0.0 (3)", formatBindXVersionLabel("1.0.0", 3L))
        assertEquals("Version 1.0.0", formatBindXVersionLabel("1.0.0", null))
        assertEquals("Version 1.0.0", formatBindXVersionLabel("1.0.0", 0L))
        assertNull(formatBindXVersionLabel(null, 3L))
        assertNull(formatBindXVersionLabel("  ", 3L))
    }
}
