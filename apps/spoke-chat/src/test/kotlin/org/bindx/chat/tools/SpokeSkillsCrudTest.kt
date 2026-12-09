package org.bindx.chat.tools

import android.app.Activity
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
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SpokeSkillsCrudTest {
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
    fun addCustomSkillValidatesFieldsAvoidsCollisionsAndPersists() {
        val prefs = FakeSharedPreferences()
        val initial = SpokeSkills.read(prefs)

        val blankName = SpokeSkills.addCustomSkill(initial, "   ", "Desc", "Body")
        assertTrue(blankName.isFailure)
        assertTrue(blankName.exceptionOrNull() is IllegalArgumentException)
        assertTrue(blankName.exceptionOrNull()?.message.orEmpty().contains("name", ignoreCase = true))

        val blankDesc = SpokeSkills.addCustomSkill(initial, "Notes", "\t", "Body")
        assertTrue(blankDesc.isFailure)
        assertTrue(blankDesc.exceptionOrNull() is IllegalArgumentException)
        assertTrue(blankDesc.exceptionOrNull()?.message.orEmpty().contains("description", ignoreCase = true))

        val blankBody = SpokeSkills.addCustomSkill(initial, "Notes", "Desc", "  \n ")
        assertTrue(blankBody.isFailure)
        assertTrue(blankBody.exceptionOrNull() is IllegalArgumentException)
        assertTrue(blankBody.exceptionOrNull()?.message.orEmpty().contains("text", ignoreCase = true))

        val first = SpokeSkills.addCustomSkill(
            initial,
            "  Clock  ",
            "  Custom time style  ",
            "  Use 24-hour ISO format.  ",
        ).getOrThrow()
        assertEquals(initial.size + 1, first.size)
        val created1 = first.last()
        assertTrue(created1.id.startsWith("custom_"))
        assertEquals("Clock", created1.name)
        assertEquals("Custom time style", created1.description)
        assertEquals("Use 24-hour ISO format.", created1.body)
        assertEquals("clock_2", created1.functionName)
        assertEquals(SkillKind.CUSTOM, created1.kind)
        assertTrue(created1.enabled)

        val second = SpokeSkills.addCustomSkill(first, "Clock", "Another", "Another body").getOrThrow()
        val created2 = second.last()
        assertNotEquals(created1.id, created2.id)
        assertEquals("clock_3", created2.functionName)

        val guideClone = SpokeSkills.addCustomSkill(second, "BindX Guide", "Extra guide", "Body").getOrThrow()
        assertEquals("bindx_guide_2", guideClone.last().functionName)

        SpokeSkills.write(prefs, guideClone)
        val reloaded = SpokeSkills.read(prefs)
        assertEquals(guideClone, reloaded)
    }

    @Test
    fun updateSkillEditsBuiltInAndCustomSkillsSafely() {
        val prefs = FakeSharedPreferences()
        var skills = SpokeSkills.read(prefs)
        skills = SpokeSkills.addCustomSkill(skills, "Style Guide", "Tone rules", "Write plainly.").getOrThrow()
        skills = SpokeSkills.addCustomSkill(skills, "Style Guide", "Second", "Be brief.").getOrThrow()
        val firstCustom = skills.first { it.functionName == "style_guide" }
        val secondCustom = skills.first { it.functionName == "style_guide_2" }

        val missing = SpokeSkills.updateSkill(skills, "does_not_exist", "Name", "Desc", "Body")
        assertTrue(missing.isFailure)
        assertTrue(missing.exceptionOrNull() is IllegalArgumentException)

        assertTrue(SpokeSkills.updateSkill(skills, firstCustom.id, "  ", "Desc", "Body").isFailure)
        assertTrue(SpokeSkills.updateSkill(skills, firstCustom.id, "Name", " ", "Body").isFailure)
        assertTrue(SpokeSkills.updateSkill(skills, firstCustom.id, "Name", "Desc", " ").isFailure)
        assertTrue(SpokeSkills.updateSkill(skills, SpokeSkills.GUIDE_SKILL_ID, "Guide", "Desc", "").isFailure)

        // Built-in Guide and Settings cannot be edited.
        val failedGuide = SpokeSkills.updateSkill(
            skills,
            SpokeSkills.GUIDE_SKILL_ID,
            "My Handbook",
            "Updated handbook",
            "Custom handbook text.",
        )
        assertTrue(failedGuide.isFailure)
        assertTrue(failedGuide.exceptionOrNull() is IllegalArgumentException)
        val unchangedGuide = skills.first { it.id == SpokeSkills.GUIDE_SKILL_ID }
        assertEquals(SkillKind.GUIDE, unchangedGuide.kind)
        assertEquals(SpokeSkills.GUIDE_FUNCTION_NAME, unchangedGuide.functionName)

        val failedSettings = SpokeSkills.updateSkill(
            skills,
            SpokeSkills.SETTINGS_SKILL_ID,
            "App Controls",
            "Updated settings desc",
            "",
        )
        assertTrue(failedSettings.isFailure)
        assertTrue(failedSettings.exceptionOrNull() is IllegalArgumentException)
        val unchangedSettings = skills.first { it.id == SpokeSkills.SETTINGS_SKILL_ID }
        assertEquals(SkillKind.SETTINGS, unchangedSettings.kind)
        assertEquals(SpokeSkills.SETTINGS_FUNCTION_NAME, unchangedSettings.functionName)

        // Editing custom skill body/description without changing name preserves its functionName.
        skills = SpokeSkills.updateSkill(
            skills,
            secondCustom.id,
            "Style Guide",
            "Second edited desc",
            "Updated body.",
        ).getOrThrow()
        assertEquals(
            "style_guide_2",
            skills.first { it.id == secondCustom.id }.functionName,
        )

        // Renaming custom skill updates functionName while avoiding built-in and sibling collisions.
        skills = SpokeSkills.updateSkill(
            skills,
            firstCustom.id,
            "Calculator",
            "Math notes",
            "Show intermediate steps.",
        ).getOrThrow()
        assertEquals(
            "calculator_2",
            skills.first { it.id == firstCustom.id }.functionName,
        )

        skills = SpokeSkills.updateSkill(
            skills,
            secondCustom.id,
            "Calculator",
            "Another math note",
            "Round to two decimals.",
        ).getOrThrow()
        assertEquals(
            "calculator_3",
            skills.first { it.id == secondCustom.id }.functionName,
        )
    }

    @Test
    fun removeSkillDeletesBuiltInsAndCustomWithoutReSeeding() {
        val prefs = FakeSharedPreferences()
        var skills = SpokeSkills.read(prefs)
        skills = SpokeSkills.addCustomSkill(skills, "Checklist", "QA checklist", "Check edge cases.").getOrThrow()
        val customId = skills.last().id

        skills = SpokeSkills.removeSkill(skills, SpokeSkills.GUIDE_SKILL_ID)
        SpokeSkills.write(prefs, skills)
        var reloaded = SpokeSkills.read(prefs)
        assertTrue(reloaded.any { it.id == SpokeSkills.GUIDE_SKILL_ID })
        assertTrue(reloaded.any { it.id == SpokeSkills.SETTINGS_SKILL_ID })
        assertTrue(reloaded.any { it.id == customId })

        skills = SpokeSkills.removeSkill(reloaded, SpokeSkills.SETTINGS_SKILL_ID)
        skills = SpokeSkills.removeSkill(skills, SpokeSkills.IMAGE_PROMPT_SKILL_ID)
        SpokeSkills.write(prefs, skills)
        reloaded = SpokeSkills.read(prefs)
        assertTrue(reloaded.any { it.id == SpokeSkills.GUIDE_SKILL_ID })
        assertTrue(reloaded.any { it.id == SpokeSkills.SETTINGS_SKILL_ID })
        assertTrue(reloaded.any { it.id == SpokeSkills.IMAGE_PROMPT_SKILL_ID })
        assertTrue(reloaded.any { it.id == customId })

        skills = SpokeSkills.removeSkill(reloaded, customId)
        SpokeSkills.write(prefs, skills)
        reloaded = SpokeSkills.read(prefs)
        assertFalse(reloaded.any { it.id == customId })
        assertEquals(
            listOf(
                SpokeSkills.GUIDE_SKILL_ID,
                SpokeSkills.SETTINGS_SKILL_ID,
                SpokeSkills.IMAGE_PROMPT_SKILL_ID,
            ),
            reloaded.map { it.id },
        )
    }

    @Test
    fun toggleOfferedToolsAndRunSkillHandleCustomSkills() {
        val prefs = FakeSharedPreferences()
        var skills = SpokeSkills.read(prefs)
        val longBody = "Custom instruction sentence. ".repeat(40).trim()
        skills = SpokeSkills.addCustomSkill(skills, "Project Style", "Coding conventions", longBody).getOrThrow()
        val custom = skills.last()

        val offeredOn = SpokeSkills.offeredTools(skills, masterEnabled = true)
        val customOffered = offeredOn.firstOrNull { it.functionName == custom.functionName }
        assertNotNull(customOffered)
        assertFalse(customOffered!!.leavesPhone)
        val schema = JSONObject(customOffered.parametersJson)
        assertEquals("object", schema.getString("type"))
        assertEquals(0, schema.getJSONObject("properties").length())

        assertTrue(SpokeSkills.offeredTools(skills, masterEnabled = false).isEmpty())

        val runFull = SpokeSkills.runSkill(custom.functionName, "{}", skills, contextTokens = 32_768)
        assertNotNull(runFull)
        assertFalse(runFull!!.error)
        assertEquals(longBody, runFull.text)

        val runClipped = SpokeSkills.runSkill(custom.functionName, "{}", skills, contextTokens = 512)
        assertNotNull(runClipped)
        assertFalse(runClipped!!.error)
        assertTrue(runClipped.text.length <= 512 * ResultCaps.CHARS_PER_TOKEN)
        assertTrue(runClipped.text.contains("Cut to 375 characters."))

        val toggledOff = SpokeSkills.toggleSkill(skills, custom.id, enabled = false)
        assertFalse(toggledOff.first { it.id == custom.id }.enabled)
        assertNull(SpokeSkills.offeredTools(toggledOff, masterEnabled = true).firstOrNull { it.functionName == custom.functionName })
        assertNull(SpokeSkills.runSkill(custom.functionName, "{}", toggledOff, contextTokens = 32_768))

        val onlyCustomOff = SpokeSkills.toggleSkill(
            SpokeSkills.toggleSkill(toggledOff, SpokeSkills.GUIDE_SKILL_ID, enabled = false),
            SpokeSkills.IMAGE_PROMPT_SKILL_ID,
            enabled = false,
        )
        val noBuiltInTools = SpokeToolSettings(master = true, clock = false, calculator = false, searchChat = false)
        assertNull(
            ToolCallCapability.warning(
                ToolCallFact.UNABLE,
                SpokeTools.anyToolEnabled(noBuiltInTools, SpokeSkills.offeredTools(onlyCustomOff, masterEnabled = true)),
            ),
        )
        val toggledBackOn = SpokeSkills.toggleSkill(onlyCustomOff, custom.id, enabled = true)
        assertEquals(
            ToolCallCapability.CANNOT_USE_TOOLS,
            ToolCallCapability.warning(
                ToolCallFact.UNABLE,
                SpokeTools.anyToolEnabled(noBuiltInTools, SpokeSkills.offeredTools(toggledBackOn, masterEnabled = true)),
            ),
        )
    }

    @Test
    fun inferenceCoordinatorExecutesCustomSkillLocallyWithToolAudit() {
        val prefs = FakeSharedPreferences().apply {
            edit().putBoolean(SpokeTools.KEY_MASTER, true).apply()
        }
        var skills = SpokeSkills.read(prefs)
        val skillBody = "Always reply with three concise bullet points."
        skills = SpokeSkills.addCustomSkill(
            skills,
            "Brief Summary",
            "Formatting guide for concise answers",
            skillBody,
        ).getOrThrow()
        SpokeSkills.write(prefs, skills)
        val custom = skills.last()

        val titles = skills.associate { it.functionName to it.name }
        assertEquals("Brief Summary", ToolRoundText.title(custom.functionName, titles))
        assertEquals("skill", ToolRoundText.summary(custom.functionName, "{}", titles))
        assertEquals("Running Brief Summary", ToolRoundText.stepLine(custom.functionName, "{}", titles))

        val dir = tempFolder.newFolder("custom-skill-coord")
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
                                toolCallsJson = """[{"id":"c1","name":"${custom.functionName}","arguments":"{}"}]""",
                            ),
                        ),
                    )
                },
                flow {
                    emit(InferenceEvent.Token("- First\n- Second\n- Third"))
                    emit(
                        InferenceEvent.Complete(
                            finishReason = "STOP",
                            promptTokens = 40,
                            completionTokens = 10,
                            durationMs = 25L,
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
        val user = tree.addRootMessage("USER", "Summarize today's plan briefly.")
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
                prompt = "Summarize today's plan briefly.",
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
        assertTrue(requests[0].toolsJson!!.contains(custom.functionName))
        assertTrue(requests[0].toolsJson!!.contains(custom.description))
        assertEquals(1, ai.toolRounds.size)
        val round = ai.toolRounds.single()
        assertEquals(custom.functionName, round.name)
        assertFalse(round.error)
        assertEquals(skillBody, round.result)
        assertFalse(ai.usedWeb)
        assertFalse(SpokeTools.leavesPhone(custom.functionName))
        val audit = audits.single()
        assertEquals("Tool / ${custom.functionName}", audit.routeUsed)
        assertEquals(skillBody, audit.responseText)
        assertTrue(requests[1].chatMessagesJson!!.contains(skillBody))
        assertEquals("- First\n- Second\n- Third", ai.text)
    }

    @Test
    fun parseMarkdownSkillHandlesFrontmatterMultilineAndFallbacks() {
        val bundled = SpokeSkills.loadBundledGuideParsed()
        assertEquals("BindX Guide", bundled.name)
        assertTrue(bundled.description.contains("Call this tool whenever the user asks about this app"))
        assertFalse(bundled.body.startsWith("---"))
        assertTrue(bundled.body.startsWith("# Spoke Chat and BindX User Guide"))

        val multilineYaml = """
            ---
            name: "Code Review"
            description: >
              Checks Kotlin changes for style,
              safety, and test coverage.
            ---

            # Code Review Checklist

            Verify edge cases and unit tests.
        """.trimIndent()
        val parsedMulti = SpokeSkills.parseMarkdownSkill(multilineYaml)
        assertEquals("Code Review", parsedMulti.name)
        assertEquals("Checks Kotlin changes for style, safety, and test coverage.", parsedMulti.description)
        assertTrue(parsedMulti.body.startsWith("# Code Review Checklist"))

        val noFrontmatter = """
            # Release Notes Helper

            Summarize user-facing changes in plain language
            across one or more sentences.
        """.trimIndent()
        val parsedPlainNoFile = SpokeSkills.parseMarkdownSkill(noFrontmatter)
        assertEquals("Release Notes Helper", parsedPlainNoFile.name)
        assertEquals("Summarize user-facing changes in plain language across one or more sentences.", parsedPlainNoFile.description)
        assertTrue(parsedPlainNoFile.missingFields.isEmpty())

        val noHeadingOrFrontmatter = "Always format output as a Markdown table."
        val parsedFromFileStem = SpokeSkills.parseMarkdownSkill(noHeadingOrFrontmatter, fileName = "table_formatter.md")
        assertEquals("Table Formatter", parsedFromFileStem.name)
        assertEquals("Always format output as a Markdown table.", parsedFromFileStem.description)
        assertTrue(parsedFromFileStem.missingFields.isEmpty())

        val formatted = SpokeSkills.formatMarkdownSkill(
            name = parsedPlainNoFile.name,
            description = parsedPlainNoFile.description,
            body = parsedPlainNoFile.body,
        )
        assertTrue(formatted.startsWith("---\nname: Release Notes Helper\ndescription: Summarize user-facing changes"))
        val reparsed = SpokeSkills.parseMarkdownSkill(formatted)
        assertEquals(parsedPlainNoFile, reparsed)
    }

    @Test
    fun importFolderSkillsAutoImportsAllMarkdownFilesDisabledAndTracksFilenames() {
        val prefs = FakeSharedPreferences()
        val initial = SpokeSkills.read(prefs)

        val folderFiles = listOf(
            SpokeSkills.FolderSkillFile(
                fileName = "alpha_style.md",
                content = """
                    ---
                    name: Alpha Style
                    description: Write in crisp bullet points.
                    ---

                    # Alpha Rules
                    Keep sentences under twenty words.
                """.trimIndent(),
            ),
            SpokeSkills.FolderSkillFile(
                fileName = "plain_note.md",
                content = """
                    # Plain Note

                    Fallback description from the first paragraph.
                """.trimIndent(),
            ),
            SpokeSkills.FolderSkillFile(
                fileName = "ignored.txt",
                content = "Not a markdown skill",
            ),
        )

        val imported = SpokeSkills.importFolderSkills(initial, folderFiles)
        assertEquals(initial.size + 2, imported.size)

        val alpha = imported.first { it.folderFileName == "alpha_style.md" }
        assertEquals("Alpha Style", alpha.name)
        assertEquals("Write in crisp bullet points.", alpha.description)
        assertEquals("# Alpha Rules\nKeep sentences under twenty words.", alpha.body)
        assertFalse(alpha.enabled)
        assertEquals(SkillKind.CUSTOM, alpha.kind)

        val plain = imported.first { it.folderFileName == "plain_note.md" }
        assertEquals("Plain Note", plain.name)
        assertEquals("Fallback description from the first paragraph.", plain.description)
        assertFalse(plain.enabled)
        assertEquals("plain_note.md", SpokeSkills.targetFolderFileName(plain))

        // Re-importing the folder updates existing skills in place without duplicating them and keeps them disabled.
        val enabledAndEdited = SpokeSkills.toggleSkill(imported, alpha.id, enabled = true)
        val updatedFiles = listOf(
            SpokeSkills.FolderSkillFile(
                fileName = "alpha_style.md",
                content = SpokeSkills.formatMarkdownSkill(
                    name = "Alpha Style v2",
                    description = "Updated folder description",
                    body = "Updated folder body.",
                ),
            ),
        )
        val reimported = SpokeSkills.importFolderSkills(enabledAndEdited, updatedFiles)
        assertEquals(imported.size, reimported.size)
        val alphaAfter = reimported.first { it.id == alpha.id }
        assertEquals("Alpha Style v2", alphaAfter.name)
        assertEquals("Updated folder description", alphaAfter.description)
        assertEquals("Updated folder body.", alphaAfter.body)
        assertEquals("alpha_style.md", alphaAfter.folderFileName)
        assertFalse(alphaAfter.enabled)

        SpokeSkills.write(prefs, reimported)
        val reloaded = SpokeSkills.read(prefs)
        assertEquals("alpha_style.md", reloaded.first { it.id == alpha.id }.folderFileName)
    }

    @Test
    fun masterModeAndSkillModeSupportOffOnAndApiScoping() {
        val prefs = FakeSharedPreferences()

        // Default master mode is ON; legacy boolean false maps to OFF.
        assertEquals(ApiScopeToggle.ON, SpokeSkills.readMasterMode(prefs))
        prefs.edit().putBoolean(SpokeSkills.PREFS_KEY_SKILLS_MASTER, false).apply()
        assertEquals(ApiScopeToggle.OFF, SpokeSkills.readMasterMode(prefs))

        SpokeSkills.writeMasterMode(prefs, ApiScopeToggle.API)
        assertEquals(ApiScopeToggle.API, SpokeSkills.readMasterMode(prefs))
        assertTrue(SpokeSkills.readMaster(prefs))

        SpokeSkills.writeMasterMode(prefs, ApiScopeToggle.OFF)
        assertEquals(ApiScopeToggle.OFF, SpokeSkills.readMasterMode(prefs))
        assertFalse(SpokeSkills.readMaster(prefs))

        // Individual skill mode round-trips through JSON and filters local vs Web API turns.
        val initial = SpokeSkills.read(prefs)
        val customAdded = SpokeSkills.addCustomSkill(
            current = initial,
            name = "Cloud Research",
            description = "Deep research workflow",
            body = "Use multi-step synthesis.",
            enabled = true,
        ).getOrThrow()
        val cloudId = customAdded.last().id

        val apiScoped = SpokeSkills.toggleSkillMode(customAdded, cloudId, ApiScopeToggle.API)
        SpokeSkills.write(prefs, apiScoped)
        val reloaded = SpokeSkills.read(prefs)
        val reloadedCloud = reloaded.first { it.id == cloudId }
        assertEquals(ApiScopeToggle.API, reloadedCloud.mode)
        assertTrue(reloadedCloud.enabled)
        assertTrue(reloadedCloud.apiOnly)

        // Master ON: API-scoped skill is omitted on local models, offered & runnable on Web API.
        val localOffered = SpokeSkills.offeredTools(reloaded, ApiScopeToggle.ON, localModel = true)
        assertEquals(
            listOf(SpokeSkills.GUIDE_FUNCTION_NAME, SpokeSkills.IMAGE_PROMPT_FUNCTION_NAME),
            localOffered.map { it.functionName },
        )
        assertNull(SpokeSkills.findEnabledSkill("cloud_research", reloaded, localModel = true))
        assertNull(SpokeSkills.runSkill("cloud_research", "{}", reloaded, contextTokens = 32_768, localModel = true))

        val webOffered = SpokeSkills.offeredTools(reloaded, ApiScopeToggle.ON, localModel = false)
        assertEquals(
            listOf(SpokeSkills.GUIDE_FUNCTION_NAME, SpokeSkills.IMAGE_PROMPT_FUNCTION_NAME, "cloud_research"),
            webOffered.map { it.functionName },
        )
        assertNotNull(SpokeSkills.findEnabledSkill("cloud_research", reloaded, localModel = false))
        assertEquals(
            "Use multi-step synthesis.",
            SpokeSkills.runSkill("cloud_research", "{}", reloaded, contextTokens = 32_768, localModel = false)?.text,
        )

        // Master API: omits all skills on local models, offers ON + API skills on Web API.
        assertTrue(SpokeSkills.offeredTools(reloaded, ApiScopeToggle.API, localModel = true).isEmpty())
        assertEquals(
            listOf(SpokeSkills.GUIDE_FUNCTION_NAME, SpokeSkills.IMAGE_PROMPT_FUNCTION_NAME, "cloud_research"),
            SpokeSkills.offeredTools(reloaded, ApiScopeToggle.API, localModel = false).map { it.functionName },
        )

        // Re-importing a folder skill resets API mode back to OFF.
        val foldered = SpokeSkills.importFolderSkills(
            reloaded,
            listOf(
                SpokeSkills.FolderSkillFile(
                    fileName = "folder_api.md",
                    content = SpokeSkills.formatMarkdownSkill("Folder API", "Desc", "Body"),
                ),
            ),
        )
        val folderSkill = foldered.first { it.folderFileName == "folder_api.md" }
        val setApi = SpokeSkills.toggleSkillMode(foldered, folderSkill.id, ApiScopeToggle.API)
        val reimported = SpokeSkills.importFolderSkills(
            setApi,
            listOf(
                SpokeSkills.FolderSkillFile(
                    fileName = "folder_api.md",
                    content = SpokeSkills.formatMarkdownSkill("Folder API", "Desc 2", "Body 2"),
                ),
            ),
        )
        assertEquals(ApiScopeToggle.OFF, reimported.first { it.id == folderSkill.id }.mode)
    }
}
