package org.bindx.chat.tools

import java.time.ZonedDateTime
import org.bindx.chat.ui.components.ModelOption
import org.json.JSONArray
import org.json.JSONObject

internal data class ParsedToolCall(
    val id: String,
    val name: String,
    val arguments: String,
    val thoughtSignature: String = "",
)

internal sealed class ToolLoopDecision {
    data object Answer : ToolLoopDecision()
    data class Run(val calls: List<ParsedToolCall>) : ToolLoopDecision() {
        val call: ParsedToolCall get() = calls.first()
    }
    data object Cap : ToolLoopDecision()
}

internal data class ToolRun(
    val text: String,
    val error: Boolean,
    val imageUri: String = "",
    val imageUris: List<String> = emptyList(),
    val attachImageToModel: Boolean = false,
    val memoryUndo: String = "",
    val debugImageUri: String = "",
    val challengeUrl: String = "",
    val challengeReason: String = "",
) {
    fun effectiveImageUris(): List<String> =
        imageUris.ifEmpty { listOfNotNull(imageUri.takeIf { it.isNotBlank() }) }
    /**
     * The string the model reads. A failure starts with "Error:" so the next round can recover.
     * The edit recovery sentences and the approval control strings stay exact.
     */
    fun forModel(): ToolRun {
        if (!error) return this
        if (text.startsWith("Error:") || text.startsWith("old_string ") || text.startsWith("status:")) return this
        if (text.startsWith("{")) return this
        if (text == WorkspaceTools.NEEDS_CONFIRM || text == AskUser.NEEDS_ANSWER) return this
        return copy(text = "Error: $text")
    }
}

internal sealed class ParsedInt {
    data object Absent : ParsedInt()
    data object Bad : ParsedInt()
    data class Ok(val value: Int) : ParsedInt()
}

/** What a tool may read on this turn. Clock and Calculator use [now] only. */
internal data class ToolTurnContext(
    val now: ZonedDateTime = ZonedDateTime.now(),
    val turns: List<ChatSearch.Turn> = emptyList(),
    val facts: RememberedFacts? = null,
    val web: WebHop = HttpWebHop,
    val webFallback: WebHop? = null,
    val cancelled: () -> Boolean = { false },
    val workspace: WorkspaceEntry? = null,
    val sandbox: CodeSandbox = CodeEngines,
    val contextTokens: Int = 0,
    val documents: ChatDocuments? = null,
    val pages: PageCache? = null,
    val chatId: String = "",
    val clipboard: ClipboardPort = ClipboardPort.NONE,
    val location: LocationPort = LocationPort.NONE,
    val pageViewer: PageViewer? = null,
    val visionZoom: VisionZoomSession? = null,
    val webSearchConfig: WebSearchConfig = WebSearchConfig(),
    val webSearchCache: WebSearchCache? = null,
    val allChats: AllChatsSource? = null,
    val phoneData: PhoneDataProviders? = null,
    val canvas: CanvasSession? = null,
    val canvasSmokeCheck: CanvasSmokeChecker? = null,
    val activeMessageId: String = "",
)

/**
 * [roundsAlreadyRun] is how many calls this turn already executed.
 * A call before the cap runs. A call once the cap is reached does not.
 * The generation after the last call is the answer, and it is not offered tools.
 */
internal object ToolLoop {
    const val ANSWER_ONLY_LINE =
        "You cannot call any more tools. Answer the question from the results you already have."

    const val CAP_NOTICE = "The tool limit was reached."

    /** Visible answer when the pass after the cap produced none. */
    fun cappedAnswer(rounds: List<ToolRound>): String {
        val result = rounds.lastOrNull()?.result?.trim().orEmpty()
        if (result.isEmpty()) return CAP_NOTICE
        return "$CAP_NOTICE\n\n$result"
    }

    fun decide(toolCallsJson: String, roundsAlreadyRun: Int, maxRounds: Int): ToolLoopDecision {
        val calls = allCalls(toolCallsJson)
        if (calls.isEmpty()) return ToolLoopDecision.Answer
        if (maxRounds > SpokeTools.UNLIMITED_ROUNDS && roundsAlreadyRun >= maxRounds) {
            return ToolLoopDecision.Cap
        }
        val batch = if (maxRounds > SpokeTools.UNLIMITED_ROUNDS) {
            calls.take((maxRounds - roundsAlreadyRun).coerceAtLeast(1))
        } else {
            calls
        }
        return ToolLoopDecision.Run(batch)
    }

    fun firstCall(toolCallsJson: String): ParsedToolCall? = allCalls(toolCallsJson).firstOrNull()

    fun allCalls(toolCallsJson: String): List<ParsedToolCall> {
        if (toolCallsJson.isBlank()) return emptyList()
        val arr = runCatching { JSONArray(toolCallsJson) }.getOrNull() ?: return emptyList()
        val out = ArrayList<ParsedToolCall>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val name = obj.optString("name").trim()
            if (name.isEmpty()) continue
            val id = obj.optString("id").trim().ifEmpty { "call-$i" }
            val thoughtSignature = obj.optString("thought_signature").ifBlank { obj.optString("thoughtSignature") }
            out.add(
                ParsedToolCall(
                    id = id,
                    name = name,
                    arguments = obj.optString("arguments"),
                    thoughtSignature = thoughtSignature,
                ),
            )
        }
        return out
    }
}

internal object SpokeToolRunner {
    fun run(name: String, arguments: String, context: ToolTurnContext = ToolTurnContext()): ToolRun {
        val budget = ResultCaps.forWindow(context.contextTokens)
        val result = try {
            dispatch(name, arguments, context, budget)
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            val detail = e.message?.lineSequence()?.firstOrNull()?.trim().orEmpty()
            ToolRun("Error: ${detail.ifBlank { "The tool failed." }}", error = true)
        }
        return result.forModel()
    }

    private fun dispatch(
        name: String,
        arguments: String,
        context: ToolTurnContext,
        budget: ResultCaps.Budget,
    ): ToolRun = when (name) {
            SpokeTools.CLOCK.functionName -> ToolRun(ClockTool.run(context.now), error = false)
            SpokeTools.CALCULATOR.functionName -> {
                val expr = expressionOf(arguments)
                CalculatorTool.run(expr).fold(
                    onSuccess = { ToolRun(it, error = false) },
                    onFailure = { ToolRun(it.message ?: "Not a math expression.", error = true) },
                )
            }
            SpokeTools.SEARCH_CHAT.functionName -> ChatSearch.run(context.turns, arguments)
            SpokeTools.SEARCH_ALL_CHATS.functionName ->
                AllChatsSearch.run(context.allChats, arguments, budget.textChars)
            SpokeTools.SEARCH_CONTACTS.functionName ->
                PhoneDataTools.searchContacts(context.phoneData?.contacts, arguments, budget.textChars)
            SpokeTools.SEARCH_CALENDAR.functionName ->
                PhoneDataTools.searchCalendar(
                    context.phoneData?.calendar,
                    arguments,
                    context.now.toInstant().toEpochMilli(),
                    budget.textChars,
                )
            SpokeTools.REMEMBER.functionName -> withFacts(context) { facts ->
                RememberTool.save(arguments, facts, context.now.toLocalDate().toString())
            }
            SpokeTools.RECALL_ALL.functionName -> withFacts(context) { facts ->
                RecallTool.all(facts)
            }
            SpokeTools.RECALL_ITEM.functionName -> withFacts(context) { facts ->
                RecallTool.item(arguments, facts)
            }
            SpokeTools.FORGET.functionName -> withFacts(context) { facts ->
                ForgetTool.forget(arguments, facts)
            }
            SpokeTools.WEB_SEARCH.functionName -> WebTools.search(
                arguments,
                context.web,
                context.cancelled,
                budget,
                context.webSearchConfig,
                context.webSearchCache,
            )
            SpokeTools.OPEN_PAGE.functionName -> WebTools.openPage(
                arguments,
                context.web,
                context.cancelled,
                pages = context.pages,
                chatId = context.chatId,
                now = context.now,
                contextTokens = context.contextTokens,
                fallback = context.webFallback,
            )
            SpokeTools.SEARCH_PAGE.functionName -> WebTools.searchPage(
                arguments,
                context.pages,
                context.chatId,
                context.now,
                context.contextTokens,
            )
            SpokeTools.READ_PAGE.functionName -> readActiveWebViewPage(arguments, context)
                ?: WebTools.readPage(
                    arguments,
                    context.pages,
                    context.chatId,
                    context.now,
                    context.contextTokens,
                )
            SpokeTools.VIEW_PAGE.functionName -> viewPage(arguments, context)
            SpokeTools.SCROLL_PAGE.functionName -> scrollPage(arguments, context)
            SpokeTools.CLICK_PAGE.functionName -> clickPage(arguments, context)
            SpokeTools.TYPE_PAGE.functionName -> typePage(arguments, context)
            SpokeTools.WEB_REQUEST.functionName -> WebTools.request(arguments, context.web, context.cancelled, budget)
            SpokeTools.RUN_JAVASCRIPT.functionName,
            SpokeTools.RUN_PYTHON.functionName,
            -> CodeTools.run(name, arguments, context.workspace, context.sandbox, budget.textChars)
            SpokeTools.LIST_FOLDER.functionName -> withWorkspace(context) { WorkspaceTools.list(it, arguments) }
            SpokeTools.READ_FILE.functionName -> readFileWithAttachmentHint(arguments, context, budget)
            SpokeTools.SEARCH_FILES.functionName, "grep" ->
                withWorkspace(context) { WorkspaceTools.search(it, arguments, budget) }
            SpokeTools.WRITE_FILE.functionName,
            SpokeTools.EDIT_FILE.functionName,
            -> ToolRun(WorkspaceTools.NEEDS_CONFIRM, error = true)
            SpokeTools.ASK_USER.functionName -> ToolRun(AskUser.NEEDS_ANSWER, error = true)
            SpokeTools.READ_CLIPBOARD.functionName -> ClipboardTool.read(context.clipboard, budget.textChars)
            SpokeTools.WRITE_CLIPBOARD.functionName ->
                ClipboardTool.write(context.clipboard, arguments, budget.textChars)
            SpokeTools.GET_LOCATION.functionName ->
                LocationTool.run(arguments, context.location, context.now, context.cancelled)
            SpokeTools.READ_DOCUMENT.functionName ->
                DocumentTools.read(arguments, context.documents, context.contextTokens)
            SpokeTools.SEARCH_DOCUMENT.functionName ->
                DocumentTools.search(arguments, context.documents, context.contextTokens)
            SpokeTools.ZOOM_IMAGE.functionName ->
                context.visionZoom?.zoom(arguments) ?: ToolRun("No image is available to zoom.", error = true)
            SpokeTools.ZOOM_POINT.functionName ->
                context.visionZoom?.zoomPoint(arguments) ?: ToolRun("No image is available to zoom.", error = true)
            SpokeTools.ZOOM_TILE.functionName ->
                context.visionZoom?.zoomTile(arguments) ?: ToolRun("No image is available to zoom.", error = true)
            SpokeTools.PAN_IMAGE.functionName ->
                context.visionZoom?.pan(arguments) ?: ToolRun("No zoomed view is available to pan.", error = true)
            SpokeTools.CANVAS_WRITE.functionName ->
                context.canvas?.let { CanvasTools.write(it, arguments, context.canvasSmokeCheck) }
                    ?: ToolRun(CanvasTools.NO_SESSION, error = true)
            SpokeTools.CANVAS_EDIT.functionName ->
                context.canvas?.let { CanvasTools.edit(it, arguments, context.canvasSmokeCheck) }
                    ?: ToolRun(CanvasTools.NO_SESSION, error = true)
            SpokeTools.CANVAS_READ.functionName ->
                context.canvas?.let { CanvasTools.read(it, arguments, budget) }
                    ?: ToolRun(CanvasTools.NO_SESSION, error = true)
            SpokeTools.CANVAS_SEARCH.functionName ->
                context.canvas?.let { CanvasTools.search(it, arguments, budget) }
                    ?: ToolRun(CanvasTools.NO_SESSION, error = true)
            SpokeTools.CANVAS_SNAPSHOT.functionName ->
                context.canvas?.let { CanvasTools.snapshot(it, arguments, context.activeMessageId) }
                    ?: ToolRun(CanvasTools.NO_SESSION, error = true)
            else -> ToolRun("Unknown tool: $name", error = true)
        }

    /** Calculator arguments are a JSON object. Anything else is the expression itself. */
    private fun viewPage(arguments: String, context: ToolTurnContext): ToolRun {
        val viewer = context.pageViewer ?: return ToolRun("Page viewer is not available.", error = true)
        val url = stringField(arguments, "url").orEmpty()
        val refresh = flag(arguments, false, "refresh")
        val res = viewer.view(url, refresh, context.cancelled)
        return pageViewToolRun(res)
    }

    private fun scrollPage(arguments: String, context: ToolTurnContext): ToolRun {
        val viewer = context.pageViewer ?: return ToolRun("Page viewer is not available.", error = true)
        val direction = stringField(arguments, "direction").orEmpty().ifBlank { "down" }
        val screens = doubleField(arguments, "screens") ?: 1.0
        val url = stringField(arguments, "url")
        val res = viewer.scroll(direction, screens, url, context.cancelled)
        return pageViewToolRun(res)
    }

    private fun clickPage(arguments: String, context: ToolTurnContext): ToolRun {
        val viewer = context.pageViewer ?: return ToolRun("Page viewer is not available.", error = true)
        val x = doubleField(arguments, "x")
        val y = doubleField(arguments, "y")
        if (x == null || y == null) {
            return ToolRun("Provide numeric x and y coordinates in 0..1000.", error = true)
        }
        val url = stringField(arguments, "url")
        val res = viewer.click(x, y, url, context.cancelled)
        return pageViewToolRun(res)
    }

    private fun typePage(arguments: String, context: ToolTurnContext): ToolRun {
        val viewer = context.pageViewer ?: return ToolRun("Page viewer is not available.", error = true)
        val text = stringField(arguments, "text")
        val key = stringField(arguments, "key")
        val clear = flag(arguments, false, "clear")
        val url = stringField(arguments, "url")
        val res = viewer.type(text, key, clear, url, context.cancelled)
        return pageViewToolRun(res)
    }

    private fun readActiveWebViewPage(arguments: String, context: ToolTurnContext): ToolRun? {
        val viewer = context.pageViewer ?: return null
        val url = stringField(arguments, "url")
        val live = viewer.readText(url, context.cancelled) ?: return null
        val lines = DocumentText.linesOf(live.text)
        if (lines.isEmpty()) return ToolRun(DocumentText.emptyHeader(live.url), error = false)
        val offset = when (val parsed = positiveInt(arguments, "offset", "offset_line")) {
            ParsedInt.Absent -> 1
            is ParsedInt.Ok -> parsed.value
            ParsedInt.Bad -> return ToolRun("offset starts at 1.", error = true)
        }
        val limits = DocumentText.limitsFor(context.contextTokens)
        val maxLines = when (val parsed = positiveInt(arguments, "limit", "max_lines")) {
            ParsedInt.Absent -> null
            is ParsedInt.Ok -> parsed.value
            ParsedInt.Bad -> return ToolRun("limit is a positive number.", error = true)
        }
        if (offset > lines.size) return ToolRun("That page ends before line $offset.", error = false)
        val span = if (maxLines == null) {
            DocumentText.section(lines, offset, limits.sectionLines, limits.readChars)
        } else {
            DocumentText.range(lines, offset, maxLines.coerceAtMost(limits.readLines), limits.readChars)
        }
        val header = DocumentText.header(live.url, span.start, span.end, lines.size, live.text.toByteArray().size.toLong())
        return ToolRun(header + "\n" + span.text, error = false)
    }

    internal fun pageViewToolRun(res: PageViewResult): ToolRun = ToolRun(
        text = res.text,
        error = res.error,
        imageUri = res.imageUri,
        attachImageToModel = !res.error && res.imageUri.isNotBlank(),
        debugImageUri = res.debugImageUri,
        challengeUrl = res.challengeUrl,
        challengeReason = if (res.challengeUrl.isNotBlank()) "This site showed a CAPTCHA or bot check." else "",
    )

    internal fun intField(arguments: String, key: String): Int? = doubleField(arguments, key)?.toInt()

    private fun doubleField(arguments: String, key: String): Double? {
        val obj = runCatching { JSONObject(arguments) }.getOrNull() ?: return null
        val raw = obj.opt(key) ?: return null
        return when (raw) {
            is Number -> raw.toDouble()
            is String -> raw.trim().toDoubleOrNull()
            else -> null
        }?.takeIf { it.isFinite() }
    }

    fun expressionOf(arguments: String): String {
        val field = stringField(arguments, "expression")
        if (field != null) return field
        return arguments.trim()
    }

    private fun readFileWithAttachmentHint(
        arguments: String,
        context: ToolTurnContext,
        budget: ResultCaps.Budget,
    ): ToolRun {
        val result = withWorkspace(context) { WorkspaceTools.read(it, arguments, budget) }
        if (result.error &&
            (result.text == WorkspaceTools.NO_FOLDER || result.text == "That file is not in the workspace.")
        ) {
            val path = stringField(arguments, "path", "file", "file_path")?.trim().orEmpty()
            val matched = context.documents?.matchAttachedPath(path)
            if (matched != null) {
                return ToolRun(
                    "${result.text} \"${matched.second}\" is an attached chat document, not a workspace file. " +
                        "Call read_document_chunk(doc_id=\"${matched.first}\") or search_document(doc_id=\"${matched.first}\", query=\"...\") instead.",
                    error = true,
                )
            }
        }
        return result
    }

    private fun withWorkspace(context: ToolTurnContext, run: (WorkspaceEntry) -> ToolRun): ToolRun {
        val root = context.workspace ?: return ToolRun(WorkspaceTools.NO_FOLDER, error = true)
        return run(root)
    }

    private fun withFacts(context: ToolTurnContext, run: (RememberedFacts) -> ToolRun): ToolRun {
        val facts = context.facts ?: return ToolRun("Saved facts are not available.", error = true)
        return run(facts)
    }

    /**
     * The first present string property, or null when the arguments are not that object.
     * Later keys are aliases for the same value.
     */
    fun stringField(arguments: String, vararg keys: String): String? {
        val trimmed = arguments.trim()
        if (!trimmed.startsWith("{")) return null
        val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
        for (key in keys) {
            if (!obj.has(key) || obj.isNull(key)) continue
            return obj.optString(key)
        }
        return null
    }

    /** The first present positive integer. Later keys are aliases. A present bad value is not skipped. */
    fun positiveInt(arguments: String, vararg keys: String): ParsedInt {
        val raw = stringField(arguments, *keys)?.trim() ?: return ParsedInt.Absent
        val value = raw.toIntOrNull() ?: return ParsedInt.Bad
        if (value < 1) return ParsedInt.Bad
        return ParsedInt.Ok(value)
    }

    /** The first present non-negative integer (>= 0). Later keys are aliases. A present bad value is not skipped. */
    fun nonNegativeInt(arguments: String, vararg keys: String): ParsedInt {
        val raw = stringField(arguments, *keys)?.trim() ?: return ParsedInt.Absent
        val value = raw.toIntOrNull() ?: return ParsedInt.Bad
        if (value < 0) return ParsedInt.Bad
        return ParsedInt.Ok(value)
    }

    /** The first present boolean. A missing key keeps [default]. */
    fun flag(arguments: String, default: Boolean, vararg keys: String): Boolean {
        val trimmed = arguments.trim()
        if (!trimmed.startsWith("{")) return default
        val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return default
        for (key in keys) {
            if (!obj.has(key) || obj.isNull(key)) continue
            return when (val value = obj.opt(key)) {
                is Boolean -> value
                is Number -> value.toInt() != 0
                is String -> value.equals("true", ignoreCase = true) || value == "1"
                else -> default
            }
        }
        return default
    }
}

internal object ToolSupport {
    fun isGguf(model: ModelOption): Boolean = model.format.equals("GGUF", ignoreCase = true)

    fun isLiteRt(model: ModelOption): Boolean = model.format.equals("LiteRT", ignoreCase = true)

    fun isTensorFold(model: ModelOption): Boolean = model.format.equals("TensorFold", ignoreCase = true)

    /**
     * Why the Tools rows are disabled, or null when this model can be offered tools.
     * LiteRT uses the conversation tool API, and TensorFold injects Qwen4 tool schemas.
     * A GGUF whose template reports no tool support, and any other on-device format, do not.
     */
    fun unsupportedReason(model: ModelOption?, resident: Int): String? {
        if (model == null || model.isCloud || isLiteRt(model) || isTensorFold(model)) return null
        if (model.format.isNotBlank() && !isGguf(model)) return SpokeTools.FORMAT_REASON
        if (resident == 0) return SpokeTools.TEMPLATE_REASON
        return null
    }

    fun sheetEnabled(model: ModelOption?, resident: Int): Boolean = unsupportedReason(model, resident) == null

    /**
     * Catalog [ModelOption.canCallTools] wins. A resident GGUF fills an unknown GGUF only.
     * LiteRT and a tool-capable Web API protocol are able without that probe.
     */
    fun resolvedFact(model: ModelOption?, resident: Int): org.bindx.runtime.common.ui.ToolCallFact {
        if (model == null) return org.bindx.runtime.common.ui.ToolCallFact.UNKNOWN
        when (model.canCallTools) {
            true -> return org.bindx.runtime.common.ui.ToolCallFact.ABLE
            false -> return org.bindx.runtime.common.ui.ToolCallFact.UNABLE
            null -> Unit
        }
        if (isGguf(model)) {
            if (resident == 1) return org.bindx.runtime.common.ui.ToolCallFact.ABLE
            if (resident == 0) return org.bindx.runtime.common.ui.ToolCallFact.UNABLE
        }
        return org.bindx.runtime.common.ui.ToolCallCapability.fact(
            format = model.format,
            path = "",
            webApi = model.isCloud,
            protocol = "",
            ggufSupportsTools = null,
        )
    }

    /**
     * Schemas for this turn. Known-unable and still-unknown models send none.
     * A model that can call tools keeps the offer list. Saved switches are not rewritten.
     */
    fun toolsForTurn(
        model: ModelOption?,
        settings: SpokeToolSettings,
        resident: Int,
        pictures: PictureAvailability = PictureAvailability(),
        factsInPrompt: Boolean = false,
        documentsInChat: Boolean = false,
        extraTools: List<OfferedTool> = emptyList(),
    ): List<OfferedTool> {
        val isLocalModel = model?.isCloud != true
        val builtIns = SpokeTools.offered(
            settings,
            templateSupportsTools = true,
            pictures,
            factsInPrompt,
            contextTokens = model?.contextWindow ?: 0,
            localModel = isLocalModel,
            documentsInChat,
        )
        val masterActive = SpokeTools.isMasterActive(settings, isLocalModel)
        val seen = builtIns.mapTo(HashSet()) { it.functionName }
        val extras = if (masterActive) {
            extraTools.filter { seen.add(it.functionName) }
        } else {
            emptyList()
        }
        val offered: List<OfferedTool> = builtIns + extras
        val gate = org.bindx.runtime.common.ui.ToolCallCapability.schemaGate(
            fact = resolvedFact(model, resident),
            toolsOn = SpokeTools.anyToolEnabled(settings, extras, localModel = isLocalModel),
            todayWouldSend = offered.isNotEmpty(),
            todaySendsWheneverToolsOn = true,
        )
        return if (gate.sendSchemas) offered else emptyList()
    }
}

internal object ToolRoundText {
    fun title(name: String, extraToolTitles: Map<String, String> = emptyMap()): String =
        SpokeTools.CATALOG.firstOrNull { it.functionName == name }?.title
            ?: extraToolTitles[name]?.takeIf { it.isNotBlank() }
            ?: SpokeSkills.builtInTitle(name)
            ?: name

    /** Done, Denied, or Error. An unanswered ask shows neither, because the card is still up. */
    fun statusMark(name: String, result: String, error: Boolean): String? {
        if (name == SpokeTools.ASK_USER.functionName && result.isEmpty()) return null
        if (ToolApproval.isDenial(result)) return "Denied"
        return if (error) "Error" else "Done"
    }

    fun summary(
        name: String,
        arguments: String,
        extraToolTitles: Map<String, String> = emptyMap(),
    ): String = when (name) {
        SpokeTools.CLOCK.functionName -> "date, time, and time zone"
        SpokeTools.CALCULATOR.functionName -> oneLine(SpokeToolRunner.expressionOf(arguments))
        SpokeTools.SEARCH_CHAT.functionName -> oneLine(ChatSearch.queryOf(arguments))
        SpokeTools.REMEMBER.functionName -> namedFact(arguments)
        SpokeTools.RECALL_ALL.functionName -> "every saved fact"
        SpokeTools.RECALL_ITEM.functionName -> oneLine(
            SpokeToolRunner.stringField(arguments, "name").orEmpty().ifBlank { arguments },
        )
        SpokeTools.FORGET.functionName -> oneLine(
            SpokeToolRunner.stringField(arguments, "name").orEmpty().ifBlank { arguments },
        )
        SpokeTools.ASK_USER.functionName -> oneLine(
            SpokeToolRunner.stringField(arguments, "question").orEmpty().ifBlank { arguments },
        )
        SpokeTools.READ_CLIPBOARD.functionName -> "clipboard text"
        SpokeTools.WRITE_CLIPBOARD.functionName -> oneLine(ClipboardTool.textOf(arguments).ifBlank { arguments })
        SpokeTools.GET_LOCATION.functionName -> {
            val accuracy = LocationTool.accuracyOf(arguments)
            if (accuracy.isEmpty()) "location" else accuracy
        }
        SpokeTools.WEB_SEARCH.functionName -> {
            val query = SpokeToolRunner.stringField(arguments, "query").orEmpty().ifBlank { arguments }
            val offset = (SpokeToolRunner.nonNegativeInt(arguments, "offset") as? ParsedInt.Ok)?.value ?: 0
            oneLine(if (offset > 0) "$query (from #${offset + 1})" else query)
        }
        SpokeTools.OPEN_PAGE.functionName,
        SpokeTools.SEARCH_PAGE.functionName,
        SpokeTools.READ_PAGE.functionName,
        SpokeTools.VIEW_PAGE.functionName,
        -> oneLine(
            SpokeToolRunner.stringField(arguments, "url").orEmpty().ifBlank { arguments },
        )
        SpokeTools.SCROLL_PAGE.functionName -> {
            val dir = SpokeToolRunner.stringField(arguments, "direction").orEmpty().ifBlank { "down" }
            if (dir.equals("up", ignoreCase = true)) "Scrolled up" else "Scrolled down"
        }
        SpokeTools.CLICK_PAGE.functionName -> "Clicked page"
        SpokeTools.TYPE_PAGE.functionName -> "Typed on page"
        SpokeTools.WEB_REQUEST.functionName -> webRequestSummary(arguments)
        SpokeTools.GENERATE_IMAGE.functionName ->
            oneLine(PictureTools.imageDescription(PictureTools.promptOf(arguments)))
        SpokeTools.ASK_PICTURE.functionName -> oneLine(PictureTools.questionOf(arguments))
        SpokeTools.RUN_JAVASCRIPT.functionName -> "Ran JavaScript"
        SpokeTools.RUN_PYTHON.functionName -> "Ran Python"
        SpokeTools.LIST_FOLDER.functionName -> oneLine(WorkspaceTools.pathOf(arguments).ifBlank { "workspace" })
        SpokeTools.READ_FILE.functionName,
        SpokeTools.WRITE_FILE.functionName,
        SpokeTools.EDIT_FILE.functionName,
        -> oneLine(WorkspaceTools.pathOf(arguments).ifBlank { arguments })
        SpokeTools.SEARCH_FILES.functionName, "grep" -> oneLine(WorkspaceTools.queryOf(arguments).ifBlank { arguments })
        SpokeTools.CANVAS_WRITE.functionName ->
            SpokeToolRunner.stringField(arguments, "label", "summary")?.takeIf { it.isNotBlank() }?.let { oneLine(it) }
                ?: "index.html"
        SpokeTools.CANVAS_EDIT.functionName -> "Patched index.html"
        SpokeTools.CANVAS_READ.functionName -> "Read index.html"
        SpokeTools.CANVAS_SEARCH.functionName ->
            oneLine(SpokeToolRunner.stringField(arguments, "pattern", "query").orEmpty().ifBlank { "index.html" })
        SpokeTools.CANVAS_SNAPSHOT.functionName ->
            oneLine(SpokeToolRunner.stringField(arguments, "label", "summary").orEmpty().ifBlank { "Saved canvas snapshot" })
        SpokeSkills.GUIDE_FUNCTION_NAME ->
            if (isEmptyArgs(arguments)) "Spoke Chat and BindX guide" else oneLine(arguments)
        SpokeSkills.IMAGE_PROMPT_FUNCTION_NAME -> "Image prompt guide"
        SpokeSkills.SETTINGS_FUNCTION_NAME -> settingsSummary(arguments)
        else -> {
            val knownTitle = extraToolTitles[name]?.takeIf { it.isNotBlank() }
            when {
                knownTitle != null && isEmptyArgs(arguments) ->
                    if (name.startsWith("mcp_")) "MCP tool" else "skill"
                else -> oneLine(arguments)
            }
        }
    }

    /** One progress line: the action and its target. */
    fun stepLine(
        name: String,
        arguments: String,
        extraToolTitles: Map<String, String> = emptyMap(),
    ): String = when (name) {
        SpokeTools.CLOCK.functionName -> "Checking the time"
        SpokeTools.CALCULATOR.functionName -> oneLine("Calculating: ${target(SpokeToolRunner.expressionOf(arguments), arguments)}")
        SpokeTools.SEARCH_CHAT.functionName -> oneLine("Searching this chat: ${target(ChatSearch.queryOf(arguments), arguments)}")
        SpokeTools.REMEMBER.functionName -> oneLine("Saving a fact: ${target(SpokeToolRunner.stringField(arguments, "name"), arguments)}")
        SpokeTools.RECALL_ALL.functionName -> "Listing saved facts"
        SpokeTools.RECALL_ITEM.functionName -> oneLine("Recalling: ${target(SpokeToolRunner.stringField(arguments, "name"), arguments)}")
        SpokeTools.FORGET.functionName -> oneLine("Forgetting: ${target(SpokeToolRunner.stringField(arguments, "name"), arguments)}")
        SpokeTools.ASK_USER.functionName -> oneLine("Asking: ${target(SpokeToolRunner.stringField(arguments, "question"), arguments)}")
        SpokeTools.READ_CLIPBOARD.functionName -> "Reading the clipboard"
        SpokeTools.WRITE_CLIPBOARD.functionName ->
            oneLine("Copying to the clipboard: ${target(ClipboardTool.textOf(arguments), arguments)}")
        SpokeTools.GET_LOCATION.functionName ->
            if (LocationTool.accuracyOf(arguments) == "fine") "Reading precise location" else "Reading coarse location"
        SpokeTools.WEB_SEARCH.functionName -> {
            val query = target(SpokeToolRunner.stringField(arguments, "query"), arguments)
            val offset = (SpokeToolRunner.nonNegativeInt(arguments, "offset") as? ParsedInt.Ok)?.value ?: 0
            oneLine(
                if (offset > 0) {
                    "Searching the web (from #${offset + 1}): $query"
                } else {
                    "Searching the web: $query"
                },
            )
        }
        SpokeTools.OPEN_PAGE.functionName -> oneLine("Opening web page: ${target(SpokeToolRunner.stringField(arguments, "url"), arguments)}")
        SpokeTools.SEARCH_PAGE.functionName -> searchPageLine(arguments)
        SpokeTools.READ_PAGE.functionName -> oneLine("Reading the page: ${target(SpokeToolRunner.stringField(arguments, "url"), arguments)}")
        SpokeTools.VIEW_PAGE.functionName -> oneLine("Viewing web page: ${target(SpokeToolRunner.stringField(arguments, "url"), arguments)}")
        SpokeTools.SCROLL_PAGE.functionName -> {
            val dir = SpokeToolRunner.stringField(arguments, "direction").orEmpty().ifBlank { "down" }
            if (dir.equals("up", ignoreCase = true)) "Scrolling up" else "Scrolling down"
        }
        SpokeTools.CLICK_PAGE.functionName -> "Clicking on the page"
        SpokeTools.TYPE_PAGE.functionName -> "Typing on the page"
        SpokeTools.WEB_REQUEST.functionName -> webRequestLine(arguments)
        SpokeTools.GENERATE_IMAGE.functionName ->
            oneLine("Generating an image: ${target(PictureTools.imageDescription(PictureTools.promptOf(arguments)), arguments)}")
        SpokeTools.ASK_PICTURE.functionName -> oneLine("Looking at the picture: ${target(PictureTools.questionOf(arguments), arguments)}")
        SpokeTools.RUN_JAVASCRIPT.functionName -> "Running JavaScript"
        SpokeTools.RUN_PYTHON.functionName -> "Running Python"
        SpokeTools.LIST_FOLDER.functionName -> oneLine("Listing files in: ${WorkspaceTools.pathOf(arguments).ifBlank { "workspace" }}")
        SpokeTools.READ_FILE.functionName -> oneLine("Reading file: ${target(WorkspaceTools.pathOf(arguments), arguments)}")
        SpokeTools.SEARCH_FILES.functionName, "grep" ->
            oneLine("Searching files for: ${target(WorkspaceTools.queryOf(arguments), arguments)}")
        SpokeTools.WRITE_FILE.functionName -> oneLine("Writing file: ${target(WorkspaceTools.pathOf(arguments), arguments)}")
        SpokeTools.EDIT_FILE.functionName -> oneLine("Editing file: ${target(WorkspaceTools.pathOf(arguments), arguments)}")
        SpokeTools.CANVAS_WRITE.functionName -> "Writing canvas: index.html"
        SpokeTools.CANVAS_EDIT.functionName -> "Editing canvas: index.html"
        SpokeTools.CANVAS_READ.functionName -> "Reading canvas: index.html"
        SpokeTools.CANVAS_SEARCH.functionName ->
            oneLine("Searching canvas for: ${target(SpokeToolRunner.stringField(arguments, "pattern", "query"), arguments)}")
        SpokeTools.CANVAS_SNAPSHOT.functionName ->
            oneLine("Saving canvas snapshot: ${target(SpokeToolRunner.stringField(arguments, "label", "summary"), arguments)}")
        SpokeTools.READ_DOCUMENT.functionName -> oneLine("Reading document: ${target(SpokeToolRunner.stringField(arguments, "doc_id"), arguments)}")
        SpokeTools.SEARCH_DOCUMENT.functionName -> oneLine(
            "Searching document for: ${target(SpokeToolRunner.stringField(arguments, "query"), arguments)}",
        )
        SpokeSkills.GUIDE_FUNCTION_NAME -> "Reading ${title(name, extraToolTitles)}"
        SpokeSkills.SETTINGS_FUNCTION_NAME -> settingsStepLine(arguments)
        else -> {
            val knownTitle = extraToolTitles[name]?.takeIf { it.isNotBlank() }
            if (knownTitle != null) {
                if (isEmptyArgs(arguments)) {
                    "Running $knownTitle"
                } else {
                    oneLine("Running $knownTitle: $arguments")
                }
            } else {
                oneLine(summary(name, arguments, extraToolTitles))
            }
        }
    }

    private fun isEmptyArgs(arguments: String): Boolean {
        val trimmed = arguments.trim()
        return trimmed.isEmpty() || trimmed == "{}"
    }

    private fun target(value: String?, fallback: String): String {
        val text = value?.trim().orEmpty()
        return text.ifEmpty { fallback.trim() }
    }

    private fun searchPageLine(arguments: String): String {
        val query = SpokeToolRunner.stringField(arguments, "query").orEmpty().trim()
        if (query.isNotEmpty()) return oneLine("Searching the page for: $query")
        return oneLine("Searching the page: ${target(SpokeToolRunner.stringField(arguments, "url"), arguments)}")
    }

    private fun webRequestLine(arguments: String): String {
        val method = SpokeToolRunner.stringField(arguments, "method").orEmpty().trim().ifEmpty { "GET" }
        val url = target(SpokeToolRunner.stringField(arguments, "url"), arguments)
        return oneLine("Sending $method to: $url")
    }

    private fun webRequestSummary(arguments: String): String {
        val method = SpokeToolRunner.stringField(arguments, "method").orEmpty().trim().ifEmpty { "GET" }
        val url = SpokeToolRunner.stringField(arguments, "url").orEmpty().trim().ifEmpty { arguments.trim() }
        return oneLine("$method $url")
    }

    private fun namedFact(arguments: String): String {
        val name = SpokeToolRunner.stringField(arguments, "name").orEmpty().trim()
        val text = SpokeToolRunner.stringField(arguments, "text").orEmpty().trim()
        val body = listOf(name, text).filter { it.isNotEmpty() }.joinToString(": ")
        return oneLine(body.ifEmpty { arguments })
    }

    private fun settingsSummary(arguments: String): String {
        val action = SpokeToolRunner.stringField(arguments, "action").orEmpty().trim().lowercase()
        val setting = SpokeToolRunner.stringField(arguments, "setting").orEmpty().trim()
        return when (action) {
            "read" -> oneLine(if (setting.isEmpty()) "read settings" else "read $setting")
            "write" -> oneLine(if (setting.isEmpty()) "write setting" else "write $setting")
            else -> oneLine(arguments.ifBlank { "settings" })
        }
    }

    private fun settingsStepLine(arguments: String): String {
        val action = SpokeToolRunner.stringField(arguments, "action").orEmpty().trim().lowercase()
        val setting = SpokeToolRunner.stringField(arguments, "setting").orEmpty().trim()
        return when (action) {
            "read" -> oneLine(if (setting.isEmpty()) "Reading Spoke Settings" else "Reading setting: $setting")
            "write" -> oneLine(if (setting.isEmpty()) "Updating Spoke Settings" else "Updating setting: $setting")
            else -> "Running ${SpokeSkills.SETTINGS_SKILL_NAME}"
        }
    }

    fun oneLine(text: String): String {
        val line = text.replace(Regex("\\s+"), " ").trim()
        if (line.length <= 80) return line
        return line.take(79) + "…"
    }
}
