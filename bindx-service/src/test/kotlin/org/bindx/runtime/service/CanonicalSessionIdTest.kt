package org.bindx.runtime.service

import org.bindx.core.InferenceRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CanonicalSessionIdTest {

    @Test
    fun `canonicalize with explicit clientSessionId creates composite key`() {
        val result = CanonicalSessionId.canonicalize(
            callingUid = 10142,
            packageName = "org.bindx.chat",
            clientSessionId = "user_chat_1",
        )
        assertEquals("10142:org.bindx.chat:user_chat_1", result)
    }

    @Test
    fun `canonicalize with null clientSessionId mints unique ephemeral key`() {
        val key1 = CanonicalSessionId.canonicalize(
            callingUid = 10142,
            packageName = "org.bindx.chat",
            clientSessionId = null,
        )
        val key2 = CanonicalSessionId.canonicalize(
            callingUid = 10142,
            packageName = "org.bindx.chat",
            clientSessionId = null,
        )
        assertTrue(key1.startsWith("10142:org.bindx.chat:ephemeral-"))
        assertTrue(key2.startsWith("10142:org.bindx.chat:ephemeral-"))
        assertNotEquals(key1, key2)
    }

    @Test
    fun `canonicalize with blank or whitespace clientSessionId mints ephemeral key eliminating sinkhole`() {
        val keyEmpty = CanonicalSessionId.canonicalize(
            callingUid = 10142,
            packageName = "org.bindx.chat",
            clientSessionId = "",
        )
        val keySpaces = CanonicalSessionId.canonicalize(
            callingUid = 10142,
            packageName = "org.bindx.chat",
            clientSessionId = "   ",
        )
        assertTrue(keyEmpty.startsWith("10142:org.bindx.chat:ephemeral-"))
        assertTrue(keySpaces.startsWith("10142:org.bindx.chat:ephemeral-"))
        assertNotEquals("", keyEmpty)
        assertNotEquals("", keySpaces)
    }

    @Test
    fun `canonicalize is idempotent when string is already canonical for caller`() {
        val canonical = "10142:org.bindx.chat:my_session"
        val result = CanonicalSessionId.canonicalize(
            callingUid = 10142,
            packageName = "org.bindx.chat",
            clientSessionId = canonical,
        )
        assertEquals(canonical, result)
    }

    @Test
    fun `canonicalize prevents spoofing across app boundaries`() {
        // App B (UID 10199, com.evil.app) tries to forge App A's prefix
        val spoofAttempt = "10142:org.bindx.chat:confidential_session"
        val result = CanonicalSessionId.canonicalize(
            callingUid = 10199,
            packageName = "com.evil.app",
            clientSessionId = spoofAttempt,
        )
        // Must be quarantined under App B's authoritative identity
        assertEquals("10199:com.evil.app:10142:org.bindx.chat:confidential_session", result)
    }

    @Test
    fun `canonicalize partitions identical clientSessionIds across distinct apps`() {
        val keyAppA = CanonicalSessionId.canonicalize(
            callingUid = 10142,
            packageName = "org.bindx.chat",
            clientSessionId = "shared_name",
        )
        val keyAppB = CanonicalSessionId.canonicalize(
            callingUid = 10145,
            packageName = "org.bindx.notes",
            clientSessionId = "shared_name",
        )
        assertNotEquals(keyAppA, keyAppB)
        assertEquals("10142:org.bindx.chat:shared_name", keyAppA)
        assertEquals("10145:org.bindx.notes:shared_name", keyAppB)
    }

    @Test
    fun `canonicalize partitions identical package across distinct UIDs`() {
        val keyWorkProfile = CanonicalSessionId.canonicalize(
            callingUid = 20142,
            packageName = "org.bindx.chat",
            clientSessionId = "daily_standup",
        )
        val keyPersonalProfile = CanonicalSessionId.canonicalize(
            callingUid = 10142,
            packageName = "org.bindx.chat",
            clientSessionId = "daily_standup",
        )
        assertNotEquals(keyWorkProfile, keyPersonalProfile)
        assertEquals("20142:org.bindx.chat:daily_standup", keyWorkProfile)
        assertEquals("10142:org.bindx.chat:daily_standup", keyPersonalProfile)
    }

    @Test
    fun `extractDisplaySessionId extracts client part or ephemeral token`() {
        assertEquals(
            "my_session",
            CanonicalSessionId.extractDisplaySessionId("10142:org.bindx.chat:my_session"),
        )
        assertEquals(
            "ephemeral-abcd-1234",
            CanonicalSessionId.extractDisplaySessionId("10142:org.bindx.chat:ephemeral-abcd-1234"),
        )
        // Non-composite legacy fallback
        assertEquals(
            "legacy-session-id",
            CanonicalSessionId.extractDisplaySessionId("legacy-session-id"),
        )
    }

    @Test
    fun `apply namespaces parent and stores branch trimmed`() {
        val applied = CanonicalSessionId.apply(
            callingUid = 10142,
            packageName = "org.bindx.chat",
            request = InferenceRequest(
                requestId = "r",
                prompt = "hi",
                sessionId = "turn",
                parentSessionId = " chat-file ",
                branchId = " node-1 ",
            ),
        )
        assertEquals("10142:org.bindx.chat:turn", applied.sessionId)
        assertEquals("10142:org.bindx.chat:chat-file", applied.parentSessionId)
        assertEquals("node-1", applied.branchId)
    }

    @Test
    fun `apply keeps a parent that is already canonical for this caller`() {
        val parent = "10142:org.bindx.chat:chat-file"
        val applied = CanonicalSessionId.apply(
            callingUid = 10142,
            packageName = "org.bindx.chat",
            request = InferenceRequest(
                requestId = "r",
                prompt = "hi",
                sessionId = "turn",
                parentSessionId = parent,
                branchId = "node-1",
            ),
        )
        assertEquals(parent, applied.parentSessionId)
        assertEquals("node-1", applied.branchId)
    }

    @Test
    fun `apply reprefixes a parent that belongs to another app`() {
        val appA = CanonicalSessionId.canonicalize(10142, "org.bindx.chat", "chat-file")
        val applied = CanonicalSessionId.apply(
            callingUid = 10199,
            packageName = "com.evil.app",
            request = InferenceRequest(
                requestId = "r",
                prompt = "hi",
                sessionId = "stolen",
                parentSessionId = appA,
                branchId = "node-1",
            ),
        )
        assertNotEquals(appA, applied.parentSessionId)
        assertEquals("10199:com.evil.app:$appA", applied.parentSessionId)
    }

    @Test
    fun `branchId without a parent is rejected`() {
        val missing = InferenceRequest(requestId = "r", prompt = "hi", branchId = "node-1")
        assertEquals(
            CanonicalSessionId.BRANCH_REQUIRES_PARENT,
            CanonicalSessionId.branchRejectReason(missing),
        )
        val spaces = InferenceRequest(requestId = "r", prompt = "hi", branchId = "  ", parentSessionId = " ")
        assertNull(CanonicalSessionId.branchRejectReason(spaces))
        val trunk = InferenceRequest(requestId = "r", prompt = "hi")
        assertNull(CanonicalSessionId.branchRejectReason(trunk))
    }
}
