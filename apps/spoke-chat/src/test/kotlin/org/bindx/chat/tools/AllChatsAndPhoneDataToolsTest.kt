package org.bindx.chat.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AllChatsAndPhoneDataToolsTest {
    @Test
    fun `new search and phone-data tools default off and support off-on-api modes`() {
        val defaults = SpokeToolSettings()
        assertFalse(defaults.searchAllChats)
        assertFalse(defaults.searchContacts)
        assertFalse(defaults.searchCalendar)
        assertFalse(defaults.recentPhotoMetadata)

        val apiMode = SpokeTools.withMode(defaults, SpokeToolId.SEARCH_ALL_CHATS, ApiScopeToggle.API)
        assertTrue(apiMode.searchAllChats)
        assertEquals(ApiScopeToggle.API, SpokeTools.savedMode(apiMode, SpokeToolId.SEARCH_ALL_CHATS))

        val contactsOn = SpokeTools.withMode(defaults, SpokeToolId.SEARCH_CONTACTS, ApiScopeToggle.ON)
        assertTrue(contactsOn.searchContacts)
        assertEquals(ApiScopeToggle.ON, SpokeTools.savedMode(contactsOn, SpokeToolId.SEARCH_CONTACTS))
    }

    @Test
    fun `AllChatsSearch searches across chats and strips base64 images and URLs`() {
        val source = object : AllChatsSource {
            override fun loadAllChats(): List<ChatRecord> = listOf(
                ChatRecord(
                    sessionId = "s1",
                    title = "Kotlin Coroutines",
                    updatedAt = 200L,
                    messages = listOf(
                        ChatMessageRecord("User", "See https://example.com/secret and ![img](data:image/png;base64,AAAA)", 100L),
                        ChatMessageRecord("Assistant", "Use structured concurrency with coroutineScope.", 150L),
                    ),
                ),
                ChatRecord(
                    sessionId = "s2",
                    title = "Dinner Plans",
                    updatedAt = 300L,
                    messages = listOf(
                        ChatMessageRecord("User", "Let us try the ramen place on Friday.", 250L),
                    ),
                ),
            )
        }

        val hit = AllChatsSearch.run(source, """{"query":"structured concurrency"}""")
        assertFalse(hit.error)
        assertTrue(hit.text.contains("Kotlin Coroutines"))
        assertTrue(hit.text.contains("structured concurrency"))

        val strippedUrl = AllChatsSearch.run(source, """{"query":"example.com"}""")
        assertTrue(strippedUrl.text.contains("No saved conversations match"))

        val strippedB64 = AllChatsSearch.run(source, """{"query":"AAAA"}""")
        assertTrue(strippedB64.text.contains("No saved conversations match"))
    }

    @Test
    fun `PhoneDataTools handles permission-denied and granted queries`() {
        val deniedContacts = object : ContactsProvider {
            override fun hasPermission() = false
            override fun search(query: String, limit: Int) = emptyList<ContactRecord>()
        }
        val deniedRun = PhoneDataTools.searchContacts(deniedContacts, """{"query":"Alice"}""")
        assertTrue(deniedRun.error)
        assertTrue(deniedRun.text.contains("Contacts permission is not granted"))

        val grantedContacts = object : ContactsProvider {
            override fun hasPermission() = true
            override fun search(query: String, limit: Int) = listOf(
                ContactRecord("Alice Smith", phones = listOf("+1-555-0100"), emails = listOf("alice@example.org")),
            )
        }
        val contactRun = PhoneDataTools.searchContacts(grantedContacts, """{"query":"Alice"}""")
        assertFalse(contactRun.error)
        assertTrue(contactRun.text.contains("Alice Smith"))
        assertTrue(contactRun.text.contains("+1-555-0100"))

        val calendar = object : CalendarProvider {
            override fun hasPermission() = true
            override fun queryEvents(startMs: Long, endMs: Long, query: String, limit: Int) = listOf(
                CalendarEventRecord("Design Sync", startMs = 1_700_000_000_000L, endMs = 1_700_003_600_000L, location = "Room B"),
            )
        }
        val calRun = PhoneDataTools.searchCalendar(calendar, """{"query":"Design"}""", nowMs = 1_700_000_000_000L)
        assertFalse(calRun.error)
        assertTrue(calRun.text.contains("Design Sync"))
        assertTrue(calRun.text.contains("Room B"))

        val photos = object : PhotoMetadataProvider {
            override fun hasPermission() = true
            override fun queryRecent(limit: Int, album: String) = listOf(
                PhotoMetadataRecord("IMG_001.jpg", dateTakenMs = 1_700_000_000_000L, width = 4032, height = 3024, album = "Camera", mimeType = "image/jpeg"),
            )
        }
        val photoRun = PhoneDataTools.recentPhotoMetadata(photos, """{"limit":5}""")
        assertFalse(photoRun.error)
        assertTrue(photoRun.text.contains("IMG_001.jpg"))
        assertTrue(photoRun.text.contains("4032x3024"))
        assertTrue(photoRun.text.contains("Camera"))
    }

    @Test
    fun `ToolApproval enforces ALWAYS_ASK and tainting for new tools`() {
        assertEquals(ApprovalPolicy.ALWAYS_ASK, ToolApproval.policyFor("search_contacts"))
        assertEquals(ApprovalPolicy.ALWAYS_ASK, ToolApproval.policyFor("search_calendar"))
        assertEquals(ApprovalPolicy.ALWAYS_ASK, ToolApproval.policyFor("recent_photo_metadata"))
        assertEquals(ApprovalPolicy.AUTO, ToolApproval.policyFor("search_all_chats"))

        assertTrue(ToolApproval.taints("search_all_chats"))
        assertTrue(ToolApproval.taints("search_contacts"))
        assertTrue(ToolApproval.taints("search_calendar"))
        assertTrue(ToolApproval.taints("recent_photo_metadata"))

        val prompt = ToolApproval.phoneDataPrompt("search_contacts", """{"query":"Bob"}""")
        assertNotNull(prompt)
        assertTrue(prompt!!.summary.contains("Bob"))
        assertTrue(prompt.detail.contains("every read"))
    }
}
