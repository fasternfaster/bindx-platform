package org.bindx.chat.tools

import android.content.SharedPreferences

/** One built-in tool the model may call. */
internal enum class SpokeToolId {
    CLOCK,
    CALCULATOR,
    SEARCH_CHAT,
    REMEMBER,
    RECALL_ALL,
    RECALL_ITEM,
    WEB_SEARCH,
    OPEN_PAGE,
    WEB_REQUEST,
    GENERATE_IMAGE,
    ASK_PICTURE,
    RUN_JAVASCRIPT,
    RUN_PYTHON,
    LIST_FOLDER,
    READ_FILE,
    SEARCH_FILES,
    WRITE_FILE,
    EDIT_FILE,
}

/**
 * Saved Tools section. The master switch defaults off, so a turn sends no schemas
 * until the user turns tools on. Clock, Calculator, and Search this chat default on
 * and are offered only while the master switch is on. Remember, Recall all, and
 * Recall item default off. Generate image and Ask about a picture default off.
 * List folder, Read file, Search in files, Write file, and Edit file default off
 * and stay off until a workspace folder is chosen.
 * JavaScript and Python default off. They run in an isolated process with no network.
 * Web access defaults off. Web search, Open page, and
 * Web request stay off until that gate is on, and each of those switches defaults off.
 */
data class SpokeToolSettings(
    val master: Boolean = false,
    val maxRounds: Int = 8,
    val clock: Boolean = true,
    val calculator: Boolean = true,
    val searchChat: Boolean = true,
    val remember: Boolean = false,
    val recallAll: Boolean = false,
    val recallItem: Boolean = false,
    val webAccess: Boolean = false,
    val webAccessExplained: Boolean = false,
    val webSearch: Boolean = false,
    val openPage: Boolean = false,
    val webRequest: Boolean = false,
    val generateImage: Boolean = false,
    val askPicture: Boolean = false,
    val workspaceUri: String = "",
    val workspaceName: String = "",
    val listFolder: Boolean = false,
    val readFile: Boolean = false,
    val searchFiles: Boolean = false,
    val writeFile: Boolean = false,
    val editFile: Boolean = false,
    val runJavascript: Boolean = false,
    val runPython: Boolean = false,
)

/**
 * Whether this turn may offer the picture tools. The saved switches stay as they are.
 * Generate image also needs an installed image model. Ask about a picture is hidden
 * when the chat model already sees pictures, and it needs a selected vision model.
 */
data class PictureAvailability(
    val imageModelInstalled: Boolean = false,
    val centerSeesImages: Boolean = false,
    val visionModelSelected: Boolean = false,
)

/** Schema and the short description the info icon shows. */
internal data class SpokeTool(
    val id: SpokeToolId,
    val title: String,
    val functionName: String,
    val description: String,
    val touches: String,
    val leavesPhone: Boolean,
    val parametersJson: String,
    val defaultEnabled: Boolean,
    val needsWorkspace: Boolean = false,
) {
    fun infoBody(): String {
        val where = if (leavesPhone) "A call leaves the phone." else "A call stays on the phone."
        return "$description\n\n$touches\n\n$where"
    }
}

internal object SpokeTools {
    const val KEY_MASTER = "tools_master"
    const val KEY_MAX_ROUNDS = "tools_max_rounds"
    const val KEY_CLOCK = "tools_clock"
    const val KEY_CALCULATOR = "tools_calculator"
    const val KEY_SEARCH_CHAT = "tools_search_chat"
    const val KEY_REMEMBER = "tools_remember"
    const val KEY_RECALL_ALL = "tools_recall_all"
    const val KEY_RECALL_ITEM = "tools_recall_item"
    const val KEY_WEB_ACCESS = "tools_web_access"
    const val KEY_WEB_ACCESS_EXPLAINED = "tools_web_access_explained"
    const val KEY_WEB_SEARCH = "tools_web_search"
    const val KEY_OPEN_PAGE = "tools_open_page"
    const val KEY_WEB_REQUEST = "tools_web_request"
    const val KEY_GENERATE_IMAGE = "tools_generate_image"
    const val KEY_ASK_PICTURE = "tools_ask_picture"
    const val KEY_WORKSPACE_URI = "tools_workspace_uri"
    const val KEY_WORKSPACE_NAME = "tools_workspace_name"
    const val KEY_LIST_FOLDER = "tools_list_folder"
    const val KEY_READ_FILE = "tools_read_file"
    const val KEY_SEARCH_FILES = "tools_search_files"
    const val KEY_WRITE_FILE = "tools_write_file"
    const val KEY_EDIT_FILE = "tools_edit_file"
    const val KEY_RUN_JAVASCRIPT = "tools_run_javascript"
    const val KEY_RUN_PYTHON = "tools_run_python"

    const val DEFAULT_MAX_ROUNDS = 8
    const val MIN_ROUNDS = 1
    const val MAX_ROUNDS = 32

    const val ROUNDS_INFO =
        "This is the safety stop. A turn still ends earlier when the model stops calling tools. " +
            "After the last call, one more pass writes the answer and cannot call a tool."

    const val WEB_ACCESS_INFO =
        "Lets Web search, Open page, and Web request run. Each of those calls leaves the phone. Android granted internet at install and shows no permission dialog. This switch is the gate. The three tools stay off until you turn them on."

    const val WEB_ACCESS_EXPLAINER =
        "Calls leave the phone. Web search, Open page, and Web request send the query or the address to a site. A reply that uses them shows an amber chip."

    const val WORKSPACE_INFO =
        "A folder you pick. The model sees paths inside that folder only. List folder, Read file, and Search in files do not change files. Write file and Edit file ask before every change. A call stays on the phone."

    const val UNSUPPORTED_REASON = "This model cannot call tools."

    val CLOCK = SpokeTool(
        id = SpokeToolId.CLOCK,
        title = "Clock",
        functionName = "clock",
        description = "Reports the phone's date, time, and time zone.",
        touches = "Reads the device clock. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{},"additionalProperties":false}""",
        defaultEnabled = true,
    )

    val CALCULATOR = SpokeTool(
        id = SpokeToolId.CALCULATOR,
        title = "Calculator",
        functionName = "calculator",
        description = "Evaluates one math expression. Arithmetic, powers, roots, trigonometry, logarithms, factorial, rounding, and scientific notation. SIN, COS, and TAN take degrees. SINR, COSR, and TANR take radians. Constants are PI and E. No variables and no assignment.",
        touches = "Reads the expression only. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"expression":{"type":"string","description":"One math expression. Operators + - * / ^ %. Functions such as SQRT, SIN, COS, TAN, LOG, LOG10, ABS, and FACT. Constants PI and E. No variables."}},"required":["expression"],"additionalProperties":false}""",
        defaultEnabled = true,
    )

    val SEARCH_CHAT = SpokeTool(
        id = SpokeToolId.SEARCH_CHAT,
        title = "Search this chat",
        functionName = "search_chat",
        description = "Finds earlier turns in the open conversation by text.",
        touches = "Reads this chat's open path, including turns a memory anchor has summarized. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"query":{"type":"string","description":"Words to find in earlier turns of this chat."}},"required":["query"],"additionalProperties":false}""",
        defaultEnabled = true,
    )

    val REMEMBER = SpokeTool(
        id = SpokeToolId.REMEMBER,
        title = "Remember",
        functionName = "remember",
        description = "Call this when the user tells you something about themselves, their life, or their past, or asks you to remember it. Save it even if they do not say the word remember. The name is a short label such as name, birthday, job, or hometown. The text is the fact. Saving an existing name replaces that fact.",
        touches = "Writes one plain-text file in app storage. Each row has a name, a fact, and the day it last changed. This row shows the name and the fact. It does not change the chat.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"name":{"type":"string","description":"Short label for this fact about the user, such as name, birthday, job, or hometown."},"text":{"type":"string","description":"The fact about the user to keep."}},"required":["name","text"],"additionalProperties":false}""",
        defaultEnabled = false,
    )

    val RECALL_ALL = SpokeTool(
        id = SpokeToolId.RECALL_ALL,
        title = "Recall all",
        functionName = "recall_all",
        description = "Call this before you answer when the user asks about themselves, who they are, their past, or what you know about them. Also call this when they ask what you remember. It lists every saved fact and takes no arguments.",
        touches = "Reads the saved-fact file. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{},"additionalProperties":false}""",
        defaultEnabled = false,
    )

    val RECALL_ITEM = SpokeTool(
        id = SpokeToolId.RECALL_ITEM,
        title = "Recall item",
        functionName = "recall_item",
        description = "Call this when the user asks about one detail of themselves or their past and you know the label, such as their name, birthday, job, or a preference. It returns that one saved fact. If you are not sure which label to use, call recall_all instead.",
        touches = "Reads the saved-fact file. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"name":{"type":"string","description":"The label to look up, such as name, birthday, or job. Use the same label the fact was saved under."}},"required":["name"],"additionalProperties":false}""",
        defaultEnabled = false,
    )

    val WEB_SEARCH = SpokeTool(
        id = SpokeToolId.WEB_SEARCH,
        title = "Web search",
        functionName = "web_search",
        description = "Searches the web and returns up to five short results. Each result is a title, an address, and a snippet. To read one of those pages, call open_page with its address. The search goes to DuckDuckGo and needs no API key.",
        touches = "Sends the query to DuckDuckGo. Changes nothing on the phone.",
        leavesPhone = true,
        parametersJson = """{"type":"object","properties":{"query":{"type":"string","description":"What to look up on the web."}},"required":["query"],"additionalProperties":false}""",
        defaultEnabled = false,
    )

    val OPEN_PAGE = SpokeTool(
        id = SpokeToolId.OPEN_PAGE,
        title = "Open page",
        functionName = "open_page",
        description = "Fetches one web page and returns its main text, cut to ${WebTools.PAGE_CAP} characters. Menus and scripts are left out. No general browser.",
        touches = "Sends the address to that site. Changes nothing on the phone.",
        leavesPhone = true,
        parametersJson = """{"type":"object","properties":{"url":{"type":"string","description":"http or https address of one page."}},"required":["url"],"additionalProperties":false}""",
        defaultEnabled = false,
    )

    val WEB_REQUEST = SpokeTool(
        id = SpokeToolId.WEB_REQUEST,
        title = "Web request",
        functionName = "web_request",
        description = "Makes one HTTP call with a method, an address, optional headers, and an optional body. The response is cut to ${WebTools.RESULT_CAP} characters. Chat-completion addresses are refused, so a call cannot run inference around BindX.",
        touches = "Sends that call off the phone. Changes nothing stored on the phone.",
        leavesPhone = true,
        parametersJson = """{"type":"object","properties":{"method":{"type":"string","description":"GET, POST, PUT, PATCH, DELETE, or HEAD. Defaults to GET."},"url":{"type":"string","description":"http or https address. Chat-completion addresses are refused."},"headers":{"type":"object","description":"Optional header names and values."},"body":{"type":"string","description":"Optional request body."}},"required":["url"],"additionalProperties":false}""",
        defaultEnabled = false,
    )

    val GENERATE_IMAGE = SpokeTool(
        id = SpokeToolId.GENERATE_IMAGE,
        title = "Generate image",
        functionName = "generate_image",
        description = "Draws a picture by calling the installed image model. The prompt is the picture. The words draw and create an image are the request and stay out of the prompt. /image and /draw still work when typed. Offered only while an image model is installed. The engine unloads the text model or keeps both, using the existing memory policy.",
        touches = "Runs the image model and saves the picture in this chat. Does not change other files.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"prompt":{"type":"string","description":"The picture to generate. The words draw and create an image are the request and stay out of this text."}},"required":["prompt"],"additionalProperties":false}""",
        defaultEnabled = false,
    )

    val ASK_PICTURE = SpokeTool(
        id = SpokeToolId.ASK_PICTURE,
        title = "Ask about a picture",
        functionName = "ask_about_picture",
        description = "Answers a question about the latest picture in this chat by calling the selected vision model. Offered only when the chat model cannot see pictures and a vision model is selected. Hidden when the chat model already sees the picture.",
        touches = "Reads one picture already in this chat. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"question":{"type":"string","description":"What to answer about the latest picture in this chat."}},"required":["question"],"additionalProperties":false}""",
        defaultEnabled = false,
    )

    val RUN_JAVASCRIPT = SpokeTool(
        id = SpokeToolId.RUN_JAVASCRIPT,
        title = "JavaScript",
        functionName = "run_javascript",
        description = "Runs one JavaScript program. Read a copied file with inputs[path]. Set outputs[path] to the text of a scratch file. Print with console.log. There is no network and no filesystem. A scratch file is not saved until write file confirms.",
        touches = "Runs a JavaScript program in an isolated process. Changes nothing until write file confirms.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"code":{"type":"string","description":"The JavaScript program. Read inputs[path]. Set outputs[path] to text you want back. Print with console.log. No network and no filesystem."},"files":{"type":"array","items":{"type":"string"},"description":"Workspace paths to copy in as inputs. Omit when the program needs no files."}},"required":["code"],"additionalProperties":false}""",
        defaultEnabled = false,
    )

    val RUN_PYTHON = SpokeTool(
        id = SpokeToolId.RUN_PYTHON,
        title = "Python",
        functionName = "run_python",
        description = "Runs one Python program. Read a copied file with inputs[path]. Set outputs[path] to the text of a scratch file. Print with print. There is no network and no filesystem. A scratch file is not saved until write file confirms.",
        touches = "Runs a Python program in an isolated process. Changes nothing until write file confirms.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"code":{"type":"string","description":"The Python program. Read inputs[path]. Set outputs[path] to text you want back. Print with print. No network and no filesystem."},"files":{"type":"array","items":{"type":"string"},"description":"Workspace paths to copy in as inputs. Omit when the program needs no files."}},"required":["code"],"additionalProperties":false}""",
        defaultEnabled = false,
    )

    val LIST_FOLDER = SpokeTool(
        id = SpokeToolId.LIST_FOLDER,
        title = "List folder",
        functionName = "list_folder",
        description = "Lists one folder inside the workspace. The path is relative to the folder the user picked, such as notes or notes/2026. An empty path lists the workspace root. A directory name ends with a slash. At most ${WorkspaceTools.LIST_CAP} names.",
        touches = "Reads the folder the user picked. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"path":{"type":"string","description":"Folder relative to the workspace, such as notes. Empty lists the workspace root."}},"additionalProperties":false}""",
        defaultEnabled = false,
        needsWorkspace = true,
    )

    val READ_FILE = SpokeTool(
        id = SpokeToolId.READ_FILE,
        title = "Read file",
        functionName = "read_file",
        description = "Reads one text file inside the workspace. The path is relative, such as notes/today.txt. The text is cut to ${WorkspaceTools.READ_CAP} characters.",
        touches = "Reads one file in the folder the user picked. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"path":{"type":"string","description":"File relative to the workspace, such as notes/today.txt."}},"required":["path"],"additionalProperties":false}""",
        defaultEnabled = false,
        needsWorkspace = true,
    )

    val SEARCH_FILES = SpokeTool(
        id = SpokeToolId.SEARCH_FILES,
        title = "Search in files",
        functionName = "search_files",
        description = "Finds a word or phrase in text files inside the workspace. The path limits the search to one folder. An empty path searches the whole workspace. Each file is cut to ${WorkspaceTools.READ_CAP} characters.",
        touches = "Reads files in the folder the user picked. Changes nothing.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"query":{"type":"string","description":"The word or phrase to find."},"path":{"type":"string","description":"Folder relative to the workspace. Empty searches the whole workspace."}},"required":["query"],"additionalProperties":false}""",
        defaultEnabled = false,
        needsWorkspace = true,
    )

    val WRITE_FILE = SpokeTool(
        id = SpokeToolId.WRITE_FILE,
        title = "Write file",
        functionName = "write_file",
        description = "Writes one text file inside the workspace. The path is relative. This creates the file or replaces it. The text is at most ${WorkspaceTools.WRITE_CAP} characters. The user confirms before the file changes.",
        touches = "Changes one file in the folder the user picked, after they confirm.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"path":{"type":"string","description":"File relative to the workspace, such as notes/today.txt."},"content":{"type":"string","description":"The full new text of the file."}},"required":["path","content"],"additionalProperties":false}""",
        defaultEnabled = false,
        needsWorkspace = true,
    )

    val EDIT_FILE = SpokeTool(
        id = SpokeToolId.EDIT_FILE,
        title = "Edit file",
        functionName = "edit_file",
        description = "Replaces one exact passage in a text file inside the workspace. old must occur once. new is the replacement and may be empty. The file must be at most ${WorkspaceTools.WRITE_CAP} characters. The user confirms before the file changes.",
        touches = "Changes one file in the folder the user picked, after they confirm.",
        leavesPhone = false,
        parametersJson = """{"type":"object","properties":{"path":{"type":"string","description":"File relative to the workspace."},"old":{"type":"string","description":"The exact passage to replace. It must occur once."},"new":{"type":"string","description":"The replacement text. Empty removes the passage."}},"required":["path","old","new"],"additionalProperties":false}""",
        defaultEnabled = false,
        needsWorkspace = true,
    )

    /** Rows in the Tools section, in catalog order. */
    val CATALOG = listOf(
        CLOCK,
        CALCULATOR,
        SEARCH_CHAT,
        REMEMBER,
        RECALL_ALL,
        RECALL_ITEM,
        GENERATE_IMAGE,
        ASK_PICTURE,
        RUN_JAVASCRIPT,
        RUN_PYTHON,
        LIST_FOLDER,
        READ_FILE,
        SEARCH_FILES,
        WRITE_FILE,
        EDIT_FILE,
        WEB_SEARCH,
        OPEN_PAGE,
        WEB_REQUEST,
    )

    fun clampRounds(value: Int): Int = value.coerceIn(MIN_ROUNDS, MAX_ROUNDS)

    fun normalize(settings: SpokeToolSettings): SpokeToolSettings =
        settings.copy(maxRounds = clampRounds(settings.maxRounds))

    /**
     * Tools this turn may offer. Empty when the master switch is off, or when the
     * loaded template reports that it cannot call tools. Saved switches are unchanged.
     */
    fun offered(
        settings: SpokeToolSettings,
        templateSupportsTools: Boolean,
        pictures: PictureAvailability = PictureAvailability(),
    ): List<SpokeTool> {
        if (!templateSupportsTools || !settings.master) return emptyList()
        return CATALOG.filter { tool ->
            when (tool.id) {
                SpokeToolId.GENERATE_IMAGE -> settings.generateImage && pictures.imageModelInstalled
                SpokeToolId.ASK_PICTURE ->
                    settings.askPicture && !pictures.centerSeesImages && pictures.visionModelSelected
                else -> enabled(settings, tool.id)
            }
        }
    }

    /** The stored switch, including a web tool whose gate is off. */
    fun saved(settings: SpokeToolSettings, id: SpokeToolId): Boolean = when (id) {
        SpokeToolId.CLOCK -> settings.clock
        SpokeToolId.CALCULATOR -> settings.calculator
        SpokeToolId.SEARCH_CHAT -> settings.searchChat
        SpokeToolId.REMEMBER -> settings.remember
        SpokeToolId.RECALL_ALL -> settings.recallAll
        SpokeToolId.RECALL_ITEM -> settings.recallItem
        SpokeToolId.WEB_SEARCH -> settings.webSearch
        SpokeToolId.OPEN_PAGE -> settings.openPage
        SpokeToolId.WEB_REQUEST -> settings.webRequest
        SpokeToolId.GENERATE_IMAGE -> settings.generateImage
        SpokeToolId.ASK_PICTURE -> settings.askPicture
        SpokeToolId.RUN_JAVASCRIPT -> settings.runJavascript
        SpokeToolId.RUN_PYTHON -> settings.runPython
        SpokeToolId.LIST_FOLDER -> settings.listFolder
        SpokeToolId.READ_FILE -> settings.readFile
        SpokeToolId.SEARCH_FILES -> settings.searchFiles
        SpokeToolId.WRITE_FILE -> settings.writeFile
        SpokeToolId.EDIT_FILE -> settings.editFile
    }

    fun enabled(settings: SpokeToolSettings, id: SpokeToolId): Boolean = when (id) {
        SpokeToolId.CLOCK -> settings.clock
        SpokeToolId.CALCULATOR -> settings.calculator
        SpokeToolId.SEARCH_CHAT -> settings.searchChat
        SpokeToolId.REMEMBER -> settings.remember
        SpokeToolId.RECALL_ALL -> settings.recallAll
        SpokeToolId.RECALL_ITEM -> settings.recallItem
        SpokeToolId.WEB_SEARCH -> settings.webAccess && settings.webSearch
        SpokeToolId.OPEN_PAGE -> settings.webAccess && settings.openPage
        SpokeToolId.WEB_REQUEST -> settings.webAccess && settings.webRequest
        SpokeToolId.GENERATE_IMAGE -> settings.generateImage
        SpokeToolId.ASK_PICTURE -> settings.askPicture
        SpokeToolId.RUN_JAVASCRIPT -> settings.runJavascript
        SpokeToolId.RUN_PYTHON -> settings.runPython
        SpokeToolId.LIST_FOLDER -> settings.workspaceUri.isNotBlank() && settings.listFolder
        SpokeToolId.READ_FILE -> settings.workspaceUri.isNotBlank() && settings.readFile
        SpokeToolId.SEARCH_FILES -> settings.workspaceUri.isNotBlank() && settings.searchFiles
        SpokeToolId.WRITE_FILE -> settings.workspaceUri.isNotBlank() && settings.writeFile
        SpokeToolId.EDIT_FILE -> settings.workspaceUri.isNotBlank() && settings.editFile
    }

    fun leavesPhone(functionName: String): Boolean =
        CATALOG.any { it.functionName == functionName && it.leavesPhone }

    fun withEnabled(settings: SpokeToolSettings, id: SpokeToolId, enabled: Boolean): SpokeToolSettings =
        when (id) {
            SpokeToolId.CLOCK -> settings.copy(clock = enabled)
            SpokeToolId.CALCULATOR -> settings.copy(calculator = enabled)
            SpokeToolId.SEARCH_CHAT -> settings.copy(searchChat = enabled)
            SpokeToolId.REMEMBER -> settings.copy(remember = enabled)
            SpokeToolId.RECALL_ALL -> settings.copy(recallAll = enabled)
            SpokeToolId.RECALL_ITEM -> settings.copy(recallItem = enabled)
            SpokeToolId.WEB_SEARCH -> settings.copy(webSearch = enabled)
            SpokeToolId.OPEN_PAGE -> settings.copy(openPage = enabled)
            SpokeToolId.WEB_REQUEST -> settings.copy(webRequest = enabled)
            SpokeToolId.GENERATE_IMAGE -> settings.copy(generateImage = enabled)
            SpokeToolId.ASK_PICTURE -> settings.copy(askPicture = enabled)
            SpokeToolId.RUN_JAVASCRIPT -> settings.copy(runJavascript = enabled)
            SpokeToolId.RUN_PYTHON -> settings.copy(runPython = enabled)
            SpokeToolId.LIST_FOLDER -> settings.copy(listFolder = enabled)
            SpokeToolId.READ_FILE -> settings.copy(readFile = enabled)
            SpokeToolId.SEARCH_FILES -> settings.copy(searchFiles = enabled)
            SpokeToolId.WRITE_FILE -> settings.copy(writeFile = enabled)
            SpokeToolId.EDIT_FILE -> settings.copy(editFile = enabled)
        }

    fun read(prefs: SharedPreferences): SpokeToolSettings = normalize(
        SpokeToolSettings(
            master = prefs.getBoolean(KEY_MASTER, false),
            maxRounds = prefs.getInt(KEY_MAX_ROUNDS, DEFAULT_MAX_ROUNDS),
            clock = prefs.getBoolean(KEY_CLOCK, true),
            calculator = prefs.getBoolean(KEY_CALCULATOR, true),
            searchChat = prefs.getBoolean(KEY_SEARCH_CHAT, true),
            remember = prefs.getBoolean(KEY_REMEMBER, false),
            recallAll = prefs.getBoolean(KEY_RECALL_ALL, false),
            recallItem = prefs.getBoolean(KEY_RECALL_ITEM, false),
            webAccess = prefs.getBoolean(KEY_WEB_ACCESS, false),
            webAccessExplained = prefs.getBoolean(KEY_WEB_ACCESS_EXPLAINED, false),
            webSearch = prefs.getBoolean(KEY_WEB_SEARCH, false),
            openPage = prefs.getBoolean(KEY_OPEN_PAGE, false),
            webRequest = prefs.getBoolean(KEY_WEB_REQUEST, false),
            generateImage = prefs.getBoolean(KEY_GENERATE_IMAGE, false),
            askPicture = prefs.getBoolean(KEY_ASK_PICTURE, false),
            workspaceUri = prefs.getString(KEY_WORKSPACE_URI, "").orEmpty(),
            workspaceName = prefs.getString(KEY_WORKSPACE_NAME, "").orEmpty(),
            listFolder = prefs.getBoolean(KEY_LIST_FOLDER, false),
            readFile = prefs.getBoolean(KEY_READ_FILE, false),
            searchFiles = prefs.getBoolean(KEY_SEARCH_FILES, false),
            writeFile = prefs.getBoolean(KEY_WRITE_FILE, false),
            editFile = prefs.getBoolean(KEY_EDIT_FILE, false),
            runJavascript = prefs.getBoolean(KEY_RUN_JAVASCRIPT, false),
            runPython = prefs.getBoolean(KEY_RUN_PYTHON, false),
        ),
    )

    fun write(prefs: SharedPreferences, settings: SpokeToolSettings) {
        val next = normalize(settings)
        prefs.edit()
            .putBoolean(KEY_MASTER, next.master)
            .putInt(KEY_MAX_ROUNDS, next.maxRounds)
            .putBoolean(KEY_CLOCK, next.clock)
            .putBoolean(KEY_CALCULATOR, next.calculator)
            .putBoolean(KEY_SEARCH_CHAT, next.searchChat)
            .putBoolean(KEY_REMEMBER, next.remember)
            .putBoolean(KEY_RECALL_ALL, next.recallAll)
            .putBoolean(KEY_RECALL_ITEM, next.recallItem)
            .putBoolean(KEY_WEB_ACCESS, next.webAccess)
            .putBoolean(KEY_WEB_ACCESS_EXPLAINED, next.webAccessExplained)
            .putBoolean(KEY_WEB_SEARCH, next.webSearch)
            .putBoolean(KEY_OPEN_PAGE, next.openPage)
            .putBoolean(KEY_WEB_REQUEST, next.webRequest)
            .putBoolean(KEY_GENERATE_IMAGE, next.generateImage)
            .putBoolean(KEY_ASK_PICTURE, next.askPicture)
            .putString(KEY_WORKSPACE_URI, next.workspaceUri)
            .putString(KEY_WORKSPACE_NAME, next.workspaceName)
            .putBoolean(KEY_LIST_FOLDER, next.listFolder)
            .putBoolean(KEY_READ_FILE, next.readFile)
            .putBoolean(KEY_SEARCH_FILES, next.searchFiles)
            .putBoolean(KEY_WRITE_FILE, next.writeFile)
            .putBoolean(KEY_EDIT_FILE, next.editFile)
            .putBoolean(KEY_RUN_JAVASCRIPT, next.runJavascript)
            .putBoolean(KEY_RUN_PYTHON, next.runPython)
            .apply()
    }
}
