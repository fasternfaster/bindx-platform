package org.bindx.chat.routing

import org.bindx.chat.tools.SkillKind
import org.bindx.chat.tools.SpokeSkill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SlashCommandCatalogTest {
    private val sampleSkills = listOf(
        SpokeSkill(
            id = "s1",
            name = "BindX Guide",
            functionName = "bindx_guide",
            description = "Read the guide",
            body = "",
            kind = SkillKind.GUIDE,
            enabled = true,
        ),
        SpokeSkill(
            id = "s2",
            name = "Disabled Skill",
            functionName = "disabled_skill",
            description = "Should stay hidden",
            body = "",
            kind = SkillKind.CUSTOM,
            enabled = false,
        ),
    )

    @Test
    fun leadingSlashShowsImageCommandsAndEnabledSkillsOnly() {
        val items = SlashCommandCatalog.suggestionsFor("/", sampleSkills)
        val cmds = items.map { it.command }
        assertTrue("/image" in cmds)
        assertTrue("/draw" in cmds)
        assertTrue("/image --help" in cmds)
        assertTrue("/bindx_guide" in cmds)
        assertFalse("/disabled_skill" in cmds)
        assertFalse("/grill-me" in cmds)
    }

    @Test
    fun nonSlashOrMultiWordPromptHidesPopup() {
        assertEquals(emptyList<SlashSuggestion>(), SlashCommandCatalog.suggestionsFor("hello", sampleSkills))
        assertEquals(emptyList<SlashSuggestion>(), SlashCommandCatalog.suggestionsFor("/image a cat", sampleSkills))
        assertTrue(SlashCommandCatalog.suggestionsFor("/image --h", sampleSkills).any { it.command == "/image --help" })
    }
}
