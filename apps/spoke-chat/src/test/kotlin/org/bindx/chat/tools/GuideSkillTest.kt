package org.bindx.chat.tools

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import java.io.File
import java.util.ArrayDeque
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.ui.components.ModelOption
import org.bindx.chat.viewmodel.InferenceCoordinator
import org.bindx.client.BindXClient
import org.bindx.client.InferenceEvent
import org.bindx.core.IBindXService
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStats
import org.bindx.core.Modality
import org.bindx.runtime.common.ui.ToolCallCapability
import org.bindx.runtime.common.ui.ToolCallFact
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GuideSkillTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeEditor(
        private val storage: MutableMap<String, Any?>,
    ) : SharedPreferences.Editor {
        private val pending = LinkedHashMap<String, Any?>()
        private var clearAll = false

        override fun putString(key: String, value: String?): SharedPreferences.Editor {
            pending[key] = value
            return this
        }

        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor {
            pending[key] = values?.toMutableSet()
            return this
        }

        override fun putInt(key: String, value: Int): SharedPreferences.Editor {
            pending[key] = value
            return this
        }

        override fun putLong(key: String, value: Long): SharedPreferences.Editor {
            pending[key] = value
            return this
        }

        override fun putFloat(key: String, value: Float): SharedPreferences.Editor {
            pending[key] = value
            return this
        }

        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor {
            pending[key] = value
            return this
        }

        override fun remove(key: String): SharedPreferences.Editor {
            pending[key] = null
            return this
        }

        override fun clear(): SharedPreferences.Editor {
            clearAll = true
            pending.clear()
            return this
        }

        override fun commit(): Boolean {
            apply()
            return true
        }

        override fun apply() {
            if (clearAll) storage.clear()
            pending.forEach { (key, value) ->
                if (value == null) storage.remove(key) else storage[key] = value
            }
            pending.clear()
            clearAll = false
        }
    }

    private class FakeSharedPreferences : SharedPreferences {
        val map = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(map)

        override fun getString(key: String?, defValue: String?): String? =
            (map[key] as? String) ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? MutableSet<String>) ?: defValues

        override fun getInt(key: String?, defValue: Int): Int =
            (map[key] as? Int) ?: defValue

        override fun getLong(key: String?, defValue: Long): Long =
            (map[key] as? Long) ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float =
            (map[key] as? Float) ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            (map[key] as? Boolean) ?: defValue

        override fun contains(key: String?): Boolean = map.containsKey(key)

        override fun edit(): SharedPreferences.Editor = FakeEditor(map)

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit
    }

    @Test
    fun readSeedsGuideSkillEnabledByDefault() {
        val prefs = FakeSharedPreferences()
        val skills = SpokeSkills.read(prefs)
        assertEquals(3, skills.size)
        val guide = skills.first { it.id == SpokeSkills.GUIDE_SKILL_ID }
        assertEquals(SpokeSkills.GUIDE_SKILL_ID, guide.id)
        assertEquals(SpokeSkills.GUIDE_FUNCTION_NAME, guide.functionName)
        assertEquals(SkillKind.GUIDE, guide.kind)
        assertTrue(guide.enabled)
        assertEquals(SpokeSkills.GUIDE_SKILL_NAME, guide.name)
        assertTrue(guide.description.isNotBlank())
        assertTrue(guide.body.isNotBlank())
        val settings = skills.first { it.id == SpokeSkills.SETTINGS_SKILL_ID }
        assertEquals(SpokeSkills.SETTINGS_FUNCTION_NAME, settings.functionName)
        assertEquals(SkillKind.SETTINGS, settings.kind)
        assertFalse(settings.enabled)
        assertEquals(
            SpokeSkills.CURRENT_SEED_VERSION,
            prefs.getInt(SpokeSkills.PREFS_KEY_SEED_VERSION, 0),
        )
        assertTrue(prefs.getString(SpokeSkills.PREFS_KEY_SKILLS, "").orEmpty().contains("bindx_guide"))
        assertTrue(prefs.getString(SpokeSkills.PREFS_KEY_SKILLS, "").orEmpty().contains("spoke_settings"))
    }

    @Test
    fun offeredToolsFollowsMasterSwitchAndModelToolSupport() {
        val prefs = FakeSharedPreferences()
        val skills = SpokeSkills.read(prefs)

        assertTrue(SpokeSkills.offeredTools(skills, masterEnabled = false).isEmpty())
        val offeredWhenOn = SpokeSkills.offeredTools(skills, masterEnabled = true)
        assertEquals(listOf("bindx_guide", "image_prompt_guide"), offeredWhenOn.map { it.functionName })
        assertFalse(offeredWhenOn.first().leavesPhone)

        val onlySkillsSettings = SpokeToolSettings(
            master = true,
            clock = false,
            calculator = false,
            searchChat = false,
        )
        val capableModel = ModelOption(
            id = "litert-gemma",
            name = "Gemma LiteRT",
            modality = Modality.TEXT_LLM,
            tier = "",
            sizeText = "",
            format = "LiteRT",
            canCallTools = true,
        )
        val unableModel = capableModel.copy(id = "unable", canCallTools = false)
        val ggufUnable = capableModel.copy(id = "gguf", format = "GGUF", canCallTools = null)

        val turnTools = ToolSupport.toolsForTurn(
            capableModel,
            onlySkillsSettings,
            resident = -1,
            extraTools = offeredWhenOn,
        )
        assertEquals(listOf("bindx_guide", "image_prompt_guide"), turnTools.map { it.functionName })

        assertTrue(
            ToolSupport.toolsForTurn(
                capableModel,
                onlySkillsSettings.copy(master = false),
                resident = -1,
                extraTools = offeredWhenOn,
            ).isEmpty(),
        )
        assertTrue(
            ToolSupport.toolsForTurn(
                unableModel,
                onlySkillsSettings,
                resident = -1,
                extraTools = offeredWhenOn,
            ).isEmpty(),
        )
        assertTrue(
            ToolSupport.toolsForTurn(
                ggufUnable,
                onlySkillsSettings,
                resident = 0,
                extraTools = offeredWhenOn,
            ).isEmpty(),
        )

        assertTrue(SpokeTools.anyToolEnabled(onlySkillsSettings, offeredWhenOn))
        assertEquals(
            ToolCallCapability.CANNOT_USE_TOOLS,
            ToolCallCapability.warning(
                ToolCallFact.UNABLE,
                SpokeTools.anyToolEnabled(onlySkillsSettings, offeredWhenOn),
            ),
        )
        assertNull(
            ToolCallCapability.warning(
                ToolCallFact.UNABLE,
                SpokeTools.anyToolEnabled(
                    onlySkillsSettings.copy(master = false),
                    SpokeSkills.offeredTools(skills, masterEnabled = false),
                ),
            ),
        )
    }

    @Test
    fun guideSchemaHasEmptyPropertiesAndNoRequiredArgs() {
        val prefs = FakeSharedPreferences()
        val guideTool = SpokeSkills.offeredTools(SpokeSkills.read(prefs), masterEnabled = true)
            .first { it.functionName == SpokeSkills.GUIDE_FUNCTION_NAME }

        val schema = JSONObject(guideTool.parametersJson)
        assertEquals("object", schema.getString("type"))
        assertEquals(0, schema.getJSONObject("properties").length())
        assertFalse(schema.has("required"))

        val published = JSONArray(ChatToolTranscript.toolsJson(listOf(guideTool)))
        assertEquals(1, published.length())
        val fn = published.getJSONObject(0).getJSONObject("function")
        assertEquals("bindx_guide", fn.getString("name"))
        assertEquals(0, fn.getJSONObject("parameters").getJSONObject("properties").length())
        assertFalse(fn.getJSONObject("parameters").has("required"))
    }

    @Test
    fun runSkillReturnsBundledGuideTextAndClipsToWindow() {
        val prefs = FakeSharedPreferences()
        val skills = SpokeSkills.read(prefs)

        val run = SpokeSkills.runSkill(
            name = "bindx_guide",
            arguments = """{"unexpected":"ignored"}""",
            skills = skills,
            contextTokens = 32_768,
        )
        assertNotNull(run)
        assertFalse(run!!.error)
        assertTrue(run.text.contains("Spoke Chat"))
        assertTrue(run.text.contains("BindX Platform"))
        assertTrue(run.text.contains("Context Capacity"))
        assertTrue(run.text.contains("Preserved steps"))
        assertTrue(run.text.contains("Mermaid"))
        assertTrue(run.text.contains("Model Manager"))
        assertTrue(run.text.contains("Conversation Inspector"))

        val clipped = SpokeSkills.runSkill(
            name = "bindx_guide",
            arguments = "{}",
            skills = skills,
            contextTokens = 512,
        )
        assertNotNull(clipped)
        assertFalse(clipped!!.error)
        assertTrue(clipped.text.length <= 512 * ResultCaps.CHARS_PER_TOKEN)
        assertTrue(clipped.text.contains("Cut to 375 characters."))

        val disabled = skills.map { it.copy(enabled = false) }
        assertNull(SpokeSkills.runSkill("bindx_guide", "{}", disabled, contextTokens = 32_768))

        val guide = skills.first { it.id == SpokeSkills.GUIDE_SKILL_ID }
        val settingsKind = listOf(
            guide.copy(id = "s", functionName = "spoke_settings", kind = SkillKind.SETTINGS),
        )
        assertNull(SpokeSkills.runSkill("spoke_settings", "{}", settingsKind, contextTokens = 32_768))
    }

    @Test
    fun bundledGuideContainsZeroPlanningArtifactsOrUrls() {
        val text = SpokeSkills.loadBundledGuideText()
        assertTrue("Guide length ${text.length} out of expected range", text.length in 2500..4000)

        val forbidden = listOf(
            "TODO.md",
            "TRACE.md",
            "IN_PROGRESS.md",
            "SPEC_GAP",
            "SPRINTS.md",
            "SPRINT_",
            "TESTING.md",
            "SPEC_",
            "AGENTS.md",
            "bindx-plan",
            "bindx-platform",
            "bindx-open",
            "SPOKE-",
            "ENG-",
            "AST-",
            "SEC-",
            "INSP-",
            "RT-",
            "http://",
            "https://",
            "Sprint ",
        )
        forbidden.forEach { token ->
            assertFalse(
                "Bundled guide must not contain '$token'",
                text.contains(token, ignoreCase = true),
            )
        }
    }

    @Test
    fun editingDisablingOrRemovingGuidePersistsWithoutReSeeding() {
        val prefs = FakeSharedPreferences()
        val initial = SpokeSkills.read(prefs)
        assertEquals(3, initial.size)
        val guide = initial.first { it.id == SpokeSkills.GUIDE_SKILL_ID }
        val others = initial.filterNot { it.id == SpokeSkills.GUIDE_SKILL_ID }

        val edited = listOf(
            guide.copy(
                name = "Edited Guide",
                description = "Custom guide description",
                body = "Custom guide body text.",
            ),
        ) + others
        SpokeSkills.write(prefs, edited)
        val afterEdit = SpokeSkills.read(prefs)
        assertEquals(3, afterEdit.size)
        val editedGuide = afterEdit.first { it.id == SpokeSkills.GUIDE_SKILL_ID }
        assertEquals("Edited Guide", editedGuide.name)
        assertEquals("Custom guide body text.", editedGuide.body)

        val disabled = afterEdit.map {
            if (it.id == SpokeSkills.GUIDE_SKILL_ID) it.copy(enabled = false) else it
        }
        SpokeSkills.write(prefs, disabled)
        val afterDisable = SpokeSkills.read(prefs)
        assertFalse(afterDisable.first { it.id == SpokeSkills.GUIDE_SKILL_ID }.enabled)
        assertFalse(SpokeSkills.offeredTools(afterDisable, masterEnabled = true).any { it.functionName == SpokeSkills.GUIDE_FUNCTION_NAME })

        SpokeSkills.write(prefs, emptyList())
        val afterRemove = SpokeSkills.read(prefs)
        assertTrue(afterRemove.isEmpty())
    }

    @Test
    fun normalizeFunctionNameAvoidsBuiltinAndExistingCollisions() {
        assertEquals("bindx_guide", SpokeSkills.normalizeFunctionName("BindX Guide"))
        assertEquals("clock_2", SpokeSkills.normalizeFunctionName("clock"))
        assertEquals("calculator_2", SpokeSkills.normalizeFunctionName("Calculator"))
        assertEquals("skill_123_helper", SpokeSkills.normalizeFunctionName("123 helper"))
        assertEquals("skill", SpokeSkills.normalizeFunctionName("   ---   "))
        assertEquals(
            "my_skill_3",
            SpokeSkills.normalizeFunctionName("My Skill", setOf("my_skill", "my_skill_2")),
        )
        val longName = "a".repeat(60)
        val firstLong = SpokeSkills.normalizeFunctionName(longName)
        assertEquals(48, firstLong.length)
        val secondLong = SpokeSkills.normalizeFunctionName(longName, setOf(firstLong))
        assertTrue(secondLong.length <= 48)
        assertTrue(secondLong.endsWith("_2"))
    }

    @Test
    fun toolRoundTextFormatsGuideAndCustomSkillsWithoutBreakingUnknownNames() {
        assertEquals("BindX Guide", ToolRoundText.title("bindx_guide"))
        assertEquals("Spoke Chat and BindX guide", ToolRoundText.summary("bindx_guide", "{}"))
        assertEquals("Reading BindX Guide", ToolRoundText.stepLine("bindx_guide", "{}"))

        val customTitles = mapOf("project_notes" to "Project Notes")
        assertEquals("Project Notes", ToolRoundText.title("project_notes", customTitles))
        assertEquals("skill", ToolRoundText.summary("project_notes", "{}", customTitles))
        assertEquals("Running Project Notes", ToolRoundText.stepLine("project_notes", "{}", customTitles))
        assertEquals("other", ToolRoundText.title("other"))
    }

    @Test
    fun inferenceCoordinatorOffersAndExecutesGuideSkillLocally() {
        val prefs = FakeSharedPreferences().apply {
            edit().putBoolean(SpokeTools.KEY_MASTER, true).apply()
        }
        val dir = tempFolder.newFolder("guide-coord")
        val context = object : Activity() {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
            override fun getCacheDir(): File = dir
            override fun getFilesDir(): File = dir
        }
        val service = java.lang.reflect.Proxy.newProxyInstance(
            IBindXService::class.java.classLoader,
            arrayOf(IBindXService::class.java),
        ) { _, method, _ ->
            when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                java.lang.Float.TYPE -> 0f
                java.lang.Double.TYPE -> 0.0
                else -> null
            }
        } as IBindXService
        val client = BindXClient(context, service)
        val requests = mutableListOf<InferenceRequest>()
        val audits = mutableListOf<ToolAudit.Row>()
        val scripts = ArrayDeque<Flow<InferenceEvent>>(
            listOf(
                flow {
                    emit(
                        InferenceEvent.Complete(
                            finishReason = "STOP",
                            promptTokens = 10,
                            completionTokens = 5,
                            durationMs = 20L,
                            stats = InferenceStats(
                                toolCallsJson = """[{"id":"g1","name":"bindx_guide","arguments":"{}"}]""",
                            ),
                        ),
                    )
                },
                flow {
                    emit(InferenceEvent.Token("Spoke Chat supports branching and local tools."))
                    emit(
                        InferenceEvent.Complete(
                            finishReason = "STOP",
                            promptTokens = 50,
                            completionTokens = 8,
                            durationMs = 30L,
                        ),
                    )
                },
            ),
        )
        val coordinator = object : InferenceCoordinator(context) {
            override fun openStream(client: BindXClient, request: InferenceRequest): Flow<InferenceEvent> {
                requests += request
                return scripts.removeFirst()
            }

            override fun recordToolAudit(
                client: BindXClient,
                sessionId: String?,
                parentSessionId: String?,
                branchId: String?,
                name: String,
                arguments: String,
                outcome: ToolRun,
                durationMs: Long,
                timestampMs: Long,
            ) {
                audits += ToolAudit.row(name, arguments, outcome, durationMs)
            }
        }
        val tree = ConversationTree()
        val user = tree.addRootMessage("USER", "What features does Spoke Chat have?")
        val ai = tree.appendChild(user.id, "AI", "")
        val model = ModelOption(
            id = "litert-gemma",
            name = "Gemma LiteRT",
            modality = Modality.TEXT_LLM,
            tier = "",
            sizeText = "",
            format = "LiteRT",
            contextWindow = 32_768,
            canCallTools = true,
        )

        runBlocking {
            coordinator.streamInference(
                scope = this,
                client = client,
                conversationTree = tree,
                aiNodeId = ai.id,
                prompt = "What features does Spoke Chat have?",
                currentModelName = model.name,
                availableModels = listOf(model),
                customSystemPrompt = "",
                onDisplayRefresh = {},
                onVoiceTranscriptUpdated = {},
                onInferenceCompleted = { _, _ -> },
                onGenerationStateChanged = {},
            )
        }

        assertEquals(2, requests.size)
        assertTrue(requests[0].toolsJson!!.contains("bindx_guide"))
        assertEquals(1, ai.toolRounds.size)
        val round = ai.toolRounds.single()
        assertEquals("bindx_guide", round.name)
        assertFalse(round.error)
        assertTrue(round.result.contains("Spoke Chat"))
        assertTrue(round.result.contains("BindX Platform"))
        assertFalse(ai.usedWeb)
        assertFalse(SpokeTools.leavesPhone("bindx_guide"))
        val audit = audits.single()
        assertEquals("Tool / bindx_guide", audit.routeUsed)
        assertTrue(audit.responseText.contains("Spoke Chat"))
        assertTrue(requests[1].chatMessagesJson!!.contains("BindX Platform"))
        assertEquals("Spoke Chat supports branching and local tools.", ai.text)
    }
}
