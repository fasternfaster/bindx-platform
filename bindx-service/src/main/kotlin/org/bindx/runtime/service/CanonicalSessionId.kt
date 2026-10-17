package org.bindx.runtime.service

import java.util.UUID

/**
 * Authoritative UID & package composite session key helper (IPC-01.8, SPOKE-05.1, RT-04.6).
 *
 * Mints canonical composite session keys at the Binder boundary:
 *   CanonicalSessionId = "${callingUid}:${packageName}:${clientPart}"
 *
 * Where [clientPart] is the non-blank clientSessionId or a unique ephemeral key
 * ("ephemeral-${UUID.randomUUID()}"), completely eliminating the empty-string audit sinkhole
 * and guaranteeing cryptographic & OS boundary isolation against cross-app session hijacking.
 */
object CanonicalSessionId {
    fun canonicalize(callingUid: Int, packageName: String, clientSessionId: String?): String {
        val trimmed = clientSessionId?.trim()
        val prefix = "$callingUid:$packageName:"
        if (trimmed != null && trimmed.startsWith(prefix) && trimmed.length > prefix.length) {
            return trimmed
        }
        val clientPart = trimmed?.takeIf { it.isNotEmpty() } ?: "ephemeral-${UUID.randomUUID()}"
        return "$prefix$clientPart"
    }

    /**
     * Extracts the client-facing session identifier for display in UI cards,
     * session lists, and titles (e.g. Conversation Inspector).
     * If the session ID is not in composite format, returns the raw string.
     */
    fun extractDisplaySessionId(canonicalSessionId: String): String {
        val parts = canonicalSessionId.split(":", limit = 3)
        return if (parts.size == 3 && parts[0].toIntOrNull() != null) {
            parts[2]
        } else {
            canonicalSessionId
        }
    }
}
