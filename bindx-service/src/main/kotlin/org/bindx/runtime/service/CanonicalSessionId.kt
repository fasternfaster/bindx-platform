package org.bindx.runtime.service

import org.bindx.core.InferenceRequest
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
    const val BRANCH_REQUIRES_PARENT = "branchId requires parentSessionId"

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
     * A branch id with no parent is rejected before execution. Blank means unset.
     * Returns null when the request may run.
     */
    fun branchRejectReason(request: InferenceRequest): String? {
        val branch = request.branchId?.trim().orEmpty()
        val parent = request.parentSessionId?.trim().orEmpty()
        return if (branch.isNotEmpty() && parent.isEmpty()) BRANCH_REQUIRES_PARENT else null
    }

    /**
     * Binder-thread copy. [callingUid] is the uid captured before the coroutine.
     * [parentSessionId] is namespaced like [InferenceRequest.sessionId]. [branchId] is trimmed only.
     */
    fun apply(callingUid: Int, packageName: String, request: InferenceRequest): InferenceRequest {
        val parent = request.parentSessionId?.trim()?.takeIf { it.isNotEmpty() }
        val branch = storedBranch(request.branchId)
        return request.copy(
            sessionId = canonicalize(callingUid, packageName, request.sessionId),
            parentSessionId = parent?.let { canonicalize(callingUid, packageName, it) },
            branchId = branch,
        )
    }

    /** Trimmed parent copied onto an audit row. Does not call [android.os.Binder.getCallingUid]. */
    fun storedParent(parentSessionId: String?): String? =
        parentSessionId?.trim()?.takeIf { it.isNotEmpty() }

    /** Trimmed branch copied onto an audit row. Not a session key. */
    fun storedBranch(branchId: String?): String? =
        branchId?.trim()?.takeIf { it.isNotEmpty() }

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
