package org.bindx.manager.ui.components.playground

/**
 * Text, TTS and STT benchmarks never share results: a saved benchmark is one (name, task) slot, the workspace holds
 * only the selected task's results, and switching task saves this slot and opens that task's own slot.
 */
internal object BenchmarkTaskScope {
    fun task(c: SavedBenchmarkConfig): BenchmarkTask = BenchmarkTask.fromName(c.task)

    fun isSlot(c: SavedBenchmarkConfig, name: String, task: BenchmarkTask): Boolean =
        c.name.equals(name, ignoreCase = true) && task(c) == task

    fun find(configs: List<SavedBenchmarkConfig>, name: String, task: BenchmarkTask): SavedBenchmarkConfig? =
        configs.firstOrNull { isSlot(it, name, task) }

    /** Only [task]'s results (the matrix, results pages, Copy MD and run controls read this). */
    fun resultsFor(results: Map<String, BenchmarkCandidateResult>, task: BenchmarkTask): Map<String, BenchmarkCandidateResult> =
        results.filterValues { it.task == task }

    /** Replaces the same (name, task) slot or appends; other tasks under the same name are untouched. */
    fun upsert(existing: List<SavedBenchmarkConfig>, config: SavedBenchmarkConfig): List<SavedBenchmarkConfig> {
        val idx = existing.indexOfFirst { isSlot(it, config.name, task(config)) }
        return if (idx >= 0) existing.toMutableList().also { it[idx] = config } else existing + config
    }

    fun remove(existing: List<SavedBenchmarkConfig>, name: String, task: BenchmarkTask): List<SavedBenchmarkConfig> =
        existing.filterNot { isSlot(it, name, task) }

    /**
     * Older saves could hold several tasks' results in one benchmark (STT run, then TTS appended). Splits one into a
     * config per task; each keeps only its own results and candidates. A placeholder (no turns, never run) belongs
     * to the config's own task.
     */
    fun split(config: SavedBenchmarkConfig): List<SavedBenchmarkConfig> {
        val own = task(config)
        fun taskOf(r: SavedCandidateResultData): BenchmarkTask =
            if (r.turns.isEmpty() && !r.isFinished && r.errorMessage == null) own else BenchmarkTask.fromName(r.task)
        val groups = config.savedResults.groupBy(::taskOf)
        if (groups.keys.all { it == own }) return listOf(config)
        val withResult = config.savedResults.map { it.candidateKey }.toSet()
        return (listOf(own) + groups.keys.filter { it != own }).map { t ->
            val res = groups[t].orEmpty()
            val keys = res.map { it.candidateKey }.toSet()
            val candidateKeys = config.candidateKeys.filter { it in keys || (t == own && it !in withResult) } +
                keys.filter { it !in config.candidateKeys }
            config.copy(task = t.name, savedResults = res, candidateKeys = candidateKeys)
        }
    }

    /** User saves plus presets; a preset is hidden only by a user save of the same (name, task) slot. */
    fun withPresets(userSaved: List<SavedBenchmarkConfig>, presets: List<SavedBenchmarkConfig>): List<SavedBenchmarkConfig> =
        userSaved + presets.filterNot { p -> userSaved.any { isSlot(it, p.name, task(p)) } }
}
