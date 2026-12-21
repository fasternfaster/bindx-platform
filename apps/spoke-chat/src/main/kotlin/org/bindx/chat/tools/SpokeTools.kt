package org.bindx.chat.tools

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** One built-in tool the model may call. */
internal enum class SpokeToolId {
    CLOCK,
    CALCULATOR,
    SEARCH_CHAT,
    SEARCH_ALL_CHATS,
    REMEMBER,
    RECALL_ALL,
    RECALL_ITEM,
    FORGET,
    ASK_USER,
    READ_CLIPBOARD,
    WRITE_CLIPBOARD,
    GET_LOCATION,
    SEARCH_CONTACTS,
    SEARCH_CALENDAR,
    READ_DOCUMENT,
    SEARCH_DOCUMENT,
    WEB_SEARCH,
    OPEN_PAGE,
    SEARCH_PAGE,
    READ_PAGE,
    VIEW_PAGE,
    SCROLL_PAGE,
    CLICK_PAGE,
    TYPE_PAGE,
    WEB_REQUEST,
    GENERATE_IMAGE,
    ASK_PICTURE,
    ZOOM_IMAGE,
    ZOOM_POINT,
    ZOOM_TILE,
    PAN_IMAGE,
    RUN_JAVASCRIPT,
    RUN_PYTHON,
    LIST_FOLDER,
    READ_FILE,
    SEARCH_FILES,
    WRITE_FILE,
    EDIT_FILE,
    CANVAS_WRITE,
    CANVAS_EDIT,
    CANVAS_READ,
}

/** The four gates on the toolbox badge row. Other tools have no category. */
internal enum class ToolboxCategory(val title: String) {
    WORKSPACE("Workspace"),
    WEB("Web"),
    CODE("Code"),
    CANVAS("Canvas"),
}

/**
 * Saved Tools section. The master switch defaults off, so a turn sends no schemas
 * until the user turns tools on. Clock, Calculator, and Search this chat default on
 * and are offered only while the master switch is on. Remember, Recall all, and
 * Recall item default off. Ask the user, Read clipboard, Write clipboard, and Location default off.
 * Documents defaults off and
 * offers Read document and Search document only while this chat has a cached document.
 * Generate image and Ask about a picture default off.
 * List folder, Read file, Search in files, Write file, and Edit file default off
 * and stay off until a workspace folder is chosen.
 * JavaScript and Python default off. They run in an isolated process with no network.
 * Web access defaults off. Web search, Open page, and
 * Web request stay off until that gate is on, and each of those switches defaults off.
 * Search page and Read page follow Open page and have no switch of their own.
 * Workspace, Web, and Code on the toolbox badge row default off. A category that is off
 * is not offered, even when a tool's own switch is on.
 */
data class SpokeToolSettings(
    val master: Boolean = false,
    val maxRounds: Int = 8,
    val clock: Boolean = true,
    val calculator: Boolean = true,
    val searchChat: Boolean = true,
    val searchAllChats: Boolean = false,
    val remember: Boolean = false,
    val recallAll: Boolean = false,
    val recallItem: Boolean = false,
    val forget: Boolean = false,
    val askUser: Boolean = false,
    val readClipboard: Boolean = false,
    val writeClipboard: Boolean = false,
    val location: Boolean = false,
    val searchContacts: Boolean = false,
    val searchCalendar: Boolean = false,
    val documents: Boolean = false,
    val canvas: Boolean = false,
    val webAccess: Boolean = false,
    val workspaceAccess: Boolean = false,
    val codeAccess: Boolean = false,
    val webAccessExplained: Boolean = false,
    val webSearch: Boolean = false,
    val openPage: Boolean = false,
    val viewPage: Boolean = false,
    val webRequest: Boolean = false,
    val generateImage: Boolean = false,
    val askPicture: Boolean = false,
    val zoomImage: Boolean = false,
    val zoomPoint: Boolean = false,
    val zoomTile: Boolean = false,
    val workspaceUri: String = "",
    val workspaceName: String = "",
    val listFolder: Boolean = false,
    val readFile: Boolean = false,
    val searchFiles: Boolean = false,
    val writeFile: Boolean = false,
    val editFile: Boolean = false,
    val runJavascript: Boolean = false,
    val runPython: Boolean = false,
    val categoryWorkspace: Boolean = false,
    val categoryWeb: Boolean = false,
    val categoryCode: Boolean = false,
    val deferredDiscovery: LocalScopeToggle = LocalScopeToggle.LOCAL,
    val apiOnlyKeys: Set<String> = emptySet(),
    val alwaysApprovedTools: Set<String> = emptySet(),
    val webSearchEngine: WebSearchEngine = WebSearchEngine.DUCKDUCKGO,
    val webSearchMaxResults: Int = WebTools.DEFAULT_RESULTS,
    val webSearchCustomUrl: String = "",
    val webSearchCustomHeaders: Map<String, String> = emptyMap(),
) {
    fun webSearchConfig(): WebSearchConfig = WebSearchConfig(
        engine = webSearchEngine,
        maxResults = WebTools.clampResults(webSearchMaxResults),
        customUrl = webSearchCustomUrl,
        customHeaders = webSearchCustomHeaders,
    )

    override fun toString(): String {
        val redactedHeaders = webSearchCustomHeaders.keys.associateWith { "***" }
        return "SpokeToolSettings(master=$master, maxRounds=$maxRounds, webAccess=$webAccess, webSearch=$webSearch, webSearchEngine=$webSearchEngine, webSearchMaxResults=$webSearchMaxResults, webSearchCustomUrl=$webSearchCustomUrl, webSearchCustomHeaders=$redactedHeaders)"
    }
}

/**
 * Whether this turn may offer the picture tools. The saved switches stay as they are.
 * Generate image also needs an installed image model. Ask about a picture is hidden
 * when the chat model already sees pictures, and it needs a selected vision model.
 */
data class PictureAvailability(
    val imageModelInstalled: Boolean = false,
    val centerSeesImages: Boolean = false,
    val visionModelSelected: Boolean = false,
    val hasDownscaledImage: Boolean = false,
    val hasZoomedView: Boolean = false,
    val imageModelProfile: ImagePromptProfile? = null,
)

/** How the loaded model receives one enabled tool. */
internal enum class SchemaDelivery {
    FULL,
    COMPACT,
    OMITTED,
}

/**
 * How a call is allowed to run.
 * The turn loop decides this as each call is emitted. It does not batch the turn.
 */
internal enum class ApprovalPolicy {
    /** Executes silently. Shows the standard status indicator. */
    AUTO,

    /** Executes immediately without blocking the turn loop. The chat row offers Undo. */
    AUTO_WITH_UNDO,

    /** Checks the HTTP call and this turn's taint, and may block for approval. */
    DYNAMIC_NETWORK,

    /** Suspends and shows an inline approval card before mutating state. */
    ALWAYS_ASK,
}

/** Schema for the model, and the longer text the info icon shows. */
internal data class SpokeTool(
    val id: SpokeToolId,
    override val title: String,
    override val functionName: String,
    val userDescription: String,
    override val modelDescription: String,
    val compactSignature: String,
    val touches: String,
    override val leavesPhone: Boolean,
    override val parametersJson: String,
    val defaultEnabled: Boolean,
    val needsWorkspace: Boolean = false,
    val documentReader: Boolean = false,
    val inSettings: Boolean = true,
    val approval: ApprovalPolicy = ApprovalPolicy.AUTO,
) : OfferedTool {
    fun infoBody(): String {
        val where = if (leavesPhone) "A call leaves the phone." else "A call stays on the phone."
        return "$userDescription\n\n$touches\n\n$where"
    }
}

internal object SpokeTools {
    const val KEY_MASTER = "tools_master"
    const val KEY_MAX_ROUNDS = "tools_max_rounds"
    const val KEY_CLOCK = "tools_clock"
    const val KEY_CALCULATOR = "tools_calculator"
    const val KEY_SEARCH_CHAT = "tools_search_chat"
    const val KEY_SEARCH_ALL_CHATS = "tools_search_all_chats"
    const val KEY_REMEMBER = "tools_remember"
    const val KEY_RECALL_ALL = "tools_recall_all"
    const val KEY_RECALL_ITEM = "tools_recall_item"
    const val KEY_FORGET = "tools_forget"
    const val KEY_ASK_USER = "tools_ask_user"
    const val KEY_READ_CLIPBOARD = "tools_read_clipboard"
    const val KEY_WRITE_CLIPBOARD = "tools_write_clipboard"
    const val KEY_LOCATION = "tools_location"
    const val KEY_SEARCH_CONTACTS = "tools_search_contacts"
    const val KEY_SEARCH_CALENDAR = "tools_search_calendar"
    const val KEY_DOCUMENTS = "tools_documents"
    const val KEY_CANVAS = "tools_canvas"
    const val KEY_WEB_ACCESS = "tools_web_access"
    const val KEY_WORKSPACE_ACCESS = "tools_workspace_access"
    const val KEY_CODE_ACCESS = "tools_code_access"
    const val KEY_WEB_ACCESS_EXPLAINED = "tools_web_access_explained"
    const val KEY_WEB_SEARCH = "tools_web_search"
    const val KEY_OPEN_PAGE = "tools_open_page"
    const val KEY_VIEW_PAGE = "tools_view_page"
    const val KEY_WEB_REQUEST = "tools_web_request"
    const val KEY_GENERATE_IMAGE = "tools_generate_image"
    const val KEY_ASK_PICTURE = "tools_ask_picture"
    const val KEY_ZOOM_IMAGE = "tools_zoom_image"
    const val KEY_ZOOM_POINT = "tools_zoom_point"
    const val KEY_ZOOM_TILE = "tools_zoom_tile"
    const val KEY_WORKSPACE_URI = "tools_workspace_uri"
    const val KEY_WORKSPACE_NAME = "tools_workspace_name"
    const val KEY_LIST_FOLDER = "tools_list_folder"
    const val KEY_READ_FILE = "tools_read_file"
    const val KEY_SEARCH_FILES = "tools_search_files"
    const val KEY_WRITE_FILE = "tools_write_file"
    const val KEY_EDIT_FILE = "tools_edit_file"
    const val KEY_RUN_JAVASCRIPT = "tools_run_javascript"
    const val KEY_RUN_PYTHON = "tools_run_python"
    const val KEY_CATEGORY_WORKSPACE = "tools_category_workspace"
    const val KEY_CATEGORY_WEB = "tools_category_web"
    const val KEY_CATEGORY_CODE = "tools_category_code"
    const val KEY_WEB_SEARCH_ENGINE = "tools_web_search_engine"
    const val KEY_WEB_SEARCH_MAX_RESULTS = "tools_web_search_max_results"
    const val KEY_WEB_SEARCH_CUSTOM_URL = "tools_web_search_custom_url"
    const val KEY_WEB_SEARCH_CUSTOM_HEADERS = "tools_web_search_custom_headers_json"
    const val KEY_ALWAYS_APPROVED_TOOLS = "tools_always_approved"
    const val KEY_DEFERRED_DISCOVERY = "tools_deferred_discovery"

    const val DEFAULT_MAX_ROUNDS = 8
    const val UNLIMITED_ROUNDS = 0
    const val MIN_ROUNDS = 1
    const val MAX_ROUNDS = 32

    const val ROUNDS_INFO =
        "This is the safety stop (1 to 32, or Unlimited). A turn still ends earlier when the model stops calling tools. " +
            "After the last call, one more pass writes the answer and cannot call a tool."

    const val DOCUMENTS_INFO =
        "Caches an attached TXT, Markdown, CSV, HTML, DOCX, or PDF file on the phone. Read document returns one line range. Search document finds a phrase. Both are offered while this chat has a cached document. The message that attaches the file sends an index line and the first section. A later message sends the index line. When tools are off, or this switch is off, the converted text is added to the prompt instead. The cache is removed when that attachment is removed. A call stays on the phone."

    const val CANVAS_INFO =
        "Lets the model create and iteratively edit an app-private interactive HTML/CSS/JS canvas (index.html) for this chat using canvas_write, canvas_edit, and canvas_read. Changes stay isolated to this chat and commit once per turn."

    const val WEB_ACCESS_INFO =
        "Lets Web search, Open page, and Web request run. Each of those calls leaves the phone. Android granted internet at install and shows no permission dialog. This switch is the gate. The three tools stay off until you turn them on."

    const val WEB_ACCESS_EXPLAINER =
        "Calls leave the phone. Web search, Open page, and Web request send the query or the address to a site. A reply that uses them shows an amber chip."

    const val WORKSPACE_INFO =
        "A folder you pick. The model sees paths inside that folder only. List folder, Read file, and Search in files do not change files. Write file and Edit file ask before a change. Allowing a file for this chat skips later asks for that path until you switch chats. A call stays on the phone."

    const val CODE_ACCESS_INFO =
        "Lets JavaScript and Python run in an isolated sandbox with no network. This switch is the gate. Both tools stay off until you turn them on."

    const val TEMPLATE_REASON = "This model's chat template does not include tool calls."
    const val FORMAT_REASON = "Tool calls are not available for this model format."

    val CLOCK = SpokeTool(
        id = SpokeToolId.CLOCK,
        title = "Clock",
        functionName = "clock",
        userDescription = "Reports the phone's date, time, and time zone.",
        modelDescription = "Phone date, time, and time zone.",
        compactSignature = "clock()",
        touches = "Reads the device clock. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{}}""",
        defaultEnabled = true,
    )

    val CALCULATOR = SpokeTool(
        id = SpokeToolId.CALCULATOR,
        title = "Calculator",
        functionName = "calculator",
        userDescription = "Evaluates one math expression. Arithmetic, powers, roots, trigonometry, logarithms, factorial, rounding, and scientific notation. SIN, COS, and TAN take degrees. SINR, COSR, and TANR take radians. Constants are PI and E. No variables and no assignment.",
        modelDescription = "Evaluates one math expression. No variables and no assignment.",
        compactSignature = "calculator(expression)",
        touches = "Reads the expression only. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"expression":{"type":"string","description":"One math expression. Operators + - * / ^ %. Functions such as SQRT, SIN, COS, TAN, LOG, LOG10, ABS, and FACT. Constants PI and E. No variables."}},"required":["expression"]}""",
        defaultEnabled = true,
    )

    val SEARCH_CHAT = SpokeTool(
        id = SpokeToolId.SEARCH_CHAT,
        title = "Search this chat",
        functionName = "search_chat",
        userDescription = "Finds earlier turns in the open conversation by text.",
        modelDescription = "Finds earlier turns in this chat by text.",
        compactSignature = "search_chat(query)",
        touches = "Reads this chat's open path, including turns a memory anchor has summarized. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"query":{"type":"string","description":"Words to find in earlier turns of this chat."}},"required":["query"]}""",
        defaultEnabled = true,
    )

    val SEARCH_ALL_CHATS = SpokeTool(
        id = SpokeToolId.SEARCH_ALL_CHATS,
        title = "Search all chats",
        functionName = "search_all_chats",
        userDescription = "Searches titles and messages across all saved local conversations on this phone.",
        modelDescription = "Searches across all saved local conversations by text.",
        compactSignature = "search_all_chats(query, limit)",
        touches = "Reads saved local conversation titles and messages on this phone (excluding images and URLs). Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"query":{"type":"string","description":"Words to find across saved chats."},"limit":{"type":"integer","description":"Maximum number of snippets to return (1-15, default 8)."}},"required":["query"]}""",
        defaultEnabled = false,
    )

    val SEARCH_CONTACTS = SpokeTool(
        id = SpokeToolId.SEARCH_CONTACTS,
        title = "Search contacts",
        functionName = "search_contacts",
        userDescription = "Read-only search of local Contacts (names, phone numbers, emails). Asks before every read.",
        modelDescription = "Read-only search of the user's local contacts by name, phone, or email.",
        compactSignature = "search_contacts(query, limit)",
        touches = "Reads Android Contacts on this phone after your confirmation on every call. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"query":{"type":"string","description":"Name, phone number, or email to look up."},"limit":{"type":"integer","description":"Maximum contacts to return (1-20, default 8)."}},"required":["query"]}""",
        defaultEnabled = false,
        approval = ApprovalPolicy.ALWAYS_ASK,
    )

    val SEARCH_CALENDAR = SpokeTool(
        id = SpokeToolId.SEARCH_CALENDAR,
        title = "Search calendar",
        functionName = "search_calendar",
        userDescription = "Read-only search of local Calendar events. Asks before every read.",
        modelDescription = "Read-only broad search of local calendar events across title, venue, description, and calendar name.",
        compactSignature = "search_calendar(query, days_ahead, days_back, limit)",
        touches = "Reads Android Calendar events on this phone after your confirmation on every call. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"query":{"type":"string","description":"Optional keyword filter matched across event title, location, description, and calendar name."},"days_ahead":{"type":"integer","description":"Days ahead from today (1-365, default 90 with query or 7 without)."},"days_back":{"type":"integer","description":"Days back from today (0-365, default 30 with query or 1 without)."},"limit":{"type":"integer","description":"Maximum events to return (1-25, default 10)."}}}""",
        defaultEnabled = false,
        approval = ApprovalPolicy.ALWAYS_ASK,
    )

    val REMEMBER = SpokeTool(
        id = SpokeToolId.REMEMBER,
        title = "Remember",
        functionName = "remember",
        userDescription = "Saves a short fact under a name. Saving an existing name replaces that fact. The file keeps the name, the fact, and the day.",
        modelDescription = "Saves a long-term personal fact about the user under a short label. name is the label; text is the fact. Saving an existing name replaces that fact.",
        compactSignature = "remember(name, text)",
        touches = "Writes one plain-text file in app storage. Each row has a name, a fact, and the day it last changed. This row shows the name and the fact. It does not change the chat.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"name":{"type":"string","description":"Short label for this fact about the user, such as name, birthday, job, or hometown."},"text":{"type":"string","description":"The fact about the user to keep."}},"required":["name","text"]}""",
        defaultEnabled = false,
        approval = ApprovalPolicy.AUTO_WITH_UNDO,
    )

    val RECALL_ALL = SpokeTool(
        id = SpokeToolId.RECALL_ALL,
        title = "Recall all",
        functionName = "recall_all",
        userDescription = "Lists every saved fact. No name is required.",
        modelDescription = "Lists every saved long-term fact about the user. No arguments.",
        compactSignature = "recall_all()",
        touches = "Reads the saved-fact file. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{}}""",
        defaultEnabled = false,
    )

    val RECALL_ITEM = SpokeTool(
        id = SpokeToolId.RECALL_ITEM,
        title = "Recall item",
        functionName = "recall_item",
        userDescription = "Returns the one saved fact for a name.",
        modelDescription = "Returns the one saved fact for a name.",
        compactSignature = "recall_item(name)",
        touches = "Reads the saved-fact file. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"name":{"type":"string","description":"The label to look up, such as name, birthday, or job. Use the same label the fact was saved under."}},"required":["name"]}""",
        defaultEnabled = false,
    )

    val FORGET = SpokeTool(
        id = SpokeToolId.FORGET,
        title = "Forget",
        functionName = "forget",
        userDescription = "Deletes one saved fact by its name. The Remember screen can also delete a row.",
        modelDescription = "Deletes one saved fact. name is the label it was saved under.",
        compactSignature = "forget(name)",
        touches = "Removes one row from the saved-fact file. Does not change the chat.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"name":{"type":"string","description":"The label of the fact to delete."}},"required":["name"]}""",
        defaultEnabled = false,
        approval = ApprovalPolicy.AUTO_WITH_UNDO,
    )

    val ASK_USER = SpokeTool(
        id = SpokeToolId.ASK_USER,
        title = "Ask the user",
        functionName = "ask_user",
        userDescription = "Shows one question and two to five choices on a card above the composer. The reply waits until you pick a choice, or type your own answer in the composer and send it. Your choice appears as your message, and that call ends the assistant turn. A question is at most ${AskUser.QUESTION_CAP} characters. A choice is at most ${AskUser.CHOICE_CAP} characters.",
        modelDescription = "Asks the user one question of at most ${AskUser.QUESTION_CAP} characters. choices is two to five labels, each at most ${AskUser.CHOICE_CAP} characters. The result is the label the user picks, or the answer they type when none of the labels fits.",
        compactSignature = "ask_user(question, choices)",
        touches = "Shows a card in this chat. Changes nothing else.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"question":{"type":"string","description":"The question shown to the user."},"choices":{"type":"array","minItems":${AskUser.MIN_CHOICES},"maxItems":${AskUser.MAX_CHOICES},"items":{"type":"string"},"description":"Two to five short labels. The result is the label the user picks, or their own answer when none fits."}},"required":["question","choices"]}""",
        defaultEnabled = false,
    )

    val READ_CLIPBOARD = SpokeTool(
        id = SpokeToolId.READ_CLIPBOARD,
        title = "Read clipboard",
        functionName = "read_clipboard",
        userDescription = "Returns the text on the system clipboard. That can include text copied in another app. A long clip is cut. Copying this chat from the drawer is separate.",
        modelDescription = "Returns the plain text on the system clipboard.",
        compactSignature = "read_clipboard()",
        touches = "Reads the system clipboard. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{}}""",
        defaultEnabled = false,
    )

    val WRITE_CLIPBOARD = SpokeTool(
        id = SpokeToolId.WRITE_CLIPBOARD,
        title = "Write clipboard",
        functionName = "write_clipboard",
        userDescription = "Places the given text on the system clipboard. A long text is cut.",
        modelDescription = "Places text on the system clipboard.",
        compactSignature = "write_clipboard(text)",
        touches = "Replaces the system clipboard text. Does not change the chat.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"text":{"type":"string","description":"The text to place on the clipboard."}},"required":["text"]}""",
        defaultEnabled = false,
    )

    val GET_LOCATION = SpokeTool(
        id = SpokeToolId.GET_LOCATION,
        title = "Location",
        functionName = "get_location",
        userDescription = "Reads the phone's location. accuracy is coarse or fine. Coarse is about a kilometer. Fine is the precise fix and needs precise location permission. Turning this on asks for that permission. Approximate permission still answers a fine call with the coarse fix.",
        modelDescription = "Phone location. accuracy is coarse or fine. coarse is about a kilometer. fine is the precise fix. Defaults to coarse.",
        compactSignature = "get_location(accuracy)",
        touches = "Reads the device location. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"accuracy":{"type":"string","enum":["coarse","fine"],"description":"coarse is about a kilometer. fine is the precise fix. Defaults to coarse."}}}""",
        defaultEnabled = false,
    )

    val READ_DOCUMENT = SpokeTool(
        id = SpokeToolId.READ_DOCUMENT,
        title = "Read document",
        functionName = "read_document_chunk",
        userDescription = "Returns one line range of a TXT, Markdown, CSV, HTML, DOCX, or PDF file cached from this chat.",
        modelDescription = "Returns one line range of a cached document. doc_id is the id from the index line. offset is the first line, starting at 1. limit is how many lines. A missing offset starts at line 1. A missing limit reads one section. The result is a line-range header and then those lines, at most ${DocumentText.READ_LINES} lines and ${DocumentText.READ_CHARS} characters.",
        compactSignature = "read_document_chunk(doc_id, offset, limit)",
        touches = "Reads the cached copy of a document attached to this chat. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"doc_id":{"type":"string","description":"Document id from the index line."},"offset":{"type":"integer","description":"First line to return. Line 1 is the start. Omit to start at line 1."},"limit":{"type":"integer","description":"How many lines to return. Omit to read one section."}},"required":["doc_id"]}""",
        defaultEnabled = false,
        documentReader = true,
    )

    val SEARCH_DOCUMENT = SpokeTool(
        id = SpokeToolId.SEARCH_DOCUMENT,
        title = "Search document",
        functionName = "search_document",
        userDescription = "Finds a phrase in a TXT, Markdown, CSV, HTML, DOCX, or PDF file cached from this chat. Each hit is a line number and a snippet.",
        modelDescription = "Finds a phrase in a cached document. doc_id is the id from the index line. query is the phrase, matched without case. Each hit is line: snippet. At most 8 hits, then a line that more match.",
        compactSignature = "search_document(doc_id, query)",
        touches = "Reads the cached copy of a document attached to this chat. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"doc_id":{"type":"string","description":"Document id from the index line."},"query":{"type":"string","description":"The phrase to find. The match ignores case. Each hit is line: snippet."}},"required":["doc_id","query"]}""",
        defaultEnabled = false,
        documentReader = true,
    )

    val WEB_SEARCH = SpokeTool(
        id = SpokeToolId.WEB_SEARCH,
        title = "Web search",
        functionName = "web_search",
        userDescription = "Searches the web and returns titles, addresses, and snippets. Choose the search engine and result count in Web Access settings. To read one page, use Open page.",
        modelDescription = "Searches the web and returns titles, addresses, and snippets. Pass offset to fetch more results for the same query. Call open_page to read one page.",
        compactSignature = "web_search(query, offset, count)",
        touches = "Sends the query to the configured search engine. Changes nothing on the phone.",
        leavesPhone = true,
        parametersJson = """{"type":"object","properties":{"query":{"type":"string","description":"What to look up on the web."},"offset":{"type":"integer","description":"0-based index of the first result to return. Omit or pass 0 for the first batch. Pass the next offset from a previous search to fetch more results."},"count":{"type":"integer","description":"Optional number of results to return in this batch."}},"required":["query"]}""",
        defaultEnabled = false,
    )

    val OPEN_PAGE = SpokeTool(
        id = SpokeToolId.OPEN_PAGE,
        title = "Open page",
        functionName = "open_page",
        userDescription = "Fetches one web page. The result is the title, the line count, when it was fetched, a heading index, and the opening lines. A copy fetched earlier today in this chat is reused. refresh true downloads the page again. Menus and scripts are left out. This is not a general browser. After this turn reads a file, a memory, or the chat, an address with a query or a site not already opened asks before the page loads.",
        modelDescription = "Fetches one page. Returns the title, the line count, the fetch time, a heading index, and the opening lines. A copy fetched earlier today in this chat is reused. refresh true downloads the page again. A JavaScript shell returns status requires_js. A refusal returns status blocked or paywalled. Call web_search instead of opening that address again.",
        compactSignature = "open_page(url, refresh)",
        touches = "Sends the address to that site. Changes nothing on the phone.",
        leavesPhone = true,
        parametersJson = """{"type":"object","properties":{"url":{"type":"string","description":"http or https address of one page."},"refresh":{"type":"boolean","description":"When true, downloads the page again and replaces the stored text."}},"required":["url"]}""",
        defaultEnabled = false,
        approval = ApprovalPolicy.DYNAMIC_NETWORK,
    )

    val SEARCH_PAGE = SpokeTool(
        id = SpokeToolId.SEARCH_PAGE,
        title = "Search page",
        functionName = "search_page",
        userDescription = "Finds a phrase in a page this chat has already opened. It does not download the page. Each hit is a line number and a snippet.",
        modelDescription = "Finds a phrase in a page this chat has opened. url is that address. query is the phrase, matched without case. Each hit is line: snippet. At most 8 hits, then a line that more match. The result names when the page was fetched.",
        compactSignature = "search_page(url, query)",
        touches = "Reads a page this chat already opened. Does not download. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"url":{"type":"string","description":"Address of a page this chat has opened."},"query":{"type":"string","description":"The phrase to find. The match ignores case. Each hit is line: snippet."}},"required":["url","query"]}""",
        defaultEnabled = false,
        inSettings = false,
    )

    val READ_PAGE = SpokeTool(
        id = SpokeToolId.READ_PAGE,
        title = "Read page",
        functionName = "read_page",
        userDescription = "Reads one range of a page this chat has already opened. It does not download the page. A missing start reads from line 1. A missing length reads one section.",
        modelDescription = "Reads one range of a page this chat has opened. url is that address. offset starts at 1 and defaults to the start. limit is how many lines. A missing limit reads one section. At most ${DocumentText.READ_LINES} lines and ${DocumentText.READ_CHARS} characters. The next offset is the end line plus one. The result names when the page was fetched.",
        compactSignature = "read_page(url, offset, limit)",
        touches = "Reads a page this chat already opened. Does not download. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"url":{"type":"string","description":"Address of a page this chat has opened."},"offset":{"type":"integer","description":"First line to return. Starts at 1. Omit to read from the start. The next offset is the end line plus one."},"limit":{"type":"integer","description":"How many lines to return. Omit to read one section."}},"required":["url"]}""",
        defaultEnabled = false,
        inSettings = false,
    )

    val VIEW_PAGE = SpokeTool(
        id = SpokeToolId.VIEW_PAGE,
        title = "View page",
        functionName = "view_page",
        userDescription = "Renders one web page in a WebView with images enabled and sends a screenshot of the visible viewport to a vision-capable Web API model (also enables scroll_page, click_page, and type_page). Offered only when Web access is on and the active Web API model can see pictures.",
        modelDescription = "Renders one web page in a browser viewport and returns a screenshot of the visible area along with title, viewport size, scroll_y, page_height, and can_scroll_down. After viewing, use scroll_page to scroll, click_page(x, y) with normalized 0..1000 coordinates to click links, buttons, or popups, or type_page to type into a focused field.",
        compactSignature = "view_page(url, refresh)",
        touches = "Loads the address and its page resources in a WebView. Changes nothing stored on the phone.",
        leavesPhone = true,
        parametersJson = """{"type":"object","properties":{"url":{"type":"string","description":"http or https address of the page to render."},"refresh":{"type":"boolean","description":"When true, reloads the page instead of reusing the current view."}},"required":["url"]}""",
        defaultEnabled = false,
        approval = ApprovalPolicy.DYNAMIC_NETWORK,
    )

    val SCROLL_PAGE = SpokeTool(
        id = SpokeToolId.SCROLL_PAGE,
        title = "Scroll page",
        functionName = "scroll_page",
        userDescription = "Scrolls the currently viewed web page down or up and sends a new viewport screenshot to the vision model.",
        modelDescription = "Scrolls the currently viewed web page down or up (call after view_page) and returns a new viewport screenshot along with updated scroll_y, page_height, and can_scroll_down.",
        compactSignature = "scroll_page(direction, screens)",
        touches = "Scrolls the active rendered page in this turn. Does not open a new address.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"direction":{"type":"string","enum":["down","up"],"description":"Scroll direction. Defaults to down."},"screens":{"type":"number","description":"How many viewport screens to scroll (default 1.0)."},"url":{"type":"string","description":"Optional address of the currently viewed page."}},"required":[]}""",
        defaultEnabled = false,
        inSettings = false,
    )

    val CLICK_PAGE = SpokeTool(
        id = SpokeToolId.CLICK_PAGE,
        title = "Click page",
        functionName = "click_page",
        userDescription = "Clicks at normalized (0..1000) coordinates on the currently viewed web page and sends a new viewport screenshot to the vision model.",
        modelDescription = "Clicks any visible element (links, buttons, tabs, cookie banners, dialogs, or form controls) at normalized (0..1000) coordinates on the currently viewed web page and returns a new viewport screenshot along with updated url, title, scroll_y, page_height, and can_scroll_down.",
        compactSignature = "click_page(x, y)",
        touches = "Clicks the active rendered page in this turn. Following a link may load a new page.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"x":{"type":"number","description":"Horizontal position from 0 (left edge) to 1000 (right edge) of the screenshot."},"y":{"type":"number","description":"Vertical position from 0 (top edge) to 1000 (bottom edge) of the screenshot."},"url":{"type":"string","description":"Optional address of the currently viewed page."}},"required":["x","y"]}""",
        defaultEnabled = false,
        inSettings = false,
    )

    val TYPE_PAGE = SpokeTool(
        id = SpokeToolId.TYPE_PAGE,
        title = "Type on page",
        functionName = "type_page",
        userDescription = "Sends text and/or a key press (such as Enter or Tab) to the currently viewed web page and sends a new viewport screenshot to the vision model.",
        modelDescription = "Types text and/or presses a key (Enter, Tab, Backspace, Escape, ArrowDown, ArrowUp, Space) into the currently focused element on the active web page (click an input first with click_page), then returns the updated viewport screenshot and metadata without reloading.",
        compactSignature = "type_page(text, key, clear)",
        touches = "Sends keystrokes to the active rendered page in this turn. Submitting a form may load a new page.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"text":{"type":"string","description":"Text to type into the currently focused element."},"key":{"type":"string","enum":["Enter","Tab","Backspace","Escape","ArrowDown","ArrowUp","Space"],"description":"Optional key to press after typing (or alone)."},"clear":{"type":"boolean","description":"When true, clears the focused input before typing."},"url":{"type":"string","description":"Optional address of the currently viewed page."}},"required":[]}""",
        defaultEnabled = false,
        inSettings = false,
    )

    val WEB_REQUEST = SpokeTool(
        id = SpokeToolId.WEB_REQUEST,
        title = "Web request",
        functionName = "web_request",
        userDescription = "GET calls with no body run when Web request is on. Calls that send data, use another method, or follow a file or memory read ask before sending. The response is cut to ${WebTools.RESULT_CAP} characters. Chat-completion addresses are refused, so a call cannot run inference around BindX.",
        modelDescription = "One HTTP call. The response is cut to ${WebTools.RESULT_CAP} characters. Chat-completion addresses are refused.",
        compactSignature = "web_request(url, method, headers, body)",
        touches = "Sends that call off the phone. Changes nothing stored on the phone.",
        leavesPhone = true,
        parametersJson = """{"type":"object","properties":{"method":{"type":"string","enum":["GET","POST","PUT","PATCH","DELETE","HEAD"],"description":"Defaults to GET."},"url":{"type":"string","description":"http or https address. Chat-completion addresses are refused."},"headers":{"type":"object","description":"Optional header names and values.","additionalProperties":{"type":"string"}},"body":{"type":"string","description":"Optional request body."}},"required":["url"]}""",
        defaultEnabled = false,
        approval = ApprovalPolicy.DYNAMIC_NETWORK,
    )

    val GENERATE_IMAGE = SpokeTool(
        id = SpokeToolId.GENERATE_IMAGE,
        title = "Generate image",
        functionName = "generate_image",
        userDescription = "Draws a picture by calling the installed image model, adapting prompt guidance to that model's token budget (e.g. 77-token CLIP cap) and supporting negative_prompt exclusions. /image and /draw still work when typed. Offered only while an image model is installed. The engine unloads the text model or keeps both, using the existing memory policy.",
        modelDescription = "Draws a picture. prompt is only the picture. Leave out the words draw and create an image. Put exclusions in negative_prompt.",
        compactSignature = "generate_image(prompt, negative_prompt?)",
        touches = "Runs the image model and saves the picture in this chat. Does not change other files.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"prompt":{"type":"string","description":"The picture to generate. The words draw and create an image are the request and stay out of this text."},"negative_prompt":{"type":"string","description":"Visual elements to avoid or exclude from the picture, e.g. 'people, text, watermark, blurry'."}},"required":["prompt"]}""",
        defaultEnabled = false,
    )

    val ASK_PICTURE = SpokeTool(
        id = SpokeToolId.ASK_PICTURE,
        title = "Ask about a picture",
        functionName = "ask_about_picture",
        userDescription = "Answers a question about the latest picture in this chat by calling the selected vision model. Offered only when the chat model cannot see pictures and a vision model is selected. Hidden when the chat model already sees the picture.",
        modelDescription = "Asks about the latest picture in this chat.",
        compactSignature = "ask_about_picture(question)",
        touches = "Reads one picture already in this chat. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"question":{"type":"string","description":"What to answer about the latest picture in this chat."}},"required":["question"]}""",
        defaultEnabled = false,
    )

    val ZOOM_IMAGE = SpokeTool(
        id = SpokeToolId.ZOOM_IMAGE,
        title = "Zoom image",
        functionName = "zoom_image",
        userDescription = "Crops 1 to 4 rectangular regions from an attached downscaled image (or a previously zoomed view) at higher detail. Also unlocks Pan image once a zoomed view is open.",
        modelDescription = "Crops 1 to 4 rectangular regions from a downscaled image or zoomed view at higher detail. Coordinates use normalized 0..1000 integers relative to source.",
        compactSignature = "zoom_image(source, regions)",
        touches = "Crops regions from an image already in this chat. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"source":{"type":"string","description":"Image or view ID to zoom into, such as image_1 or view_1."},"regions":{"type":"array","minItems":1,"maxItems":4,"items":{"type":"object","properties":{"left":{"type":"integer","description":"Left edge (0=left..1000=right)."},"top":{"type":"integer","description":"Top edge (0=top..1000=bottom)."},"right":{"type":"integer","description":"Right edge (0=left..1000=right)."},"bottom":{"type":"integer","description":"Bottom edge (0=top..1000=bottom)."}},"required":["left","top","right","bottom"]},"description":"1 to 4 normalized 0..1000 bounding boxes ((0,0)=top-left) to inspect."}},"required":["regions"]}""",
        defaultEnabled = false,
    )

    val ZOOM_POINT = SpokeTool(
        id = SpokeToolId.ZOOM_POINT,
        title = "Zoom point",
        functionName = "zoom_point",
        userDescription = "Crops 1 to 4 native-resolution views centered at normalized (x, y) points on an attached image. Easier for small models than estimating 4 box edges. Also unlocks Pan image once a zoomed view is open.",
        modelDescription = "Crops 1 to 4 views centered at normalized 0..1000 (x, y) points (omit zoom for full native resolution, or pass zoom > 1.0).",
        compactSignature = "zoom_point(source, points, zoom)",
        touches = "Crops centered regions from an image already in this chat. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"source":{"type":"string","description":"Image or view ID to zoom into, such as image_1 or view_1."},"points":{"type":"array","minItems":1,"maxItems":4,"items":{"type":"object","properties":{"x":{"type":"integer","description":"Horizontal center (0=left..1000=right)."},"y":{"type":"integer","description":"Vertical center (0=top..1000=bottom)."}},"required":["x","y"]},"description":"1 to 4 normalized 0..1000 center points ((0,0)=top-left) to inspect."},"zoom":{"type":"number","description":"Optional magnification factor > 1.0. Omit for 100% native resolution."}},"required":["points"]}""",
        defaultEnabled = false,
    )

    val ZOOM_TILE = SpokeTool(
        id = SpokeToolId.ZOOM_TILE,
        title = "Zoom tile",
        functionName = "zoom_tile",
        userDescription = "Crops 1 to 4 named grid tiles (3x3, 2x2, 3x1, or 1x3) from an attached image with overlap padding, avoiding coordinate estimation. Also unlocks Pan image once a zoomed view is open.",
        modelDescription = "Crops 1 to 4 named grid cells from a downscaled image or zoomed view at higher detail without coordinate math. Grids: 3x3 (top_left..bottom_right), 2x2 (top_left..bottom_right), 3x1 (top, middle, bottom), 1x3 (left, middle, right).",
        compactSignature = "zoom_tile(source, grid, cells)",
        touches = "Crops named grid regions from an image already in this chat. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"source":{"type":"string","description":"Image or view ID to zoom into, such as image_1 or view_1."},"grid":{"type":"string","enum":["3x3","2x2","3x1","1x3"],"description":"Grid layout. Defaults to 3x3."},"cells":{"type":"array","minItems":1,"maxItems":4,"items":{"type":"string"},"description":"1 to 4 cell names (e.g. center, bottom_right, top_left, bottom)."}},"required":["cells"]}""",
        defaultEnabled = false,
    )

    val PAN_IMAGE = SpokeTool(
        id = SpokeToolId.PAN_IMAGE,
        title = "Pan image",
        functionName = "pan_image",
        userDescription = "Shifts a zoomed image view to an adjacent area at the same zoom level (including diagonals).",
        modelDescription = "Shifts an existing zoomed view (view_1, view_2, ...) to an adjacent area at the same zoom level with slight overlap.",
        compactSignature = "pan_image(source, direction)",
        touches = "Crops an adjacent region from an image already in this chat. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"source":{"type":"string","description":"Zoomed view ID to pan from, such as view_1."},"direction":{"type":"string","enum":["up","down","left","right","up_left","up_right","down_left","down_right"],"description":"Direction to shift the zoomed viewport."}},"required":["source","direction"]}""",
        defaultEnabled = false,
        inSettings = false,
    )

    val RUN_JAVASCRIPT = SpokeTool(
        id = SpokeToolId.RUN_JAVASCRIPT,
        title = "JavaScript",
        functionName = "run_javascript",
        userDescription = "Runs one JavaScript program in an isolated process. The clock is UTC. Read a copied file with inputs[path] or open(path). Set outputs[path] to text. Print with console.log. There is no network and no host filesystem. A scratch value is not saved until Write file confirms.",
        modelDescription = "Runs one JavaScript program (UTC clock). Read a copied file with inputs[path] or open(path). Pass workspace paths in files. A missing name lists the keys in inputs. Set outputs[path] to text. The result names each created output. Print with console.log. No network and no host filesystem.",
        compactSignature = "run_javascript(code, files)",
        touches = "Runs a JavaScript program in an isolated process. Changes nothing until write file confirms.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"code":{"type":"string","description":"The JavaScript program. UTC clock. Read inputs[path] or open(path) for a file passed in files. Set outputs[path] to text. Print with console.log. No network and no host filesystem."},"files":{"type":"array","items":{"type":"string"},"description":"Workspace paths to copy in as inputs. Omit when the program needs no files."}},"required":["code"]}""",
        defaultEnabled = false,
    )

    val RUN_PYTHON = SpokeTool(
        id = SpokeToolId.RUN_PYTHON,
        title = "Python",
        functionName = "run_python",
        userDescription = "Runs one MicroPython script in an isolated process. The clock is UTC. math, json, re, collections, heapq, struct, hashlib, and time are available. There is no datetime, random, or network. Read a copied file with inputs[path] or open(path). Set outputs[path] to text. Print with print. A scratch value is not saved until Write file confirms.",
        modelDescription = "Runs one MicroPython script (UTC clock; stdlib has math, json, re, collections, heapq, struct, hashlib, time; no datetime, random, or network). Read a copied file with inputs[path] or open(path). Pass workspace paths in files. A missing name lists the keys in inputs. Set outputs[path] to text. The result names each created output. Print with print.",
        compactSignature = "run_python(code, files)",
        touches = "Runs a Python program in an isolated process. Changes nothing until write file confirms.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"code":{"type":"string","description":"One MicroPython script. UTC clock. Read inputs[path] or open(path) for a file passed in files. Set outputs[path] to text. Print with print. No datetime, random, or network."},"files":{"type":"array","items":{"type":"string"},"description":"Workspace paths to copy in as inputs. Omit when the program needs no files."}},"required":["code"]}""",
        defaultEnabled = false,
    )

    val LIST_FOLDER = SpokeTool(
        id = SpokeToolId.LIST_FOLDER,
        title = "List folder",
        functionName = "list_folder",
        userDescription = "Lists one folder inside the workspace. The path is relative to the folder you picked, such as notes or notes/2026. An empty path lists the workspace root. glob filters names, and ** walks into subfolders, such as **/*.kt. A directory name ends with a slash. At most ${WorkspaceTools.LIST_CAP} names.",
        modelDescription = "Lists one workspace folder. An empty path is the root. glob filters names, and ** walks into subfolders, such as **/*.kt. A directory name ends with /. At most ${WorkspaceTools.LIST_CAP} names.",
        compactSignature = "list_folder(path, glob)",
        touches = "Reads the folder the user picked. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"path":{"type":"string","description":"Folder relative to the workspace, such as notes. Empty lists the workspace root."},"glob":{"type":"string","description":"Optional name filter, such as *.kt or **/*.kt. ** walks into subfolders."}}}""",
        defaultEnabled = false,
        needsWorkspace = true,
    )

    val READ_FILE = SpokeTool(
        id = SpokeToolId.READ_FILE,
        title = "Read file",
        functionName = "read_file",
        userDescription = "Reads one text file inside the workspace. The path is relative, such as notes/today.txt. A leading slash or ./ is the workspace root. Each line is N|text under a header that names the range and when the page was cut. offset starts at 1. limit is how many lines. The page is cut to ${WorkspaceTools.READ_CAP} characters.",
        modelDescription = "Reads one workspace text file. Each line is N|text. The header names the line range, the total, and when the page was cut. offset starts at 1 and defaults to the start. limit is how many lines. The page is cut to ${WorkspaceTools.READ_CAP} characters. The next offset is the end line plus one.",
        compactSignature = "read_file(path, offset, limit)",
        touches = "Reads one file in the folder the user picked. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"path":{"type":"string","description":"File relative to the workspace, such as notes/today.txt. A leading / or ./ is the workspace root."},"offset":{"type":"integer","description":"First line to return. Starts at 1. Omit to read from the start."},"limit":{"type":"integer","description":"How many lines to return. Omit to fill the page."}},"required":["path"],"additionalProperties":false}""",
        defaultEnabled = false,
        needsWorkspace = true,
    )

    val SEARCH_FILES = SpokeTool(
        id = SpokeToolId.SEARCH_FILES,
        title = "Search in files",
        functionName = "search_files",
        userDescription = "Finds text in files inside the workspace. pattern is a regular expression, or the literal text when it is not valid. path limits the search to one folder. include is a glob such as *.kt. ignore_case defaults to true. Each hit is path:line: snippet. A file is read up to ${WorkspaceTools.READ_BYTES} bytes.",
        modelDescription = "Finds text in workspace files. pattern is a regular expression, or the literal text when it is not valid. An empty path searches the whole workspace. include is a glob such as *.kt. ignore_case defaults to true. Each hit is path:line: snippet.",
        compactSignature = "search_files(pattern, path, include)",
        touches = "Reads files in the folder the user picked. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"pattern":{"type":"string","description":"Regular expression to find. An invalid expression is matched as literal text."},"path":{"type":"string","description":"Folder relative to the workspace. Empty searches the whole workspace."},"include":{"type":"string","description":"Optional glob, such as *.kt. A pattern with no slash matches the file name."},"ignore_case":{"type":"boolean","description":"Match without case. Defaults to true."}},"required":["pattern"]}""",
        defaultEnabled = false,
        needsWorkspace = true,
    )

    val WRITE_FILE = SpokeTool(
        id = SpokeToolId.WRITE_FILE,
        title = "Write file",
        functionName = "write_file",
        userDescription = "Writes one text file inside the workspace. The path is relative. This creates the file or replaces it. The text is at most ${WorkspaceTools.WRITE_CAP} characters. You confirm before the file changes.",
        modelDescription = "Creates or replaces one workspace text file. The user confirms before the file changes.",
        compactSignature = "write_file(path, content)",
        touches = "Changes one file in the folder the user picked, after they confirm.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"path":{"type":"string","description":"File relative to the workspace, such as notes/today.txt."},"content":{"type":"string","description":"The full new text of the file."}},"required":["path","content"]}""",
        defaultEnabled = false,
        needsWorkspace = true,
        approval = ApprovalPolicy.ALWAYS_ASK,
    )

    val EDIT_FILE = SpokeTool(
        id = SpokeToolId.EDIT_FILE,
        title = "Edit file",
        functionName = "edit_file",
        userDescription = "Replaces an exact passage in a text file inside the workspace. Do not include the N| line-number prefix. replace_all replaces every match. Otherwise the passage must occur once. The replacement may be empty. The passage and the replacement are at most ${WorkspaceTools.WRITE_CAP} characters. The rest of the file stays. A file longer than ${WorkspaceTools.READ_BYTES} bytes is refused. You confirm before the file changes.",
        modelDescription = "Replaces an exact passage. old_string and new_string are file text, without the N| line-number prefix. replace_all replaces every match. Otherwise the passage must occur once. Both strings are at most ${WorkspaceTools.WRITE_CAP} characters. The rest of a longer file stays. The replacement may be empty. The user confirms before the file changes.",
        compactSignature = "edit_file(path, old_string, new_string, replace_all)",
        touches = "Changes one file in the folder the user picked, after they confirm.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"path":{"type":"string","description":"File relative to the workspace."},"old_string":{"type":"string","description":"The exact passage to replace. Do not include N| line-number prefixes. It must occur once unless replace_all is true."},"new_string":{"type":"string","description":"The replacement text. Do not include N| line-number prefixes. Empty removes the passage."},"replace_all":{"type":"boolean","description":"When true, replace every match. Defaults to false."}},"required":["path","old_string","new_string"]}""",
        defaultEnabled = false,
        needsWorkspace = true,
        approval = ApprovalPolicy.ALWAYS_ASK,
    )

    val CANVAS_WRITE = SpokeTool(
        id = SpokeToolId.CANVAS_WRITE,
        title = "Write canvas",
        functionName = "canvas_write",
        userDescription = "Creates or replaces this chat's interactive HTML canvas (index.html) for live preview. Edits in one turn commit together as one version.",
        modelDescription = "Write or replace chat canvas index.html.",
        compactSignature = "canvas_write(content, label)",
        touches = "Updates this chat's app-private interactive canvas draft.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"content":{"type":"string","description":"Full HTML document."},"label":{"type":"string","description":"Optional short version label."}},"required":["content"]}""",
        defaultEnabled = false,
        inSettings = false,
        approval = ApprovalPolicy.AUTO,
    )

    val CANVAS_EDIT = SpokeTool(
        id = SpokeToolId.CANVAS_EDIT,
        title = "Edit canvas",
        functionName = "canvas_edit",
        userDescription = "Applies a targeted exact-passage patch to this chat's interactive HTML canvas (index.html).",
        modelDescription = "Replace exact text in canvas index.html (no N| line prefixes).",
        compactSignature = "canvas_edit(old_text, new_text, replace_all)",
        touches = "Patches this chat's app-private interactive canvas draft.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"old_text":{"type":"string","description":"Exact text to replace."},"new_text":{"type":"string","description":"Replacement text."},"replace_all":{"type":"boolean","description":"Replace all matches."}},"required":["old_text","new_text"]}""",
        defaultEnabled = false,
        inSettings = false,
        approval = ApprovalPolicy.AUTO,
    )

    val CANVAS_READ = SpokeTool(
        id = SpokeToolId.CANVAS_READ,
        title = "Read canvas",
        functionName = "canvas_read",
        userDescription = "Reads line-numbered text from this chat's interactive HTML canvas (index.html).",
        modelDescription = "Read N|line slices of canvas index.html.",
        compactSignature = "canvas_read(offset, limit, version)",
        touches = "Reads this chat's app-private interactive canvas.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"offset":{"type":"integer","description":"1-based start line."},"limit":{"type":"integer","description":"Max lines."},"version":{"type":"integer","description":"Optional version number."}}}""",
        defaultEnabled = false,
        inSettings = false,
        approval = ApprovalPolicy.AUTO,
    )

    fun byFunction(name: String): SpokeTool? = CATALOG.firstOrNull { it.functionName == name }

    /** Rows in the Tools section, in catalog order. */
    val CATALOG = listOf(
        CLOCK,
        CALCULATOR,
        SEARCH_CHAT,
        SEARCH_ALL_CHATS,
        REMEMBER,
        RECALL_ALL,
        RECALL_ITEM,
        FORGET,
        ASK_USER,
        READ_CLIPBOARD,
        WRITE_CLIPBOARD,
        GET_LOCATION,
        SEARCH_CONTACTS,
        SEARCH_CALENDAR,
        READ_DOCUMENT,
        SEARCH_DOCUMENT,
        CANVAS_WRITE,
        CANVAS_EDIT,
        CANVAS_READ,
        GENERATE_IMAGE,
        ASK_PICTURE,
        ZOOM_IMAGE,
        ZOOM_POINT,
        ZOOM_TILE,
        PAN_IMAGE,
        RUN_JAVASCRIPT,
        RUN_PYTHON,
        LIST_FOLDER,
        READ_FILE,
        SEARCH_FILES,
        WRITE_FILE,
        EDIT_FILE,
        WEB_SEARCH,
        OPEN_PAGE,
        SEARCH_PAGE,
        READ_PAGE,
        VIEW_PAGE,
        SCROLL_PAGE,
        CLICK_PAGE,
        TYPE_PAGE,
        WEB_REQUEST,
    )

    fun clampRounds(value: Int): Int =
        if (value <= UNLIMITED_ROUNDS) UNLIMITED_ROUNDS else value.coerceIn(MIN_ROUNDS, MAX_ROUNDS)

    /** Workspace, Web, Code, or Canvas. Clock and the other chat tools have none, so the drawer does not list them. */
    fun toolboxCategory(id: SpokeToolId): ToolboxCategory? = when (id) {
        SpokeToolId.LIST_FOLDER,
        SpokeToolId.READ_FILE,
        SpokeToolId.SEARCH_FILES,
        SpokeToolId.WRITE_FILE,
        SpokeToolId.EDIT_FILE,
        -> ToolboxCategory.WORKSPACE
        SpokeToolId.WEB_SEARCH,
        SpokeToolId.OPEN_PAGE,
        SpokeToolId.VIEW_PAGE,
        SpokeToolId.WEB_REQUEST,
        -> ToolboxCategory.WEB
        SpokeToolId.RUN_JAVASCRIPT,
        SpokeToolId.RUN_PYTHON,
        -> ToolboxCategory.CODE
        SpokeToolId.CANVAS_WRITE,
        SpokeToolId.CANVAS_EDIT,
        SpokeToolId.CANVAS_READ,
        -> ToolboxCategory.CANVAS
        else -> null
    }

    fun toolsIn(category: ToolboxCategory): List<SpokeTool> =
        CATALOG.filter { toolboxCategory(it.id) == category }

    /** A category is on when its master gate is on. The badge and the settings master switch are one choice. */
    fun categoryOn(settings: SpokeToolSettings, category: ToolboxCategory): Boolean = when (category) {
        ToolboxCategory.WORKSPACE -> settings.workspaceAccess
        ToolboxCategory.WEB -> settings.webAccess
        ToolboxCategory.CODE -> settings.codeAccess
        ToolboxCategory.CANVAS -> settings.canvas
    }

    /** Turning a category on/off toggles its master gate without overwriting individual tool switches. */
    fun withCategory(settings: SpokeToolSettings, category: ToolboxCategory, on: Boolean): SpokeToolSettings {
        val mode = ApiScopeToggle.fromBoolean(on)
        val switched = when (category) {
            ToolboxCategory.WORKSPACE -> withWorkspaceAccessMode(settings, mode)
            ToolboxCategory.WEB -> withWebAccessMode(settings, mode)
            ToolboxCategory.CODE -> withCodeAccessMode(settings, mode)
            ToolboxCategory.CANVAS -> withCanvasMode(settings, mode)
        }
        return syncCategories(switched)
    }

    /** True when the Tools master switch is effectively active for the loaded model. */
    fun isQuickToolsActive(settings: SpokeToolSettings, localModel: Boolean): Boolean =
        isMasterActive(settings, localModel)

    /**
     * True when [category] is effectively active for the loaded model (requires Tools master active,
     * the category gate active, and for gated categories at least one sub-tool active).
     */
    fun isQuickCategoryActive(
        settings: SpokeToolSettings,
        category: ToolboxCategory,
        localModel: Boolean,
    ): Boolean {
        if (!isMasterActive(settings, localModel)) return false
        return when (category) {
            ToolboxCategory.WEB -> isWebAccessActive(settings, localModel) &&
                listOf(
                    SpokeToolId.WEB_SEARCH,
                    SpokeToolId.OPEN_PAGE,
                    SpokeToolId.VIEW_PAGE,
                    SpokeToolId.WEB_REQUEST,
                ).any { savedMode(settings, it).isActive(localModel) }
            ToolboxCategory.WORKSPACE -> isWorkspaceAccessActive(settings, localModel) &&
                listOf(
                    SpokeToolId.LIST_FOLDER,
                    SpokeToolId.READ_FILE,
                    SpokeToolId.SEARCH_FILES,
                    SpokeToolId.WRITE_FILE,
                    SpokeToolId.EDIT_FILE,
                ).any { savedMode(settings, it).isActive(localModel) }
            ToolboxCategory.CODE -> isCodeAccessActive(settings, localModel) &&
                listOf(
                    SpokeToolId.RUN_JAVASCRIPT,
                    SpokeToolId.RUN_PYTHON,
                ).any { savedMode(settings, it).isActive(localModel) }
            ToolboxCategory.CANVAS -> isCanvasActive(settings, localModel)
        }
    }

    /**
     * Quick-drawer toggle for the Tools master badge: turns OFF if currently active for [localModel],
     * otherwise sets Tools master to `ON` and promotes any `API`-scoped non-category built-in tools
     * (and `documents`) to `ON` when [localModel] is true.
     */
    fun withQuickMasterToggle(settings: SpokeToolSettings, localModel: Boolean): SpokeToolSettings {
        if (isQuickToolsActive(settings, localModel)) {
            return withMasterMode(settings, ApiScopeToggle.OFF)
        }
        var next = withMasterMode(settings, ApiScopeToggle.ON)
        if (localModel) {
            for (tool in CATALOG) {
                if (tool.inSettings && toolboxCategory(tool.id) == null && savedMode(next, tool.id) == ApiScopeToggle.API) {
                    next = withMode(next, tool.id, ApiScopeToggle.ON)
                }
            }
            if (documentsMode(next) == ApiScopeToggle.API) {
                next = withDocumentsMode(next, ApiScopeToggle.ON)
            }
        }
        return normalize(next)
    }

    /**
     * Quick-drawer toggle for a category badge: turns the category gate OFF if currently active for
     * [localModel], otherwise ensures Tools master is `ON`, sets the category gate to `ON`, overrides
     * `API`-only locks to `ON`, and unlocks core sub-tools so one tap is immediately effective.
     */
    fun withQuickCategoryToggle(
        settings: SpokeToolSettings,
        category: ToolboxCategory,
        localModel: Boolean,
    ): SpokeToolSettings {
        if (isQuickCategoryActive(settings, category, localModel)) {
            return withCategory(settings, category, false)
        }
        var next = if (!isMasterActive(settings, localModel)) {
            withMasterMode(settings, ApiScopeToggle.ON)
        } else {
            settings
        }
        next = when (category) {
            ToolboxCategory.WEB -> {
                next = withWebAccessMode(next, ApiScopeToggle.ON)
                next = withMode(next, SpokeToolId.WEB_SEARCH, ApiScopeToggle.ON)
                next = withMode(next, SpokeToolId.OPEN_PAGE, ApiScopeToggle.ON)
                if (localModel) {
                    for (id in listOf(SpokeToolId.VIEW_PAGE, SpokeToolId.WEB_REQUEST)) {
                        if (savedMode(next, id) == ApiScopeToggle.API) {
                            next = withMode(next, id, ApiScopeToggle.ON)
                        }
                    }
                }
                next
            }
            ToolboxCategory.WORKSPACE -> {
                next = withWorkspaceAccessMode(next, ApiScopeToggle.ON)
                val wsIds = listOf(
                    SpokeToolId.LIST_FOLDER,
                    SpokeToolId.READ_FILE,
                    SpokeToolId.SEARCH_FILES,
                    SpokeToolId.WRITE_FILE,
                    SpokeToolId.EDIT_FILE,
                )
                if (localModel) {
                    for (id in wsIds) {
                        if (savedMode(next, id) == ApiScopeToggle.API) {
                            next = withMode(next, id, ApiScopeToggle.ON)
                        }
                    }
                }
                if (wsIds.none { savedMode(next, it).isActive(localModel) }) {
                    for (id in wsIds) {
                        next = withMode(next, id, ApiScopeToggle.ON)
                    }
                }
                next
            }
            ToolboxCategory.CODE -> {
                next = withCodeAccessMode(next, ApiScopeToggle.ON)
                val codeIds = listOf(SpokeToolId.RUN_JAVASCRIPT, SpokeToolId.RUN_PYTHON)
                if (localModel) {
                    for (id in codeIds) {
                        if (savedMode(next, id) == ApiScopeToggle.API) {
                            next = withMode(next, id, ApiScopeToggle.ON)
                        }
                    }
                }
                if (codeIds.none { savedMode(next, it).isActive(localModel) }) {
                    for (id in codeIds) {
                        next = withMode(next, id, ApiScopeToggle.ON)
                    }
                }
                next
            }
            ToolboxCategory.CANVAS -> withCanvasMode(next, ApiScopeToggle.ON)
        }
        return normalize(next)
    }

    /** The Tools badge is on only when Workspace, Web, and Code are all on. */
    fun allCategoriesOn(settings: SpokeToolSettings): Boolean =
        ToolboxCategory.entries.all { categoryOn(settings, it) }

    fun anyCategoryOn(settings: SpokeToolSettings): Boolean =
        ToolboxCategory.entries.any { categoryOn(settings, it) }

    /** Master is on and at least one saved tool switch or extra tool is enabled. Saved switches are not rewritten. */
    fun anyToolEnabled(
        settings: SpokeToolSettings,
        extraTools: List<OfferedTool> = emptyList(),
        localModel: Boolean = false,
    ): Boolean = isMasterActive(settings, localModel) &&
        (CATALOG.any { savedMode(settings, it.id).isActive(localModel) } || extraTools.isNotEmpty())

    fun withAllCategories(settings: SpokeToolSettings, on: Boolean): SpokeToolSettings =
        ToolboxCategory.entries.fold(settings) { acc, category -> withCategory(acc, category, on) }

    fun normalize(settings: SpokeToolSettings): SpokeToolSettings {
        val cleaned = cleanApiOnlyKeys(
            settings.copy(
                maxRounds = clampRounds(settings.maxRounds),
                webSearchMaxResults = WebTools.clampResults(settings.webSearchMaxResults),
            ),
        )
        return syncCategories(cleaned)
    }

    private fun cleanApiOnlyKeys(settings: SpokeToolSettings): SpokeToolSettings {
        if (settings.apiOnlyKeys.isEmpty()) return settings
        val kept = settings.apiOnlyKeys.filterTo(LinkedHashSet()) { key ->
            key in TOGGLE_KEYS && flagForKey(settings, key)
        }
        return if (kept == settings.apiOnlyKeys) settings else settings.copy(apiOnlyKeys = kept)
    }

    fun prefKey(id: SpokeToolId): String = when (id) {
        SpokeToolId.CLOCK -> KEY_CLOCK
        SpokeToolId.CALCULATOR -> KEY_CALCULATOR
        SpokeToolId.SEARCH_CHAT -> KEY_SEARCH_CHAT
        SpokeToolId.SEARCH_ALL_CHATS -> KEY_SEARCH_ALL_CHATS
        SpokeToolId.REMEMBER -> KEY_REMEMBER
        SpokeToolId.RECALL_ALL -> KEY_RECALL_ALL
        SpokeToolId.RECALL_ITEM -> KEY_RECALL_ITEM
        SpokeToolId.FORGET -> KEY_FORGET
        SpokeToolId.ASK_USER -> KEY_ASK_USER
        SpokeToolId.READ_CLIPBOARD -> KEY_READ_CLIPBOARD
        SpokeToolId.WRITE_CLIPBOARD -> KEY_WRITE_CLIPBOARD
        SpokeToolId.GET_LOCATION -> KEY_LOCATION
        SpokeToolId.SEARCH_CONTACTS -> KEY_SEARCH_CONTACTS
        SpokeToolId.SEARCH_CALENDAR -> KEY_SEARCH_CALENDAR
        SpokeToolId.READ_DOCUMENT,
        SpokeToolId.SEARCH_DOCUMENT,
        -> KEY_DOCUMENTS
        SpokeToolId.WEB_SEARCH -> KEY_WEB_SEARCH
        SpokeToolId.OPEN_PAGE,
        SpokeToolId.SEARCH_PAGE,
        SpokeToolId.READ_PAGE,
        -> KEY_OPEN_PAGE
        SpokeToolId.VIEW_PAGE,
        SpokeToolId.SCROLL_PAGE,
        SpokeToolId.CLICK_PAGE,
        SpokeToolId.TYPE_PAGE,
        -> KEY_VIEW_PAGE
        SpokeToolId.WEB_REQUEST -> KEY_WEB_REQUEST
        SpokeToolId.GENERATE_IMAGE -> KEY_GENERATE_IMAGE
        SpokeToolId.ASK_PICTURE -> KEY_ASK_PICTURE
        SpokeToolId.ZOOM_IMAGE,
        SpokeToolId.PAN_IMAGE,
        -> KEY_ZOOM_IMAGE
        SpokeToolId.ZOOM_POINT -> KEY_ZOOM_POINT
        SpokeToolId.ZOOM_TILE -> KEY_ZOOM_TILE
        SpokeToolId.RUN_JAVASCRIPT -> KEY_RUN_JAVASCRIPT
        SpokeToolId.RUN_PYTHON -> KEY_RUN_PYTHON
        SpokeToolId.LIST_FOLDER -> KEY_LIST_FOLDER
        SpokeToolId.READ_FILE -> KEY_READ_FILE
        SpokeToolId.SEARCH_FILES -> KEY_SEARCH_FILES
        SpokeToolId.WRITE_FILE -> KEY_WRITE_FILE
        SpokeToolId.EDIT_FILE -> KEY_EDIT_FILE
        SpokeToolId.CANVAS_WRITE,
        SpokeToolId.CANVAS_EDIT,
        SpokeToolId.CANVAS_READ,
        -> KEY_CANVAS
    }

    fun masterMode(settings: SpokeToolSettings): ApiScopeToggle =
        modeForFlag(settings.master, KEY_MASTER, settings.apiOnlyKeys)

    fun withMasterMode(settings: SpokeToolSettings, mode: ApiScopeToggle): SpokeToolSettings =
        settings.copy(
            master = mode.isEnabled(),
            apiOnlyKeys = updatedApiKeys(settings.apiOnlyKeys, KEY_MASTER, mode),
        )

    fun isMasterActive(settings: SpokeToolSettings, localModel: Boolean): Boolean =
        masterMode(settings).isActive(localModel)

    fun webAccessMode(settings: SpokeToolSettings): ApiScopeToggle =
        modeForFlag(settings.webAccess, KEY_WEB_ACCESS, settings.apiOnlyKeys)

    fun withWebAccessMode(settings: SpokeToolSettings, mode: ApiScopeToggle): SpokeToolSettings =
        settings.copy(
            webAccess = mode.isEnabled(),
            apiOnlyKeys = updatedApiKeys(settings.apiOnlyKeys, KEY_WEB_ACCESS, mode),
        )

    fun isWebAccessActive(settings: SpokeToolSettings, localModel: Boolean): Boolean =
        webAccessMode(settings).isActive(localModel)

    fun workspaceAccessMode(settings: SpokeToolSettings): ApiScopeToggle =
        modeForFlag(settings.workspaceAccess, KEY_WORKSPACE_ACCESS, settings.apiOnlyKeys)

    fun withWorkspaceAccessMode(settings: SpokeToolSettings, mode: ApiScopeToggle): SpokeToolSettings =
        settings.copy(
            workspaceAccess = mode.isEnabled(),
            categoryWorkspace = mode.isEnabled(),
            apiOnlyKeys = updatedApiKeys(settings.apiOnlyKeys, KEY_WORKSPACE_ACCESS, mode),
        )

    fun isWorkspaceAccessActive(settings: SpokeToolSettings, localModel: Boolean): Boolean =
        workspaceAccessMode(settings).isActive(localModel)

    fun codeAccessMode(settings: SpokeToolSettings): ApiScopeToggle =
        modeForFlag(settings.codeAccess, KEY_CODE_ACCESS, settings.apiOnlyKeys)

    fun withCodeAccessMode(settings: SpokeToolSettings, mode: ApiScopeToggle): SpokeToolSettings =
        settings.copy(
            codeAccess = mode.isEnabled(),
            categoryCode = mode.isEnabled(),
            apiOnlyKeys = updatedApiKeys(settings.apiOnlyKeys, KEY_CODE_ACCESS, mode),
        )

    fun isCodeAccessActive(settings: SpokeToolSettings, localModel: Boolean): Boolean =
        codeAccessMode(settings).isActive(localModel)

    fun documentsMode(settings: SpokeToolSettings): ApiScopeToggle =
        modeForFlag(settings.documents, KEY_DOCUMENTS, settings.apiOnlyKeys)

    fun withDocumentsMode(settings: SpokeToolSettings, mode: ApiScopeToggle): SpokeToolSettings =
        settings.copy(
            documents = mode.isEnabled(),
            apiOnlyKeys = updatedApiKeys(settings.apiOnlyKeys, KEY_DOCUMENTS, mode),
        )

    fun isDocumentsActive(settings: SpokeToolSettings, localModel: Boolean): Boolean =
        documentsMode(settings).isActive(localModel)

    fun canvasMode(settings: SpokeToolSettings): ApiScopeToggle =
        modeForFlag(settings.canvas, KEY_CANVAS, settings.apiOnlyKeys)

    fun withCanvasMode(settings: SpokeToolSettings, mode: ApiScopeToggle): SpokeToolSettings =
        settings.copy(
            canvas = mode.isEnabled(),
            apiOnlyKeys = updatedApiKeys(settings.apiOnlyKeys, KEY_CANVAS, mode),
        )

    fun isCanvasActive(settings: SpokeToolSettings, localModel: Boolean): Boolean =
        canvasMode(settings).isActive(localModel)

    fun withDeferredDiscoveryMode(settings: SpokeToolSettings, mode: LocalScopeToggle): SpokeToolSettings =
        settings.copy(deferredDiscovery = mode)

    fun isAlwaysApproved(settings: SpokeToolSettings, functionName: String): Boolean =
        functionName in settings.alwaysApprovedTools

    fun withAlwaysApproved(
        settings: SpokeToolSettings,
        functionName: String,
        approved: Boolean,
    ): SpokeToolSettings {
        val next = if (approved) {
            settings.alwaysApprovedTools + functionName
        } else {
            settings.alwaysApprovedTools - functionName
        }
        return settings.copy(alwaysApprovedTools = next)
    }

    fun savedMode(settings: SpokeToolSettings, id: SpokeToolId): ApiScopeToggle =
        modeForFlag(saved(settings, id), prefKey(id), settings.apiOnlyKeys)

    fun withMode(settings: SpokeToolSettings, id: SpokeToolId, mode: ApiScopeToggle): SpokeToolSettings =
        withEnabledFlag(settings, id, mode.isEnabled()).copy(
            apiOnlyKeys = updatedApiKeys(settings.apiOnlyKeys, prefKey(id), mode),
        )

    fun enabledForModel(
        settings: SpokeToolSettings,
        id: SpokeToolId,
        localModel: Boolean,
    ): Boolean {
        if (!savedMode(settings, id).isActive(localModel)) return false
        return when (id) {
            SpokeToolId.WEB_SEARCH,
            SpokeToolId.OPEN_PAGE,
            SpokeToolId.SEARCH_PAGE,
            SpokeToolId.READ_PAGE,
            SpokeToolId.VIEW_PAGE,
            SpokeToolId.SCROLL_PAGE,
            SpokeToolId.CLICK_PAGE,
            SpokeToolId.TYPE_PAGE,
            SpokeToolId.WEB_REQUEST,
            -> isWebAccessActive(settings, localModel)
            SpokeToolId.LIST_FOLDER,
            SpokeToolId.READ_FILE,
            SpokeToolId.SEARCH_FILES,
            SpokeToolId.WRITE_FILE,
            SpokeToolId.EDIT_FILE,
            -> isWorkspaceAccessActive(settings, localModel) && settings.workspaceUri.isNotBlank()
            SpokeToolId.RUN_JAVASCRIPT,
            SpokeToolId.RUN_PYTHON,
            -> isCodeAccessActive(settings, localModel)
            else -> true
        }
    }

    private fun modeForFlag(
        enabled: Boolean,
        key: String,
        apiOnlyKeys: Set<String>,
    ): ApiScopeToggle = when {
        !enabled -> ApiScopeToggle.OFF
        key in apiOnlyKeys -> ApiScopeToggle.API
        else -> ApiScopeToggle.ON
    }

    private fun updatedApiKeys(
        existing: Set<String>,
        key: String,
        mode: ApiScopeToggle,
    ): Set<String> = when (mode) {
        ApiScopeToggle.API -> existing + key
        ApiScopeToggle.OFF, ApiScopeToggle.ON -> existing - key
    }

    private val TOGGLE_KEYS: List<String> by lazy {
        (listOf(KEY_MASTER, KEY_DOCUMENTS, KEY_CANVAS, KEY_WEB_ACCESS, KEY_WORKSPACE_ACCESS, KEY_CODE_ACCESS) + CATALOG.map { prefKey(it.id) }).distinct()
    }

    private fun flagForKey(settings: SpokeToolSettings, key: String): Boolean = when (key) {
        KEY_MASTER -> settings.master
        KEY_CLOCK -> settings.clock
        KEY_CALCULATOR -> settings.calculator
        KEY_SEARCH_CHAT -> settings.searchChat
        KEY_SEARCH_ALL_CHATS -> settings.searchAllChats
        KEY_REMEMBER -> settings.remember
        KEY_RECALL_ALL -> settings.recallAll
        KEY_RECALL_ITEM -> settings.recallItem
        KEY_FORGET -> settings.forget
        KEY_ASK_USER -> settings.askUser
        KEY_READ_CLIPBOARD -> settings.readClipboard
        KEY_WRITE_CLIPBOARD -> settings.writeClipboard
        KEY_LOCATION -> settings.location
        KEY_SEARCH_CONTACTS -> settings.searchContacts
        KEY_SEARCH_CALENDAR -> settings.searchCalendar
        KEY_DOCUMENTS -> settings.documents
        KEY_CANVAS -> settings.canvas
        KEY_WEB_ACCESS -> settings.webAccess
        KEY_WORKSPACE_ACCESS -> settings.workspaceAccess
        KEY_CODE_ACCESS -> settings.codeAccess
        KEY_WEB_SEARCH -> settings.webSearch
        KEY_OPEN_PAGE -> settings.openPage
        KEY_VIEW_PAGE -> settings.viewPage
        KEY_WEB_REQUEST -> settings.webRequest
        KEY_GENERATE_IMAGE -> settings.generateImage
        KEY_ASK_PICTURE -> settings.askPicture
        KEY_ZOOM_IMAGE -> settings.zoomImage
        KEY_ZOOM_POINT -> settings.zoomPoint
        KEY_ZOOM_TILE -> settings.zoomTile
        KEY_RUN_JAVASCRIPT -> settings.runJavascript
        KEY_RUN_PYTHON -> settings.runPython
        KEY_LIST_FOLDER -> settings.listFolder
        KEY_READ_FILE -> settings.readFile
        KEY_SEARCH_FILES -> settings.searchFiles
        KEY_WRITE_FILE -> settings.writeFile
        KEY_EDIT_FILE -> settings.editFile
        else -> false
    }

    private fun syncCategories(settings: SpokeToolSettings): SpokeToolSettings = settings.copy(
        categoryWorkspace = categoryOn(settings, ToolboxCategory.WORKSPACE),
        categoryWeb = categoryOn(settings, ToolboxCategory.WEB),
        categoryCode = categoryOn(settings, ToolboxCategory.CODE),
    )

    /** A local model at or under this window keeps Calculator and skips Python for that turn. */
    const val SMALL_CONTEXT = 16_384

    /**
     * Tools this turn may offer. Empty when the master switch is off, or when the
     * loaded template reports that it cannot call tools. Saved switches are unchanged.
     * On a local model, Python and JavaScript are not both offered. Python wins when
     * both switches are on, and it takes Calculator's place. At or under [SMALL_CONTEXT],
     * that turn keeps Calculator and omits Python.
     * A toolbox category is on when one of its tools is on, and that is the same choice as the badge.
     */
    fun offered(
        settings: SpokeToolSettings,
        templateSupportsTools: Boolean,
        pictures: PictureAvailability = PictureAvailability(),
        factsInPrompt: Boolean = false,
        contextTokens: Int = 0,
        localModel: Boolean = false,
        documentsInChat: Boolean = false,
        pagesOpenedInChat: Boolean = true,
        canvasActiveInChat: Boolean = true,
        viewedPageActive: Boolean = true,
    ): List<SpokeTool> {
        if (!templateSupportsTools || !isMasterActive(settings, localModel)) return emptyList()
        val enabled = CATALOG.filter { tool ->
            val category = toolboxCategory(tool.id)
            if (category != null && !categoryOn(settings, category)) return@filter false
            if (factsInPrompt && (tool.id == SpokeToolId.RECALL_ALL || tool.id == SpokeToolId.RECALL_ITEM)) {
                return@filter false
            }
            val modeActive = savedMode(settings, tool.id).isActive(localModel)
            when (tool.id) {
                SpokeToolId.GENERATE_IMAGE -> modeActive && pictures.imageModelInstalled
                SpokeToolId.ASK_PICTURE ->
                    modeActive && !pictures.centerSeesImages && pictures.visionModelSelected
                SpokeToolId.ZOOM_IMAGE ->
                    modeActive && pictures.centerSeesImages && pictures.hasDownscaledImage
                SpokeToolId.ZOOM_POINT ->
                    modeActive && pictures.centerSeesImages && pictures.hasDownscaledImage
                SpokeToolId.ZOOM_TILE ->
                    modeActive && pictures.centerSeesImages && pictures.hasDownscaledImage
                SpokeToolId.PAN_IMAGE -> {
                    val zoomActive = modeActive ||
                        savedMode(settings, SpokeToolId.ZOOM_POINT).isActive(localModel) ||
                        savedMode(settings, SpokeToolId.ZOOM_TILE).isActive(localModel)
                    zoomActive && pictures.centerSeesImages && pictures.hasZoomedView
                }
                SpokeToolId.SEARCH_PAGE,
                SpokeToolId.READ_PAGE,
                -> isWebAccessActive(settings, localModel) && modeActive && pagesOpenedInChat
                SpokeToolId.VIEW_PAGE,
                -> isWebAccessActive(settings, localModel) && modeActive && pictures.centerSeesImages && !localModel
                SpokeToolId.SCROLL_PAGE,
                SpokeToolId.CLICK_PAGE,
                SpokeToolId.TYPE_PAGE,
                -> isWebAccessActive(settings, localModel) && modeActive && pictures.centerSeesImages && !localModel && viewedPageActive
                SpokeToolId.READ_DOCUMENT,
                SpokeToolId.SEARCH_DOCUMENT,
                -> isDocumentsActive(settings, localModel) && documentsInChat
                SpokeToolId.CANVAS_WRITE,
                -> isCanvasActive(settings, localModel)
                SpokeToolId.CANVAS_EDIT,
                SpokeToolId.CANVAS_READ,
                -> isCanvasActive(settings, localModel) && canvasActiveInChat
                else -> enabledForModel(settings, tool.id, localModel)
            }
        }
        val customized = pictures.imageModelProfile?.let { profile ->
            enabled.map { tool ->
                if (tool.id == SpokeToolId.GENERATE_IMAGE) {
                    tool.copy(
                        modelDescription = ImagePromptSkill.toolModelDescription(profile),
                        parametersJson = ImagePromptSkill.toolParametersJson(profile),
                    )
                } else {
                    tool
                }
            }
        } ?: enabled
        return dietCode(customized, contextTokens, localModel)
    }

    /**
     * One code tool on a local model. A Web API turn keeps every enabled code tool.
     * Calculator is omitted only while Python is actually offered.
     */
    private fun dietCode(tools: List<SpokeTool>, contextTokens: Int, localModel: Boolean): List<SpokeTool> {
        val pythonOn = tools.any { it.id == SpokeToolId.RUN_PYTHON }
        if (!localModel) {
            return if (pythonOn) tools.filter { it.id != SpokeToolId.CALCULATOR } else tools
        }
        val offerPython = pythonOn && contextTokens > SMALL_CONTEXT
        return tools.filter { tool ->
            when (tool.id) {
                SpokeToolId.RUN_JAVASCRIPT -> !pythonOn
                SpokeToolId.RUN_PYTHON -> offerPython
                SpokeToolId.CALCULATOR -> !offerPython
                else -> true
            }
        }
    }

    /**
     * How [tool] reaches the loaded model, or null when this row is not a context decision.
     * Null covers no loaded model, the master switch off, a template that cannot call tools,
     * a switch that is off, and a category, web, workspace, or picture gate.
     * [compactNames] are tools the model receives only as a compact signature on `use_extra_tool`.
     * That set is empty until tool tiers. Read document, Search document, Search page, and Read page
     * use that signature when their names are in the set. A chat with no cached document is a gate, not a mark.
     * Web access off is a gate for Search page and Read page, the same as Open page.
     * Saved switches are not changed.
     */
    fun contextDelivery(
        tool: SpokeTool,
        settings: SpokeToolSettings,
        templateSupportsTools: Boolean,
        pictures: PictureAvailability = PictureAvailability(),
        factsInPrompt: Boolean = false,
        contextTokens: Int = 0,
        localModel: Boolean = false,
        modelLoaded: Boolean = false,
        compactNames: Set<String> = emptySet(),
        documentsInChat: Boolean = false,
        pagesOpenedInChat: Boolean = true,
        canvasActiveInChat: Boolean = true,
        viewedPageActive: Boolean = true,
    ): SchemaDelivery? {
        if (!modelLoaded || !templateSupportsTools || !settings.master) return null
        if (!saved(settings, tool.id)) return null
        val category = toolboxCategory(tool.id)
        if (category != null && !categoryOn(settings, category)) return null
        if (tool.leavesPhone && !settings.webAccess) return null
        if ((tool.id == SpokeToolId.SEARCH_PAGE ||
                tool.id == SpokeToolId.READ_PAGE ||
                tool.id == SpokeToolId.SCROLL_PAGE ||
                tool.id == SpokeToolId.CLICK_PAGE ||
                tool.id == SpokeToolId.TYPE_PAGE) &&
            !settings.webAccess
        ) {
            return null
        }
        if ((tool.id == SpokeToolId.SEARCH_PAGE || tool.id == SpokeToolId.READ_PAGE) && !pagesOpenedInChat) {
            return null
        }
        if ((tool.id == SpokeToolId.VIEW_PAGE ||
                tool.id == SpokeToolId.SCROLL_PAGE ||
                tool.id == SpokeToolId.CLICK_PAGE ||
                tool.id == SpokeToolId.TYPE_PAGE) &&
            (!pictures.centerSeesImages || localModel)
        ) {
            return null
        }
        if ((tool.id == SpokeToolId.SCROLL_PAGE ||
                tool.id == SpokeToolId.CLICK_PAGE ||
                tool.id == SpokeToolId.TYPE_PAGE) &&
            !viewedPageActive
        ) {
            return null
        }
        if ((tool.id == SpokeToolId.CANVAS_EDIT || tool.id == SpokeToolId.CANVAS_READ) && !canvasActiveInChat) {
            return null
        }
        if (tool.needsWorkspace && settings.workspaceUri.isBlank()) return null
        if (tool.documentReader && !documentsInChat) return null
        if (localModel && isApiScopedFor(settings, tool)) {
            return SchemaDelivery.OMITTED
        }
        val included = offered(
            settings,
            templateSupportsTools = true,
            pictures,
            factsInPrompt,
            contextTokens,
            localModel,
            documentsInChat,
            pagesOpenedInChat,
            canvasActiveInChat,
            viewedPageActive,
        ).any { it.id == tool.id }
        if (!included) {
            if (tool.id == SpokeToolId.GENERATE_IMAGE ||
                tool.id == SpokeToolId.ASK_PICTURE ||
                tool.id == SpokeToolId.ZOOM_IMAGE ||
                tool.id == SpokeToolId.ZOOM_POINT ||
                tool.id == SpokeToolId.ZOOM_TILE ||
                tool.id == SpokeToolId.PAN_IMAGE
            ) return null
            return SchemaDelivery.OMITTED
        }
        if (tool.functionName in compactNames) return SchemaDelivery.COMPACT
        return SchemaDelivery.FULL
    }

    /** The info dialog sentence for how this model receives the tool. */
    fun contextMark(delivery: SchemaDelivery): String = when (delivery) {
        SchemaDelivery.FULL ->
            "This model is given the full instructions for how to call this tool."
        SchemaDelivery.COMPACT ->
            "Deferred (on-demand): this model receives only a one-line summary until it calls load_tools to inspect full parameters."
        SchemaDelivery.OMITTED ->
            "This model is not offered this tool for the current chat. The switch stays where you set it."
    }

    private fun isApiScopedFor(settings: SpokeToolSettings, tool: SpokeTool): Boolean {
        val isWebTool = tool.leavesPhone ||
            tool.id == SpokeToolId.SEARCH_PAGE ||
            tool.id == SpokeToolId.READ_PAGE ||
            tool.id == SpokeToolId.SCROLL_PAGE ||
            tool.id == SpokeToolId.CLICK_PAGE ||
            tool.id == SpokeToolId.TYPE_PAGE
        return masterMode(settings) == ApiScopeToggle.API ||
            (isWebTool && webAccessMode(settings) == ApiScopeToggle.API) ||
            (tool.needsWorkspace && workspaceAccessMode(settings) == ApiScopeToggle.API) ||
            ((tool.id == SpokeToolId.RUN_JAVASCRIPT || tool.id == SpokeToolId.RUN_PYTHON) &&
                codeAccessMode(settings) == ApiScopeToggle.API) ||
            savedMode(settings, tool.id) == ApiScopeToggle.API
    }

    /**
     * Why an omitted tool is left out, in the words the info dialog shows in amber.
     * Null when this tool is not omitted for context.
     */
    fun omissionReason(
        tool: SpokeTool,
        settings: SpokeToolSettings,
        factsInPrompt: Boolean = false,
        contextTokens: Int = 0,
        localModel: Boolean = false,
    ): String? {
        if (localModel && isApiScopedFor(settings, tool)) {
            return "Set to API only. Offered on Web API models and omitted on on-device models."
        }
        if (factsInPrompt && (tool.id == SpokeToolId.RECALL_ALL || tool.id == SpokeToolId.RECALL_ITEM)) {
            return "Your saved facts are short enough to include with every message, so this model already has them and does not need to look them up. Remember can still save a new fact, and Forget can still delete one. If the list grows too long to include, Recall all and Recall item are offered again."
        }
        val pythonOn = settings.runPython && categoryOn(settings, ToolboxCategory.CODE)
        if (!pythonOn) return null
        if (tool.id == SpokeToolId.RUN_PYTHON && localModel && contextTokens <= SMALL_CONTEXT) {
            return "This on-device model's context window is 16k or smaller. That is how much text it can hold in one chat. Python is left out so Calculator can stay. A model with a larger context window offers Python instead."
        }
        if (tool.id == SpokeToolId.RUN_JAVASCRIPT && localModel) {
            return "An on-device model is offered one code tool. Python is turned on, so JavaScript is left out. Turn Python off to offer JavaScript."
        }
        val pythonOffered = if (localModel) contextTokens > SMALL_CONTEXT else true
        if (tool.id == SpokeToolId.CALCULATOR && pythonOffered) {
            return "Python is offered for this model, and it can do this math, so Calculator is left out. Turn Python off to offer Calculator again."
        }
        return null
    }

    /** The row icon is for a schema this model does not receive in full. */
    fun showsContextMark(delivery: SchemaDelivery): Boolean = delivery != SchemaDelivery.FULL

    fun infoWithContext(tool: SpokeTool, delivery: SchemaDelivery?): String {
        if (delivery == null) return tool.infoBody()
        return tool.infoBody() + "\n\n" + contextMark(delivery)
    }

    /** The stored switch, including a web tool whose gate is off. */
    fun saved(settings: SpokeToolSettings, id: SpokeToolId): Boolean = when (id) {
        SpokeToolId.CLOCK -> settings.clock
        SpokeToolId.CALCULATOR -> settings.calculator
        SpokeToolId.SEARCH_CHAT -> settings.searchChat
        SpokeToolId.SEARCH_ALL_CHATS -> settings.searchAllChats
        SpokeToolId.REMEMBER -> settings.remember
        SpokeToolId.RECALL_ALL -> settings.recallAll
        SpokeToolId.RECALL_ITEM -> settings.recallItem
        SpokeToolId.FORGET -> settings.forget
        SpokeToolId.ASK_USER -> settings.askUser
        SpokeToolId.READ_CLIPBOARD -> settings.readClipboard
        SpokeToolId.WRITE_CLIPBOARD -> settings.writeClipboard
        SpokeToolId.GET_LOCATION -> settings.location
        SpokeToolId.SEARCH_CONTACTS -> settings.searchContacts
        SpokeToolId.SEARCH_CALENDAR -> settings.searchCalendar
        SpokeToolId.READ_DOCUMENT -> settings.documents
        SpokeToolId.SEARCH_DOCUMENT -> settings.documents
        SpokeToolId.WEB_SEARCH -> settings.webSearch
        SpokeToolId.OPEN_PAGE -> settings.openPage
        SpokeToolId.SEARCH_PAGE -> settings.openPage
        SpokeToolId.READ_PAGE -> settings.openPage
        SpokeToolId.VIEW_PAGE -> settings.viewPage
        SpokeToolId.SCROLL_PAGE -> settings.viewPage
        SpokeToolId.CLICK_PAGE -> settings.viewPage
        SpokeToolId.TYPE_PAGE -> settings.viewPage
        SpokeToolId.WEB_REQUEST -> settings.webRequest
        SpokeToolId.GENERATE_IMAGE -> settings.generateImage
        SpokeToolId.ASK_PICTURE -> settings.askPicture
        SpokeToolId.ZOOM_IMAGE -> settings.zoomImage
        SpokeToolId.ZOOM_POINT -> settings.zoomPoint
        SpokeToolId.ZOOM_TILE -> settings.zoomTile
        SpokeToolId.PAN_IMAGE -> settings.zoomImage || settings.zoomPoint || settings.zoomTile
        SpokeToolId.RUN_JAVASCRIPT -> settings.runJavascript
        SpokeToolId.RUN_PYTHON -> settings.runPython
        SpokeToolId.LIST_FOLDER -> settings.listFolder
        SpokeToolId.READ_FILE -> settings.readFile
        SpokeToolId.SEARCH_FILES -> settings.searchFiles
        SpokeToolId.WRITE_FILE -> settings.writeFile
        SpokeToolId.EDIT_FILE -> settings.editFile
        SpokeToolId.CANVAS_WRITE,
        SpokeToolId.CANVAS_EDIT,
        SpokeToolId.CANVAS_READ,
        -> settings.canvas
    }

    fun enabled(settings: SpokeToolSettings, id: SpokeToolId): Boolean = when (id) {
        SpokeToolId.CLOCK -> settings.clock
        SpokeToolId.CALCULATOR -> settings.calculator
        SpokeToolId.SEARCH_CHAT -> settings.searchChat
        SpokeToolId.SEARCH_ALL_CHATS -> settings.searchAllChats
        SpokeToolId.REMEMBER -> settings.remember
        SpokeToolId.RECALL_ALL -> settings.recallAll
        SpokeToolId.RECALL_ITEM -> settings.recallItem
        SpokeToolId.FORGET -> settings.forget
        SpokeToolId.ASK_USER -> settings.askUser
        SpokeToolId.READ_CLIPBOARD -> settings.readClipboard
        SpokeToolId.WRITE_CLIPBOARD -> settings.writeClipboard
        SpokeToolId.GET_LOCATION -> settings.location
        SpokeToolId.SEARCH_CONTACTS -> settings.searchContacts
        SpokeToolId.SEARCH_CALENDAR -> settings.searchCalendar
        SpokeToolId.READ_DOCUMENT -> settings.documents
        SpokeToolId.SEARCH_DOCUMENT -> settings.documents
        SpokeToolId.WEB_SEARCH -> settings.webAccess && settings.webSearch
        SpokeToolId.OPEN_PAGE -> settings.webAccess && settings.openPage
        SpokeToolId.SEARCH_PAGE -> settings.webAccess && settings.openPage
        SpokeToolId.READ_PAGE -> settings.webAccess && settings.openPage
        SpokeToolId.VIEW_PAGE -> settings.webAccess && settings.viewPage
        SpokeToolId.SCROLL_PAGE -> settings.webAccess && settings.viewPage
        SpokeToolId.CLICK_PAGE -> settings.webAccess && settings.viewPage
        SpokeToolId.TYPE_PAGE -> settings.webAccess && settings.viewPage
        SpokeToolId.WEB_REQUEST -> settings.webAccess && settings.webRequest
        SpokeToolId.GENERATE_IMAGE -> settings.generateImage
        SpokeToolId.ASK_PICTURE -> settings.askPicture
        SpokeToolId.ZOOM_IMAGE -> settings.zoomImage
        SpokeToolId.ZOOM_POINT -> settings.zoomPoint
        SpokeToolId.ZOOM_TILE -> settings.zoomTile
        SpokeToolId.PAN_IMAGE -> settings.zoomImage || settings.zoomPoint || settings.zoomTile
        SpokeToolId.RUN_JAVASCRIPT -> settings.codeAccess && settings.runJavascript
        SpokeToolId.RUN_PYTHON -> settings.codeAccess && settings.runPython
        SpokeToolId.LIST_FOLDER -> settings.workspaceAccess && settings.workspaceUri.isNotBlank() && settings.listFolder
        SpokeToolId.READ_FILE -> settings.workspaceAccess && settings.workspaceUri.isNotBlank() && settings.readFile
        SpokeToolId.SEARCH_FILES -> settings.workspaceAccess && settings.workspaceUri.isNotBlank() && settings.searchFiles
        SpokeToolId.WRITE_FILE -> settings.workspaceAccess && settings.workspaceUri.isNotBlank() && settings.writeFile
        SpokeToolId.EDIT_FILE -> settings.workspaceAccess && settings.workspaceUri.isNotBlank() && settings.editFile
        SpokeToolId.CANVAS_WRITE,
        SpokeToolId.CANVAS_EDIT,
        SpokeToolId.CANVAS_READ,
        -> settings.canvas
    }

    fun leavesPhone(functionName: String): Boolean =
        CATALOG.any { it.functionName == functionName && it.leavesPhone }

    fun withEnabled(settings: SpokeToolSettings, id: SpokeToolId, enabled: Boolean): SpokeToolSettings =
        withMode(settings, id, ApiScopeToggle.fromBoolean(enabled))

    private fun withEnabledFlag(settings: SpokeToolSettings, id: SpokeToolId, enabled: Boolean): SpokeToolSettings =
        when (id) {
            SpokeToolId.CLOCK -> settings.copy(clock = enabled)
            SpokeToolId.CALCULATOR -> settings.copy(calculator = enabled)
            SpokeToolId.SEARCH_CHAT -> settings.copy(searchChat = enabled)
            SpokeToolId.SEARCH_ALL_CHATS -> settings.copy(searchAllChats = enabled)
            SpokeToolId.REMEMBER -> settings.copy(remember = enabled)
            SpokeToolId.RECALL_ALL -> settings.copy(recallAll = enabled)
            SpokeToolId.RECALL_ITEM -> settings.copy(recallItem = enabled)
            SpokeToolId.FORGET -> settings.copy(forget = enabled)
            SpokeToolId.ASK_USER -> settings.copy(askUser = enabled)
            SpokeToolId.READ_CLIPBOARD -> settings.copy(readClipboard = enabled)
            SpokeToolId.WRITE_CLIPBOARD -> settings.copy(writeClipboard = enabled)
            SpokeToolId.GET_LOCATION -> settings.copy(location = enabled)
            SpokeToolId.SEARCH_CONTACTS -> settings.copy(searchContacts = enabled)
            SpokeToolId.SEARCH_CALENDAR -> settings.copy(searchCalendar = enabled)
            SpokeToolId.READ_DOCUMENT -> settings.copy(documents = enabled)
            SpokeToolId.SEARCH_DOCUMENT -> settings.copy(documents = enabled)
            SpokeToolId.WEB_SEARCH -> settings.copy(webSearch = enabled)
            SpokeToolId.OPEN_PAGE -> settings.copy(openPage = enabled)
            SpokeToolId.SEARCH_PAGE -> settings.copy(openPage = enabled)
            SpokeToolId.READ_PAGE -> settings.copy(openPage = enabled)
            SpokeToolId.VIEW_PAGE -> settings.copy(viewPage = enabled)
            SpokeToolId.SCROLL_PAGE -> settings.copy(viewPage = enabled)
            SpokeToolId.CLICK_PAGE -> settings.copy(viewPage = enabled)
            SpokeToolId.TYPE_PAGE -> settings.copy(viewPage = enabled)
            SpokeToolId.WEB_REQUEST -> settings.copy(webRequest = enabled)
            SpokeToolId.GENERATE_IMAGE -> settings.copy(generateImage = enabled)
            SpokeToolId.ASK_PICTURE -> settings.copy(askPicture = enabled)
            SpokeToolId.ZOOM_IMAGE,
            SpokeToolId.PAN_IMAGE,
            -> settings.copy(zoomImage = enabled)
            SpokeToolId.ZOOM_POINT -> settings.copy(zoomPoint = enabled)
            SpokeToolId.ZOOM_TILE -> settings.copy(zoomTile = enabled)
            SpokeToolId.RUN_JAVASCRIPT -> settings.copy(runJavascript = enabled)
            SpokeToolId.RUN_PYTHON -> settings.copy(runPython = enabled)
            SpokeToolId.LIST_FOLDER -> settings.copy(listFolder = enabled)
            SpokeToolId.READ_FILE -> settings.copy(readFile = enabled)
            SpokeToolId.SEARCH_FILES -> settings.copy(searchFiles = enabled)
            SpokeToolId.WRITE_FILE -> settings.copy(writeFile = enabled)
            SpokeToolId.EDIT_FILE -> settings.copy(editFile = enabled)
            SpokeToolId.CANVAS_WRITE,
            SpokeToolId.CANVAS_EDIT,
            SpokeToolId.CANVAS_READ,
            -> settings.copy(canvas = enabled)
        }

    private fun defaultOn(key: String): Boolean =
        key == KEY_CLOCK || key == KEY_CALCULATOR || key == KEY_SEARCH_CHAT

    fun read(prefs: SharedPreferences): SpokeToolSettings {
        val modes = LinkedHashMap<String, ApiScopeToggle>(TOGGLE_KEYS.size)
        val apiOnly = LinkedHashSet<String>()
        for (key in TOGGLE_KEYS) {
            val mode = EndpointTogglePrefs.readApiScope(prefs, key, defaultOn(key))
            modes[key] = mode
            if (mode == ApiScopeToggle.API) apiOnly.add(key)
        }
        fun on(key: String): Boolean = modes[key]?.isEnabled() ?: defaultOn(key)
        val listFolder = on(KEY_LIST_FOLDER)
        val readFile = on(KEY_READ_FILE)
        val searchFiles = on(KEY_SEARCH_FILES)
        val writeFile = on(KEY_WRITE_FILE)
        val editFile = on(KEY_EDIT_FILE)
        val runJavascript = on(KEY_RUN_JAVASCRIPT)
        val runPython = on(KEY_RUN_PYTHON)
        val hasWorkspaceAccessKey = prefs.contains(KEY_WORKSPACE_ACCESS) ||
            prefs.contains(EndpointTogglePrefs.modeKey(KEY_WORKSPACE_ACCESS))
        val workspaceAccess = if (hasWorkspaceAccessKey) {
            on(KEY_WORKSPACE_ACCESS)
        } else {
            listFolder || readFile || searchFiles || writeFile || editFile
        }
        val hasCodeAccessKey = prefs.contains(KEY_CODE_ACCESS) ||
            prefs.contains(EndpointTogglePrefs.modeKey(KEY_CODE_ACCESS))
        val codeAccess = if (hasCodeAccessKey) {
            on(KEY_CODE_ACCESS)
        } else {
            runJavascript || runPython
        }
        val hasDeferredKey = prefs.contains(KEY_DEFERRED_DISCOVERY) ||
            prefs.contains(EndpointTogglePrefs.modeKey(KEY_DEFERRED_DISCOVERY))
        val deferredDiscovery = if (hasDeferredKey) {
            EndpointTogglePrefs.readLocalScope(prefs, KEY_DEFERRED_DISCOVERY, defaultOn = false)
        } else {
            LocalScopeToggle.LOCAL
        }
        return normalize(
            SpokeToolSettings(
                master = on(KEY_MASTER),
                maxRounds = prefs.getInt(KEY_MAX_ROUNDS, DEFAULT_MAX_ROUNDS),
                clock = on(KEY_CLOCK),
                calculator = on(KEY_CALCULATOR),
                searchChat = on(KEY_SEARCH_CHAT),
                searchAllChats = on(KEY_SEARCH_ALL_CHATS),
                remember = on(KEY_REMEMBER),
                recallAll = on(KEY_RECALL_ALL),
                recallItem = on(KEY_RECALL_ITEM),
                forget = on(KEY_FORGET),
                askUser = on(KEY_ASK_USER),
                readClipboard = on(KEY_READ_CLIPBOARD),
                writeClipboard = on(KEY_WRITE_CLIPBOARD),
                location = on(KEY_LOCATION),
                searchContacts = on(KEY_SEARCH_CONTACTS),
                searchCalendar = on(KEY_SEARCH_CALENDAR),
                documents = on(KEY_DOCUMENTS),
                canvas = on(KEY_CANVAS),
                webAccess = on(KEY_WEB_ACCESS),
                workspaceAccess = workspaceAccess,
                codeAccess = codeAccess,
                webAccessExplained = prefs.getBoolean(KEY_WEB_ACCESS_EXPLAINED, false),
                webSearch = on(KEY_WEB_SEARCH),
                openPage = on(KEY_OPEN_PAGE),
                viewPage = on(KEY_VIEW_PAGE),
                webRequest = on(KEY_WEB_REQUEST),
                generateImage = on(KEY_GENERATE_IMAGE),
                askPicture = on(KEY_ASK_PICTURE),
                zoomImage = on(KEY_ZOOM_IMAGE),
                zoomPoint = on(KEY_ZOOM_POINT),
                zoomTile = on(KEY_ZOOM_TILE),
                workspaceUri = prefs.getString(KEY_WORKSPACE_URI, "").orEmpty(),
                workspaceName = prefs.getString(KEY_WORKSPACE_NAME, "").orEmpty(),
                listFolder = listFolder,
                readFile = readFile,
                searchFiles = searchFiles,
                writeFile = writeFile,
                editFile = editFile,
                runJavascript = runJavascript,
                runPython = runPython,
                categoryWorkspace = prefs.getBoolean(KEY_CATEGORY_WORKSPACE, false),
                categoryWeb = prefs.getBoolean(KEY_CATEGORY_WEB, false),
                categoryCode = prefs.getBoolean(KEY_CATEGORY_CODE, false),
                deferredDiscovery = deferredDiscovery,
                apiOnlyKeys = apiOnly,
                alwaysApprovedTools = readStringSet(prefs.getString(KEY_ALWAYS_APPROVED_TOOLS, null)),
                webSearchEngine = WebSearchEngine.fromId(prefs.getString(KEY_WEB_SEARCH_ENGINE, null)),
                webSearchMaxResults = WebTools.clampResults(
                    prefs.getInt(KEY_WEB_SEARCH_MAX_RESULTS, WebTools.DEFAULT_RESULTS),
                ),
                webSearchCustomUrl = prefs.getString(KEY_WEB_SEARCH_CUSTOM_URL, "").orEmpty(),
                webSearchCustomHeaders = readSearchHeaders(prefs.getString(KEY_WEB_SEARCH_CUSTOM_HEADERS, null)),
            ),
        )
    }

    fun write(prefs: SharedPreferences, settings: SpokeToolSettings) {
        val next = normalize(settings)
        val editor = prefs.edit()
            .putInt(KEY_MAX_ROUNDS, next.maxRounds)
            .putBoolean(KEY_WEB_ACCESS_EXPLAINED, next.webAccessExplained)
            .putString(KEY_WORKSPACE_URI, next.workspaceUri)
            .putString(KEY_WORKSPACE_NAME, next.workspaceName)
            .putBoolean(KEY_CATEGORY_WORKSPACE, next.categoryWorkspace)
            .putBoolean(KEY_CATEGORY_WEB, next.categoryWeb)
            .putBoolean(KEY_CATEGORY_CODE, next.categoryCode)
            .putString(KEY_WEB_SEARCH_ENGINE, next.webSearchEngine.id)
            .putInt(KEY_WEB_SEARCH_MAX_RESULTS, next.webSearchMaxResults)
            .putString(KEY_WEB_SEARCH_CUSTOM_URL, next.webSearchCustomUrl)
        val encodedHeaders = encodeSearchHeaders(next.webSearchCustomHeaders)
        if (encodedHeaders.isEmpty()) {
            editor.remove(KEY_WEB_SEARCH_CUSTOM_HEADERS)
        } else {
            editor.putString(KEY_WEB_SEARCH_CUSTOM_HEADERS, encodedHeaders)
        }
        val encodedApproved = encodeStringSet(next.alwaysApprovedTools)
        if (encodedApproved.isEmpty()) {
            editor.remove(KEY_ALWAYS_APPROVED_TOOLS)
        } else {
            editor.putString(KEY_ALWAYS_APPROVED_TOOLS, encodedApproved)
        }
        for (key in TOGGLE_KEYS) {
            val mode = modeForFlag(flagForKey(next, key), key, next.apiOnlyKeys)
            EndpointTogglePrefs.writeApiScope(editor, key, mode)
        }
        EndpointTogglePrefs.writeLocalScope(editor, KEY_DEFERRED_DISCOVERY, next.deferredDiscovery)
        editor.apply()
    }

    private fun readSearchHeaders(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        val map = LinkedHashMap<String, String>(obj.length())
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next().trim()
            if (key.isEmpty()) continue
            map[key] = obj.optString(key)
        }
        return map
    }

    private fun encodeSearchHeaders(headers: Map<String, String>): String {
        if (headers.isEmpty()) return ""
        val obj = JSONObject()
        headers.forEach { (k, v) ->
            val key = k.trim()
            if (key.isNotEmpty()) obj.put(key, v)
        }
        return if (obj.length() == 0) "" else obj.toString()
    }

    private fun readStringSet(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptySet()
        val set = LinkedHashSet<String>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optString(i).trim()
            if (item.isNotEmpty()) set.add(item)
        }
        return set
    }

    private fun encodeStringSet(values: Set<String>): String {
        if (values.isEmpty()) return ""
        val arr = JSONArray()
        values.sorted().forEach { v ->
            val trimmed = v.trim()
            if (trimmed.isNotEmpty()) arr.put(trimmed)
        }
        return if (arr.length() == 0) "" else arr.toString()
    }
}
