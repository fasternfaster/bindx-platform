package org.bindx.runtime.engine

/**
 * RT-04.6 session slot decision. Pure: no engine, no Room, no disk.
 * A warm hit extends the stored turns by one user turn. Anything else prefills the whole prompt.
 */
enum class SessionRole { SYSTEM, USER, ASSISTANT }

data class SessionTurn(val role: SessionRole, val text: String)

sealed class SlotDecision {
    data object FullPrefill : SlotDecision()

    data class WarmSuffix(val userText: String) : SlotDecision()
}

data class AuditReplayRow(
    val promptText: String?,
    val responseText: String?,
    val silent: Boolean = false,
)

object SessionCache {
    private val marker = Regex("""(?m)^(User|Assistant): """)
    private val thinkBlock = Regex("(?is)<think>.*?</think>")
    private val thinkTag = Regex("(?is)</?think>")

    fun isOneShot(canonicalSessionId: String): Boolean {
        if (canonicalSessionId.isBlank()) return true
        val parts = canonicalSessionId.split(":", limit = 3)
        val client = if (parts.size == 3 && parts[0].toIntOrNull() != null) parts[2] else canonicalSessionId
        return client.startsWith("ephemeral-")
    }

    /** Assistant text the way the next Spoke prompt writes it: thought tags removed. */
    fun assistantText(raw: String): String {
        val stripped = thinkTag.replace(thinkBlock.replace(raw, " "), " ").trim()
        return stripped.ifBlank { raw.trim() }
    }

    fun parseSpokePrompt(prompt: String): List<SessionTurn> {
        val turns = mutableListOf<SessionTurn>()
        var rest = prompt
        if (rest.startsWith("System: ")) {
            val sep = rest.indexOf("\n\n")
            if (sep >= 0) {
                turns += SessionTurn(SessionRole.SYSTEM, rest.substring("System: ".length, sep).trim())
                rest = rest.substring(sep + 2)
            }
        }
        if (rest.isEmpty()) return turns
        val matches = marker.findAll(rest).toList()
        if (matches.isEmpty()) {
            val text = rest.trim()
            if (text.isNotEmpty()) turns += SessionTurn(SessionRole.USER, text)
            return turns
        }
        if (matches.first().range.first > 0) {
            val lead = rest.substring(0, matches.first().range.first).trim()
            if (lead.isNotEmpty()) turns += SessionTurn(SessionRole.USER, lead)
        }
        for (i in matches.indices) {
            val role = if (matches[i].groupValues[1] == "User") SessionRole.USER else SessionRole.ASSISTANT
            val start = matches[i].range.last + 1
            val end = if (i + 1 < matches.size) matches[i + 1].range.first else rest.length
            turns += SessionTurn(role, rest.substring(start, end).trim())
        }
        return turns
    }

    fun decide(stored: List<SessionTurn>, prompt: String): SlotDecision {
        if (stored.isEmpty()) return SlotDecision.FullPrefill
        val parsed = parseSpokePrompt(prompt)
        if (parsed.size != stored.size + 1) return SlotDecision.FullPrefill
        val samePrefix = parsed.dropLast(1).zip(stored).all { (next, kept) ->
            next.role == kept.role && next.text == kept.text
        }
        val added = parsed.last()
        if (!samePrefix || added.role != SessionRole.USER) return SlotDecision.FullPrefill
        return SlotDecision.WarmSuffix(added.text)
    }

    fun committedTurns(prompt: String, assistantRaw: String): List<SessionTurn> {
        return parseSpokePrompt(prompt) + SessionTurn(SessionRole.ASSISTANT, assistantText(assistantRaw))
    }

    /**
     * Prompt the worker should prefill.
     * A client prompt that already contains the previous turn is returned unchanged.
     * A null text column returns the client prompt with no audit history.
     * A silent row is not a replay source.
     */
    fun promptForWorker(clientPrompt: String, rows: List<AuditReplayRow>): String {
        val replayable = rows.filter { !it.silent }
        if (replayable.isEmpty()) return clientPrompt
        if (replayable.any { it.promptText == null || it.responseText == null }) return clientPrompt
        val previous = replayable.last().promptText.orEmpty()
        if (previous.isNotEmpty() && clientPrompt.contains(previous)) return clientPrompt
        val built = StringBuilder()
        for (row in replayable) {
            built.append("User: ").append(row.promptText!!.trim()).append('\n')
            built.append("Assistant: ").append(row.responseText!!.trim()).append("\n\n")
        }
        built.append("User: ").append(clientPrompt.trim())
        return built.toString()
    }

    fun keepParkedCopy(stateBytes: Long, permissibleBytes: Long): Boolean {
        return stateBytes > 0L && stateBytes <= permissibleBytes
    }

    /** Rough RAM for a second LiteRT conversation. Two kilobytes per context token. */
    fun litertSlotBytes(contextTokens: Int): Long {
        return contextTokens.coerceAtLeast(512).toLong() * 2048L
    }

    fun suffixText(userText: String): String = "\n\nUser: $userText"
}

/**
 * RAM copies of session turns and, for llama, the KV bytes. No files.
 * The active slot is the one whose KV is in the native context.
 */
class SessionSlotMemory {
    private data class Parked(
        val turns: List<SessionTurn>,
        val state: ByteArray,
        var usedAt: Long,
    )

    private val parked = LinkedHashMap<String, Parked>()
    var activeId: String? = null
        private set
    var activeTurns: List<SessionTurn> = emptyList()
        private set
    var modelId: String? = null
        private set

    sealed class Switch {
        data object Stay : Switch()

        data class Restore(val state: ByteArray) : Switch()

        data object Fresh : Switch()
    }

    fun discardAll() {
        parked.clear()
        activeId = null
        activeTurns = emptyList()
    }

    fun bindModel(modelId: String) {
        if (this.modelId != null && this.modelId != modelId) discardAll()
        this.modelId = modelId
    }

    fun dropActive() {
        activeId?.let { parked.remove(it) }
        activeId = null
        activeTurns = emptyList()
    }

    fun clearActiveTurns() {
        activeTurns = emptyList()
    }

    /** Point the active slot back at a resident the caller kept. Drops a parked copy of that id. */
    fun adopt(id: String?, turns: List<SessionTurn>) {
        if (id != null) parked.remove(id)
        activeId = id
        activeTurns = turns
    }

    /** Park the active slot's KV, then clear the active pointer. */
    fun reparkActive(state: ByteArray, permissibleBytes: Long) {
        val id = activeId ?: return
        if (activeTurns.isNotEmpty() &&
            state.isNotEmpty() &&
            SessionCache.keepParkedCopy(state.size.toLong(), permissibleBytes)
        ) {
            parked[id] = Parked(activeTurns, state, System.nanoTime())
            trim(permissibleBytes)
        } else {
            parked.remove(id)
        }
        activeId = null
        activeTurns = emptyList()
    }

    /**
     * Move the native context to [sessionId].
     * [capture] is the active slot's KV, or null when it could not be copied.
     * [retainPrevious] keeps the previous turns with no byte copy (LiteRT parks the conversation itself).
     * Copies that do not fit [permissibleBytes] are dropped, oldest first.
     */
    fun switchTo(
        sessionId: String,
        capture: ByteArray?,
        permissibleBytes: Long,
        retainPrevious: Boolean = false,
    ): Switch {
        if (sessionId == activeId) return Switch.Stay
        val previous = activeId
        if (previous != null && activeTurns.isNotEmpty()) {
            val keepBytes = capture != null && SessionCache.keepParkedCopy(capture.size.toLong(), permissibleBytes)
            val keepTurns = capture == null && retainPrevious
            if (keepBytes || keepTurns) {
                parked[previous] = Parked(activeTurns, capture ?: ByteArray(0), System.nanoTime())
            } else {
                parked.remove(previous)
            }
        }
        val hit = parked.remove(sessionId)
        if (capture != null) trim(permissibleBytes)
        if (retainPrevious) trimTurnOnly()
        activeId = sessionId
        return if (hit != null) {
            activeTurns = hit.turns
            Switch.Restore(hit.state)
        } else {
            activeTurns = emptyList()
            Switch.Fresh
        }
    }

    fun decide(prompt: String): SlotDecision = SessionCache.decide(activeTurns, prompt)

    fun commit(prompt: String, assistantRaw: String) {
        activeTurns = SessionCache.committedTurns(prompt, assistantRaw)
    }

    fun parkedCount(): Int = parked.size

    private fun trim(permissibleBytes: Long) {
        while (parked.values.sumOf { it.state.size.toLong() } > permissibleBytes && parked.isNotEmpty()) {
            val eldest = parked.entries.minByOrNull { it.value.usedAt } ?: break
            parked.remove(eldest.key)
        }
    }

    /** LiteRT keeps at most one extra conversation. Empty state marks those turn lists. */
    private fun trimTurnOnly() {
        while (parked.entries.count { it.value.state.isEmpty() } > 1) {
            val eldest = parked.entries.filter { it.value.state.isEmpty() }.minByOrNull { it.value.usedAt } ?: break
            parked.remove(eldest.key)
        }
    }
}
