package org.bindx.manager.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalApiClientStoreTest {

    @Test
    fun `provisions bx_ key, retrieves for card view-copy, and enforces duplicate name check`() {
        val store = LocalApiClientStore(InMemoryBackingStore())
        val created = store.createClient("Open WebUI", listOf("TEXT_LLM", "VISION"))

        assertTrue(created.apiKey.startsWith("bx_"))
        assertEquals("webapi:open-webui", created.client.virtualPackageName)
        assertEquals(created.apiKey, store.getApiKey(created.client.id))

        // Duplicate name (case-insensitive) is detected
        assertNotNull(store.findActiveByAppName("open webui"))
        var threw = false
        try {
            store.createClient("OPEN WEBUI", listOf("TEXT_LLM"))
        } catch (_: IllegalStateException) {
            threw = true
        }
        assertTrue("Duplicate App Name should fail createClient so UI shows Revoke/Renew", threw)
    }

    @Test
    fun `renewing key immediately invalidates previous key and authorizes new key`() {
        val store = LocalApiClientStore(InMemoryBackingStore())
        val created = store.createClient("Continue", listOf("TEXT_LLM"))
        val oldKey = created.apiKey

        val renewed = store.renewClientKey(created.client.id)!!
        assertNotEquals(oldKey, renewed.apiKey)
        assertTrue(renewed.renewed)
        assertEquals(renewed.apiKey, store.getApiKey(created.client.id))

        // Old key -> 401
        val oldAuth = store.authorizeRequest("Bearer $oldKey", "TEXT_LLM")
        assertTrue(oldAuth is BearerAuthResult.Unauthorized)

        // New key -> Authorized
        val newAuth = store.authorizeRequest("Bearer ${renewed.apiKey}", "TEXT_LLM")
        assertTrue(newAuth is BearerAuthResult.Authorized)
    }

    @Test
    fun `enforces 401 on missing-invalid-revoked key and 403 on ungranted modality`() {
        val store = LocalApiClientStore(InMemoryBackingStore())
        val created = store.createClient("My Script", listOf("TEXT_LLM"))

        assertTrue(store.authorizeRequest(null, "TEXT_LLM") is BearerAuthResult.Unauthorized)
        assertTrue(store.authorizeRequest("Bearer wrong", "TEXT_LLM") is BearerAuthResult.Unauthorized)

        // Granted modality -> Authorized
        assertTrue(store.authorizeRequest("Bearer ${created.apiKey}", "TEXT_LLM") is BearerAuthResult.Authorized)

        // Ungranted modality -> 403 Forbidden
        assertTrue(store.authorizeRequest("Bearer ${created.apiKey}", "VISION") is BearerAuthResult.Forbidden)
        assertTrue(store.authorizeRequest("Bearer ${created.apiKey}", "TEXT_TO_IMAGE") is BearerAuthResult.Forbidden)

        // Revoke -> 401 Unauthorized and key wiped
        store.revokeClient(created.client.id)
        assertNull(store.getApiKey(created.client.id))
        assertTrue(store.authorizeRequest("Bearer ${created.apiKey}", "TEXT_LLM") is BearerAuthResult.Unauthorized)
    }

    @Test
    fun `respects live BindX Hub grant revocation, expiry, and modality switches`() {
        val store = LocalApiClientStore(InMemoryBackingStore())
        val created = store.createClient("Desktop Client", listOf("TEXT_LLM", "SPEECH_TO_TEXT"))

        // Hub revoked -> 401
        val blocked = store.authorizeRequest("Bearer ${created.apiKey}", "TEXT_LLM") {
            HubClientGrant(found = true, allowedModalities = setOf("TEXT_LLM"), isBlocked = true)
        }
        assertTrue(blocked is BearerAuthResult.Unauthorized)

        // Hub expired -> 401
        val expired = store.authorizeRequest("Bearer ${created.apiKey}", "TEXT_LLM") {
            HubClientGrant(found = true, allowedModalities = setOf("TEXT_LLM"), isExpired = true)
        }
        assertTrue(expired is BearerAuthResult.Unauthorized)

        // Hub granted STT (short alias) -> Authorized for SPEECH_TO_TEXT
        val sttOk = store.authorizeRequest("Bearer ${created.apiKey}", "SPEECH_TO_TEXT") {
            HubClientGrant(found = true, allowedModalities = setOf("TEXT_LLM", "STT"))
        }
        assertTrue(sttOk is BearerAuthResult.Authorized)

        // Hub toggled off STT -> 403 Forbidden
        val sttDenied = store.authorizeRequest("Bearer ${created.apiKey}", "SPEECH_TO_TEXT") {
            HubClientGrant(found = true, allowedModalities = setOf("TEXT_LLM"))
        }
        assertTrue(sttDenied is BearerAuthResult.Forbidden)
    }
}
