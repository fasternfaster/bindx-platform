package org.bindx.chat.tools

import java.io.File

/** One saved row. [savedOn] is the day the name or fact last changed, `yyyy-MM-dd`. */
internal data class RememberedFact(
    val name: String,
    val fact: String,
    val savedOn: String,
)

/**
 * A row from the editor. [savedOn] is the stored day. [originalName] and [originalFact]
 * are what the row held when the editor opened. A new row leaves those blank.
 */
internal data class RememberedFactDraft(
    val name: String,
    val fact: String,
    val savedOn: String = "",
    val originalName: String = "",
    val originalFact: String = "",
)

/**
 * One plain-text file of facts for the whole app. Each line is a name, a fact, and the
 * day that row last changed, separated by tabs. The Remember row edits the name and the fact.
 */
internal class RememberedFacts(private val file: File) {
    fun save(name: String, fact: String, savedOn: String): ToolRun {
        val cleanName = normalize(name)
        val cleanFact = normalize(fact)
        fieldError(cleanName, cleanFact)?.let { return it }
        val rows = readRows().toMutableList()
        val index = rows.indexOfFirst { it.name.equals(cleanName, ignoreCase = true) }
        if (index >= 0) {
            val current = rows[index]
            if (current.fact.equals(cleanFact, ignoreCase = true)) return ToolRun("Already saved.", error = false)
            rows[index] = RememberedFact(cleanName, cleanFact, savedOn)
            return writeResult(rows, "Updated.")
        }
        rows.add(RememberedFact(cleanName, cleanFact, savedOn))
        return writeResult(rows, "Saved.")
    }

    /** Deletes the one row whose name matches [name], ignoring case. */
    fun forget(name: String): ToolRun {
        val clean = normalize(name)
        if (clean.isEmpty()) return ToolRun("Say the name to forget.", error = true)
        val rows = readRows()
        val kept = rows.filterNot { it.name.equals(clean, ignoreCase = true) }
        if (kept.size == rows.size) {
            return ToolRun("No fact is saved under \"${ToolRoundText.oneLine(clean)}\".", error = false)
        }
        return writeResult(kept, "Forgot.")
    }

    /**
     * The fact list for the system prompt, or null when there are no rows or the list
     * is over [PROMPT_TOKEN_BUDGET] tokens. A token is four characters.
     */
    fun promptBlock(): String? {
        val rows = readRows()
        if (rows.isEmpty()) return null
        val lines = rows.joinToString("\n") { row ->
            val whenSaved = if (row.savedOn.isBlank()) "" else " (${row.savedOn})"
            "${row.name}: ${row.fact}$whenSaved"
        }
        val block = "Saved facts:\n$lines"
        val tokens = (block.length + 3) / 4
        return if (tokens <= PROMPT_TOKEN_BUDGET) block else null
    }

    fun appendPrompt(system: String): String {
        val block = promptBlock() ?: return system
        return if (system.isBlank()) block else system.trim() + "\n\n" + block
    }

    /** The one row whose name matches [name], ignoring case. */
    fun recallItem(name: String): ToolRun {
        val clean = normalize(name)
        if (clean.isEmpty()) return ToolRun("Say the name to look up.", error = true)
        val row = readRows().firstOrNull { it.name.equals(clean, ignoreCase = true) }
            ?: return ToolRun("No fact is saved under \"${ToolRoundText.oneLine(clean)}\".", error = false)
        val whenSaved = if (row.savedOn.isBlank()) "" else " (${row.savedOn})"
        return ToolRun("${row.name}: ${row.fact}$whenSaved", error = false)
    }

    fun recall(nameQuery: String, textQuery: String): ToolRun {
        val rows = readRows()
        if (rows.isEmpty()) return ToolRun("No saved facts.", error = false)
        val nameNeedle = nameQuery.trim().lowercase()
        val textNeedle = textQuery.trim().lowercase()
        val matched = rows.filter { row ->
            val name = row.name.lowercase()
            val fact = row.fact.lowercase()
            val nameOk = nameNeedle.isEmpty() || name.contains(nameNeedle)
            val textOk = textNeedle.isEmpty() || name.contains(textNeedle) || fact.contains(textNeedle)
            nameOk && textOk
        }
        if (matched.isEmpty()) {
            val needle = listOf(nameQuery, textQuery).map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ")
            return ToolRun("No saved fact matches \"${ToolRoundText.oneLine(needle)}\".", error = false)
        }
        val shown = matched.take(MAX_SHOWN)
        val lines = shown.mapIndexed { index, row ->
            val whenSaved = if (row.savedOn.isBlank()) "" else " (${row.savedOn})"
            "${index + 1}. ${row.name}: ${row.fact}$whenSaved"
        }.toMutableList()
        if (matched.size > shown.size) lines.add("More facts match. Narrow the words.")
        return ToolRun(lines.joinToString("\n"), error = false)
    }

    fun readRows(): List<RememberedFact> {
        if (!file.isFile) return emptyList()
        val raw = runCatching { file.readText() }.getOrDefault("")
        val rows = ArrayList<RememberedFact>()
        for (line in raw.lineSequence()) {
            if (line.isBlank()) continue
            val parts = line.split('\t')
            if (parts.size != 3) continue
            val name = parts[0].trim()
            val fact = parts[1].trim()
            if (name.isEmpty() || fact.isEmpty()) continue
            rows.add(RememberedFact(name, fact, parts[2].trim()))
        }
        return rows
    }

    /** Replaces the file with the editor rows. An unchanged row keeps its day. */
    fun replaceAll(drafts: List<RememberedFactDraft>, today: String) {
        val cleaned = ArrayList<RememberedFact>()
        val seen = HashSet<String>()
        for (draft in drafts) {
            val name = normalize(draft.name)
            val fact = normalize(draft.fact)
            if (name.isEmpty() && fact.isEmpty()) continue
            fieldError(name, fact)?.let { throw IllegalArgumentException(it.text) }
            val key = name.lowercase()
            if (!seen.add(key)) throw IllegalArgumentException("The name \"$name\" is already used.")
            val unchanged = name == normalize(draft.originalName) &&
                fact == normalize(draft.originalFact) &&
                draft.savedOn.isNotBlank()
            cleaned.add(RememberedFact(name, fact, if (unchanged) draft.savedOn else today))
        }
        writeRows(cleaned)
    }

    private fun fieldError(name: String, fact: String): ToolRun? = when {
        name.isEmpty() -> ToolRun("A row needs a name.", error = true)
        fact.isEmpty() -> ToolRun("A row needs a fact.", error = true)
        name.length > MAX_NAME -> ToolRun("A name must be $MAX_NAME characters or fewer.", error = true)
        fact.length > MAX_FACT -> ToolRun("A fact must be $MAX_FACT characters or fewer.", error = true)
        else -> null
    }

    private fun writeResult(rows: List<RememberedFact>, note: String): ToolRun = try {
        writeRows(rows)
        ToolRun(note, error = false)
    } catch (e: Exception) {
        ToolRun(e.message ?: "Could not update saved facts.", error = true)
    }

    private fun writeRows(rows: List<RememberedFact>) {
        writeText(rows.joinToString("\n") { "${it.name}\t${it.fact}\t${it.savedOn}" })
    }

    private fun writeText(text: String) {
        val dir = file.parentFile ?: throw IllegalStateException("Could not update saved facts.")
        if (!dir.isDirectory && !dir.mkdirs()) throw IllegalStateException("Could not update saved facts.")
        val tmp = File(dir, "${file.name}.tmp")
        tmp.writeText(text)
        if (file.exists() && !file.delete()) {
            tmp.delete()
            throw IllegalStateException("Could not update saved facts.")
        }
        if (!tmp.renameTo(file)) {
            tmp.delete()
            throw IllegalStateException("Could not update saved facts.")
        }
    }

    private fun normalize(text: String): String = text.trim().replace(Regex("\\s+"), " ")

    companion object {
        const val FILE_NAME = "remembered_facts.txt"
        const val MAX_NAME = 80
        const val MAX_FACT = 240
        const val MAX_SHOWN = 20
        const val PROMPT_TOKEN_BUDGET = 300
    }
}

internal object RememberTool {
    fun save(arguments: String, facts: RememberedFacts, savedOn: String): ToolRun {
        val name = SpokeToolRunner.stringField(arguments, "name").orEmpty()
        val text = SpokeToolRunner.stringField(arguments, "text").orEmpty()
        return facts.save(name, text, savedOn)
    }
}

internal object RecallTool {
    fun all(facts: RememberedFacts): ToolRun = facts.recall("", "")

    fun item(arguments: String, facts: RememberedFacts): ToolRun {
        val name = SpokeToolRunner.stringField(arguments, "name").orEmpty()
        return facts.recallItem(name)
    }
}

internal object ForgetTool {
    fun forget(arguments: String, facts: RememberedFacts): ToolRun {
        val name = SpokeToolRunner.stringField(arguments, "name").orEmpty()
        return facts.forget(name)
    }
}
