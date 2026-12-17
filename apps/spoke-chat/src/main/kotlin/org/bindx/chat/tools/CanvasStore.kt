package org.bindx.chat.tools

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

/**
 * One immutable committed snapshot of a chat's single-file (`index.html`) interactive canvas (`SPOKE-28.1`).
 */
data class CanvasRevision(
    val version: Int,
    val label: String = "",
    val html: String,
    val diffFromPrev: String = "",
    val messageId: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val linesAdded: Int = 0,
    val linesRemoved: Int = 0,
) {
    fun lineCount(): Int = CanvasDiff.splitLines(html).size

    fun toJson(): JSONObject = JSONObject().apply {
        put("version", version)
        put("label", label)
        put("html", html)
        put("diffFromPrev", diffFromPrev)
        put("messageId", messageId)
        put("createdAt", createdAt)
        put("linesAdded", linesAdded)
        put("linesRemoved", linesRemoved)
    }

    companion object {
        fun fromJson(obj: JSONObject): CanvasRevision = CanvasRevision(
            version = obj.optInt("version", 1),
            label = obj.optString("label", ""),
            html = obj.optString("html", ""),
            diffFromPrev = obj.optString("diffFromPrev", ""),
            messageId = obj.optString("messageId", ""),
            createdAt = obj.optLong("createdAt", 0L),
            linesAdded = obj.optInt("linesAdded", 0),
            linesRemoved = obj.optInt("linesRemoved", 0),
        )
    }
}

internal data class DiffSummary(
    val unified: String,
    val added: Int,
    val removed: Int,
)

/**
 * Lightweight LCS-based unified line diff for single-file canvas revisions (`SPOKE-28.1`, `SPOKE-28.3`).
 */
internal object CanvasDiff {
    private const val CONTEXT_LINES = 2
    private const val MAX_LCS_CELLS = 250_000

    fun splitLines(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val normalized = text.replace("\r\n", "\n")
        val raw = normalized.split('\n')
        return if (normalized.endsWith('\n') && raw.last().isEmpty()) raw.dropLast(1) else raw
    }

    fun diff(before: String, after: String): DiffSummary {
        val oldLines = splitLines(before)
        val newLines = splitLines(after)
        if (oldLines == newLines) return DiffSummary("", 0, 0)
        if (oldLines.isEmpty()) {
            val sb = StringBuilder("@@ -0,0 +1,${newLines.size} @@\n")
            newLines.forEach { sb.append('+').append(it).append('\n') }
            return DiffSummary(sb.toString().trimEnd('\n'), added = newLines.size, removed = 0)
        }
        if (newLines.isEmpty()) {
            val sb = StringBuilder("@@ -1,${oldLines.size} +0,0 @@\n")
            oldLines.forEach { sb.append('-').append(it).append('\n') }
            return DiffSummary(sb.toString().trimEnd('\n'), added = 0, removed = oldLines.size)
        }

        // Trim common prefix and suffix to keep the DP table tiny even for large HTML files.
        var prefix = 0
        val minLen = minOf(oldLines.size, newLines.size)
        while (prefix < minLen && oldLines[prefix] == newLines[prefix]) {
            prefix++
        }
        var suffix = 0
        while (
            suffix < (minLen - prefix) &&
            oldLines[oldLines.size - 1 - suffix] == newLines[newLines.size - 1 - suffix]
        ) {
            suffix++
        }

        val oldMid = oldLines.subList(prefix, oldLines.size - suffix)
        val newMid = newLines.subList(prefix, newLines.size - suffix)

        val ops = ArrayList<DiffOp>(oldLines.size + newLines.size)
        for (i in 0 until prefix) ops.add(DiffOp(' ', i + 1, i + 1, oldLines[i]))

        if (oldMid.size.toLong() * newMid.size.toLong() > MAX_LCS_CELLS) {
            oldMid.forEachIndexed { idx, line ->
                ops.add(DiffOp('-', prefix + idx + 1, -1, line))
            }
            newMid.forEachIndexed { idx, line ->
                ops.add(DiffOp('+', -1, prefix + idx + 1, line))
            }
        } else {
            val m = oldMid.size
            val n = newMid.size
            val dp = Array(m + 1) { IntArray(n + 1) }
            for (i in m - 1 downTo 0) {
                for (j in n - 1 downTo 0) {
                    dp[i][j] = if (oldMid[i] == newMid[j]) {
                        dp[i + 1][j + 1] + 1
                    } else {
                        maxOf(dp[i + 1][j], dp[i][j + 1])
                    }
                }
            }
            var i = 0
            var j = 0
            while (i < m && j < n) {
                if (oldMid[i] == newMid[j]) {
                    ops.add(DiffOp(' ', prefix + i + 1, prefix + j + 1, oldMid[i]))
                    i++
                    j++
                } else if (dp[i + 1][j] >= dp[i][j + 1]) {
                    ops.add(DiffOp('-', prefix + i + 1, -1, oldMid[i]))
                    i++
                } else {
                    ops.add(DiffOp('+', -1, prefix + j + 1, newMid[j]))
                    j++
                }
            }
            while (i < m) {
                ops.add(DiffOp('-', prefix + i + 1, -1, oldMid[i]))
                i++
            }
            while (j < n) {
                ops.add(DiffOp('+', -1, prefix + j + 1, newMid[j]))
                j++
            }
        }

        val oldSuffixStart = oldLines.size - suffix
        val newSuffixStart = newLines.size - suffix
        for (k in 0 until suffix) {
            ops.add(DiffOp(' ', oldSuffixStart + k + 1, newSuffixStart + k + 1, oldLines[oldSuffixStart + k]))
        }

        var added = 0
        var removed = 0
        for (op in ops) {
            if (op.kind == '+') added++ else if (op.kind == '-') removed++
        }
        val unified = formatHunks(ops)
        return DiffSummary(unified, added, removed)
    }

    private data class DiffOp(val kind: Char, val oldLine: Int, val newLine: Int, val text: String)

    private fun formatHunks(ops: List<DiffOp>): String {
        val changed = ops.indices.filter { ops[it].kind != ' ' }
        if (changed.isEmpty()) return ""
        val hunks = ArrayList<IntRange>()
        var start = (changed.first() - CONTEXT_LINES).coerceAtLeast(0)
        var end = (changed.first() + CONTEXT_LINES).coerceAtMost(ops.lastIndex)
        for (idx in changed.drop(1)) {
            val nextStart = (idx - CONTEXT_LINES).coerceAtLeast(0)
            val nextEnd = (idx + CONTEXT_LINES).coerceAtMost(ops.lastIndex)
            if (nextStart <= end + 1) {
                end = maxOf(end, nextEnd)
            } else {
                hunks.add(start..end)
                start = nextStart
                end = nextEnd
            }
        }
        hunks.add(start..end)

        val out = StringBuilder()
        for ((hunkIndex, range) in hunks.withIndex()) {
            if (hunkIndex > 0) out.append('\n')
            val slice = ops.subList(range.first, range.last + 1)
            val oldStart = slice.firstOrNull { it.oldLine > 0 }?.oldLine ?: 0
            val newStart = slice.firstOrNull { it.newLine > 0 }?.newLine ?: 0
            val oldCount = slice.count { it.kind != '+' }
            val newCount = slice.count { it.kind != '-' }
            out.append("@@ -").append(oldStart).append(',').append(oldCount)
                .append(" +").append(newStart).append(',').append(newCount).append(" @@")
            for (op in slice) {
                out.append('\n').append(op.kind).append(op.text)
            }
        }
        return out.toString()
    }
}

internal sealed class CanvasEditOutcome {
    data class Applied(
        val replacedCount: Int,
        val linesAdded: Int,
        val linesRemoved: Int,
        val totalLines: Int,
        val snippet: String,
    ) : CanvasEditOutcome()

    data class Failed(val message: String) : CanvasEditOutcome()
}

internal data class CanvasWriteOutcome(
    val created: Boolean,
    val totalLines: Int,
    val bytes: Int,
    val linesAdded: Int,
    val linesRemoved: Int,
)

internal sealed class CanvasSnapshotOutcome {
    data class Committed(
        val revision: CanvasRevision,
        val resetToVersion: Int?,
    ) : CanvasSnapshotOutcome()

    data class Failed(val message: String) : CanvasSnapshotOutcome()
}

/**
 * Per-chat single-file (`index.html`) interactive canvas session (`SPOKE-28.1`).
 *
 * All `canvas_write` and `canvas_edit` calls within a turn mutate an in-turn working draft.
 * When the turn finishes, [commitTurn] commits a single version increment (`v(N+1)`) if the draft
 * changed. The model may optionally call [snapshot] mid-turn to commit multiple named variations
 * within one turn (and optionally reset the working draft to an earlier version `vK`).
 */
class CanvasSession(
    val chatId: String,
    initialRevisions: List<CanvasRevision> = emptyList(),
) {
    private val revisions = ArrayList<CanvasRevision>(initialRevisions.sortedBy { it.version })
    private var inTurn: Boolean = false
    private var draftHtml: String? = null
    private var draftLabel: String = ""
    private var draftDirty: Boolean = false
    private val turnCommittedVersions = ArrayList<Int>()

    @Synchronized
    fun beginTurn() {
        inTurn = true
        draftHtml = revisions.lastOrNull()?.html
        draftLabel = ""
        draftDirty = false
        turnCommittedVersions.clear()
    }

    @Synchronized
    fun currentHtml(): String? = if (inTurn) draftHtml else revisions.lastOrNull()?.html

    @Synchronized
    fun hasContent(): Boolean = currentHtml() != null

    @Synchronized
    fun revisions(): List<CanvasRevision> = revisions.toList()

    @Synchronized
    fun latestRevision(): CanvasRevision? = revisions.lastOrNull()

    @Synchronized
    fun revision(version: Int): CanvasRevision? = revisions.firstOrNull { it.version == version }

    @Synchronized
    fun versionsForMessage(messageId: String): List<CanvasRevision> =
        if (messageId.isBlank()) emptyList() else revisions.filter { it.messageId == messageId }

    @Synchronized
    internal fun writeDraft(content: String, label: String? = null): CanvasWriteOutcome {
        if (!inTurn) beginTurn()
        val prev = draftHtml
        val created = prev == null
        val diff = CanvasDiff.diff(prev.orEmpty(), content)
        draftHtml = content
        if (!label.isNullOrBlank()) {
            draftLabel = label.trim()
        }
        draftDirty = true
        return CanvasWriteOutcome(
            created = created,
            totalLines = CanvasDiff.splitLines(content).size,
            bytes = content.toByteArray(Charsets.UTF_8).size,
            linesAdded = diff.added,
            linesRemoved = diff.removed,
        )
    }

    @Synchronized
    internal fun editDraft(oldText: String, newText: String, replaceAll: Boolean): CanvasEditOutcome {
        if (!inTurn) beginTurn()
        val body = draftHtml
            ?: return CanvasEditOutcome.Failed("The canvas is empty. Use canvas_write to create index.html first.")
        if (oldText.isEmpty()) {
            return CanvasEditOutcome.Failed("Say the passage to replace.")
        }
        val matched = matchPassage(body, oldText, newText)
        if (matched.count == 0) {
            return CanvasEditOutcome.Failed(
                "old_string was not found in index.html. Read the canvas with canvas_read or canvas_search and retry with an exact passage.",
            )
        }
        if (matched.count > 1 && !replaceAll) {
            return CanvasEditOutcome.Failed(
                "old_string matched ${matched.count} places in index.html. Include more surrounding lines so it matches once, or set replace_all to true.",
            )
        }
        val firstMatchOffset = body.indexOf(matched.old)
        val updated = if (replaceAll) {
            body.replace(matched.old, matched.replacement)
        } else {
            body.replaceFirst(matched.old, matched.replacement)
        }
        val diff = CanvasDiff.diff(body, updated)
        draftHtml = updated
        draftDirty = true
        val snippet = surroundingSnippet(updated, firstMatchOffset, matched.replacement)
        return CanvasEditOutcome.Applied(
            replacedCount = if (replaceAll) matched.count else 1,
            linesAdded = diff.added,
            linesRemoved = diff.removed,
            totalLines = CanvasDiff.splitLines(updated).size,
            snippet = snippet,
        )
    }

    @Synchronized
    internal fun snapshot(
        label: String,
        resetToVersion: Int? = null,
        messageId: String = "",
        nowMs: Long = System.currentTimeMillis(),
    ): CanvasSnapshotOutcome {
        if (!inTurn) beginTurn()
        val html = draftHtml
            ?: return CanvasSnapshotOutcome.Failed("The canvas is empty. Use canvas_write first.")
        val resetTarget = if (resetToVersion != null) {
            revisions.firstOrNull { it.version == resetToVersion }
                ?: return CanvasSnapshotOutcome.Failed(
                    "Canvas version v$resetToVersion does not exist. Available versions: ${versionRangeLabel()}.",
                )
        } else {
            null
        }
        val effectiveLabel = label.trim().ifEmpty { draftLabel }
        val committed = appendRevision(html = html, label = effectiveLabel, messageId = messageId, nowMs = nowMs)
        turnCommittedVersions.add(committed.version)
        if (resetTarget != null) {
            draftHtml = resetTarget.html
            draftLabel = ""
            draftDirty = false
        } else {
            draftLabel = ""
            draftDirty = false
        }
        return CanvasSnapshotOutcome.Committed(committed, resetTarget?.version)
    }

    /**
     * Commits the in-turn working draft as a single new revision if it changed since the last
     * committed revision. Returns null if no edits occurred or the draft matches the latest revision.
     */
    @Synchronized
    fun commitTurn(
        messageId: String,
        nowMs: Long = System.currentTimeMillis(),
    ): CanvasRevision? {
        val html = draftHtml
        val dirty = draftDirty
        val label = draftLabel
        inTurn = false
        draftDirty = false
        draftLabel = ""
        if (!dirty || html == null) {
            return null
        }
        val latest = revisions.lastOrNull()
        if (latest != null && latest.html == html) {
            return null
        }
        val committed = appendRevision(html = html, label = label, messageId = messageId, nowMs = nowMs)
        turnCommittedVersions.add(committed.version)
        return committed
    }

    @Synchronized
    fun committedVersionsInLastTurn(): List<Int> = turnCommittedVersions.toList()

    /**
     * 1-tap "Open in Canvas" promotion (`SPOKE-28.4`): seeds a new committed revision from an
     * existing fenced HTML code block so follow-up turns can iterate on it with canvas tools.
     */
    @Synchronized
    fun seedFromCodeBlock(
        html: String,
        messageId: String,
        label: String = "Opened from code block",
        nowMs: Long = System.currentTimeMillis(),
    ): CanvasRevision {
        val committed = appendRevision(html = html, label = label, messageId = messageId, nowMs = nowMs)
        if (inTurn) {
            draftHtml = committed.html
            draftDirty = false
            draftLabel = ""
        }
        return committed
    }

    /**
     * Compact 1-line active-canvas context note injected into follow-up turns (`SPOKE-28.1`).
     */
    @Synchronized
    fun activeContextLine(): String? {
        val latest = revisions.lastOrNull() ?: return null
        val lines = latest.lineCount()
        val lineWord = if (lines == 1) "line" else "lines"
        val labelPart = if (latest.label.isNotBlank()) " (${latest.label})" else ""
        return "Active canvas (v${latest.version}$labelPart): index.html ($lines $lineWord). " +
            "Use canvas_read, canvas_search, or canvas_edit to inspect or update."
    }

    @Synchronized
    fun toJson(): String {
        val arr = JSONArray()
        for (rev in revisions) {
            arr.put(rev.toJson())
        }
        return JSONObject()
            .put("chatId", chatId)
            .put("revisions", arr)
            .toString()
    }

    private fun appendRevision(
        html: String,
        label: String,
        messageId: String,
        nowMs: Long,
    ): CanvasRevision {
        val prev = revisions.lastOrNull()
        val nextVersion = (prev?.version ?: 0) + 1
        val diff = if (prev == null) {
            DiffSummary("", added = CanvasDiff.splitLines(html).size, removed = 0)
        } else {
            CanvasDiff.diff(prev.html, html)
        }
        val rev = CanvasRevision(
            version = nextVersion,
            label = label,
            html = html,
            diffFromPrev = diff.unified,
            messageId = messageId,
            createdAt = nowMs,
            linesAdded = diff.added,
            linesRemoved = diff.removed,
        )
        revisions.add(rev)
        return rev
    }

    private fun versionRangeLabel(): String =
        if (revisions.isEmpty()) "none" else "v1..v${revisions.last().version}"

    private data class MatchedPassage(val old: String, val replacement: String, val count: Int)

    private fun matchPassage(body: String, old: String, replacement: String): MatchedPassage {
        val direct = countOccurrences(body, old)
        if (direct > 0) return MatchedPassage(old, replacement, direct)
        // Tolerate LF vs CRLF line endings when the model supplies LF against CRLF source (or vice versa).
        if (body.contains("\r\n") && !old.contains("\r\n")) {
            val crlfOld = old.replace("\n", "\r\n")
            val crlfCount = countOccurrences(body, crlfOld)
            if (crlfCount > 0) {
                return MatchedPassage(crlfOld, replacement.replace("\n", "\r\n"), crlfCount)
            }
        }
        return MatchedPassage(old, replacement, 0)
    }

    private fun countOccurrences(haystack: String, needle: String): Int {
        if (needle.isEmpty()) return 0
        var count = 0
        var idx = 0
        while (true) {
            val found = haystack.indexOf(needle, idx)
            if (found < 0) return count
            count++
            idx = found + needle.length
        }
    }

    private fun surroundingSnippet(updated: String, charOffset: Int, replacement: String): String {
        val lines = CanvasDiff.splitLines(updated)
        if (lines.isEmpty()) return ""
        val prefixLines = if (charOffset <= 0) 0 else updated.substring(0, charOffset.coerceAtMost(updated.length)).count { it == '\n' }
        val replacedLines = CanvasDiff.splitLines(replacement).size.coerceAtLeast(1)
        val start = (prefixLines - 1).coerceAtLeast(0)
        val end = (prefixLines + replacedLines + 1).coerceAtMost(lines.size)
        return (start until end).joinToString("\n") { i -> "${i + 1}|${lines[i]}" }
    }

    companion object {
        fun fromJson(chatId: String, raw: String): CanvasSession {
            val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return CanvasSession(chatId)
            val arr = obj.optJSONArray("revisions") ?: return CanvasSession(chatId)
            val list = ArrayList<CanvasRevision>(arr.length())
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                list.add(CanvasRevision.fromJson(item))
            }
            return CanvasSession(chatId = chatId, initialRevisions = list)
        }
    }
}

/**
 * App-private file persistence for per-chat [CanvasSession] histories (`filesDir/canvases/`).
 */
class CanvasStorage(private val rootDir: File) {
    private val cache = ConcurrentHashMap<String, CanvasSession>()

    fun sessionFor(chatId: String): CanvasSession {
        val key = chatId.ifBlank { "default" }
        return cache.computeIfAbsent(key) { load(it) }
    }

    fun save(session: CanvasSession) {
        val key = session.chatId.ifBlank { "default" }
        cache[key] = session
        runCatching {
            if (!rootDir.exists()) rootDir.mkdirs()
            val target = fileFor(key)
            val tmp = File(rootDir, "${target.name}.tmp")
            tmp.writeText(session.toJson(), Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(session.toJson(), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    fun delete(chatId: String) {
        val key = chatId.ifBlank { "default" }
        cache.remove(key)
        runCatching { fileFor(key).delete() }
    }

    private fun load(chatId: String): CanvasSession {
        val file = fileFor(chatId)
        if (!file.exists()) return CanvasSession(chatId)
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return CanvasSession(chatId)
        return CanvasSession.fromJson(chatId, raw)
    }

    private fun fileFor(chatId: String): File {
        val safe = chatId.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(rootDir, "$safe.json")
    }
}
