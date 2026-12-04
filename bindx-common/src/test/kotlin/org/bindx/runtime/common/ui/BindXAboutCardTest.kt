package org.bindx.runtime.common.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BindXAboutCardTest {
    @Test
    fun embeddedLegalDocsHaveExpectedTitlesAndContent() {
        assertEquals("Privacy policy", BINDX_PRIVACY_POLICY.title)
        assertTrue(BINDX_PRIVACY_POLICY.metadata.contains("29 Nov 2026"))
        assertTrue(BINDX_PRIVACY_POLICY.sections.isNotEmpty())
        assertFalse(BINDX_PRIVACY_POLICY.sections.any { it.first == "The website" })

        assertEquals("Terms of use", BINDX_TERMS_OF_USE.title)
        assertTrue(BINDX_TERMS_OF_USE.metadata.contains("25 Nov 2026"))
        assertTrue(BINDX_TERMS_OF_USE.sections.isNotEmpty())

        assertEquals("Disclaimer", BINDX_DISCLAIMER.title)
        assertTrue(BINDX_DISCLAIMER.metadata.contains("25 Nov 2026"))
        assertTrue(BINDX_DISCLAIMER.sections.isNotEmpty())
        assertFalse(BINDX_DISCLAIMER.sections.any { it.first == "Cost figures" })

        for (doc in listOf(BINDX_PRIVACY_POLICY, BINDX_TERMS_OF_USE, BINDX_DISCLAIMER)) {
            val allText = buildString {
                if (doc.intro != null) append(doc.intro).append('\n')
                for ((heading, body) in doc.sections) {
                    append(heading).append('\n').append(body).append('\n')
                }
            }.lowercase()
            assertFalse("${doc.title} should not reference 'the website'", allText.contains("the website"))
            assertFalse("${doc.title} should not reference 'this website'", allText.contains("this website"))
            assertFalse("${doc.title} should not reference 'the site'", allText.contains("the site"))
        }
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
