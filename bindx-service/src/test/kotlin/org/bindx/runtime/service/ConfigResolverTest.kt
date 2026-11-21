package org.bindx.runtime.service

import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import java.io.File
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.ui.models.ModelTuningPrefs
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ConfigResolverTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun prefsWith(
        prompt: String = "",
        mode: ModelTuningPrefs.SystemPromptOverrideMode = ModelTuningPrefs.SystemPromptOverrideMode.PREPEND,
        important: Boolean = false,
    ): SharedPreferences {
        val prefs = mockk<SharedPreferences>(relaxed = true)
        every { prefs.getString(ModelTuningPrefs.KEY_GLOBAL_SYSTEM_PROMPT, "") } returns prompt
        every { prefs.getString(ModelTuningPrefs.KEY_GLOBAL_SYSTEM_PROMPT_MODE, null) } returns mode.name
        every { prefs.getBoolean(ModelTuningPrefs.KEY_GLOBAL_SYSTEM_PROMPT_IMPORTANT, false) } returns important
        return prefs
    }

    private fun modelWithFile(uri: String = "file:///tmp/model.gguf") = LocalModelEntity(
        modelId = "m1",
        displayName = "Model 1",
        modality = Modality.TEXT_LLM,
        tier = "SMALL",
        contextWindow = 4096,
        fileUriString = uri,
        sizeBytes = 100L,
    )

    @Test
    fun unlockedCascadeFollowsEngineModelAppOrderAndUsesHubFallbackWhenAppUnset() {
        val hubFallback = ModelTuningPrefs.GlobalSystemPromptPolicy(
            prompt = "Hub safety rule",
            mode = ModelTuningPrefs.SystemPromptOverrideMode.PREPEND,
            important = false,
        )
        // App beats Hub when Hub is NOT marked Important!
        val appWins = ConfigResolver.resolveSystemPrompt(
            engineDefault = "Engine def",
            modelDefault = "Model def",
            appRequest = "App persona",
            hubPolicy = hubFallback,
        )
        assertEquals("App persona", appWins.value)
        assertFalse(appWins.importantOverride)
        assertFalse(appWins.hubFinalSay)

        // When App omits system prompt, Hub fallback prepends ahead of Model/Engine default.
        val hubPrepend = ConfigResolver.resolveSystemPrompt(
            engineDefault = "Engine def",
            modelDefault = "Model def",
            appRequest = null,
            hubPolicy = hubFallback,
        )
        assertEquals("Hub safety rule\n\nModel def", hubPrepend.value)
        assertFalse(hubPrepend.importantOverride)
        assertFalse(hubPrepend.hubFinalSay)

        // With no Hub prompt and no App prompt, Model default beats Engine default.
        val modelWins = ConfigResolver.resolveSystemPrompt(
            engineDefault = "Engine def",
            modelDefault = "Model def",
            appRequest = null,
            hubPolicy = ModelTuningPrefs.GlobalSystemPromptPolicy(),
        )
        assertEquals("Model def", modelWins.value)
    }

    @Test
    fun importantPrependAndReplaceEnforceHubFinalSayAndFlagOverrides() {
        val prepend = ConfigResolver.resolveSystemPrompt(
            engineDefault = "Engine def",
            modelDefault = "Model def",
            appRequest = "App persona",
            hubPolicy = ModelTuningPrefs.GlobalSystemPromptPolicy(
                prompt = "Always reply concisely.",
                mode = ModelTuningPrefs.SystemPromptOverrideMode.PREPEND,
                important = true,
            ),
        )
        assertEquals("Always reply concisely.\n\nApp persona", prepend.value)
        assertEquals("App persona", prepend.asked)
        assertTrue(prepend.importantOverride)
        assertTrue(prepend.hubFinalSay)
        assertEquals(ModelTuningPrefs.SystemPromptOverrideMode.PREPEND, prepend.appliedMode)

        val replace = ConfigResolver.resolveSystemPrompt(
            engineDefault = "Engine def",
            modelDefault = "Model def",
            appRequest = "App persona",
            hubPolicy = ModelTuningPrefs.GlobalSystemPromptPolicy(
                prompt = "Strict Hub lockdown.",
                mode = ModelTuningPrefs.SystemPromptOverrideMode.REPLACE,
                important = true,
            ),
        )
        assertEquals("Strict Hub lockdown.", replace.value)
        assertTrue(replace.importantOverride)
        assertTrue(replace.hubFinalSay)
        assertEquals(ModelTuningPrefs.SystemPromptOverrideMode.REPLACE, replace.appliedMode)

        // Locked Hub prompt with no app prompt injects with HUB_FINAL_SAY (not IMPORTANT_OVERRIDE).
        val inject = ConfigResolver.resolveSystemPrompt(
            appRequest = null,
            hubPolicy = ModelTuningPrefs.GlobalSystemPromptPolicy(
                prompt = "Always reply concisely.",
                mode = ModelTuningPrefs.SystemPromptOverrideMode.REPLACE,
                important = true,
            ),
        )
        assertEquals("Always reply concisely.", inject.value)
        assertFalse(inject.importantOverride)
        assertTrue(inject.hubFinalSay)
    }

    @Test
    fun resolveForRequestRewritesInlineAndPipedStructuredMessagesPreservingConversationTurns() {
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", "App system"))
            .put(JSONObject().put("role", "user").put("content", "Hi"))
            .put(JSONObject().put("role", "assistant").put("content", "Hello"))
            .put(JSONObject().put("role", "tool").put("name", "clock").put("content", "12:00"))
            .toString()

        val inlineReq = InferenceRequest(
            requestId = "r1",
            prompt = "Hi",
            systemPrompt = null,
            chatMessagesJson = messages,
        )
        val prefs = prefsWith(
            prompt = "Global Hub rule",
            mode = ModelTuningPrefs.SystemPromptOverrideMode.PREPEND,
            important = true,
        )
        val resolvedInline = ConfigResolver.resolveForRequest(inlineReq, modelWithFile(), prefs)
        assertEquals("Global Hub rule\n\nApp system", resolvedInline.request.systemPrompt)
        assertTrue(resolvedInline.resolution.importantOverride)
        val inlineArr = JSONArray(resolvedInline.request.chatMessagesJson!!)
        assertEquals(4, inlineArr.length())
        assertEquals("system", inlineArr.getJSONObject(0).getString("role"))
        assertEquals("Global Hub rule\n\nApp system", inlineArr.getJSONObject(0).getString("content"))
        assertEquals("user", inlineArr.getJSONObject(1).getString("role"))
        assertEquals("tool", inlineArr.getJSONObject(3).getString("role"))

        val pipedReq = InferenceRequest(
            requestId = "r2",
            prompt = messages,
            systemPrompt = "App system",
            chatMessagesJson = InferenceRequest.CHAT_MESSAGES_IN_PROMPT,
        )
        val replacePrefs = prefsWith(
            prompt = "Only Hub",
            mode = ModelTuningPrefs.SystemPromptOverrideMode.REPLACE,
            important = true,
        )
        val resolvedPiped = ConfigResolver.resolveForRequest(pipedReq, modelWithFile(), replacePrefs)
        assertEquals(InferenceRequest.CHAT_MESSAGES_IN_PROMPT, resolvedPiped.request.chatMessagesJson)
        assertEquals("Only Hub", resolvedPiped.request.systemPrompt)
        val pipedArr = JSONArray(resolvedPiped.request.prompt)
        assertEquals("Only Hub", pipedArr.getJSONObject(0).getString("content"))
        assertEquals(4, pipedArr.length())
    }

    @Test
    fun readsModelDefaultFromBindxJsonAndHonorsSkipOverride() {
        val packDir = tempFolder.newFolder("pack")
        val weights = File(packDir, "model.gguf").apply { writeText("gguf") }
        File(packDir, "bindx.json").writeText("""{"system_prompt":"Model manifest prompt"}""")
        val model = modelWithFile(uri = "file://${weights.absolutePath}")
        assertEquals("Model manifest prompt", ConfigResolver.readModelDefaultSystemPrompt(model))

        val req = InferenceRequest(requestId = "r3", prompt = "raw", systemPrompt = "App")
        val prefs = prefsWith(prompt = "Hub", important = true)
        val skipped = ConfigResolver.resolveForRequest(req, model, prefs, skipOverride = true)
        assertEquals("App", skipped.request.systemPrompt)
        assertNull(skipped.resolution.appliedMode)
        assertFalse(skipped.resolution.importantOverride)
    }
}
