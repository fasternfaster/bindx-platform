package org.bindx.chat.tools

import android.app.Activity
import android.content.SharedPreferences
import java.io.File
import java.util.ArrayDeque
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.bindx.chat.data.CompactionSplit
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.ui.components.ModelOption
import org.bindx.chat.viewmodel.InferenceCoordinator
import org.bindx.chat.viewmodel.coordinators.PromptCoordinator
import org.bindx.client.BindXClient
import org.bindx.client.InferenceEvent
import org.bindx.core.IBindXService
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStats
import org.bindx.core.Modality
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SettingsSkillTest {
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
    fun seedsDefaultOffAndOfferedOnlyWhenEnabledWithMasterAndCapableModel() {
        val prefs = FakeSharedPreferences()
        val seeded = SpokeSkills.read(prefs)
        val settings = seeded.firstOrNull { it.id == SpokeSkills.SETTINGS_SKILL_ID }
        assertNotNull(settings)
        settings!!
        assertEquals(SpokeSkills.SETTINGS_FUNCTION_NAME, settings.functionName)
        assertEquals(SkillKind.SETTINGS, settings.kind)
        assertFalse(settings.enabled)
        assertEquals(SpokeSkills.CURRENT_SEED_VERSION, prefs.getInt(SpokeSkills.PREFS_KEY_SEED_VERSION, 0))

        // Default off: bindx_guide and image_prompt_guide are offered when master is on.
        assertEquals(
            listOf("bindx_guide", "image_prompt_guide"),
            SpokeSkills.offeredTools(seeded, masterEnabled = true).map { it.functionName },
        )

        // Enabling settings skill offers its schema when master is on and model supports tools.
        val enabledList = seeded.map {
            if (it.id == SpokeSkills.SETTINGS_SKILL_ID) it.copy(enabled = true) else it
        }
        SpokeSkills.write(prefs, enabledList)
        assertTrue(SpokeSkills.offeredTools(enabledList, masterEnabled = false).isEmpty())

        val offered = SpokeSkills.offeredTools(enabledList, masterEnabled = true)
        assertEquals(listOf("bindx_guide", "spoke_settings", "image_prompt_guide"), offered.map { it.functionName })
        val settingsTool = offered.first { it.functionName == "spoke_settings" }
        assertFalse(settingsTool.leavesPhone)

        val schema = JSONObject(settingsTool.parametersJson)
        assertEquals("object", schema.getString("type"))
        val props = schema.getJSONObject("properties")
        val actions = props.getJSONObject("action").getJSONArray("enum")
        assertEquals(listOf("read", "write"), (0 until actions.length()).map { actions.getString(it) })
        assertTrue(props.has("setting"))
        assertTrue(props.has("value"))
        assertEquals(listOf("action"), schema.getJSONArray("required").let { arr -> (0 until arr.length()).map { arr.getString(it) } })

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
        val onlySkills = SpokeToolSettings(
            master = true,
            clock = false,
            calculator = false,
            searchChat = false,
        )
        assertEquals(
            listOf("bindx_guide", "spoke_settings", "image_prompt_guide"),
            ToolSupport.toolsForTurn(capableModel, onlySkills, resident = -1, extraTools = offered).map { it.functionName },
        )
        assertTrue(
            ToolSupport.toolsForTurn(capableModel, onlySkills.copy(master = false), resident = -1, extraTools = offered).isEmpty(),
        )
        assertTrue(
            ToolSupport.toolsForTurn(unableModel, onlySkills, resident = -1, extraTools = offered).isEmpty(),
        )

        // Removing settings skill after seed v2 does not re-seed it on future reads.
        SpokeSkills.write(prefs, enabledList.filterNot { it.id == SpokeSkills.SETTINGS_SKILL_ID })
        assertFalse(SpokeSkills.read(prefs).any { it.id == SpokeSkills.SETTINGS_SKILL_ID })

        // Upgrading from seed v1 where guide was already removed seeds settings once without re-seeding guide.
        val upgradePrefs = FakeSharedPreferences().apply {
            edit()
                .putString(SpokeSkills.PREFS_KEY_SKILLS, "[]")
                .putInt(SpokeSkills.PREFS_KEY_SEED_VERSION, 1)
                .apply()
        }
        val upgraded = SpokeSkills.read(upgradePrefs)
        assertEquals(
            listOf(SpokeSkills.SETTINGS_SKILL_ID, SpokeSkills.IMAGE_PROMPT_SKILL_ID),
            upgraded.map { it.id },
        )
        assertEquals(SpokeSkills.CURRENT_SEED_VERSION, upgradePrefs.getInt(SpokeSkills.PREFS_KEY_SEED_VERSION, 0))
    }

    @Test
    fun readReturnsAllDisplayChatAndToolsSettingsAndRejectsRestrictedReads() = runBlocking {
        val prefs = FakeSharedPreferences().apply {
            edit()
                .putBoolean("show_metrics", true)
                .putBoolean("background_animations", false)
                .putBoolean("privacy_audio_cloud_accepted", true)
                .putBoolean("auto_compress", true)
                .putString("compaction_prompt", "")
                .putInt("preserved_steps", 4)
                .putBoolean(PromptCoordinator.INCLUDE_TIME, false)
                .putBoolean("transcript_verbose", true)
                .putBoolean("thinking_expanded", true)
                .putString("system_prompt", "Be concise.")
                .putBoolean(SpokeTools.KEY_MASTER, true)
                .putInt(SpokeTools.KEY_MAX_ROUNDS, 12)
                .putString(SpokeTools.KEY_WORKSPACE_URI, "content://com.android.externalstorage.documents/tree/primary%3ANotes")
                .putString(SpokeTools.KEY_WORKSPACE_NAME, "Notes")
                .apply()
        }
        val port = PrefsSpokeSettingsPort(prefs)

        val allRun = SettingsSkill.run("""{"action":"read"}""", port)
        assertFalse(allRun.error)
        val json = JSONObject(allRun.text)
        assertTrue(json.getBoolean("show_metrics"))
        assertFalse(json.getBoolean("background_animations"))
        assertTrue(json.getBoolean("compact_code_blocks"))
        assertFalse(json.getBoolean("warn_cloud_speech_fallback"))
        assertTrue(json.getBoolean("auto_compress"))
        assertEquals("", json.getString("compaction_prompt"))
        assertEquals(CompactionSplit.DEFAULT_PROMPT, json.getString("effective_compaction_prompt"))
        assertEquals(4, json.getInt("preserved_steps"))
        assertFalse(json.getBoolean("include_time"))
        assertTrue(json.getBoolean("verbose_transcript"))
        assertTrue(json.getBoolean("expand_thinking"))
        assertEquals("Be concise.", json.getString("system_prompt"))
        assertTrue(json.getBoolean("tools_master"))
        assertEquals(12, json.getInt("max_tool_rounds"))
        assertEquals("Notes", json.getString("workspace_folder"))
        assertFalse(allRun.text.contains("content://"))

        // Verify warn_cloud_speech_fallback flips when privacy_audio_cloud_accepted is false.
        prefs.edit().putBoolean("privacy_audio_cloud_accepted", false).apply()
        val singleWarn = SettingsSkill.run("""{"action":"read","setting":"warn_cloud_speech_fallback"}""", port)
        assertFalse(singleWarn.error)
        assertTrue(JSONObject(singleWarn.text).getBoolean("value"))

        val singleCompaction = SettingsSkill.run("""{"action":"read","setting":"compaction_prompt"}""", port)
        assertFalse(singleCompaction.error)
        assertEquals(CompactionSplit.DEFAULT_PROMPT, JSONObject(singleCompaction.text).getString("effective_default"))

        val restrictedKeys = listOf(
            "n_ctx",
            "max_tokens",
            "preferred_text_model",
            "authorization",
            "custom_user_name",
            "voice_capture",
            "hub_port",
            "tools_workspace_uri",
            "privacy_audio_cloud_accepted",
        )
        restrictedKeys.forEach { key ->
            val bad = SettingsSkill.run("""{"action":"read","setting":"$key"}""", port)
            assertTrue("Expected error for restricted read '$key'", bad.error)
            assertTrue(bad.text.contains("Unknown or restricted setting '$key'"))
        }
    }

    @Test
    fun writeUpdatesDisplayChatAndToolsWithClampingAndUpdatesSnapshot() = runBlocking {
        val prefs = FakeSharedPreferences()
        val observedSnapshots = mutableListOf<SpokeSettingsSnapshot>()
        val port = PrefsSpokeSettingsPort(
            prefs = prefs,
            onApplied = { observedSnapshots += it },
        )

        // Display
        assertFalse(SettingsSkill.run("""{"action":"write","setting":"show_metrics","value":true}""", port).error)
        assertFalse(SettingsSkill.run("""{"action":"write","setting":"background_animations","value":"false"}""", port).error)
        assertFalse(SettingsSkill.run("""{"action":"write","setting":"compact_code_blocks","value":false}""", port).error)
        assertFalse(SettingsSkill.run("""{"action":"write","setting":"warn_cloud_speech_fallback","value":false}""", port).error)
        assertTrue(prefs.getBoolean("show_metrics", false))
        assertFalse(prefs.getBoolean("background_animations", true))
        assertFalse(prefs.getBoolean("compact_code_blocks", true))
        assertTrue(prefs.getBoolean("privacy_audio_cloud_accepted", false))

        // Chat + clamping preserved_steps 0..32
        assertFalse(SettingsSkill.run("""{"action":"write","setting":"auto_compress","value":true}""", port).error)
        assertFalse(SettingsSkill.run("""{"action":"write","setting":"compaction_prompt","value":"Keep key facts."}""", port).error)
        val clampedHighSteps = SettingsSkill.run("""{"action":"write","setting":"preserved_steps","value":99}""", port)
        assertFalse(clampedHighSteps.error)
        assertEquals(32, JSONObject(clampedHighSteps.text).getInt("value"))
        assertEquals(32, prefs.getInt("preserved_steps", -1))
        val clampedLowSteps = SettingsSkill.run("""{"action":"write","setting":"preserved_steps","value":"-5"}""", port)
        assertFalse(clampedLowSteps.error)
        assertEquals(0, JSONObject(clampedLowSteps.text).getInt("value"))
        assertFalse(SettingsSkill.run("""{"action":"write","setting":"include_time","value":false}""", port).error)
        assertFalse(SettingsSkill.run("""{"action":"write","setting":"verbose_transcript","value":true}""", port).error)
        assertFalse(SettingsSkill.run("""{"action":"write","setting":"expand_thinking","value":true}""", port).error)
        assertFalse(SettingsSkill.run("""{"action":"write","setting":"system_prompt","value":"Speak concisely."}""", port).error)

        // Tools + clamping max_tool_rounds 0 (unlimited) or 1..32 + individual built-in switches
        assertFalse(SettingsSkill.run("""{"action":"write","setting":"tools_master","value":true}""", port).error)
        val clampedHighRounds = SettingsSkill.run("""{"action":"write","setting":"max_tool_rounds","value":100}""", port)
        assertFalse(clampedHighRounds.error)
        assertEquals(32, JSONObject(clampedHighRounds.text).getInt("value"))
        val unlimitedRounds = SettingsSkill.run("""{"action":"write","setting":"max_tool_rounds","value":0}""", port)
        assertFalse(unlimitedRounds.error)
        assertEquals(0, JSONObject(unlimitedRounds.text).getInt("value"))

        val toolToggles = listOf(
            "clock" to false,
            "calculator" to false,
            "search_chat" to false,
            "remember" to true,
            "recall_all" to true,
            "recall_item" to true,
            "forget" to true,
            "ask_user" to true,
            "documents" to true,
            "read_clipboard" to true,
            "write_clipboard" to true,
            "generate_image" to true,
            "ask_picture" to true,
            "run_javascript" to true,
            "run_python" to true,
            "list_folder" to true,
            "read_file" to true,
            "search_files" to true,
            "write_file" to true,
            "edit_file" to true,
            "web_search" to true,
            "open_page" to true,
            "web_request" to true,
        )
        for ((key, target) in toolToggles) {
            val res = SettingsSkill.run("""{"action":"write","setting":"$key","value":$target}""", port)
            assertFalse("Expected write ok for $key: ${res.text}", res.error)
        }

        val snapshot = port.readSettings()
        assertEquals(snapshot, observedSnapshots.last())
        assertTrue(snapshot.showMetrics)
        assertFalse(snapshot.backgroundAnimations)
        assertFalse(snapshot.warnCloudSpeechFallback)
        assertTrue(snapshot.autoCompress)
        assertEquals("Keep key facts.", snapshot.compactionPrompt)
        assertEquals(0, snapshot.preservedSteps)
        assertFalse(snapshot.includeTime)
        assertTrue(snapshot.verboseTranscript)
        assertTrue(snapshot.expandThinking)
        assertEquals("Speak concisely.", snapshot.systemPrompt)
        assertTrue(snapshot.toolsMaster)
        assertEquals(0, snapshot.maxToolRounds)
        assertFalse(snapshot.clock)
        assertFalse(snapshot.calculator)
        assertFalse(snapshot.searchChat)
        assertTrue(snapshot.remember)
        assertTrue(snapshot.recallAll)
        assertTrue(snapshot.recallItem)
        assertTrue(snapshot.forget)
        assertTrue(snapshot.askUser)
        assertTrue(snapshot.documents)
        assertTrue(snapshot.readClipboard)
        assertTrue(snapshot.writeClipboard)
        assertTrue(snapshot.generateImage)
        assertTrue(snapshot.askPicture)
        assertTrue(snapshot.runJavascript)
        assertTrue(snapshot.runPython)
        assertTrue(snapshot.listFolder)
        assertTrue(snapshot.readFile)
        assertTrue(snapshot.searchFiles)
        assertTrue(snapshot.writeFile)
        assertTrue(snapshot.editFile)
        assertTrue(snapshot.webSearch)
        assertTrue(snapshot.openPage)
        assertTrue(snapshot.webRequest)
        // Turning on web/workspace switches did not bypass web_access or workspace_folder gates.
        assertFalse(snapshot.webAccess)
        assertEquals("", snapshot.workspaceFolder)
    }

    @Test
    fun rejectsOutOfScopeKeysAndMalformedInputsWithZeroPrefWrites() = runBlocking {
        val prefs = FakeSharedPreferences().apply {
            edit().putBoolean("show_metrics", false).apply()
        }
        val before = HashMap(prefs.map)
        val port = PrefsSpokeSettingsPort(prefs)

        val rejectedKeys = listOf(
            "hub_port",
            "model_manager_tuning",
            "n_ctx",
            "max_tokens",
            "authorization",
            "preferred_text_model",
            "custom_user_name",
            "voice_capture",
            "other_app_setting",
            "tools_web_access_explained",
            "tools_workspace_uri",
        )
        for (key in rejectedKeys) {
            val res = SettingsSkill.run("""{"action":"write","setting":"$key","value":true}""", port)
            assertTrue("Expected rejection for '$key'", res.error)
            assertTrue(res.text.contains("Unknown or restricted setting '$key'"))
            assertFalse(port.applyImmediate(key, true).ok)
        }

        val badPayloads = listOf(
            "",
            "not json",
            "{}",
            """{"action":"delete","setting":"show_metrics"}""",
            """{"action":"write"}""",
            """{"action":"write","setting":"show_metrics"}""",
            """{"action":"write","setting":"show_metrics","value":null}""",
            """{"action":"write","setting":"show_metrics","value":123}""",
            """{"action":"write","setting":"show_metrics","value":"yes"}""",
            """{"action":"write","setting":"preserved_steps","value":"abc"}""",
            """{"action":"write","setting":"preserved_steps","value":2.5}""",
            """{"action":"write","setting":"preserved_steps","value":true}""",
            """{"action":"write","setting":"system_prompt","value":42}""",
        )
        for (payload in badPayloads) {
            val res = SettingsSkill.run(payload, port)
            assertTrue("Expected error for payload: $payload", res.error)
        }

        assertEquals(before, prefs.map)
    }

    @Test
    fun webAccessAlwaysRequiresExplainerConfirmationEvenWhenAlreadyExplained() = runBlocking {
        val prefs = FakeSharedPreferences().apply {
            edit().putBoolean(SpokeTools.KEY_WEB_ACCESS_EXPLAINED, true).apply()
        }
        var confirmCalls = 0
        var nextConfirm = false
        val port = PrefsSpokeSettingsPort(
            prefs = prefs,
            confirmWebAccess = {
                confirmCalls++
                nextConfirm
            },
        )

        // Declined: keeps webAccess = false even though KEY_WEB_ACCESS_EXPLAINED was already true.
        val declined = SettingsSkill.run("""{"action":"write","setting":"web_access","value":true}""", port)
        assertEquals(1, confirmCalls)
        assertFalse(declined.error)
        assertTrue(ToolApproval.isDenial(declined.text))
        assertTrue(declined.text.contains("declined", ignoreCase = true))
        assertFalse(SpokeTools.read(prefs).webAccess)

        // Approved: invokes explainer again and sets webAccess = true + webAccessExplained = true.
        nextConfirm = true
        prefs.edit().putBoolean(SpokeTools.KEY_WEB_ACCESS_EXPLAINED, false).apply()
        val approved = SettingsSkill.run("""{"action":"write","setting":"web_access","value":true}""", port)
        assertEquals(2, confirmCalls)
        assertFalse(approved.error)
        assertTrue(SpokeTools.read(prefs).webAccess)
        assertTrue(SpokeTools.read(prefs).webAccessExplained)

        // Disabling web_access skips explainer and turns webAccess off while keeping webAccessExplained intact.
        val disabled = SettingsSkill.run("""{"action":"write","setting":"web_access","value":false}""", port)
        assertEquals(2, confirmCalls)
        assertFalse(disabled.error)
        assertFalse(SpokeTools.read(prefs).webAccess)
        assertTrue(SpokeTools.read(prefs).webAccessExplained)
    }

    @Test
    fun locationAlwaysRequiresSystemPermissionPromptOnEnable() = runBlocking {
        val prefs = FakeSharedPreferences()
        var promptCalls = 0
        var grantNext = false
        val port = PrefsSpokeSettingsPort(
            prefs = prefs,
            requestLocation = {
                promptCalls++
                grantNext
            },
        )

        val denied = SettingsSkill.run("""{"action":"write","setting":"location","value":true}""", port)
        assertEquals(1, promptCalls)
        assertFalse(denied.error)
        assertTrue(ToolApproval.isDenial(denied.text))
        assertTrue(denied.text.contains("not granted", ignoreCase = true))
        assertFalse(SpokeTools.read(prefs).location)

        grantNext = true
        val granted = SettingsSkill.run("""{"action":"write","setting":"location","value":true}""", port)
        assertEquals(2, promptCalls)
        assertFalse(granted.error)
        assertTrue(SpokeTools.read(prefs).location)

        val disabled = SettingsSkill.run("""{"action":"write","setting":"location","value":false}""", port)
        assertEquals(2, promptCalls)
        assertFalse(disabled.error)
        assertFalse(SpokeTools.read(prefs).location)
    }

    @Test
    fun workspaceFolderRejectsDirectPathsAndUsesPickerOrClear() = runBlocking {
        val prefs = FakeSharedPreferences()
        var pickCalls = 0
        var clearCalls = 0
        var nextPick: String? = null
        val port = PrefsSpokeSettingsPort(
            prefs = prefs,
            pickWorkspace = {
                pickCalls++
                if (nextPick != null) {
                    val current = SpokeTools.read(prefs)
                    SpokeTools.write(
                        prefs,
                        current.copy(
                            workspaceUri = "content://com.android.externalstorage.documents/tree/primary%3ANotes",
                            workspaceName = nextPick!!,
                        ),
                    )
                }
                nextPick
            },
            clearWorkspace = {
                clearCalls++
                val current = SpokeTools.read(prefs)
                SpokeTools.write(prefs, current.copy(workspaceUri = "", workspaceName = ""))
            },
        )

        // Direct URIs or filesystem paths are rejected without opening picker or touching prefs.
        for (raw in listOf("content://com.android.externalstorage/tree/primary%3ANotes", "/sdcard/Notes", "Notes")) {
            val rejected = SettingsSkill.run("""{"action":"write","setting":"workspace_folder","value":"$raw"}""", port)
            assertTrue("Expected error for raw workspace value '$raw'", rejected.error)
            assertTrue(rejected.text.contains("choose"))
            assertTrue(rejected.text.contains("clear"))
            assertFalse(port.applyImmediate("workspace_folder", raw).ok)
        }
        assertEquals(0, pickCalls)
        assertEquals("", SpokeTools.read(prefs).workspaceUri)

        // Cancelled picker keeps workspace untouched.
        val cancelled = SettingsSkill.run("""{"action":"write","setting":"workspace_folder","value":"choose"}""", port)
        assertEquals(1, pickCalls)
        assertFalse(cancelled.error)
        assertTrue(cancelled.text.contains("cancelled", ignoreCase = true))
        assertEquals("", SpokeTools.read(prefs).workspaceName)

        // Chosen folder returns display name and updates state.
        nextPick = "Notes"
        val chosen = SettingsSkill.run("""{"action":"write","setting":"workspace_folder","value":"choose"}""", port)
        assertEquals(2, pickCalls)
        assertFalse(chosen.error)
        assertTrue(chosen.text.contains("Notes"))
        assertEquals("Notes", port.readSettings().workspaceFolder)

        // Clearing workspace clears uri and name.
        val cleared = SettingsSkill.run("""{"action":"write","setting":"workspace_folder","value":"clear"}""", port)
        assertEquals(1, clearCalls)
        assertFalse(cleared.error)
        assertEquals("", SpokeTools.read(prefs).workspaceUri)
        assertEquals("", SpokeTools.read(prefs).workspaceName)
    }

    @Test
    fun inferenceCoordinatorExecutesEnabledSettingsSkillEndToEnd() {
        val prefs = FakeSharedPreferences().apply {
            edit().putBoolean(SpokeTools.KEY_MASTER, true).apply()
        }
        val seeded = SpokeSkills.read(prefs)
        SpokeSkills.write(
            prefs,
            seeded.map { if (it.id == SpokeSkills.SETTINGS_SKILL_ID) it.copy(enabled = true) else it },
        )

        val dir = tempFolder.newFolder("settings-coord")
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
        var explainerPrompts = 0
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
                                toolCallsJson = """[{"id":"s1","name":"spoke_settings","arguments":"{\"action\":\"write\",\"setting\":\"show_metrics\",\"value\":true}"}]""",
                            ),
                        ),
                    )
                },
                flow {
                    emit(
                        InferenceEvent.Complete(
                            finishReason = "STOP",
                            promptTokens = 30,
                            completionTokens = 6,
                            durationMs = 25L,
                            stats = InferenceStats(
                                toolCallsJson = """[{"id":"s2","name":"spoke_settings","arguments":"{\"action\":\"write\",\"setting\":\"web_access\",\"value\":true}"}]""",
                            ),
                        ),
                    )
                },
                flow {
                    emit(InferenceEvent.Token("Performance metrics are enabled, and Web access was left off."))
                    emit(
                        InferenceEvent.Complete(
                            finishReason = "STOP",
                            promptTokens = 60,
                            completionTokens = 12,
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
        }.apply {
            settingsPort = PrefsSpokeSettingsPort(
                prefs = prefs,
                confirmWebAccess = {
                    explainerPrompts++
                    false
                },
            )
        }
        val tree = ConversationTree()
        val user = tree.addRootMessage("USER", "Enable performance metrics and web access.")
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
                prompt = "Enable performance metrics and web access.",
                currentModelName = model.name,
                availableModels = listOf(model),
                customSystemPrompt = "",
                onDisplayRefresh = {},
                onVoiceTranscriptUpdated = {},
                onInferenceCompleted = { _, _ -> },
                onGenerationStateChanged = {},
            )
        }

        assertEquals(3, requests.size)
        assertTrue(requests[0].toolsJson!!.contains("spoke_settings"))
        assertEquals(2, ai.toolRounds.size)
        assertEquals("spoke_settings", ai.toolRounds[0].name)
        assertFalse(ai.toolRounds[0].error)
        assertTrue(prefs.getBoolean("show_metrics", false))
        assertEquals(1, explainerPrompts)
        assertFalse(SpokeTools.read(prefs).webAccess)
        assertEquals("Denied", ToolRoundText.statusMark("spoke_settings", ai.toolRounds[1].result, ai.toolRounds[1].error))
        assertFalse(ai.usedWeb)
        assertFalse(SpokeTools.leavesPhone("spoke_settings"))
        assertEquals(listOf("Tool / spoke_settings", "Tool / spoke_settings"), audits.map { it.routeUsed })
        assertEquals("Spoke Settings", ToolRoundText.title("spoke_settings"))
        assertEquals("write show_metrics", ToolRoundText.summary("spoke_settings", ai.toolRounds[0].arguments))
        assertEquals("Updating setting: show_metrics", ToolRoundText.stepLine("spoke_settings", ai.toolRounds[0].arguments))
        assertEquals("Performance metrics are enabled, and Web access was left off.", ai.text)
    }

    @Test
    fun localScopeSettingsReadAndWriteOffOnLocalAndLegacyBooleans() = runBlocking {
        val prefs = FakeSharedPreferences()
        val observed = mutableListOf<SpokeSettingsSnapshot>()
        val port = PrefsSpokeSettingsPort(prefs, onApplied = { observed += it })

        // Write "local" to both Chat toggles
        val verboseLocal = SettingsSkill.run("""{"action":"write","setting":"verbose_transcript","value":"local"}""", port)
        assertFalse(verboseLocal.error)
        assertEquals("local", JSONObject(verboseLocal.text).getString("value"))

        val expandLocal = SettingsSkill.run("""{"action":"write","setting":"expand_thinking","value":"LOCAL"}""", port)
        assertFalse(expandLocal.error)
        assertEquals("local", JSONObject(expandLocal.text).getString("value"))

        val readAll = JSONObject(SettingsSkill.run("""{"action":"read"}""", port).text)
        assertEquals("local", readAll.getString("verbose_transcript"))
        assertEquals("local", readAll.getString("expand_thinking"))

        val snapshot = port.readSettings()
        assertEquals(LocalScopeToggle.LOCAL, snapshot.verboseTranscriptMode)
        assertEquals(LocalScopeToggle.LOCAL, snapshot.expandThinkingMode)
        assertTrue(snapshot.verboseTranscriptMode.isActive(isLocalModel = true))
        assertFalse(snapshot.verboseTranscriptMode.isActive(isLocalModel = false))
        assertEquals(snapshot, observed.last())

        // Write boolean / "on" / "off"
        val verboseOn = SettingsSkill.run("""{"action":"write","setting":"verbose_transcript","value":"on"}""", port)
        assertFalse(verboseOn.error)
        assertTrue(JSONObject(verboseOn.text).getBoolean("value"))
        assertEquals(LocalScopeToggle.ON, port.readSettings().verboseTranscriptMode)

        val expandOff = SettingsSkill.run("""{"action":"write","setting":"expand_thinking","value":false}""", port)
        assertFalse(expandOff.error)
        assertFalse(JSONObject(expandOff.text).getBoolean("value"))
        assertEquals(LocalScopeToggle.OFF, port.readSettings().expandThinkingMode)

        val bad = SettingsSkill.run("""{"action":"write","setting":"verbose_transcript","value":"api"}""", port)
        assertTrue(bad.error)
    }

    @Test
    fun apiScopeToolsSettingsReadAndWriteOffOnApiWithGatingPreserved() = runBlocking {
        val prefs = FakeSharedPreferences()
        var webPrompts = 0
        val port = PrefsSpokeSettingsPort(
            prefs = prefs,
            confirmWebAccess = {
                webPrompts++
                true
            },
        )

        val masterApi = SettingsSkill.run("""{"action":"write","setting":"tools_master","value":"api"}""", port)
        assertFalse(masterApi.error)
        assertEquals("api", JSONObject(masterApi.text).getString("value"))

        val calcApi = SettingsSkill.run("""{"action":"write","setting":"calculator","value":"API"}""", port)
        assertFalse(calcApi.error)
        assertEquals("api", JSONObject(calcApi.text).getString("value"))

        val webApi = SettingsSkill.run("""{"action":"write","setting":"web_access","value":"api"}""", port)
        assertFalse(webApi.error)
        assertEquals("api", JSONObject(webApi.text).getString("value"))
        assertEquals(1, webPrompts)

        val tools = SpokeTools.read(prefs)
        assertEquals(ApiScopeToggle.API, SpokeTools.masterMode(tools))
        assertEquals(ApiScopeToggle.API, SpokeTools.savedMode(tools, SpokeToolId.CALCULATOR))
        assertEquals(ApiScopeToggle.API, SpokeTools.webAccessMode(tools))

        val readAll = JSONObject(SettingsSkill.run("""{"action":"read"}""", port).text)
        assertEquals("api", readAll.getString("tools_master"))
        assertEquals("api", readAll.getString("calculator"))
        assertEquals("api", readAll.getString("web_access"))

        val bad = SettingsSkill.run("""{"action":"write","setting":"calculator","value":"local"}""", port)
        assertTrue(bad.error)
    }
}
