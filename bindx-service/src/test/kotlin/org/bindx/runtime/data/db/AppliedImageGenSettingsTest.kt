package org.bindx.runtime.data.db

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** INSP-06 — applied image settings JSON round-trip and Inspector display lines. */
class AppliedImageGenSettingsTest {
    @Test
    fun `round trip preserves applied diffusion flags`() {
        val original =
            AppliedImageGenSettings(
                steps = 20,
                cfgScale = 7.5f,
                seed = 42L,
                negativePrompt = "blurry, low quality",
                inspectAllSteps = true,
                width = 512,
                height = 512,
            )
        val parsed = AppliedImageGenSettings.fromJson(original.toJson())
        requireNotNull(parsed)
        assertEquals(20, parsed.steps)
        assertEquals(7.5f, parsed.cfgScale, 0.001f)
        assertEquals(42L, parsed.seed)
        assertEquals("blurry, low quality", parsed.negativePrompt)
        assertTrue(parsed.inspectAllSteps)
        assertEquals(512, parsed.width)
        assertEquals(512, parsed.height)
    }

    @Test
    fun `null and blank negative prompt serialize as none`() {
        val blankNeg =
            AppliedImageGenSettings(
                steps = 8,
                cfgScale = 1f,
                seed = 1L,
                negativePrompt = "  ",
                inspectAllSteps = false,
            )
        val parsed = AppliedImageGenSettings.fromJson(blankNeg.toJson())
        requireNotNull(parsed)
        assertNull(parsed.negativePrompt)
        val lines = parsed.toDisplayLines()
        assertTrue(lines.any { it == "Negative prompt: (none)" })
        assertTrue(lines.any { it == "Steps: 8" })
        assertTrue(lines.any { it == "Inspect all steps: false" })
        assertTrue(lines.any { it.startsWith("Size: 512") })
    }

    @Test
    fun `fromJson returns null for empty or non-image bags`() {
        assertNull(AppliedImageGenSettings.fromJson(null))
        assertNull(AppliedImageGenSettings.fromJson(""))
        assertNull(AppliedImageGenSettings.fromJson("""{"kind":"text","temperature":0.7}"""))
    }

    @Test
    fun `random seed serializes and shows rand indicator`() {
        val rand = AppliedImageGenSettings(
            steps = 20,
            cfgScale = 4f,
            seed = 7284363191902356596L,
            negativePrompt = null,
            inspectAllSteps = false,
            seedRandom = true,
        )
        val parsed = AppliedImageGenSettings.fromJson(rand.toJson())
        requireNotNull(parsed)
        assertTrue(parsed.seedRandom)
        assertEquals(7284363191902356596L, parsed.seed)
        assertTrue(parsed.toDisplayLines().contains("Seed: 7284363191902356596 (rand)"))
    }

    @Test
    fun `edit turn keeps source, mask and strength for the Inspector`() {
        val edit = AppliedImageGenSettings(
            steps = 28,
            cfgScale = 7.5f,
            seed = 42L,
            negativePrompt = null,
            inspectAllSteps = false,
            strength = 0.5f,
            sourceFile = "/x/img_1_source.png",
            maskFile = "/x/img_1_mask.png",
        )
        val parsed = requireNotNull(AppliedImageGenSettings.fromJson(edit.toJson()))
        assertEquals("/x/img_1_source.png", parsed.sourceFile)
        assertEquals("/x/img_1_mask.png", parsed.maskFile)
        assertEquals(0.5f, parsed.strength)
        val txt = requireNotNull(AppliedImageGenSettings.fromJson(edit.copy(strength = 0f, sourceFile = null, maskFile = null).toJson()))
        assertNull(txt.sourceFile)
        assertTrue(txt.toDisplayLines().none { it.startsWith("Edit:") })
    }
}
