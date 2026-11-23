package org.bindx.runtime.storage

import android.content.Context
import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.engine.LlamaEngine
import org.bindx.runtime.ui.models.ModelTuningPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GgufThinkingCapsTest {
    @Test
    fun webApiReflectsStoredCanThinkAndNonGgufReturnsNull() {
        val context = mockk<Context>(relaxed = true)
        val cloudUnknown = LocalModelEntity(
            modelId = "cloud-1",
            displayName = "GPT",
            modality = "TEXT_LLM",
            tier = "MEDIUM",
            contextWindow = 8192,
            fileUriString = "webapi://openai/gpt-4o",
            sizeBytes = 0L,
            isCloud = true,
            canThink = null,
        )
        val cloudNoThink = cloudUnknown.copy(modelId = "cloud-2", canThink = false)
        val cloudCanThink = cloudUnknown.copy(modelId = "cloud-3", canThink = true)
        val litertModel = LocalModelEntity(
            modelId = "litert-1",
            displayName = "Gemma",
            modality = "TEXT_LLM",
            tier = "SMALL",
            contextWindow = 4096,
            fileUriString = "/data/local/tmp/model.litertlm",
            sizeBytes = 1024L,
            isCloud = false,
        )
        assertNull(localModelCanThink(context, cloudUnknown))
        assertEquals(false, localModelCanThink(context, cloudNoThink))
        assertEquals(true, localModelCanThink(context, cloudCanThink))
        assertNull(localModelCanThink(context, litertModel))
    }

    @Test
    fun emptyTemplateReturnsUnknownWithoutNativeLibrary() {
        assertEquals(-1, LlamaEngine.templateCapsSupportsThinking(""))
    }

    @Test
    fun toolCallingOverrideOverridesDetectedCapability() {
        val prefs = mockk<SharedPreferences>()
        val context = mockk<Context>(relaxed = true)
        every { context.getSharedPreferences(ModelTuningPrefs.PREFS_NAME, Context.MODE_PRIVATE) } returns prefs

        val litertModel = LocalModelEntity(
            modelId = "litert-1",
            displayName = "Gemma",
            modality = "TEXT_LLM",
            tier = "SMALL",
            contextWindow = 4096,
            fileUriString = "/data/local/tmp/model.litertlm",
            sizeBytes = 1024L,
            isCloud = false,
        )
        val key = ModelTuningPrefs.canCallToolsKey(litertModel.modelId)

        every { prefs.contains(key) } returns false
        assertEquals(true, localModelCanCallTools(context, litertModel))

        every { prefs.contains(key) } returns true
        every { prefs.getBoolean(key, false) } returns false
        assertEquals(false, localModelCanCallTools(context, litertModel))
    }
}
