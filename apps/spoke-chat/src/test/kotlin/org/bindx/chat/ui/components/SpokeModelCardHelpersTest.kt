package org.bindx.chat.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class SpokeModelCardHelpersTest {
    @Test
    fun resolveTierLevelOrdersKnownTiers() {
        assertEquals(1, resolveTierLevel("nano"))
        assertEquals(2, resolveTierLevel("small"))
        assertEquals(3, resolveTierLevel("medium"))
        assertEquals(4, resolveTierLevel("large"))
        assertEquals(2, resolveTierLevel("unknown"))
    }

    @Test
    fun mapFormatToIconIsStableForGguf() {
        val icon = mapFormatToIcon("gguf")
        assertEquals(mapFormatToIcon("GGUF"), icon)
    }
}
