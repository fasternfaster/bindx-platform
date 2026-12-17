package org.bindx.chat.tools

import android.content.SharedPreferences
import java.util.Locale
import kotlin.coroutines.coroutineContext
import kotlin.math.floor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive
import org.bindx.chat.data.CompactionSplit
import org.bindx.chat.viewmodel.coordinators.PromptCoordinator
import org.json.JSONObject

/** Snapshot of every Display, Chat, and Tools setting exposed on ChatSettingsSheet. */
internal data class SpokeSettingsSnapshot(
    val showMetrics: Boolean = false,
    val backgroundAnimations: Boolean = true,
    val compactCodeBlocks: Boolean = true,
    val warnCloudSpeechFallback: Boolean = true,
    val autoCompress: Boolean = true,
    val compactionPrompt: String = "",
    val preservedSteps: Int = 0,
    val visionLocalTokenBudget: Int = 0,
    val visionCloudMaxEdge: Int = 2048,
    val includeTime: Boolean = true,
    val verboseTranscript: Boolean = false,
    val expandThinking: Boolean = false,
    val verboseTranscriptMode: LocalScopeToggle = LocalScopeToggle.fromBoolean(verboseTranscript),
    val expandThinkingMode: LocalScopeToggle = LocalScopeToggle.fromBoolean(expandThinking),
    val systemPrompt: String = "",
    val toolsMaster: Boolean = false,
    val maxToolRounds: Int = SpokeTools.DEFAULT_MAX_ROUNDS,
    val clock: Boolean = true,
    val calculator: Boolean = true,
    val searchChat: Boolean = true,
    val remember: Boolean = false,
    val recallAll: Boolean = false,
    val recallItem: Boolean = false,
    val forget: Boolean = false,
    val askUser: Boolean = false,
    val documents: Boolean = false,
    val canvas: Boolean = false,
    val readClipboard: Boolean = false,
    val writeClipboard: Boolean = false,
    val location: Boolean = false,
    val generateImage: Boolean = false,
    val askPicture: Boolean = false,
    val codeAccess: Boolean = false,
    val runJavascript: Boolean = false,
    val runPython: Boolean = false,
    val workspaceAccess: Boolean = false,
    val workspaceFolder: String = "",
    val listFolder: Boolean = false,
    val readFile: Boolean = false,
    val searchFiles: Boolean = false,
    val writeFile: Boolean = false,
    val editFile: Boolean = false,
    val webAccess: Boolean = false,
    val webSearch: Boolean = false,
    val openPage: Boolean = false,
    val webRequest: Boolean = false,
    val apiOnlyToolKeys: Set<String> = emptySet(),
) {
    /** Resolves the three-state mode (`OFF`/`ON`/`API`) for one tool or gate preference key. */
    fun toolMode(prefKey: String, enabled: Boolean): ApiScopeToggle = when {
        !enabled -> ApiScopeToggle.OFF
        prefKey in apiOnlyToolKeys -> ApiScopeToggle.API
        else -> ApiScopeToggle.ON
    }

    /** Serializes all allowlisted Spoke Chat settings as a JSON object. */
    fun toJson(): JSONObject = SettingsSkill.snapshotToJson(this)

    /** Returns the snapshot value for one allowlisted setting key, or null when out of scope. */
    fun valueFor(setting: String): Any? = SettingsSkill.valueInSnapshot(this, setting)
}

/** Result of applying an immediate setting write through [SpokeSettingsPort]. */
internal data class SettingsWriteOutcome(
    val ok: Boolean,
    val message: String,
)

/** Port bridging [SettingsSkill] to Spoke Chat preferences and UI confirmation flows. */
internal interface SpokeSettingsPort {
    fun readSettings(): SpokeSettingsSnapshot

    fun applyImmediate(setting: String, value: Any?): SettingsWriteOutcome

    suspend fun confirmWebAccessExplainer(): Boolean

    suspend fun requestLocationPermission(): Boolean

    suspend fun pickWorkspaceFolder(): String?

    fun clearWorkspaceFolder()
}

/**
 * Default [SpokeSettingsPort] backed directly by `spoke_chat_prefs` and optional UI hooks.
 * Both JVM unit tests and [org.bindx.chat.viewmodel.ChatViewModel] share this implementation.
 */
internal class PrefsSpokeSettingsPort(
    private val prefs: SharedPreferences,
    private val onApplied: (SpokeSettingsSnapshot) -> Unit = {},
    private val confirmWebAccess: suspend () -> Boolean = { false },
    private val requestLocation: suspend () -> Boolean = { false },
    private val pickWorkspace: suspend () -> String? = { null },
    private val clearWorkspace: (() -> Unit)? = null,
) : SpokeSettingsPort {
    override fun readSettings(): SpokeSettingsSnapshot = SettingsSkill.readFromPrefs(prefs)

    override fun applyImmediate(setting: String, value: Any?): SettingsWriteOutcome {
        val result = SettingsSkill.applyToPrefs(prefs, setting, value)
        if (result.outcome.ok && result.snapshot != null) {
            onApplied(result.snapshot)
        }
        return result.outcome
    }

    override suspend fun confirmWebAccessExplainer(): Boolean = confirmWebAccess()

    override suspend fun requestLocationPermission(): Boolean = requestLocation()

    override suspend fun pickWorkspaceFolder(): String? = pickWorkspace()

    override fun clearWorkspaceFolder() {
        val customClear = clearWorkspace
        if (customClear != null) {
            customClear()
            return
        }
        val current = SpokeTools.read(prefs)
        SpokeTools.write(prefs, current.copy(workspaceUri = "", workspaceName = ""))
        onApplied(SettingsSkill.readFromPrefs(prefs))
    }
}

/**
 * Executor and single allowlist source of truth for the `spoke_settings` skill (`SPOKE-16.2`).
 * Reads and writes only the Spoke Chat preferences shown on `ChatSettingsSheet`, enforcing
 * confirmation dialogs and system permission/SAF pickers on gated capabilities.
 */
internal object SettingsSkill {
    private const val PREF_SHOW_METRICS = "show_metrics"
    private const val PREF_BACKGROUND_ANIMATIONS = "background_animations"
    private const val PREF_COMPACT_CODE_BLOCKS = "compact_code_blocks"
    private const val PREF_PRIVACY_AUDIO_CLOUD_ACCEPTED = "privacy_audio_cloud_accepted"
    private const val PREF_AUTO_COMPRESS = "auto_compress"
    private const val PREF_COMPACTION_PROMPT = "compaction_prompt"
    private const val PREF_PRESERVED_STEPS = "preserved_steps"
    private const val PREF_VISION_LOCAL_TOKEN_BUDGET = "vision_local_token_budget"
    private const val PREF_VISION_CLOUD_MAX_EDGE = "vision_cloud_max_edge"
    private const val PREF_VERBOSE_TRANSCRIPT = "transcript_verbose"
    private const val PREF_EXPAND_THINKING = "thinking_expanded"
    private const val PREF_SYSTEM_PROMPT = "system_prompt"

    const val SETTING_COMPACTION_PROMPT = "compaction_prompt"
    const val SETTING_PRESERVED_STEPS = "preserved_steps"
    const val SETTING_MAX_TOOL_ROUNDS = "max_tool_rounds"
    const val SETTING_WEB_ACCESS = "web_access"
    const val SETTING_LOCATION = "location"
    const val SETTING_WORKSPACE_FOLDER = "workspace_folder"

    private enum class ValueKind {
        BOOLEAN,
        LOCAL_SCOPE,
        API_SCOPE,
        INT,
        STRING,
        WORKSPACE,
    }

    private class SettingDescriptor(
        val key: String,
        val kind: ValueKind,
        val clamp: (Int) -> Int = { it },
        val readValue: (SpokeSettingsSnapshot) -> Any,
        val writePrefs: (SharedPreferences, Any) -> String,
    )

    internal data class ApplyResult(
        val outcome: SettingsWriteOutcome,
        val snapshot: SpokeSettingsSnapshot? = null,
    )

    private fun boolPrefDescriptor(
        key: String,
        prefKey: String,
        readValue: (SpokeSettingsSnapshot) -> Boolean,
    ): SettingDescriptor = SettingDescriptor(
        key = key,
        kind = ValueKind.BOOLEAN,
        readValue = readValue,
        writePrefs = { prefs, value ->
            val enabled = value as Boolean
            prefs.edit().putBoolean(prefKey, enabled).apply()
            "Set $key to $enabled."
        },
    )

    private fun localScopePrefDescriptor(
        key: String,
        prefKey: String,
        readMode: (SpokeSettingsSnapshot) -> LocalScopeToggle,
    ): SettingDescriptor = SettingDescriptor(
        key = key,
        kind = ValueKind.LOCAL_SCOPE,
        readValue = { readMode(it).toSettingsJsonValue() },
        writePrefs = { prefs, value ->
            val mode = value as LocalScopeToggle
            EndpointTogglePrefs.writeLocalScope(prefs.edit(), prefKey, mode).apply()
            "Set $key to ${mode.wireValue}."
        },
    )

    private fun stringPrefDescriptor(
        key: String,
        prefKey: String,
        readValue: (SpokeSettingsSnapshot) -> String,
    ): SettingDescriptor = SettingDescriptor(
        key = key,
        kind = ValueKind.STRING,
        readValue = readValue,
        writePrefs = { prefs, value ->
            val text = value as String
            prefs.edit().putString(prefKey, text).apply()
            "Updated $key."
        },
    )

    private fun toolSwitchDescriptor(
        key: String,
        toolId: SpokeToolId,
        readValue: (SpokeSettingsSnapshot) -> Boolean,
    ): SettingDescriptor = SettingDescriptor(
        key = key,
        kind = ValueKind.API_SCOPE,
        readValue = { it.toolMode(SpokeTools.prefKey(toolId), readValue(it)).toSettingsJsonValue() },
        writePrefs = { prefs, value ->
            val mode = value as ApiScopeToggle
            val current = SpokeTools.read(prefs)
            SpokeTools.write(prefs, SpokeTools.withMode(current, toolId, mode))
            "Set $key to ${mode.wireValue}."
        },
    )

    private fun toolsScopeDescriptor(
        key: String,
        prefKey: String,
        readValue: (SpokeSettingsSnapshot) -> Boolean,
        update: (SpokeToolSettings, ApiScopeToggle) -> SpokeToolSettings,
    ): SettingDescriptor = SettingDescriptor(
        key = key,
        kind = ValueKind.API_SCOPE,
        readValue = { it.toolMode(prefKey, readValue(it)).toSettingsJsonValue() },
        writePrefs = { prefs, value ->
            val mode = value as ApiScopeToggle
            SpokeTools.write(prefs, update(SpokeTools.read(prefs), mode))
            "Set $key to ${mode.wireValue}."
        },
    )

    private val DESCRIPTORS: List<SettingDescriptor> = listOf(
        // Display
        boolPrefDescriptor("show_metrics", PREF_SHOW_METRICS) { it.showMetrics },
        boolPrefDescriptor("background_animations", PREF_BACKGROUND_ANIMATIONS) { it.backgroundAnimations },
        boolPrefDescriptor("compact_code_blocks", PREF_COMPACT_CODE_BLOCKS) { it.compactCodeBlocks },
        SettingDescriptor(
            key = "warn_cloud_speech_fallback",
            kind = ValueKind.BOOLEAN,
            readValue = { it.warnCloudSpeechFallback },
            writePrefs = { prefs, value ->
                val warn = value as Boolean
                prefs.edit().putBoolean(PREF_PRIVACY_AUDIO_CLOUD_ACCEPTED, !warn).apply()
                "Set warn_cloud_speech_fallback to $warn."
            },
        ),
        // Chat
        boolPrefDescriptor("auto_compress", PREF_AUTO_COMPRESS) { it.autoCompress },
        stringPrefDescriptor(SETTING_COMPACTION_PROMPT, PREF_COMPACTION_PROMPT) { it.compactionPrompt },
        SettingDescriptor(
            key = SETTING_PRESERVED_STEPS,
            kind = ValueKind.INT,
            clamp = { CompactionSplit.clampPreserved(it) },
            readValue = { it.preservedSteps },
            writePrefs = { prefs, value ->
                val clamped = CompactionSplit.clampPreserved(value as Int)
                prefs.edit().putInt(PREF_PRESERVED_STEPS, clamped).apply()
                "Set preserved_steps to $clamped."
            },
        ),
        boolPrefDescriptor("include_time", PromptCoordinator.INCLUDE_TIME) { it.includeTime },
        SettingDescriptor(
            key = "vision_local_token_budget",
            kind = ValueKind.INT,
            clamp = { it.coerceIn(0, 1024) },
            readValue = { it.visionLocalTokenBudget },
            writePrefs = { prefs, value ->
                val clamped = (value as Int).coerceIn(0, 1024)
                prefs.edit().putInt(PREF_VISION_LOCAL_TOKEN_BUDGET, clamped).apply()
                if (clamped == 0) "Set vision_local_token_budget to BindX default (0)." else "Set vision_local_token_budget to $clamped."
            },
        ),
        SettingDescriptor(
            key = "vision_cloud_max_edge",
            kind = ValueKind.INT,
            clamp = { it.coerceIn(512, 4096) },
            readValue = { it.visionCloudMaxEdge },
            writePrefs = { prefs, value ->
                val clamped = (value as Int).coerceIn(512, 4096)
                prefs.edit().putInt(PREF_VISION_CLOUD_MAX_EDGE, clamped).apply()
                "Set vision_cloud_max_edge to ${clamped}px."
            },
        ),
        localScopePrefDescriptor("verbose_transcript", PREF_VERBOSE_TRANSCRIPT) { it.verboseTranscriptMode },
        localScopePrefDescriptor("expand_thinking", PREF_EXPAND_THINKING) { it.expandThinkingMode },
        stringPrefDescriptor("system_prompt", PREF_SYSTEM_PROMPT) { it.systemPrompt },
        // Tools
        toolsScopeDescriptor("tools_master", SpokeTools.KEY_MASTER, { it.toolsMaster }) { s, mode ->
            SpokeTools.withMasterMode(s, mode)
        },
        SettingDescriptor(
            key = SETTING_MAX_TOOL_ROUNDS,
            kind = ValueKind.INT,
            clamp = { SpokeTools.clampRounds(it) },
            readValue = { it.maxToolRounds },
            writePrefs = { prefs, value ->
                val clamped = SpokeTools.clampRounds(value as Int)
                SpokeTools.write(prefs, SpokeTools.read(prefs).copy(maxRounds = clamped))
                if (clamped == SpokeTools.UNLIMITED_ROUNDS) {
                    "Set max_tool_rounds to unlimited (0)."
                } else {
                    "Set max_tool_rounds to $clamped."
                }
            },
        ),
        toolSwitchDescriptor("clock", SpokeToolId.CLOCK) { it.clock },
        toolSwitchDescriptor("calculator", SpokeToolId.CALCULATOR) { it.calculator },
        toolSwitchDescriptor("search_chat", SpokeToolId.SEARCH_CHAT) { it.searchChat },
        toolSwitchDescriptor("remember", SpokeToolId.REMEMBER) { it.remember },
        toolSwitchDescriptor("recall_all", SpokeToolId.RECALL_ALL) { it.recallAll },
        toolSwitchDescriptor("recall_item", SpokeToolId.RECALL_ITEM) { it.recallItem },
        toolSwitchDescriptor("forget", SpokeToolId.FORGET) { it.forget },
        toolSwitchDescriptor("ask_user", SpokeToolId.ASK_USER) { it.askUser },
        toolsScopeDescriptor("documents", SpokeTools.KEY_DOCUMENTS, { it.documents }) { s, mode ->
            SpokeTools.withDocumentsMode(s, mode)
        },
        toolsScopeDescriptor("canvas", SpokeTools.KEY_CANVAS, { it.canvas }) { s, mode ->
            SpokeTools.withCanvasMode(s, mode)
        },
        toolSwitchDescriptor("read_clipboard", SpokeToolId.READ_CLIPBOARD) { it.readClipboard },
        toolSwitchDescriptor("write_clipboard", SpokeToolId.WRITE_CLIPBOARD) { it.writeClipboard },
        toolSwitchDescriptor(SETTING_LOCATION, SpokeToolId.GET_LOCATION) { it.location },
        toolSwitchDescriptor("generate_image", SpokeToolId.GENERATE_IMAGE) { it.generateImage },
        toolSwitchDescriptor("ask_picture", SpokeToolId.ASK_PICTURE) { it.askPicture },
        toolsScopeDescriptor("code_access", SpokeTools.KEY_CODE_ACCESS, { it.codeAccess }) { s, mode ->
            SpokeTools.withCodeAccessMode(s, mode)
        },
        toolSwitchDescriptor("run_javascript", SpokeToolId.RUN_JAVASCRIPT) { it.runJavascript },
        toolSwitchDescriptor("run_python", SpokeToolId.RUN_PYTHON) { it.runPython },
        toolsScopeDescriptor("workspace_access", SpokeTools.KEY_WORKSPACE_ACCESS, { it.workspaceAccess }) { s, mode ->
            SpokeTools.withWorkspaceAccessMode(s, mode)
        },
        SettingDescriptor(
            key = SETTING_WORKSPACE_FOLDER,
            kind = ValueKind.WORKSPACE,
            readValue = { it.workspaceFolder },
            writePrefs = { _, _ -> error("Workspace folder requires picker or clear.") },
        ),
        toolSwitchDescriptor("list_folder", SpokeToolId.LIST_FOLDER) { it.listFolder },
        toolSwitchDescriptor("read_file", SpokeToolId.READ_FILE) { it.readFile },
        toolSwitchDescriptor("search_files", SpokeToolId.SEARCH_FILES) { it.searchFiles },
        toolSwitchDescriptor("write_file", SpokeToolId.WRITE_FILE) { it.writeFile },
        toolSwitchDescriptor("edit_file", SpokeToolId.EDIT_FILE) { it.editFile },
        toolsScopeDescriptor(SETTING_WEB_ACCESS, SpokeTools.KEY_WEB_ACCESS, { it.webAccess }) { s, mode ->
            SpokeTools.withWebAccessMode(s, mode).copy(
                webAccessExplained = s.webAccessExplained || mode.isEnabled(),
            )
        },
        toolSwitchDescriptor("web_search", SpokeToolId.WEB_SEARCH) { it.webSearch },
        toolSwitchDescriptor("open_page", SpokeToolId.OPEN_PAGE) { it.openPage },
        toolSwitchDescriptor("web_request", SpokeToolId.WEB_REQUEST) { it.webRequest },
    )

    private val DESCRIPTOR_BY_KEY: Map<String, SettingDescriptor> = DESCRIPTORS.associateBy { it.key }

    /** All setting keys exposed to the Settings skill. */
    val ALLOWED_KEYS: Set<String> = DESCRIPTOR_BY_KEY.keys

    /** Reads the full settings snapshot from [prefs]. */
    fun readFromPrefs(prefs: SharedPreferences): SpokeSettingsSnapshot {
        val tools = SpokeTools.read(prefs)
        val verboseMode = EndpointTogglePrefs.readLocalScope(prefs, PREF_VERBOSE_TRANSCRIPT, false)
        val expandMode = EndpointTogglePrefs.readLocalScope(prefs, PREF_EXPAND_THINKING, false)
        return SpokeSettingsSnapshot(
            showMetrics = prefs.getBoolean(PREF_SHOW_METRICS, false),
            backgroundAnimations = prefs.getBoolean(PREF_BACKGROUND_ANIMATIONS, true),
            compactCodeBlocks = prefs.getBoolean(PREF_COMPACT_CODE_BLOCKS, true),
            warnCloudSpeechFallback = !prefs.getBoolean(PREF_PRIVACY_AUDIO_CLOUD_ACCEPTED, false),
            autoCompress = prefs.getBoolean(PREF_AUTO_COMPRESS, true),
            compactionPrompt = prefs.getString(PREF_COMPACTION_PROMPT, "").orEmpty(),
            preservedSteps = CompactionSplit.clampPreserved(prefs.getInt(PREF_PRESERVED_STEPS, 0)),
            visionLocalTokenBudget = prefs.getInt(PREF_VISION_LOCAL_TOKEN_BUDGET, 0).coerceIn(0, 1024),
            visionCloudMaxEdge = prefs.getInt(PREF_VISION_CLOUD_MAX_EDGE, 2048).coerceIn(512, 4096),
            includeTime = PromptCoordinator.includeTime(prefs),
            verboseTranscript = verboseMode.isEnabled(),
            expandThinking = expandMode.isEnabled(),
            verboseTranscriptMode = verboseMode,
            expandThinkingMode = expandMode,
            systemPrompt = prefs.getString(PREF_SYSTEM_PROMPT, "").orEmpty(),
            toolsMaster = tools.master,
            maxToolRounds = tools.maxRounds,
            clock = tools.clock,
            calculator = tools.calculator,
            searchChat = tools.searchChat,
            remember = tools.remember,
            recallAll = tools.recallAll,
            recallItem = tools.recallItem,
            forget = tools.forget,
            askUser = tools.askUser,
            documents = tools.documents,
            canvas = tools.canvas,
            readClipboard = tools.readClipboard,
            writeClipboard = tools.writeClipboard,
            location = tools.location,
            generateImage = tools.generateImage,
            askPicture = tools.askPicture,
            codeAccess = tools.codeAccess,
            runJavascript = tools.runJavascript,
            runPython = tools.runPython,
            workspaceAccess = tools.workspaceAccess,
            workspaceFolder = workspaceLabel(tools),
            listFolder = tools.listFolder,
            readFile = tools.readFile,
            searchFiles = tools.searchFiles,
            writeFile = tools.writeFile,
            editFile = tools.editFile,
            webAccess = tools.webAccess,
            webSearch = tools.webSearch,
            openPage = tools.openPage,
            webRequest = tools.webRequest,
            apiOnlyToolKeys = tools.apiOnlyKeys,
        )
    }

    /** Applies an immediate (non-interactive) write directly to [prefs] if [setting] is allowlisted. */
    fun applyToPrefs(
        prefs: SharedPreferences,
        setting: String,
        value: Any?,
    ): ApplyResult {
        val trimmed = setting.trim()
        val descriptor = descriptorFor(trimmed)
            ?: return ApplyResult(SettingsWriteOutcome(ok = false, message = restrictedMessage(trimmed)))
        if (descriptor.kind == ValueKind.WORKSPACE) {
            return ApplyResult(
                SettingsWriteOutcome(
                    ok = false,
                    message = "Workspace folder can only be granted through the system folder picker ('choose') or cleared ('clear').",
                ),
            )
        }
        val parsed = parseValue(descriptor, value)
            ?: return ApplyResult(
                SettingsWriteOutcome(
                    ok = false,
                    message = invalidValueMessage(descriptor.key, descriptor.kind),
                ),
            )
        val message = descriptor.writePrefs(prefs, parsed)
        return ApplyResult(
            outcome = SettingsWriteOutcome(ok = true, message = message),
            snapshot = readFromPrefs(prefs),
        )
    }

    internal fun snapshotToJson(snapshot: SpokeSettingsSnapshot): JSONObject {
        val json = JSONObject()
        for (descriptor in DESCRIPTORS) {
            json.put(descriptor.key, descriptor.readValue(snapshot))
        }
        return json
    }

    internal fun valueInSnapshot(snapshot: SpokeSettingsSnapshot, setting: String): Any? {
        val descriptor = descriptorFor(setting) ?: return null
        return descriptor.readValue(snapshot)
    }

    /**
     * Executes one `spoke_settings` skill tool call (`read` or `write`), preserving confirmation
     * gates on `web_access`, `location`, and `workspace_folder`.
     */
    suspend fun run(
        arguments: String,
        port: SpokeSettingsPort,
        contextTokens: Int = 0,
    ): ToolRun {
        val obj = parseJsonObject(arguments)
            ?: return errorRun("Expected a JSON object with 'action' ('read' or 'write').")
        val action = (obj.opt("action") as? String)?.trim()?.lowercase(Locale.US).orEmpty()
        return when (action) {
            "read" -> runRead(obj, port, contextTokens)
            "write" -> runWrite(obj, port)
            else -> errorRun("Invalid or missing 'action'. Expected 'read' or 'write'.")
        }
    }

    private fun runRead(
        obj: JSONObject,
        port: SpokeSettingsPort,
        contextTokens: Int,
    ): ToolRun {
        val hasSetting = obj.has("setting") && !obj.isNull("setting")
        val rawSetting = if (hasSetting) (obj.opt("setting") as? String) else null
        if (hasSetting && rawSetting == null) {
            return errorRun("Invalid 'setting' parameter. Expected a setting key string.")
        }
        val trimmed = rawSetting?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            val snapshot = port.readSettings()
            val json = snapshot.toJson()
            if (snapshot.compactionPrompt.isBlank()) {
                json.put("effective_compaction_prompt", CompactionSplit.DEFAULT_PROMPT)
            }
            val clipped = ResultCaps.forWindow(contextTokens).clip(json.toString())
            return ToolRun(text = clipped, error = false)
        }
        val descriptor = descriptorFor(trimmed) ?: return errorRun(restrictedMessage(trimmed))
        val snapshot = port.readSettings()
        val json = JSONObject()
            .put("setting", descriptor.key)
            .put("value", descriptor.readValue(snapshot))
        if (descriptor.key == SETTING_COMPACTION_PROMPT && snapshot.compactionPrompt.isBlank()) {
            json.put("effective_default", CompactionSplit.DEFAULT_PROMPT)
        }
        val clipped = ResultCaps.forWindow(contextTokens).clip(json.toString())
        return ToolRun(text = clipped, error = false)
    }

    private suspend fun runWrite(
        obj: JSONObject,
        port: SpokeSettingsPort,
    ): ToolRun {
        val rawSetting = (obj.opt("setting") as? String)?.trim().orEmpty()
        if (rawSetting.isEmpty()) {
            return errorRun("Missing 'setting' for write.")
        }
        val descriptor = descriptorFor(rawSetting) ?: return errorRun(restrictedMessage(rawSetting))
        if (!obj.has("value") || obj.isNull("value")) {
            return errorRun("Missing 'value' for '${descriptor.key}'.")
        }
        val rawValue = obj.get("value")
        val parsed = parseValue(descriptor, rawValue)
            ?: return errorRun(invalidValueMessage(descriptor.key, descriptor.kind))

        return when (descriptor.key) {
            SETTING_WORKSPACE_FOLDER -> handleWorkspaceWrite(parsed as String, port)
            SETTING_WEB_ACCESS -> handleGatedApiScopeWrite(
                key = SETTING_WEB_ACCESS,
                target = parsed as ApiScopeToggle,
                port = port,
                confirm = { port.confirmWebAccessExplainer() },
                declinedMessage = "The user declined Web access. Web access remains off.",
            )
            SETTING_LOCATION -> handleGatedApiScopeWrite(
                key = SETTING_LOCATION,
                target = parsed as ApiScopeToggle,
                port = port,
                confirm = { port.requestLocationPermission() },
                declinedMessage = "Location permission was not granted. Location remains off.",
            )
            else -> commitImmediate(descriptor.key, parsed, port)
        }
    }

    private suspend fun handleWorkspaceWrite(
        rawAction: String,
        port: SpokeSettingsPort,
    ): ToolRun {
        val command = rawAction.trim()
        if (command.isEmpty() || command.equals("clear", ignoreCase = true)) {
            port.clearWorkspaceFolder()
            return okWriteResult(SETTING_WORKSPACE_FOLDER, "", "Workspace folder cleared.")
        }
        if (command.equals("choose", ignoreCase = true)) {
            if (!coroutineContext.isActive) throw CancellationException()
            val chosen = port.pickWorkspaceFolder()
            if (!coroutineContext.isActive) throw CancellationException()
            if (chosen == null) {
                return ToolRun(
                    text = JSONObject()
                        .put("status", "cancelled")
                        .put("setting", SETTING_WORKSPACE_FOLDER)
                        .put("message", "Folder selection was cancelled. Workspace folder was not changed.")
                        .toString(),
                    error = false,
                )
            }
            return okWriteResult(SETTING_WORKSPACE_FOLDER, chosen, "Workspace folder set to '$chosen'.")
        }
        return errorRun(
            "Workspace folder can only be granted through the system folder picker ('choose') or cleared ('clear').",
        )
    }

    private suspend fun handleGatedApiScopeWrite(
        key: String,
        target: ApiScopeToggle,
        port: SpokeSettingsPort,
        confirm: suspend () -> Boolean,
        declinedMessage: String,
    ): ToolRun {
        if (!target.isEnabled()) {
            return commitImmediate(key, ApiScopeToggle.OFF, port)
        }
        if (!coroutineContext.isActive) throw CancellationException()
        val allowed = confirm()
        if (!coroutineContext.isActive) throw CancellationException()
        if (!allowed) {
            return ToolRun(
                text = JSONObject()
                    .put("status", "denied_by_user")
                    .put("setting", key)
                    .put("message", declinedMessage)
                    .toString(),
                error = false,
            )
        }
        return commitImmediate(key, target, port)
    }

    private fun commitImmediate(
        key: String,
        value: Any,
        port: SpokeSettingsPort,
    ): ToolRun {
        val outcome = port.applyImmediate(key, value)
        if (!outcome.ok) return errorRun(outcome.message)
        return okWriteResult(key, value, outcome.message)
    }

    private fun okWriteResult(
        key: String,
        value: Any,
        message: String,
    ): ToolRun {
        val jsonValue = when (value) {
            is LocalScopeToggle -> value.toSettingsJsonValue()
            is ApiScopeToggle -> value.toSettingsJsonValue()
            else -> value
        }
        return ToolRun(
            text = JSONObject()
                .put("ok", true)
                .put("setting", key)
                .put("value", jsonValue)
                .put("message", message)
                .toString(),
            error = false,
        )
    }

    private fun descriptorFor(setting: String): SettingDescriptor? =
        DESCRIPTOR_BY_KEY[setting.trim().lowercase(Locale.US)]

    private fun parseJsonObject(arguments: String): JSONObject? {
        val trimmed = arguments.trim()
        if (!trimmed.startsWith("{")) return null
        return runCatching { JSONObject(trimmed) }.getOrNull()
    }

    private fun parseValue(descriptor: SettingDescriptor, raw: Any?): Any? = when (descriptor.kind) {
        ValueKind.BOOLEAN -> parseBoolean(raw)
        ValueKind.LOCAL_SCOPE -> LocalScopeToggle.parse(raw)
        ValueKind.API_SCOPE -> ApiScopeToggle.parse(raw)
        ValueKind.INT -> parseInt(raw)?.let(descriptor.clamp)
        ValueKind.STRING, ValueKind.WORKSPACE -> raw as? String
    }

    private fun parseBoolean(raw: Any?): Boolean? = when (raw) {
        is Boolean -> raw
        is String -> when (raw.trim().lowercase(Locale.US)) {
            "true" -> true
            "false" -> false
            else -> null
        }
        else -> null
    }

    private fun parseInt(raw: Any?): Int? {
        val parsedLong: Long? = when (raw) {
            is Int -> raw.toLong()
            is Long -> raw
            is Number -> {
                val d = raw.toDouble()
                if (!d.isFinite() || d != floor(d) || d < Long.MIN_VALUE.toDouble() || d > Long.MAX_VALUE.toDouble()) {
                    null
                } else {
                    d.toLong()
                }
            }
            is String -> raw.trim().toLongOrNull()
            else -> null
        }
        return parsedLong?.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())?.toInt()
    }

    private fun workspaceLabel(tools: SpokeToolSettings): String {
        if (tools.workspaceUri.isBlank()) return ""
        if (tools.workspaceName.isNotBlank()) return tools.workspaceName
        val decoded = SafWorkspace.folderPath(tools.workspaceUri)
        return if (decoded.startsWith("content://")) "Selected folder" else decoded
    }

    private fun restrictedMessage(key: String): String =
        "Unknown or restricted setting '$key'. Only Spoke Chat settings on the Settings sheet can be read or changed."

    private fun invalidValueMessage(key: String, kind: ValueKind): String = when (kind) {
        ValueKind.BOOLEAN -> "Invalid boolean value for '$key'. Expected true or false."
        ValueKind.LOCAL_SCOPE -> "Invalid value for '$key'. Expected true, false, 'on', 'off', or 'local'."
        ValueKind.API_SCOPE -> "Invalid value for '$key'. Expected true, false, 'on', 'off', or 'api'."
        ValueKind.INT -> "Invalid integer value for '$key'. Expected an integer."
        ValueKind.STRING, ValueKind.WORKSPACE -> "Invalid string value for '$key'. Expected a string."
    }

    private fun errorRun(message: String): ToolRun = ToolRun(text = message, error = true).forModel()
}
