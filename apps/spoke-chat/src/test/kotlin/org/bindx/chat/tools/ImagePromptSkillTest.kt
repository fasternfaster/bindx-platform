package org.bindx.chat.tools

import android.content.SharedPreferences
import org.bindx.chat.ui.components.ModelOption
import org.bindx.core.Modality
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImagePromptSkillTest {
    private class FakeEditor(
        private val storage: MutableMap<String, Any?>,
    ) : SharedPreferences.Editor {
        private val pending = LinkedHashMap<String, Any?>()
        private var clearAll = false

        override fun putString(key: String, value: String?): SharedPreferences.Editor = apply { pending[key] = value }
        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = apply { pending[key] = values?.toMutableSet() }
        override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply { pending[key] = value }
        override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply { pending[key] = value }
        override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply { pending[key] = value }
        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply { pending[key] = value }
        override fun remove(key: String): SharedPreferences.Editor = apply { pending[key] = null }
        override fun clear(): SharedPreferences.Editor = apply {
            clearAll = true
            pending.clear()
        }

        override fun commit(): Boolean {
            apply()
            return true
        }

        override fun apply() {
            if (clearAll) storage.clear()
            pending.forEach { (k, v) -> if (v == null) storage.remove(k) else storage[k] = v }
            pending.clear()
            clearAll = false
        }
    }

    private class FakeSharedPreferences : SharedPreferences {
        val map = LinkedHashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = LinkedHashMap(map)
        override fun getString(key: String?, defValue: String?): String? = (map[key] as? String) ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? MutableSet<String>) ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = (map[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (map[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (map[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (map[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = FakeEditor(map)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }

    private val localSdModel = ModelOption(
        id = "sd21-qnn",
        name = "Stable Diffusion 2.1 (QNN)",
        modality = Modality.TEXT_TO_IMAGE,
        tier = "NPU",
        sizeText = "1.2 GB",
        isCloud = false,
    )

    private val cloudFluxModel = ModelOption(
        id = "flux-pro",
        name = "Flux Pro",
        modality = Modality.TEXT_TO_IMAGE,
        tier = "Cloud",
        sizeText = "Cloud",
        isCloud = true,
    )

    private val localFluxModel = ModelOption(
        id = "flux-schnell-qnn",
        name = "Flux Schnell",
        modality = Modality.TEXT_TO_IMAGE,
        tier = "NPU",
        sizeText = "4.0 GB",
        isCloud = false,
    )

    @Test
    fun profileClassifiesClip77AndLongContextModels() {
        val sd = ImagePromptProfile.forModel(localSdModel)
        assertEquals(ImagePromptTier.CLIP_77, sd.tier)
        assertEquals(77, sd.maxPromptTokens)
        assertFalse(sd.isCloud)

        val fluxCloud = ImagePromptProfile.forModel(cloudFluxModel)
        assertEquals(ImagePromptTier.LONG_CONTEXT, fluxCloud.tier)
        assertEquals(256, fluxCloud.maxPromptTokens)
        assertTrue(fluxCloud.isCloud)

        val fluxLocal = ImagePromptProfile.forModel(localFluxModel)
        assertEquals(ImagePromptTier.LONG_CONTEXT, fluxLocal.tier)
    }

    @Test
    fun offeredToolsCustomizesGenerateImageForSelectedModel() {
        val settings = SpokeToolSettings(master = true, generateImage = true)
        val clipOffered = SpokeTools.offered(
            settings = settings,
            templateSupportsTools = true,
            pictures = PictureAvailability(
                imageModelInstalled = true,
                imageModelProfile = ImagePromptProfile.forModel(localSdModel),
            ),
        )
        val clipGen = clipOffered.first { it.id == SpokeToolId.GENERATE_IMAGE }
        assertTrue(clipGen.modelDescription.contains("77-token CLIP limit"))
        assertTrue(clipGen.modelDescription.contains(localSdModel.name))
        val clipParams = JSONObject(clipGen.parametersJson).getJSONObject("properties")
        assertTrue(clipParams.has("prompt"))
        assertTrue(clipParams.has("negative_prompt"))
        assertTrue(clipParams.getJSONObject("prompt").getString("description").contains("77 CLIP tokens"))

        val longOffered = SpokeTools.offered(
            settings = settings,
            templateSupportsTools = true,
            pictures = PictureAvailability(
                imageModelInstalled = true,
                imageModelProfile = ImagePromptProfile.forModel(cloudFluxModel),
            ),
        )
        val longGen = longOffered.first { it.id == SpokeToolId.GENERATE_IMAGE }
        assertFalse(longGen.modelDescription.contains("77-token CLIP limit"))
        assertTrue(longGen.modelDescription.contains(cloudFluxModel.name))
    }

    @Test
    fun imagePromptSkillReturnsModelSpecificGuidanceAndHandlesMissingModel() {
        val missing = ImagePromptSkill.run(model = null, contextTokens = 8192)
        assertTrue(missing.error)
        assertEquals(PictureTools.NO_IMAGE_MODEL, missing.text)

        val sdRun = ImagePromptSkill.run(model = localSdModel, contextTokens = 8192)
        assertFalse(sdRun.error)
        assertTrue(sdRun.text.contains("77 CLIP tokens"))
        assertTrue(sdRun.text.contains("Expand short or vague prompts"))
        assertTrue(sdRun.text.contains("Summarize long or verbose prompts"))
        assertTrue(sdRun.text.contains("negative_prompt"))

        val fluxRun = ImagePromptSkill.run(model = cloudFluxModel, contextTokens = 8192)
        assertFalse(fluxRun.error)
        assertTrue(fluxRun.text.contains("long natural-language prompt"))
        assertTrue(fluxRun.text.contains("cloud"))
    }

    @Test
    fun pictureToolsExtractsNegativePromptAndBuildsImageRequest() {
        val args = """{"prompt":"draw a red sports car","negative_prompt":"people, text"}"""
        assertEquals("people, text", PictureTools.negativePromptOf(args))

        val withNeg = PictureTools.imageRequest(
            prompt = PictureTools.promptOf(args),
            model = localSdModel,
            sessionId = "s1",
            parentSessionId = null,
            branchId = null,
            negativePrompt = PictureTools.negativePromptOf(args),
        )
        assertEquals("a red sports car", withNeg.prompt)
        assertEquals("people, text", withNeg.imageParams?.negativePrompt)

        val withoutNeg = PictureTools.imageRequest(
            prompt = "sunset over mountains",
            model = localSdModel,
            sessionId = "s1",
            parentSessionId = null,
            branchId = null,
        )
        assertNull(withoutNeg.imageParams)
    }

    @Test
    fun spokeSkillsSeedsImagePromptSkillAndGatesByImageModelInstalled() {
        val prefs = FakeSharedPreferences()
        val seeded = SpokeSkills.read(prefs)
        val imageSkill = seeded.firstOrNull { it.id == SpokeSkills.IMAGE_PROMPT_SKILL_ID }
        assertNotNull(imageSkill)
        assertEquals(SkillKind.IMAGE_PROMPT, imageSkill?.kind)
        assertTrue(imageSkill?.enabled == true)
        assertEquals(SpokeSkills.CURRENT_SEED_VERSION, prefs.getInt(SpokeSkills.PREFS_KEY_SEED_VERSION, 0))

        val offeredWithModel = SpokeSkills.offeredTools(
            skills = seeded,
            masterEnabled = true,
            localModel = true,
            imageModelInstalled = true,
        )
        assertTrue(offeredWithModel.any { it.functionName == SpokeSkills.IMAGE_PROMPT_FUNCTION_NAME })

        val offeredWithoutModel = SpokeSkills.offeredTools(
            skills = seeded,
            masterEnabled = true,
            localModel = true,
            imageModelInstalled = false,
        )
        assertFalse(offeredWithoutModel.any { it.functionName == SpokeSkills.IMAGE_PROMPT_FUNCTION_NAME })
    }
}
