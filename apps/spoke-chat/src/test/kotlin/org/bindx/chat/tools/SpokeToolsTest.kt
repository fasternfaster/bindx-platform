package org.bindx.chat.tools

import android.content.SharedPreferences
import java.math.BigDecimal
import java.time.ZoneId
import java.time.ZonedDateTime
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.data.MessageNode
import org.bindx.chat.viewmodel.InferenceTurnText
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpokeToolsTest {
    @Test
    fun defaultsOfferNothingUntilTheMasterSwitchIsOn() {
        val saved = SpokeToolSettings()
        assertFalse(saved.master)
        assertEquals(8, saved.maxRounds)
        assertTrue(saved.clock)
        assertTrue(saved.calculator)
        assertTrue(saved.searchChat)
        assertFalse(saved.remember)
        assertFalse(saved.recallAll)
        assertFalse(saved.recallItem)
        assertFalse(saved.webAccess)
        assertFalse(saved.webSearch)
        assertFalse(saved.openPage)
        assertFalse(saved.webRequest)
        assertFalse(saved.categoryWorkspace)
        assertFalse(saved.categoryWeb)
        assertFalse(saved.categoryCode)
        assertTrue(SpokeTools.offered(saved, templateSupportsTools = true).isEmpty())
    }

    @Test
    fun masterOnOffersTheToolsThatDefaultOn() {
        val offered = SpokeTools.offered(SpokeToolSettings(master = true), templateSupportsTools = true)
        assertEquals(listOf("clock", "calculator", "search_chat"), offered.map { it.functionName })
    }

    @Test
    fun anOffToolIsNotOffered() {
        val offered = SpokeTools.offered(
            SpokeToolSettings(master = true, calculator = false, searchChat = false),
            templateSupportsTools = true,
        )
        assertEquals(listOf("clock"), offered.map { it.functionName })
    }

    @Test
    fun rememberIsOfferedOnlyWhenItsSwitchIsOn() {
        val offered = SpokeTools.offered(
            SpokeToolSettings(master = true, remember = true),
            templateSupportsTools = true,
        )
        assertEquals(
            listOf("clock", "calculator", "search_chat", "remember"),
            offered.map { it.functionName },
        )
        val recall = SpokeTools.offered(
            SpokeToolSettings(master = true, recallAll = true, recallItem = true),
            templateSupportsTools = true,
        )
        assertEquals(
            listOf("clock", "calculator", "search_chat", "recall_all", "recall_item"),
            recall.map { it.functionName },
        )
    }

    @Test
    fun aTemplateThatCannotCallToolsOffersNothing() {
        val offered = SpokeTools.offered(SpokeToolSettings(master = true), templateSupportsTools = false)
        assertTrue(offered.isEmpty())
        assertTrue(SpokeToolSettings(master = true).master)
    }

    @Test
    fun roundCapClampsToTheAllowedRange() {
        assertEquals(0, SpokeTools.clampRounds(0))
        assertEquals(0, SpokeTools.clampRounds(-4))
        assertEquals(1, SpokeTools.clampRounds(1))
        assertEquals(8, SpokeTools.clampRounds(8))
        assertEquals(32, SpokeTools.clampRounds(33))
        assertEquals(32, SpokeTools.normalize(SpokeToolSettings(maxRounds = 99)).maxRounds)
        assertEquals(0, SpokeTools.normalize(SpokeToolSettings(maxRounds = 0)).maxRounds)
    }

    @Test
    fun schemasAreObjectsTheTemplateCanPrint() {
        SpokeTools.CATALOG.forEach { tool ->
            val schema = JSONObject(tool.parametersJson)
            assertEquals("object", schema.getString("type"))
        }
        val calculator = JSONObject(SpokeTools.CALCULATOR.parametersJson)
        assertEquals("expression", calculator.getJSONArray("required").getString(0))
        val search = JSONObject(SpokeTools.SEARCH_CHAT.parametersJson)
        assertEquals("query", search.getJSONArray("required").getString(0))
        val remember = JSONObject(SpokeTools.REMEMBER.parametersJson)
        assertEquals("name", remember.getJSONArray("required").getString(0))
        assertEquals("text", remember.getJSONArray("required").getString(1))
        assertFalse(remember.has("action"))
        val recallItem = JSONObject(SpokeTools.RECALL_ITEM.parametersJson)
        assertEquals("name", recallItem.getJSONArray("required").getString(0))
        assertFalse(JSONObject(SpokeTools.RECALL_ALL.parametersJson).has("required"))
        assertFalse(SpokeTools.REMEMBER.defaultEnabled)
        assertFalse(SpokeTools.RECALL_ALL.defaultEnabled)
        assertFalse(SpokeTools.RECALL_ITEM.defaultEnabled)
        assertTrue(SpokeTools.REMEMBER.modelDescription.contains("long-term"))
        assertFalse(SpokeTools.REMEMBER.modelDescription.contains("Call this"))
        assertFalse(SpokeTools.RECALL_ALL.modelDescription.contains("Call this"))
        assertTrue(SpokeTools.RECALL_ALL.modelDescription.contains("saved"))
        assertFalse(SpokeTools.RECALL_ITEM.modelDescription.contains("Call this"))
        assertTrue(SpokeTools.RUN_PYTHON.modelDescription.contains("MicroPython"))
        assertTrue(SpokeTools.RUN_PYTHON.modelDescription.contains("UTC"))
        assertTrue(SpokeTools.RUN_JAVASCRIPT.modelDescription.contains("UTC"))
        val published = ChatToolTranscript.toolsJson(SpokeTools.CATALOG)
        assertFalse(published.contains("\"additionalProperties\":false"))
        val web = JSONObject(SpokeTools.WEB_REQUEST.parametersJson).getJSONObject("properties")
        val methods = web.getJSONObject("method").getJSONArray("enum")
        assertEquals(
            listOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD"),
            (0 until methods.length()).map { methods.getString(it) },
        )
        assertEquals("string", web.getJSONObject("headers").getJSONObject("additionalProperties").getString("type"))
        val editRequired = JSONObject(SpokeTools.EDIT_FILE.parametersJson).getJSONArray("required")
        assertEquals("old_string", editRequired.getString(1))
        assertEquals("new_string", editRequired.getString(2))
        val signatures = SpokeTools.CATALOG.map { it.compactSignature }
        assertEquals(signatures.size, signatures.toSet().size)
        SpokeTools.CATALOG.forEach { tool ->
            assertFalse(tool.compactSignature.contains("\n"))
            assertTrue(tool.compactSignature.startsWith(tool.functionName))
            assertTrue(tool.modelDescription.isNotBlank())
            assertTrue(tool.userDescription.isNotBlank())
            val published = JSONArray(ChatToolTranscript.toolsJson(listOf(tool)))
                .getJSONObject(0)
                .getJSONObject("function")
                .getString("description")
            assertEquals(tool.modelDescription, published)
        }
        assertFalse(SpokeTools.GENERATE_IMAGE.modelDescription.contains("/image"))
        assertFalse(SpokeTools.GENERATE_IMAGE.modelDescription.contains("unloads"))
        assertTrue(SpokeTools.GENERATE_IMAGE.infoBody().contains("/image"))
    }

    @Test
    fun webToolsStayOffUntilWebAccessAndTheirOwnSwitchesAreOn() {
        val switchesOn = SpokeToolSettings(
            master = true,
            webAccess = false,
            webSearch = true,
            openPage = true,
            webRequest = true,
        )
        assertEquals(listOf("clock", "calculator", "search_chat"), names(switchesOn))
        assertTrue(switchesOn.webSearch)
        val offered = SpokeToolSettings(
            master = true,
            webAccess = true,
            webSearch = true,
            openPage = true,
            webRequest = true,
            categoryWeb = true,
        )
        assertEquals(
            listOf(
                "clock",
                "calculator",
                "search_chat",
                "web_search",
                "open_page",
                "search_page",
                "read_page",
                "web_request",
            ),
            names(offered),
        )
        assertTrue(SpokeTools.offered(offered.copy(master = false), templateSupportsTools = true).isEmpty())
        assertFalse(SpokeTools.OPEN_PAGE.modelDescription.contains(WebTools.PAGE_CAP.toString()))
        SpokeTools.CATALOG.filter { it.leavesPhone }.forEach { tool ->
            assertFalse(tool.defaultEnabled)
            assertTrue(tool.infoBody().contains("leaves the phone"))
            assertTrue(
                tool.modelDescription.contains(WebTools.RESULT_CAP.toString()) ||
                    tool.functionName == "web_search" ||
                    tool.functionName == "open_page" ||
                    tool.functionName == "view_page",
            )
        }
        SpokeTools.CATALOG.filter { !it.leavesPhone }.forEach { tool ->
            assertTrue(tool.infoBody().contains("stays on the phone"))
        }
    }

    @Test
    fun toolboxCategoriesFollowTheirToolSwitches() {
        val armed = SpokeToolSettings(
            master = true,
            workspaceAccess = true,
            webAccess = true,
            codeAccess = true,
            webSearch = true,
            openPage = true,
            webRequest = true,
            listFolder = true,
            readFile = true,
            searchFiles = true,
            writeFile = true,
            editFile = true,
            workspaceUri = "content://tree",
            runJavascript = true,
            runPython = true,
            remember = true,
            generateImage = true,
            askPicture = true,
        )
        val pictures = PictureAvailability(imageModelInstalled = true, visionModelSelected = true)
        val offered = names(armed, pictures)
        assertTrue(offered.contains("read_file"))
        assertTrue(offered.contains("web_search"))
        assertTrue(offered.contains("search_page"))
        assertTrue(offered.contains("read_page"))
        assertTrue(offered.contains("run_python"))
        assertTrue(offered.contains("run_javascript"))
        assertFalse(offered.contains("calculator"))
        assertTrue(armed.readFile)
        assertTrue(armed.webSearch)
        assertTrue(armed.runPython)
        val workspace = names(SpokeTools.withCategory(armed, ToolboxCategory.WORKSPACE, false), pictures)
        assertFalse(workspace.contains("read_file"))
        assertFalse(workspace.contains("edit_file"))
        assertTrue(workspace.contains("web_search"))
        assertTrue(workspace.contains("run_python"))
        val web = names(SpokeTools.withCategory(armed, ToolboxCategory.WEB, false), pictures)
        assertFalse(web.contains("web_search"))
        assertFalse(web.contains("open_page"))
        assertFalse(web.contains("search_page"))
        assertFalse(web.contains("read_page"))
        assertFalse(web.contains("web_request"))
        assertTrue(web.contains("read_file"))
        val code = SpokeTools.offered(
            SpokeTools.withCategory(armed, ToolboxCategory.CODE, true),
            templateSupportsTools = true,
            pictures = pictures,
            contextTokens = 32_768,
            localModel = true,
        ).map { it.functionName }
        assertTrue(code.contains("run_python"))
        assertFalse(code.contains("run_javascript"))
        assertFalse(code.contains("calculator"))
        val listed = ToolboxCategory.entries.flatMap { category ->
            SpokeTools.toolsIn(category).map { it.title }
        }
        assertEquals(
            listOf(
                "List folder",
                "Read file",
                "Search in files",
                "Write file",
                "Edit file",
                "Web search",
                "Open page",
                "View page",
                "Web request",
                "JavaScript",
                "Python",
                "Write canvas",
                "Edit canvas",
                "Read canvas",
            ),
            listed,
        )
        listOf(
            "Clock",
            "Calculator",
            "Search this chat",
            "Remember",
            "Recall all",
            "Recall item",
            "Forget",
            "Ask the user",
            "Generate image",
            "Ask about a picture",
            "Search page",
            "Read page",
        ).forEach { title -> assertFalse(listed.contains(title)) }
        assertFalse(SpokeTools.allCategoriesOn(armed))
        val every = SpokeTools.withAllCategories(armed, true)
        assertTrue(SpokeTools.allCategoriesOn(every))
        assertTrue(every.runJavascript && every.webSearch && every.readFile && every.canvas)
        assertTrue(names(every, pictures).contains("read_file"))
        assertTrue(names(every, pictures).contains("web_search"))
        assertTrue(names(every, pictures).contains("canvas_write"))
        val none = SpokeTools.withAllCategories(every, false)
        assertFalse(none.categoryWorkspace || none.categoryWeb || none.categoryCode || none.canvas)
        assertFalse(none.workspaceAccess || none.webAccess || none.codeAccess)
        assertTrue(none.runPython && none.webSearch && none.readFile)
        assertTrue(none.calculator)
        assertFalse(names(none, pictures).contains("read_file"))
        assertFalse(names(none, pictures).contains("web_search"))
        assertFalse(names(none, pictures).contains("run_python"))
    }

    @Test
    fun masterCategoryGatesSyncWithoutOverwritingIndividualSwitches() {
        val off = SpokeToolSettings(master = true, runPython = true, webSearch = true, readFile = true, workspaceUri = "content://tree")
        assertFalse(SpokeTools.categoryOn(off, ToolboxCategory.CODE))
        assertFalse(SpokeTools.categoryOn(off, ToolboxCategory.WEB))
        assertFalse(SpokeTools.categoryOn(off, ToolboxCategory.WORKSPACE))
        assertFalse(names(off).contains("run_python"))
        assertFalse(names(off).contains("web_search"))
        assertFalse(names(off).contains("read_file"))

        val codeOn = SpokeTools.withCategory(off, ToolboxCategory.CODE, true)
        assertTrue(codeOn.codeAccess && codeOn.categoryCode)
        assertTrue(SpokeTools.categoryOn(codeOn, ToolboxCategory.CODE))
        assertTrue(codeOn.runPython && !codeOn.runJavascript)

        val codeOff = SpokeTools.withCategory(codeOn, ToolboxCategory.CODE, false)
        assertFalse(codeOff.codeAccess || codeOff.categoryCode)
        assertTrue(codeOff.runPython)

        val webOn = SpokeTools.withCategory(off, ToolboxCategory.WEB, true)
        assertTrue(webOn.webAccess && webOn.categoryWeb)
        assertTrue(webOn.webSearch && !webOn.openPage)

        val folderOn = SpokeTools.withCategory(off, ToolboxCategory.WORKSPACE, true)
        assertTrue(folderOn.workspaceAccess && folderOn.categoryWorkspace)
        assertTrue(folderOn.readFile && !folderOn.listFolder)

        val folderNoUri = folderOn.copy(workspaceUri = "")
        assertTrue(folderNoUri.workspaceAccess)
        assertFalse(names(folderNoUri).contains("read_file"))
    }

    @Test
    fun searchPageAndReadPageFollowOpenPage() {
        val openOnly = SpokeToolSettings(
            master = true,
            webAccess = true,
            openPage = true,
            categoryWeb = true,
        )
        val offered = names(openOnly)
        assertTrue(offered.contains("open_page"))
        assertTrue(offered.contains("search_page"))
        assertTrue(offered.contains("read_page"))
        assertFalse(offered.contains("web_search"))
        assertFalse(names(openOnly.copy(openPage = false)).contains("search_page"))
        assertFalse(names(openOnly.copy(openPage = false)).contains("read_page"))
        val webOff = SpokeTools.withCategory(openOnly, ToolboxCategory.WEB, false)
        assertFalse(webOff.webAccess)
        assertTrue(webOff.openPage)
        assertFalse(names(webOff).contains("search_page"))
        assertFalse(names(webOff).contains("read_page"))
        assertFalse(SpokeTools.SEARCH_PAGE.inSettings)
        assertFalse(SpokeTools.READ_PAGE.inSettings)
        assertFalse(SpokeTools.SEARCH_PAGE.defaultEnabled)
        assertFalse(SpokeTools.READ_PAGE.defaultEnabled)
        assertNull(SpokeTools.toolboxCategory(SpokeToolId.SEARCH_PAGE))
        assertNull(SpokeTools.toolboxCategory(SpokeToolId.READ_PAGE))
        assertEquals(
            SchemaDelivery.COMPACT,
            SpokeTools.contextDelivery(
                SpokeTools.SEARCH_PAGE,
                openOnly,
                templateSupportsTools = true,
                modelLoaded = true,
                compactNames = setOf("search_page"),
            ),
        )
        assertEquals(
            SchemaDelivery.FULL,
            SpokeTools.contextDelivery(
                SpokeTools.READ_PAGE,
                openOnly,
                templateSupportsTools = true,
                modelLoaded = true,
            ),
        )
        assertNull(
            SpokeTools.contextDelivery(
                SpokeTools.SEARCH_PAGE,
                openOnly.copy(webAccess = false),
                templateSupportsTools = true,
                modelLoaded = true,
            ),
        )
        assertFalse(SpokeTools.SEARCH_PAGE.modelDescription.contains("Call this"))
        assertFalse(SpokeTools.READ_PAGE.modelDescription.contains("Call this"))
        val fromSearch = SpokeTools.withEnabled(SpokeToolSettings(master = true), SpokeToolId.SEARCH_PAGE, true)
        assertTrue(fromSearch.openPage)
        assertTrue(SpokeTools.enabled(fromSearch.copy(webAccess = true), SpokeToolId.READ_PAGE))
    }

    @Test
    fun webSearchOptionsPersistAndRedactHeaders() {
        val prefs = LocalTestPrefs()
        val saved = SpokeToolSettings(
            master = true,
            webAccess = true,
            webSearch = true,
            webSearchEngine = WebSearchEngine.CUSTOM,
            webSearchMaxResults = 99,
            webSearchCustomUrl = "https://searx.example/search?q={query}",
            webSearchCustomHeaders = mapOf("Authorization" to "Bearer top-secret", "X-Key" to "12345"),
        )
        assertFalse(saved.toString().contains("top-secret"))
        assertFalse(saved.webSearchConfig().toString().contains("top-secret"))

        SpokeTools.write(prefs, saved)
        val loaded = SpokeTools.read(prefs)
        assertEquals(WebSearchEngine.CUSTOM, loaded.webSearchEngine)
        assertEquals(WebTools.MAX_RESULTS_SETTING, loaded.webSearchMaxResults)
        assertEquals("https://searx.example/search?q={query}", loaded.webSearchCustomUrl)
        assertEquals(
            mapOf("Authorization" to "Bearer top-secret", "X-Key" to "12345"),
            loaded.webSearchCustomHeaders,
        )
    }

    @Test
    fun alwaysApprovedToolsPersistAndPhoneDataApprovalsWork() {
        val prefs = LocalTestPrefs()
        val added = SpokeTools.withAlwaysApproved(SpokeToolSettings(), "search_calendar", approved = true)
        assertTrue(SpokeTools.isAlwaysApproved(added, "search_calendar"))
        assertFalse(SpokeTools.isAlwaysApproved(added, "search_contacts"))

        SpokeTools.write(prefs, added)
        val reloaded = SpokeTools.read(prefs)
        assertTrue(SpokeTools.isAlwaysApproved(reloaded, "search_calendar"))

        val removed = SpokeTools.withAlwaysApproved(reloaded, "search_calendar", approved = false)
        SpokeTools.write(prefs, removed)
        assertFalse(SpokeTools.isAlwaysApproved(SpokeTools.read(prefs), "search_calendar"))
        assertFalse(prefs.contains(SpokeTools.KEY_ALWAYS_APPROVED_TOOLS))

        val trust = ChatToolTrust()
        trust.trustedPhoneDataTools.add("search_calendar")
        assertTrue("search_calendar" in trust.trustedPhoneDataTools)
        trust.clear()
        assertTrue(trust.trustedPhoneDataTools.isEmpty())

        val calPrompt = ToolApproval.phoneDataPrompt(
            "search_calendar",
            """{"query":"hockey","days_ahead":30,"days_back":0}""",
        )
        assertNotNull(calPrompt)
        assertEquals("Search calendar", calPrompt!!.title)
        assertTrue(calPrompt.summary.contains("hockey"))

        val contactsPrompt = ToolApproval.phoneDataPrompt(
            "search_contacts",
            """{"query":"Alex"}""",
        )
        assertNotNull(contactsPrompt)
        assertEquals("Search contacts", contactsPrompt!!.title)
        assertTrue(contactsPrompt.summary.contains("Alex"))
    }

    private class LocalTestPrefs : SharedPreferences {
        private val map = mutableMapOf<String, Any?>()
        override fun getAll(): MutableMap<String, *> = map
        override fun getString(key: String?, defValue: String?): String? = (map[key] as? String) ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = (map[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (map[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (map[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (map[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) pending[key] = null }
            override fun clear() = apply { map.clear() }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                for ((k, v) in pending) {
                    if (v == null) map.remove(k) else map[k] = v
                }
            }
        }
    }

    private fun names(settings: SpokeToolSettings, pictures: PictureAvailability = PictureAvailability()): List<String> =
        SpokeTools.offered(settings, templateSupportsTools = true, pictures = pictures).map { it.functionName }
}

class ClockToolTest {
    @Test
    fun reportsDateTimeAndZoneFromTheGivenClock() {
        val now = ZonedDateTime.of(2026, 11, 16, 15, 4, 2, 900_000_000, ZoneId.of("America/New_York"))
        assertEquals(
            "Date: 2026-11-16. Time: 15:04:02. Time zone: America/New_York.",
            ClockTool.run(now),
        )
    }

    @Test
    fun lineCarriesDateTimeZoneAndWeekday() {
        val now = ZonedDateTime.of(2026, 11, 16, 15, 4, 2, 900_000_000, ZoneId.of("America/New_York"))
        assertEquals("Current time: 2026-11-16 15:04:02 EST (Monday)", ClockTool.line(now))
    }

    @Test
    fun dateLineFormatsSameDayAndMultiDayForSystemPrompt() {
        val zone = ZoneId.of("America/New_York")
        val started = ZonedDateTime.of(2026, 11, 14, 9, 0, 0, 0, zone)
        val now = ZonedDateTime.of(2026, 11, 16, 15, 4, 2, 0, zone)
        assertEquals("Current date: 2026-11-16 (Monday), EST.", ClockTool.dateLine(now))
        assertEquals("Current date: 2026-11-16 (Monday), EST.", ClockTool.dateLine(now, now))
        assertEquals(
            "This conversation started on 2026-11-14 (Saturday). Current date: 2026-11-16 (Monday), EST.",
            ClockTool.dateLine(now, started),
        )
        val nowMs = now.toInstant().toEpochMilli()
        val withDate = ClockTool.appendDateToSystem("Be brief.", nowMs, nowMs, zone)
        assertEquals("Be brief.\nCurrent date: 2026-11-16 (Monday), EST.", withDate)
        // Idempotent if called again
        assertEquals(withDate, ClockTool.appendDateToSystem(withDate, nowMs, nowMs, zone))
    }
}

class ClockLineTest {
    @Test
    fun userMessagesStayPlainAndDateLivesInSystemPrompt() {
        val zone = ZoneId.systemDefault()
        val firstAt = ZonedDateTime.of(2026, 11, 16, 15, 4, 2, 0, zone).toInstant().toEpochMilli()
        val sameDaySecondAt = ZonedDateTime.of(2026, 11, 16, 18, 10, 0, 0, zone).toInstant().toEpochMilli()
        val tree = ConversationTree()
        val first = MessageNode(sender = "USER", text = "What time is it?", timestamp = firstAt)
        val earlier = MessageNode(id = "ai1", parentId = first.id, sender = "AI", text = "It is afternoon.")
        val second = MessageNode(id = "u2", parentId = earlier.id, sender = "USER", text = "And now?", timestamp = sameDaySecondAt)
        val reply = MessageNode(id = "ai2", parentId = second.id, sender = "AI", text = "")
        tree.nodes[first.id] = first
        tree.nodes[earlier.id] = earlier
        tree.nodes[second.id] = second
        tree.nodes[reply.id] = reply
        first.childrenIds.add(earlier.id)
        earlier.childrenIds.add(second.id)
        second.childrenIds.add(reply.id)
        tree.rootIds.add(first.id)

        val messages = JSONArray(
            ChatToolTranscript.messagesJson(tree, reply.id, "And now?", "Be brief.", clockEnabled = true),
        )
        assertEquals("system", messages.getJSONObject(0).getString("role"))
        assertEquals("Be brief.\n" + ClockTool.dateLine(sameDaySecondAt, firstAt, zone), messages.getJSONObject(0).getString("content"))
        assertEquals("What time is it?", messages.getJSONObject(1).getString("content"))
        assertEquals("It is afternoon.", messages.getJSONObject(2).getString("content"))
        assertEquals("And now?", messages.getJSONObject(3).getString("content"))
        assertFalse(messages.getJSONObject(1).getString("content").contains("Current time:"))
        assertFalse(messages.getJSONObject(3).getString("content").contains("Current time:"))

        val prompt = InferenceTurnText.buildFullContextPrompt(
            tree,
            reply.id,
            "And now?",
            "Be brief.\n\nSaved facts:\ncat: Miso",
            clockEnabled = true,
        )
        assertTrue(prompt.startsWith("System: Be brief.\nSaved facts:\ncat: Miso\nCurrent date: "))
        // Only one \n\n separates the system block from the user turns so Saved facts never leaks into User turn 1
        assertEquals(1, prompt.substringBefore("User: What time is it?").split("\n\n").size - 1)
        assertFalse(prompt.contains("Current time:"))

        // Multi-day resumed chat notes both dates in the index-0 system prompt, with no mid-chat system message
        val nextDayAt = ZonedDateTime.of(2026, 11, 18, 9, 30, 0, 0, zone).toInstant().toEpochMilli()
        val third = MessageNode(id = "u3", parentId = reply.id, sender = "USER", text = "Two days later", timestamp = nextDayAt)
        val reply2 = MessageNode(id = "ai3", parentId = third.id, sender = "AI", text = "")
        tree.nodes[third.id] = third
        tree.nodes[reply2.id] = reply2
        reply.childrenIds.add(third.id)
        third.childrenIds.add(reply2.id)

        val resumed = JSONArray(
            ChatToolTranscript.messagesJson(tree, reply2.id, "Two days later", "Be brief.", clockEnabled = true),
        )
        assertEquals("system", resumed.getJSONObject(0).getString("role"))
        assertEquals("Be brief.\n" + ClockTool.dateLine(nextDayAt, firstAt, zone), resumed.getJSONObject(0).getString("content"))
        for (i in 1 until resumed.length()) {
            assertFalse(resumed.getJSONObject(i).getString("role") == "system")
        }

        val plain = JSONArray(ChatToolTranscript.messagesJson(tree, reply.id, "And now?", ""))
        assertEquals("What time is it?", plain.getJSONObject(0).getString("content"))

        val answer = JSONArray(
            ChatToolTranscript.messagesJson(
                tree,
                reply.id,
                "And now?",
                "",
                ToolLoop.ANSWER_ONLY_LINE,
                true,
            ),
        )
        val last = answer.getJSONObject(answer.length() - 1).getString("content")
        assertEquals(ToolLoop.ANSWER_ONLY_LINE, last)
        assertEquals("And now?", answer.getJSONObject(answer.length() - 2).getString("content"))

        val offered = SpokeTools.offered(SpokeToolSettings(master = true), templateSupportsTools = true)
        assertTrue(offered.any { it.functionName == "clock" })
    }

    @Test
    fun apiScopedMasterGatesAndToolsAreOmittedOnLocalAndOfferedOnWebApi() {
        // 1. Individual tool set to API
        val calcApi = SpokeTools.withMode(
            SpokeToolSettings(master = true),
            SpokeToolId.CALCULATOR,
            ApiScopeToggle.API,
        )
        assertEquals(
            listOf("clock", "search_chat"),
            SpokeTools.offered(calcApi, templateSupportsTools = true, localModel = true).map { it.functionName },
        )
        assertEquals(
            listOf("clock", "calculator", "search_chat"),
            SpokeTools.offered(calcApi, templateSupportsTools = true, localModel = false).map { it.functionName },
        )
        assertEquals(
            SchemaDelivery.OMITTED,
            SpokeTools.contextDelivery(
                SpokeTools.CALCULATOR,
                calcApi,
                templateSupportsTools = true,
                localModel = true,
                modelLoaded = true,
            ),
        )

        // 2. Python set to API lets Calculator stay on local while offering Python on Web API
        val pythonApi = SpokeTools.withMode(
            SpokeToolSettings(master = true, codeAccess = true),
            SpokeToolId.RUN_PYTHON,
            ApiScopeToggle.API,
        )
        val localWithPythonApi = SpokeTools.offered(
            pythonApi,
            templateSupportsTools = true,
            contextTokens = 32_768,
            localModel = true,
        ).map { it.functionName }
        assertTrue("calculator" in localWithPythonApi)
        assertFalse("run_python" in localWithPythonApi)
        val cloudWithPythonApi = SpokeTools.offered(
            pythonApi,
            templateSupportsTools = true,
            contextTokens = 32_768,
            localModel = false,
        ).map { it.functionName }
        assertTrue("run_python" in cloudWithPythonApi)

        // 3. Web access gate set to API omits web tools on local even if individual switch is ON
        val webGateApi = SpokeTools.withWebAccessMode(
            SpokeToolSettings(master = true, webSearch = true),
            ApiScopeToggle.API,
        )
        assertFalse(
            SpokeTools.offered(webGateApi, templateSupportsTools = true, localModel = true)
                .any { it.functionName == "web_search" },
        )
        assertTrue(
            SpokeTools.offered(webGateApi, templateSupportsTools = true, localModel = false)
                .any { it.functionName == "web_search" },
        )

        // 4. Master toggle set to API omits all built-ins on local and offers on Web API
        val masterApi = SpokeTools.withMasterMode(SpokeToolSettings(), ApiScopeToggle.API)
        assertTrue(SpokeTools.offered(masterApi, templateSupportsTools = true, localModel = true).isEmpty())
        assertEquals(
            listOf("clock", "calculator", "search_chat"),
            SpokeTools.offered(masterApi, templateSupportsTools = true, localModel = false).map { it.functionName },
        )
    }

    @Test
    fun quickMasterToggleReflectsEffectiveStateAndOverridesApiScope() {
        val masterApi = SpokeTools.withMasterMode(
            SpokeTools.withMode(SpokeToolSettings(), SpokeToolId.REMEMBER, ApiScopeToggle.API),
            ApiScopeToggle.API,
        )
        assertFalse(SpokeTools.isQuickToolsActive(masterApi, localModel = true))
        assertTrue(SpokeTools.isQuickToolsActive(masterApi, localModel = false))

        val promoted = SpokeTools.withQuickMasterToggle(masterApi, localModel = true)
        assertTrue(SpokeTools.isQuickToolsActive(promoted, localModel = true))
        assertEquals(ApiScopeToggle.ON, SpokeTools.masterMode(promoted))
        assertEquals(ApiScopeToggle.ON, SpokeTools.savedMode(promoted, SpokeToolId.REMEMBER))
        val localNames = SpokeTools.offered(promoted, templateSupportsTools = true, localModel = true).map { it.functionName }
        assertTrue(localNames.contains("remember"))

        val turnedOff = SpokeTools.withQuickMasterToggle(promoted, localModel = true)
        assertFalse(SpokeTools.isQuickToolsActive(turnedOff, localModel = true))
        assertEquals(ApiScopeToggle.OFF, SpokeTools.masterMode(turnedOff))
    }

    @Test
    fun quickWebToggleAutoEnablesMasterUnlocksCoreToolsAndOverridesApiLock() {
        // Case 1: Everything off -> 1 tap enables master, webAccess, web_search, and open_page
        val allOff = SpokeToolSettings()
        assertFalse(SpokeTools.isQuickCategoryActive(allOff, ToolboxCategory.WEB, localModel = true))
        val webEnabled = SpokeTools.withQuickCategoryToggle(allOff, ToolboxCategory.WEB, localModel = true)
        assertTrue(SpokeTools.isQuickToolsActive(webEnabled, localModel = true))
        assertTrue(SpokeTools.isQuickCategoryActive(webEnabled, ToolboxCategory.WEB, localModel = true))
        assertEquals(ApiScopeToggle.ON, SpokeTools.masterMode(webEnabled))
        assertEquals(ApiScopeToggle.ON, SpokeTools.webAccessMode(webEnabled))
        assertEquals(ApiScopeToggle.ON, SpokeTools.savedMode(webEnabled, SpokeToolId.WEB_SEARCH))
        assertEquals(ApiScopeToggle.ON, SpokeTools.savedMode(webEnabled, SpokeToolId.OPEN_PAGE))
        val offeredNames = SpokeTools.offered(webEnabled, templateSupportsTools = true, localModel = true)
            .map { it.functionName }
        assertTrue(offeredNames.containsAll(listOf("web_search", "open_page", "search_page", "read_page")))

        // Case 2: master + webAccess + web_search + open_page all set to API -> inactive on local, 1 tap promotes to ON
        var apiLocked = SpokeTools.withMasterMode(SpokeToolSettings(), ApiScopeToggle.API)
        apiLocked = SpokeTools.withWebAccessMode(apiLocked, ApiScopeToggle.API)
        apiLocked = SpokeTools.withMode(apiLocked, SpokeToolId.WEB_SEARCH, ApiScopeToggle.API)
        apiLocked = SpokeTools.withMode(apiLocked, SpokeToolId.OPEN_PAGE, ApiScopeToggle.API)
        assertFalse(SpokeTools.isQuickCategoryActive(apiLocked, ToolboxCategory.WEB, localModel = true))
        assertTrue(SpokeTools.isQuickCategoryActive(apiLocked, ToolboxCategory.WEB, localModel = false))

        val unlocked = SpokeTools.withQuickCategoryToggle(apiLocked, ToolboxCategory.WEB, localModel = true)
        assertTrue(SpokeTools.isQuickCategoryActive(unlocked, ToolboxCategory.WEB, localModel = true))
        val unlockedNames = SpokeTools.offered(unlocked, templateSupportsTools = true, localModel = true)
            .map { it.functionName }
        assertTrue(unlockedNames.containsAll(listOf("web_search", "open_page", "search_page", "read_page")))

        // Case 3: Tapping an active category turns only that category OFF while keeping master ON
        val webOff = SpokeTools.withQuickCategoryToggle(unlocked, ToolboxCategory.WEB, localModel = true)
        assertTrue(SpokeTools.isQuickToolsActive(webOff, localModel = true))
        assertFalse(SpokeTools.isQuickCategoryActive(webOff, ToolboxCategory.WEB, localModel = true))
        assertFalse(webOff.webAccess)
    }

    @Test
    fun quickWorkspaceCodeAndCanvasTogglesAutoEnableMasterAndOverrideApi() {
        val base = SpokeToolSettings(workspaceUri = "content://tree")

        val ws = SpokeTools.withQuickCategoryToggle(base, ToolboxCategory.WORKSPACE, localModel = true)
        assertTrue(SpokeTools.isQuickCategoryActive(ws, ToolboxCategory.WORKSPACE, localModel = true))
        val wsNames = SpokeTools.offered(ws, templateSupportsTools = true, localModel = true).map { it.functionName }
        assertTrue(wsNames.containsAll(listOf("list_folder", "read_file", "search_files", "write_file", "edit_file")))

        val code = SpokeTools.withQuickCategoryToggle(base, ToolboxCategory.CODE, localModel = true)
        assertTrue(SpokeTools.isQuickCategoryActive(code, ToolboxCategory.CODE, localModel = true))
        assertTrue(
            SpokeTools.offered(code, templateSupportsTools = true, contextTokens = 32_768, localModel = true)
                .any { it.functionName == "run_python" },
        )

        val canvasApi = SpokeTools.withCanvasMode(SpokeTools.withMasterMode(base, ApiScopeToggle.API), ApiScopeToggle.API)
        assertFalse(SpokeTools.isQuickCategoryActive(canvasApi, ToolboxCategory.CANVAS, localModel = true))
        val canvasOn = SpokeTools.withQuickCategoryToggle(canvasApi, ToolboxCategory.CANVAS, localModel = true)
        assertTrue(SpokeTools.isQuickCategoryActive(canvasOn, ToolboxCategory.CANVAS, localModel = true))
        val canvasNames = SpokeTools.offered(canvasOn, templateSupportsTools = true, localModel = true)
            .map { it.functionName }
            .filter { it.startsWith("canvas_") }
        assertEquals(listOf("canvas_write", "canvas_edit", "canvas_read"), canvasNames)
    }
}

class CalculatorToolTest {
    @Test
    fun evaluatesArithmetic() {
        assertEquals("4", CalculatorTool.run("2+2").getOrThrow())
        assertEquals("20", CalculatorTool.run("(2+3)*4").getOrThrow())
        assertEquals("2.5", CalculatorTool.run("10/4").getOrThrow())
        assertEquals("2", CalculatorTool.run("-3+5").getOrThrow())
        assertEquals("3", CalculatorTool.run("1.5*2").getOrThrow())
        assertEquals("0.3", CalculatorTool.run("0.1+0.2").getOrThrow())
        assertEquals("1", CalculatorTool.run("((1))").getOrThrow())
        assertEquals("-6", CalculatorTool.run("2*-3").getOrThrow())
        assertEquals("100", CalculatorTool.run("1e2").getOrThrow())
        assertEquals("1024", CalculatorTool.run("2^10").getOrThrow())
        assertEquals("3", CalculatorTool.run("SQRT(9)").getOrThrow())
        assertEquals("3", CalculatorTool.run("LOG10(1000)").getOrThrow())
        assertEquals("120", CalculatorTool.run("FACT(5)").getOrThrow())
        assertEquals("1", CalculatorTool.run("SIN(90)").getOrThrow())
        assertEquals("0", CalculatorTool.run("SINR(0)").getOrThrow())
        assertEquals("true", CalculatorTool.run("2^10 > 1000").getOrThrow())
        closeTo("2*PI", "6.283185307")
    }

    @Test
    fun rejectsNamesAssignmentAndDivisionByZero() {
        assertEquals("Not a math expression.", failure(""))
        assertTrue(failure("foo").isNotBlank())
        assertTrue(failure("x=1").isNotBlank())
        assertTrue(failure("2+").isNotBlank())
        assertTrue(failure("1/0").isNotBlank())
        assertTrue(failure("STR_UPPER(\"hi\")").isNotBlank())
    }

    private fun closeTo(expression: String, expected: String) {
        val actual = BigDecimal(CalculatorTool.run(expression).getOrThrow())
        val delta = actual.subtract(BigDecimal(expected)).abs()
        assertTrue("$expression -> $actual", delta < BigDecimal("0.000001"))
    }

    private fun failure(expression: String): String =
        CalculatorTool.run(expression).exceptionOrNull()?.message ?: error("expected a failure")
}
