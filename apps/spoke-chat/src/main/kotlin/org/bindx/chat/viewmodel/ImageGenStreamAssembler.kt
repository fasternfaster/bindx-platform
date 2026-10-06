package org.bindx.chat.viewmodel

/**
 * Reassembles the TEXT_TO_IMAGE Lane 2 byte stream into whole wire messages
 * (ENG-05.2.1 interim, GAP-ENG-02 Phase 2 pending).
 *
 * Why: since GAP-IPC-01, Lane 2 is raw bytes ending in POSIX EOF with no frame boundaries.
 * `BindXClient` emits one `InferenceEvent.Token` per pipe `read()` (up to 16 KB), so a Token is
 * an arbitrary slice of the stream, not one worker `writeRaw` call. A preview JPEG
 * (~40-70 KB of Base64) or the final PNG (~550 KB of Base64) spans many Tokens. The old
 * per-Token regex treated each slice as a complete message, so the bubble flipped between a
 * rendered preview and raw Base64 text, and the final PNG slices were appended as one huge
 * unbreakable paragraph that Compose `Text` line-broke on the main thread (ANR).
 *
 * Contract relied on (WorkerImageTurn): every wire message ends in '\n', and Base64 is
 * NO_WRAP, so a data URI never contains a newline. Only complete lines are interpreted;
 * partial Base64 is never surfaced to the UI.
 */
internal class ImageGenStreamAssembler {

    sealed class Update {
        /** `*Generating… 40% (step 2/5)*` label (without asterisks). */
        data class Progress(val label: String) : Update()

        /** Complete `![preview](data:image/jpeg;base64,…)` markdown. */
        data class Preview(val markdown: String) : Update()

        /** Complete `<!--bindx:image-settings {json} -->` marker. */
        data class Settings(val marker: String) : Update()

        /** Complete final `![prompt](data:image/png;base64,…)` markdown. */
        data class FinalImage(val markdown: String) : Update()

        /** Any other non-blank line (plain text the worker wrote). */
        data class Text(val text: String) : Update()
    }

    private val pending = StringBuilder()

    /** Index in [pending] from which no newline has been seen yet. */
    private var scanFrom = 0

    /** Appends one raw stream slice; returns the updates for every line it completed. */
    fun feed(chunk: String): List<Update> {
        if (chunk.isEmpty()) return emptyList()
        pending.append(chunk)
        var out: MutableList<Update>? = null
        var lineStart = 0
        var nl = pending.indexOf("\n", scanFrom)
        while (nl >= 0) {
            val line = pending.substring(lineStart, nl)
            val list = out ?: ArrayList<Update>(2).also { out = it }
            classify(line, list)
            lineStart = nl + 1
            nl = pending.indexOf("\n", lineStart)
        }
        if (lineStart > 0) pending.delete(0, lineStart)
        scanFrom = pending.length
        return out ?: emptyList()
    }

    /** Call at stream end (Complete / EOF / timeout); interprets a trailing line with no '\n'. */
    fun finish(): List<Update> {
        if (pending.isEmpty()) return emptyList()
        val tail = pending.toString()
        pending.setLength(0)
        scanFrom = 0
        val out = ArrayList<Update>(1)
        classify(tail, out)
        return out
    }

    /** Bytes buffered waiting for a newline (diagnostics / tests). */
    val pendingLength: Int get() = pending.length

    private fun classify(rawLine: String, out: MutableList<Update>) {
        val line = rawLine.trim()
        if (line.isEmpty()) return

        if (line.startsWith("<!--") && line.contains("bindx:")) {
            if (line.contains("bindx:image-settings")) {
                SETTINGS_MARKER.find(line)?.let { out += Update.Settings(it.value) }
            }
            // diff-progress / diff-preview markers only delimit; the payload is the next line.
            return
        }

        parseDataImage(line)?.let { (alt, url) ->
            val md = "![$alt]($url)"
            val isPreview = alt == "preview" && !url.startsWith("data:image/png")
            out += if (isPreview) Update.Preview(md) else Update.FinalImage(md)
            return
        }

        // A data URI that did not parse (truncated stream, malformed line): never render Base64 as text.
        if (line.contains("data:image/")) return

        PROGRESS_LABEL.matchEntire(line)?.let {
            out += Update.Progress(it.groupValues[1].trim())
            return
        }

        out += Update.Text(line)
    }

    companion object {
        private val SETTINGS_MARKER = Regex(
            """<!--\s*bindx:image-settings\s+.*?-->""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        )
        private val PROGRESS_LABEL = Regex("""\*([^*]+)\*""")
        private const val DATA_MARK = "](data:image/"

        /**
         * Index-based parse of a single-line `![alt](data:image/…;base64,…)` (no regex
         * backtracking over ~550 KB of Base64). Returns (sanitized alt, url) or null.
         */
        internal fun parseDataImage(line: String): Pair<String, String>? {
            if (!line.startsWith("![") || !line.endsWith(")")) return null
            val mark = line.indexOf(DATA_MARK)
            if (mark < 2) return null
            val url = line.substring(mark + 2, line.length - 1)
            val comma = url.indexOf("base64,")
            if (comma < 0 || comma + 7 >= url.length) return null
            for (i in comma + 7 until url.length) {
                val c = url[i]
                val ok = (c in 'A'..'Z') || (c in 'a'..'z') || (c in '0'..'9') || c == '+' || c == '/' || c == '='
                if (!ok) return null
            }
            val alt = sanitizeAlt(line.substring(2, mark))
            return alt to url
        }

        /** Keeps alt text safe for MarkdownParser's `^!\[(.*?)\]\((.*?)\)$` image rule. */
        internal fun sanitizeAlt(alt: String): String =
            alt.replace(Regex("""[\[\]()\r\n]+"""), " ").replace(Regex("""\s+"""), " ").trim()
                .ifBlank { "image" }
    }
}
