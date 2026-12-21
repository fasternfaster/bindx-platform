package org.bindx.chat.tools

import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

/**
 * One denied call in this user turn. [canonicalArgs] ignores JSON key order and whitespace
 * so a retry of the same call matches.
 */
internal data class CallSignature(val functionName: String, val canonicalArgs: String)

/**
 * Taint and denials for one user turn. A new user message, including an ask answer, starts a new one.
 * [deniedCalls] holds calls the user already declined. The harness returns the stored payload
 * and does not show the card again.
 */
internal class TurnSecurityState {
    var localSensitiveReadOccurred: Boolean = false
    val deniedCalls: MutableSet<CallSignature> = mutableSetOf()
    val deniedCanvasHosts: MutableSet<String> = mutableSetOf()
    private val denialPayloads = HashMap<CallSignature, String>()

    fun rememberDenial(signature: CallSignature, payload: String) {
        deniedCalls.add(signature)
        denialPayloads[signature] = payload
    }

    fun denialOf(signature: CallSignature): String? = denialPayloads[signature]
}

/**
 * Trust for the open chat. Cleared when the user switches chats or starts a new one.
 * Never written to preferences.
 */
internal class ChatToolTrust {
    val trustedWorkspacePaths: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val trustedHosts: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val visitedHosts: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val trustedCanvasHosts: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val trustedPhoneDataTools: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun clear() {
        trustedWorkspacePaths.clear()
        trustedHosts.clear()
        visitedHosts.clear()
        trustedCanvasHosts.clear()
        trustedPhoneDataTools.clear()
    }
}

/** What the inline card is asking, and what the user chose. */
internal sealed class ApprovalPrompt {
    data class File(val proposal: WorkspaceProposal) : ApprovalPrompt()

    data class Network(
        val title: String,
        val method: String,
        val url: String,
        val host: String,
        val headersPreview: String,
        val bodyPreview: String,
        val highlightQuery: Boolean,
    ) : ApprovalPrompt()

    data class PhoneData(
        val toolName: String,
        val title: String,
        val summary: String,
        val detail: String,
    ) : ApprovalPrompt()
}

internal sealed class ApprovalChoice {
    data object Allow : ApprovalChoice()
    data object AllowForChat : ApprovalChoice()
    data object AllowAlways : ApprovalChoice()
    data class Deny(val feedback: String) : ApprovalChoice()
}

/**
 * Decides whether a call blocks, and the text a denial returns to the model.
 * The harness evaluates one call at a time, as soon as that call is emitted.
 */
internal object ToolApproval {
    const val DENIED =
        """{"status":"denied_by_user","instruction":"The user declined this action. Do not retry this tool call. Acknowledge the cancellation and continue."}"""

    private const val PREVIEW = 400

    fun denied(feedback: String): String {
        val note = feedback.trim()
        if (note.isEmpty()) return DENIED
        return JSONObject()
            .put("status", "denied_by_user")
            .put("user_feedback", note)
            .put(
                "instruction",
                "The user declined this action with feedback. Adjust your approach according to user_feedback.",
            )
            .toString()
    }

    fun isDenial(text: String): Boolean = text.contains("\"status\":\"denied_by_user\"")

    fun signature(name: String, arguments: String): CallSignature =
        CallSignature(name, canonicalArgs(arguments))

    fun policyFor(name: String): ApprovalPolicy =
        SpokeTools.byFunction(name)?.approval ?: ApprovalPolicy.AUTO

    fun phoneDataPrompt(name: String, arguments: String): ApprovalPrompt.PhoneData? {
        val tool = SpokeTools.byFunction(name) ?: return null
        if (tool.approval != ApprovalPolicy.ALWAYS_ASK) return null
        val summary = when (tool.id) {
            SpokeToolId.SEARCH_CONTACTS -> {
                val query = SpokeToolRunner.stringField(arguments, "query").orEmpty().ifBlank { "(empty query)" }
                "Query contacts for \"$query\""
            }
            SpokeToolId.SEARCH_CALENDAR -> {
                val query = SpokeToolRunner.stringField(arguments, "query").orEmpty().trim()
                val defaultBack = if (query.isNotEmpty()) PhoneDataTools.DEFAULT_QUERY_DAYS_BACK else PhoneDataTools.DEFAULT_BROWSE_DAYS_BACK
                val defaultAhead = if (query.isNotEmpty()) PhoneDataTools.DEFAULT_QUERY_DAYS_AHEAD else PhoneDataTools.DEFAULT_BROWSE_DAYS_AHEAD
                val daysBack = (SpokeToolRunner.intField(arguments, "days_back") ?: defaultBack)
                    .coerceIn(0, PhoneDataTools.MAX_DAYS_RANGE)
                val daysAhead = (SpokeToolRunner.intField(arguments, "days_ahead") ?: defaultAhead)
                    .coerceIn(1, PhoneDataTools.MAX_DAYS_RANGE)
                val filter = if (query.isBlank()) "all events" else "events matching \"$query\""
                "Read $filter (-${daysBack}d to +${daysAhead}d)"
            }
            else -> return null
        }
        return ApprovalPrompt.PhoneData(
            toolName = name,
            title = tool.title,
            summary = summary,
            detail = "Read-only local query.",
        )
    }

    fun taints(name: String): Boolean = when (if (name == "grep") SpokeToolId.SEARCH_FILES else SpokeTools.byFunction(name)?.id) {
        SpokeToolId.READ_FILE,
        SpokeToolId.SEARCH_FILES,
        SpokeToolId.LIST_FOLDER,
        SpokeToolId.RECALL_ALL,
        SpokeToolId.RECALL_ITEM,
        SpokeToolId.SEARCH_CHAT,
        SpokeToolId.SEARCH_ALL_CHATS,
        SpokeToolId.READ_DOCUMENT,
        SpokeToolId.SEARCH_DOCUMENT,
        SpokeToolId.READ_CLIPBOARD,
        SpokeToolId.GET_LOCATION,
        SpokeToolId.SEARCH_CONTACTS,
        SpokeToolId.SEARCH_CALENDAR,
        -> true
        else -> false
    }

    /**
     * A trusted host skips the card, including a call that sends data.
     * Otherwise a non-GET/HEAD method, a header, a body, or a tainted turn asks first.
     */
    fun webRequestNeedsApproval(arguments: String, tainted: Boolean, trustedHosts: Set<String>): Boolean {
        val host = hostOf(urlOf(arguments))
        if (host != null && host in trustedHosts) return false
        val method = methodOf(arguments)
        if (method != "GET" && method != "HEAD") return true
        if (headersNonEmpty(arguments) || bodyNonBlank(arguments)) return true
        return tainted
    }

    /**
     * Open page runs on its own. After a sensitive read, a query string or a new host asks first.
     * A host the user trusted for this chat skips the card.
     */
    fun openPageNeedsApproval(
        arguments: String,
        tainted: Boolean,
        trustedHosts: Set<String>,
        visitedHosts: Set<String>,
    ): Boolean {
        if (!tainted) return false
        val url = urlOf(arguments) ?: return false
        val host = hostOf(url)
        if (host != null && host in trustedHosts) return false
        if (hasQuery(url)) return true
        return host == null || host !in visitedHosts
    }

    fun networkPrompt(name: String, arguments: String, tainted: Boolean): ApprovalPrompt.Network? {
        val url = urlOf(arguments) ?: return null
        val host = hostOf(url) ?: return null
        val opening = name == SpokeTools.OPEN_PAGE.functionName
        return ApprovalPrompt.Network(
            title = if (opening) SpokeTools.OPEN_PAGE.title else SpokeTools.WEB_REQUEST.title,
            method = if (opening) "GET" else methodOf(arguments),
            url = url,
            host = host,
            headersPreview = clip(headersText(arguments)),
            bodyPreview = clip(bodyText(arguments)),
            highlightQuery = tainted && hasQuery(url),
        )
    }

    /** A call that never left the phone does not count as a visit. */
    fun noteVisit(trust: ChatToolTrust, arguments: String, outcome: ToolRun) {
        if (outcome.text in LOCAL_REFUSALS) return
        val host = hostOf(urlOf(arguments)) ?: return
        trust.visitedHosts.add(host)
    }

    fun canonicalArgs(arguments: String): String {
        val trimmed = arguments.trim()
        if (!trimmed.startsWith("{")) return trimmed
        val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return trimmed
        return canonicalObject(obj)
    }

    fun urlOf(arguments: String): String? {
        val field = SpokeToolRunner.stringField(arguments, "url")?.trim()
        if (!field.isNullOrEmpty()) return field
        val trimmed = arguments.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("{")) return null
        return trimmed
    }

    fun hostOf(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        val host = uri.host?.trim()?.lowercase()?.removePrefix("[")?.removeSuffix("]").orEmpty()
        return host.ifEmpty { null }
    }

    private fun methodOf(arguments: String): String =
        SpokeToolRunner.stringField(arguments, "method")?.trim()?.uppercase()?.ifEmpty { "GET" } ?: "GET"

    private fun bodyNonBlank(arguments: String): Boolean =
        SpokeToolRunner.stringField(arguments, "body")?.isNotBlank() == true

    private fun headersNonEmpty(arguments: String): Boolean {
        val obj = jsonObject(arguments) ?: return false
        if (!obj.has("headers") || obj.isNull("headers")) return false
        val headers = obj.optJSONObject("headers") ?: return true
        return headers.length() > 0
    }

    private fun headersText(arguments: String): String {
        val headers = jsonObject(arguments)?.optJSONObject("headers") ?: return ""
        if (headers.length() == 0) return ""
        val names = headers.keys().asSequence().toList().sorted()
        return names.joinToString("\n") { name ->
            val value = if (headers.isNull(name)) "" else headers.optString(name)
            "$name: $value"
        }
    }

    private fun bodyText(arguments: String): String =
        SpokeToolRunner.stringField(arguments, "body").orEmpty()

    private fun hasQuery(url: String): Boolean = url.contains('?') || url.contains('&')

    private fun jsonObject(arguments: String): JSONObject? {
        val trimmed = arguments.trim()
        if (!trimmed.startsWith("{")) return null
        return runCatching { JSONObject(trimmed) }.getOrNull()
    }

    private fun clip(text: String): String {
        val trimmed = text.trim()
        if (trimmed.length <= PREVIEW) return trimmed
        return trimmed.take(PREVIEW) + "…"
    }

    private fun canonicalObject(obj: JSONObject): String {
        val names = obj.keys().asSequence().toList().sorted()
        return buildString {
            append('{')
            names.forEachIndexed { index, name ->
                if (index > 0) append(',')
                append(JSONObject.quote(name))
                append(':')
                append(canonicalValue(if (obj.isNull(name)) JSONObject.NULL else obj.opt(name)))
            }
            append('}')
        }
    }

    private fun canonicalValue(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "null"
        is JSONObject -> canonicalObject(value)
        is JSONArray -> buildString {
            append('[')
            for (index in 0 until value.length()) {
                if (index > 0) append(',')
                append(canonicalValue(value.opt(index)))
            }
            append(']')
        }
        is String -> JSONObject.quote(value)
        is Boolean -> value.toString()
        is Number -> JSONObject().put("n", value).toString().removePrefix("{\"n\":").removeSuffix("}")
        else -> JSONObject.quote(value.toString())
    }

    private val LOCAL_REFUSALS = setOf(
        WebAddress.CHAT_REFUSAL,
        WebAddress.CLEARTEXT_REFUSAL,
        "Say which address to open.",
        "Say which address to call.",
        "That address is not an http or https URL.",
        "That HTTP method is not allowed.",
        "The request body is too long.",
        "Headers must be a JSON object.",
        "Too many headers.",
        "A header is not allowed.",
    )
}
