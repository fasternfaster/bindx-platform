package org.bindx.runtime.common.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CommonBadgesTierTest {
    @Test
    fun `formatTierLabel formats tier codes in uppercase`() {
        assertEquals("NANO", formatTierLabel("nano"))
        assertEquals("SMALL", formatTierLabel("Small"))
        assertEquals("MEDIUM", formatTierLabel("MEDIUM"))
        assertEquals("LARGE", formatTierLabel("large"))
    }

    @Test
    fun `tierExplainer provides title and description for all tiers`() {
        for (tier in listOf("NANO", "SMALL", "MEDIUM", "LARGE")) {
            val (title, desc) = tierExplainer(tier)
            assertTrue(title.isNotBlank())
            assertTrue(desc.isNotBlank())
        }
    }
}
