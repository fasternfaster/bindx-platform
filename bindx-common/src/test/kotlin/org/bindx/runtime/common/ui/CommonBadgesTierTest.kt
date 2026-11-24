package org.bindx.runtime.common.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CommonBadgesTierTest {
    @Test
    fun `formatTierLabel avoids screaming snake case`() {
        assertEquals("Nano", formatTierLabel("NANO"))
        assertEquals("Small", formatTierLabel("SMALL"))
        assertEquals("Medium", formatTierLabel("MEDIUM"))
        assertEquals("Large", formatTierLabel("LARGE"))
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
