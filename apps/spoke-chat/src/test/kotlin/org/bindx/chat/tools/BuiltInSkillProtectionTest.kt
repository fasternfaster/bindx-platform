package org.bindx.chat.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BuiltInSkillProtectionTest {
    private val guide = SpokeSkill(
        id = SpokeSkills.GUIDE_SKILL_ID,
        name = SpokeSkills.GUIDE_SKILL_NAME,
        functionName = SpokeSkills.GUIDE_FUNCTION_NAME,
        description = "Guide desc",
        body = "Guide body",
        kind = SkillKind.GUIDE,
        enabled = true,
    )
    private val settings = SpokeSkills.defaultSettingsSkill()
    private val imagePrompt = SpokeSkills.defaultImagePromptSkill()
    private val custom = SpokeSkill(
        id = "custom_1",
        name = "Custom Skill",
        functionName = "custom_skill",
        description = "Custom desc",
        body = "Custom body",
        kind = SkillKind.CUSTOM,
        enabled = true,
    )

    @Test
    fun `isBuiltIn is true for built-in kinds and false for CUSTOM`() {
        assertTrue(guide.isBuiltIn)
        assertTrue(settings.isBuiltIn)
        assertTrue(imagePrompt.isBuiltIn)
        assertFalse(custom.isBuiltIn)
    }

    @Test
    fun `removeSkill ignores built-in skills and removes custom skills`() {
        val list = listOf(guide, settings, imagePrompt, custom)
        val afterRemoveBuiltIn = SpokeSkills.removeSkill(list, guide.id)
        assertEquals(4, afterRemoveBuiltIn.size)

        val afterRemoveCustom = SpokeSkills.removeSkill(list, custom.id)
        assertEquals(3, afterRemoveCustom.size)
        assertFalse(afterRemoveCustom.any { it.id == custom.id })
    }

    @Test
    fun `updateSkill rejects built-in skills and updates custom skills`() {
        val list = listOf(guide, custom)
        val builtInEdit = SpokeSkills.updateSkill(list, guide.id, "Hacked", "Desc", "Body")
        assertTrue(builtInEdit.isFailure)

        val customEdit = SpokeSkills.updateSkill(list, custom.id, "Updated", "New desc", "New body")
        assertTrue(customEdit.isSuccess)
        assertEquals("Updated", customEdit.getOrThrow().first { it.id == custom.id }.name)
    }

    @Test
    fun `toggleSkillMode still enables and disables built-in skills`() {
        val list = listOf(guide)
        val disabled = SpokeSkills.toggleSkillMode(list, guide.id, ApiScopeToggle.OFF)
        assertFalse(disabled.single().enabled)
        val enabled = SpokeSkills.toggleSkillMode(disabled, guide.id, ApiScopeToggle.ON)
        assertTrue(enabled.single().enabled)
    }
}
