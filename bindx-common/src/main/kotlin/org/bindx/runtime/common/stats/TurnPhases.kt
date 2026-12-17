package org.bindx.runtime.common.stats

import org.bindx.core.InferenceStatus
import org.bindx.runtime.engine.EngineTurnCounts

/**
 * The three phases of one reply, in order. Each has its own clock and the clocks never overlap:
 * [LOAD] only when a model really is being swapped in or compiled, then [READ] while the prompt (and
 * any image) is read, then [GENERATE] from the first token.
 */
enum class TurnPhase {
    LOAD,
    READ,
    GENERATE,
}

/**
 * Wall-clock marks for one turn. A mark of 0 means that moment has not happened.
 * [readStartedAtMs] is only set after a real load ends. With no load the read starts at
 * [waitStartedAtMs], so it is not stored.
 */
data class TurnPhaseMarks(
    val waitStartedAtMs: Long = 0L,
    val readStartedAtMs: Long = 0L,
    val generateStartedAtMs: Long = 0L,
    /** True after this attempt saw weights being loaded or shaders being compiled. */
    val hadLoad: Boolean = false,
    /**
     * When the engine said the prompt was read. The read clock stops here, so the figure on screen while it
     * ran is the figure left on screen. 0 while the read is open or the runtime sends no such event.
     */
    val readEndedAtMs: Long = 0L,
    /**
     * True once the runtime has sent anything for this turn. Until then nobody knows whether this turn
     * loads a model first, so neither the Load nor the Read clock may show.
     */
    val answered: Boolean = false,
)

/** Clock and token count held for one tenth of a second. */
data class TimerSample(
    val nowMs: Long,
    val tokensSent: Int,
)

/**
 * Load and Gen clocks for the stored pill. [latencyMs] is load plus gen, so Gen on the pill is
 * [latencyMs] minus [loadDurationMs]. Read is not part of it: it has its own line under the user's bubble.
 */
data class FinishedTurnClock(
    val loadDurationMs: Long,
    val latencyMs: Long,
    val tokensPerSec: Float,
)

/**
 * The phase state machine and the label text for the load, read and gen timers. Spoke Chat and the
 * Playground both drive it from the same runtime status events, so they cannot disagree.
 *
 * Statuses: weights or shaders mean a real load. The daemon sends the load status the moment it routes a
 * turn to a model that is not resident, before the worker process exists, so Load starts at Send.
 * [InferenceStatus.WARMING_UP] after a load ends it and starts the read; the worker never sends it for a
 * resident model. The engine's prefill event ends the read, [InferenceStatus.GENERATING] or the first
 * token starts generation.
 */
object TurnPhases {
    /** Under a reply the engine cut off at the max-token cap. */
    const val LENGTH_NOTICE: String =
        "Cut off at the max-token limit. Ask it to continue, or raise Max Tokens in the model's tuning."

    fun begin(nowMs: Long): TurnPhaseMarks = TurnPhaseMarks(waitStartedAtMs = nowMs)

    /** The runtime's routing answer: the first thing every turn gets, so the turn is now known to be a load or not. */
    fun onRouted(marks: TurnPhaseMarks, nowMs: Long): TurnPhaseMarks = marks.ensureWaiting(nowMs).copy(answered = true)

    /**
     * The engine finished reading the prompt. Stops the read clock. If the runtime promised a load that the
     * worker never reported (the model was already resident), the load ends here with a read of nothing.
     */
    fun onPrefill(marks: TurnPhaseMarks, nowMs: Long): TurnPhaseMarks {
        val waiting = marks.ensureWaiting(nowMs).copy(answered = true)
        if (waiting.generateStartedAtMs > 0L || waiting.readEndedAtMs > 0L) return waiting
        val readOpened = if (waiting.hadLoad && waiting.readStartedAtMs <= 0L) waiting.copy(readStartedAtMs = nowMs) else waiting
        return readOpened.copy(readEndedAtMs = nowMs)
    }

    fun onStatus(marks: TurnPhaseMarks, statusCode: Int, nowMs: Long): TurnPhaseMarks {
        val waiting = marks.ensureWaiting(nowMs).copy(answered = true)
        val started = waiting.generateStartedAtMs > 0L
        return when (statusCode) {
            InferenceStatus.LOADING_WEIGHTS, InferenceStatus.COMPILING_SHADERS ->
                if (started || waiting.readStartedAtMs > 0L) waiting else waiting.copy(hadLoad = true)

            InferenceStatus.WARMING_UP ->
                if (started || !waiting.hadLoad || waiting.readStartedAtMs > 0L) waiting else waiting.copy(readStartedAtMs = nowMs)

            InferenceStatus.GENERATING -> startGenerating(waiting, nowMs)

            else -> waiting
        }
    }

    /** Lane 2 can beat status code 4. The first token ends the read and starts the gen clock. */
    fun onFirstToken(marks: TurnPhaseMarks, nowMs: Long): TurnPhaseMarks = startGenerating(marks.ensureWaiting(nowMs).copy(answered = true), nowMs)

    fun phase(marks: TurnPhaseMarks): TurnPhase = when {
        marks.generateStartedAtMs > 0L -> TurnPhase.GENERATE
        marks.hadLoad && marks.readStartedAtMs <= 0L -> TurnPhase.LOAD
        else -> TurnPhase.READ
    }

    /** Where the read clock starts, 0 while a load is still running or before the runtime has answered. */
    fun readStartMs(marks: TurnPhaseMarks): Long = when {
        marks.waitStartedAtMs <= 0L || !marks.answered -> 0L
        marks.readStartedAtMs > 0L -> marks.readStartedAtMs
        !marks.hadLoad -> marks.waitStartedAtMs
        marks.generateStartedAtMs > 0L -> marks.generateStartedAtMs
        else -> 0L
    }

    /** Where the read clock stops: the engine's prefill event, else the first token, else [nowMs]. */
    private fun readEndMs(marks: TurnPhaseMarks, nowMs: Long): Long = when {
        marks.readEndedAtMs > 0L -> marks.readEndedAtMs
        marks.generateStartedAtMs > 0L -> marks.generateStartedAtMs
        else -> nowMs
    }

    /** True once the live read clock has run and stopped, so [measuredReadMs] is the figure that was on screen. */
    fun readStopped(marks: TurnPhaseMarks): Boolean = readStartMs(marks) > 0L && (marks.readEndedAtMs > 0L || marks.generateStartedAtMs > 0L)

    /** The read as the live clock showed it, once it has stopped. 0 while it runs or never ran. */
    fun measuredReadMs(marks: TurnPhaseMarks): Long {
        if (!readStopped(marks)) return 0L
        return (readEndMs(marks, 0L) - readStartMs(marks)).coerceAtLeast(0L)
    }

    /** The load as the live clock showed it, once it has stopped. 0 when this turn loaded nothing or it still runs. */
    fun measuredLoadMs(marks: TurnPhaseMarks): Long {
        if (!marks.hadLoad || marks.waitStartedAtMs <= 0L) return 0L
        if (marks.readStartedAtMs <= 0L && marks.generateStartedAtMs <= 0L) return 0L
        return (loadEndMs(marks, 0L) - marks.waitStartedAtMs).coerceAtLeast(0L)
    }

    /** Where the load clock stops: the read start, or [nowMs] while the load is running. */
    private fun loadEndMs(marks: TurnPhaseMarks, nowMs: Long): Long = when {
        marks.readStartedAtMs > 0L -> marks.readStartedAtMs
        marks.generateStartedAtMs > 0L -> marks.generateStartedAtMs
        else -> nowMs
    }

    /**
     * Keeps the previous sample while [nowMs] is still in the same tenth.
     * A new tenth takes the token count from that call.
     */
    fun nextSample(previous: TimerSample?, nowMs: Long, tokensSent: Int): TimerSample {
        val tokens = tokensSent.coerceAtLeast(0)
        if (previous != null && nowMs / 100L == previous.nowMs / 100L) return previous
        return TimerSample(nowMs, tokens)
    }

    /** `Load: 1.23s`, only for a turn that saw a real load. */
    fun loadLabel(marks: TurnPhaseMarks, nowMs: Long): String? {
        if (!marks.hadLoad || marks.waitStartedAtMs <= 0L) return null
        return stage("Load", loadEndMs(marks, nowMs) - marks.waitStartedAtMs)
    }

    /**
     * `Read: 3.21s` from the end of the load (or from Send when nothing loaded) until the engine has read
     * the prompt (or generation starts). Null while a load is still running, and before the runtime has
     * answered the turn.
     */
    fun readLabel(marks: TurnPhaseMarks, nowMs: Long): String? {
        val start = readStartMs(marks)
        if (start <= 0L) return null
        return stage("Read", readEndMs(marks, nowMs) - start)
    }

    /**
     * `Gen: 2.00s • tok/s` from the first token. Null before generation starts.
     * When [liveTokensPerSec] is provided, uses that rolling rate (omitting the rate when <= 0f).
     * Otherwise [tokensSent] is the cumulative count so far, 0 leaves the rate off.
     */
    fun genLabel(
        marks: TurnPhaseMarks,
        nowMs: Long,
        tokensSent: Int = 0,
        liveTokensPerSec: Float? = null,
    ): String? {
        if (marks.generateStartedAtMs <= 0L) return null
        val genMs = (nowMs - marks.generateStartedAtMs).coerceAtLeast(0L)
        val line = stage("Gen", genMs)
        if (liveTokensPerSec != null) {
            return if (liveTokensPerSec > 0f) "$line \u2022 ${formatStoredTps(liveTokensPerSec)}" else line
        }
        if (tokensSent <= 0 || genMs <= 0L) return line
        return "$line \u2022 ${formatTps(tokensSent, genMs)}"
    }

    /**
     * The line under the assistant's bubble: Load (only when a load happened) then Gen.
     * Read lives under the user's bubble. Null while the turn is only reading.
     */
    fun assistantLabel(
        marks: TurnPhaseMarks,
        nowMs: Long,
        tokensSent: Int = 0,
        liveTokensPerSec: Float? = null,
    ): String? {
        val parts = ArrayList<String>(2)
        loadLabel(marks, nowMs)?.let { parts += it }
        genLabel(marks, nowMs, tokensSent, liveTokensPerSec)?.let { parts += it }
        if (parts.isEmpty()) return null
        return parts.joinToString(" \u2022 ")
    }

    /**
     * Clocks for the finished pill from the runtime stats. [loadMs] is the weight-load call, 0 on a
     * resident model. [durationMs] is generation from the start of the read and [ttftMs] is the read
     * plus the wait for the first token, so decode is the difference. A runtime that reports no
     * first-token time gets the whole [durationMs] as Gen.
     * Tok/s is [completionTokens] over the decode window. Null when the runtime published neither window.
     */
    fun runtimeClock(loadMs: Long, durationMs: Long, ttftMs: Long, completionTokens: Int): FinishedTurnClock? {
        val load = loadMs.coerceAtLeast(0L)
        val duration = durationMs.coerceAtLeast(0L)
        val gen = decodeMs(duration, ttftMs)
        if (load == 0L && gen == 0L) return null
        val latency = load + gen
        return FinishedTurnClock(
            loadDurationMs = load,
            latencyMs = if (latency > 0L) latency else 1L,
            tokensPerSec = displayedTps(completionTokens, gen),
        )
    }

    /**
     * Finished TTFT and Gen for a Web API turn whose server published timings.
     * [ttftMs] is the time to the first token. It is stored in [FinishedTurnClock.loadDurationMs]
     * so the pill can show it beside Gen. Gen tok/s matches llama.cpp `predicted_per_second`:
     * the first generated token comes from the prompt batch, so the rate uses one fewer token
     * than [completionTokens].
     */
    fun apiClock(ttftMs: Long, generationMs: Long, completionTokens: Int): FinishedTurnClock? {
        val ttft = ttftMs.coerceAtLeast(0L)
        val gen = generationMs.coerceAtLeast(0L)
        if (ttft == 0L && gen == 0L) return null
        val steps = (completionTokens - 1).coerceAtLeast(0)
        val latency = ttft + gen
        return FinishedTurnClock(
            loadDurationMs = ttft,
            latencyMs = if (latency > 0L) latency else 1L,
            tokensPerSec = displayedTps(steps, gen),
        )
    }

    /** The bolt rate already stored on a finished clock. */
    fun storedRateLabel(tokensPerSec: Float): String = formatStoredTps(tokensPerSec)

    /** Decode window of a finished turn: [durationMs] minus the time to first token, or all of it when [ttftMs] is unknown. */
    fun decodeMs(durationMs: Long, ttftMs: Long): Long {
        val duration = durationMs.coerceAtLeast(0L)
        return if (ttftMs in 1 until duration) duration - ttftMs else duration
    }

    /**
     * Freezes the assistant line at the end of the turn.
     * Null when the live line never showed Load or Gen, so the caller keeps the worker clocks.
     */
    fun finish(marks: TurnPhaseMarks, nowMs: Long, tokensSent: Int): FinishedTurnClock? {
        if (assistantLabel(marks, nowMs, tokensSent) == null) return null
        val loadMs = if (marks.hadLoad && marks.waitStartedAtMs > 0L) {
            (loadEndMs(marks, nowMs) - marks.waitStartedAtMs).coerceAtLeast(0L)
        } else {
            0L
        }
        val genMs = if (marks.generateStartedAtMs > 0L) (nowMs - marks.generateStartedAtMs).coerceAtLeast(0L) else 0L
        val latencyMs = (loadMs + genMs).let { if (it > 0L) it else 1L }
        return FinishedTurnClock(
            loadDurationMs = loadMs,
            latencyMs = latencyMs,
            tokensPerSec = displayedTps(tokensSent, genMs),
        )
    }

    /**
     * Finished assistant line from the stored clocks. Hundredths truncate and tok/s rounds the same
     * way as [assistantLabel], so the line does not jump when the turn ends.
     * A turn with no load phase says `Gen:` rather than a single stopwatch time.
     */
    fun finishedLabel(
        loadMs: Long,
        latencyMs: Long,
        tokensPerSec: Float,
        finishReason: String? = null,
        lead: String = "Load",
    ): String {
        val load = loadMs.coerceAtLeast(0L)
        val total = latencyMs.coerceAtLeast(0L)
        val gen = if (load > 0L) (total - load).coerceAtLeast(0L) else total
        val parts = ArrayList<String>(4)
        if (load > 0L) parts += stage(lead, load)
        parts += stage("Gen", gen)
        if (tokensPerSec > 0f) parts += formatStoredTps(tokensPerSec)
        if (finishReason == EngineTurnCounts.FINISH_LENGTH) parts += "Hit max tokens"
        return parts.joinToString(" \u2022 ")
    }

    /**
     * Finished line under the user's bubble: `Read: 899 tok • 46.00s • tok/s`.
     * Null when the engine published neither number.
     */
    fun readFinishedLabel(promptTokens: Int, prefillMs: Long): String? {
        val tokens = promptTokens.coerceAtLeast(0)
        val elapsed = prefillMs.coerceAtLeast(0L)
        if (tokens == 0 && elapsed == 0L) return null
        val parts = ArrayList<String>(3)
        if (tokens > 0) parts += "$tokens tok"
        if (elapsed > 0L) parts += seconds(elapsed)
        if (tokens > 0 && elapsed > 0L) parts += formatTps(tokens, elapsed)
        return "Read: " + parts.joinToString(" \u2022 ")
    }

    /** Hundredths of a second, truncated, as `1.23s`. */
    /** Shown while a Web API turn is waiting on the server to read the prompt. */
    const val READING_PROMPT = "Reading prompt..."

    /**
     * Concrete engine phase string for the empty generating bubble (`SPOKE-02.11`).
     * A Web API turn did not load a local engine. [InferenceStatus.WARMING_UP] on that turn is the
     * server reading the prompt. [promptRead] is `processed/total` when the server reports it.
     */
    fun phaseStatusLabel(statusCode: Int, cloudTurn: Boolean = false, promptRead: String? = null): String? = when (statusCode) {
        InferenceStatus.LOADING_WEIGHTS -> "Loading model weights..."
        InferenceStatus.COMPILING_SHADERS -> "Compiling shaders..."
        InferenceStatus.WARMING_UP -> if (cloudTurn || !promptRead.isNullOrBlank()) readingPromptLabel(promptRead) else "Warming up engine..."
        else -> null
    }

    /** `Reading prompt...` or `Reading prompt... 120/480` when the server sent a count. */
    fun readingPromptLabel(promptRead: String?): String {
        val counts = promptRead?.trim().orEmpty()
        if (counts.isEmpty() || !counts.matches(Regex("\\d+/\\d+"))) return READING_PROMPT
        return "$READING_PROMPT $counts"
    }

    fun seconds(elapsedMs: Long): String {
        val centis = elapsedMs.coerceAtLeast(0L) / 10
        val frac = (centis % 100).toString().padStart(2, '0')
        return "${centis / 100}.${frac}s"
    }

    /** One decimal, half up, with the bolt. [elapsedMs] must be positive. */
    fun formatTps(tokens: Int, elapsedMs: Long): String = formatTenths(tpsTenths(tokens, elapsedMs))

    private fun startGenerating(marks: TurnPhaseMarks, nowMs: Long): TurnPhaseMarks {
        if (marks.generateStartedAtMs > 0L) return marks
        // A load with no WARMING_UP before the first token had no read to speak of.
        return marks.copy(generateStartedAtMs = nowMs)
    }

    private fun stage(title: String, elapsedMs: Long): String = "$title: ${seconds(elapsedMs)}"

    /** Rate stored on the node so a later pill redraw matches [formatTps]. */
    internal fun displayedTps(tokens: Int, elapsedMs: Long): Float {
        if (tokens <= 0 || elapsedMs <= 0L) return 0f
        val tenths = tpsTenths(tokens, elapsedMs)
        return (tenths / 10).toFloat() + (tenths % 10).toFloat() / 10f
    }

    private fun tpsTenths(tokens: Int, elapsedMs: Long): Long = (tokens.toLong() * 10_000L + elapsedMs / 2) / elapsedMs

    private fun formatTenths(tenths: Long): String = "\u26A1 ${tenths / 10}.${tenths % 10} t/s"

    private fun formatStoredTps(rate: Float): String {
        val tenths = kotlin.math.round(rate.toDouble() * 10.0).toLong().coerceAtLeast(0L)
        return formatTenths(tenths)
    }

    private fun TurnPhaseMarks.ensureWaiting(nowMs: Long): TurnPhaseMarks = if (waitStartedAtMs > 0L) this else copy(waitStartedAtMs = nowMs)
}

/**
 * Rolling-window live tok/s estimator (`Δtokens / Δtime` over the last [windowMs]).
 * Excludes leading flat stalls (`>= 1_000 ms` with no new tokens, e.g. `llama-swap` model loading
 * after a canned first chunk) as soon as generation resumes.
 */
class LiveTokenRateWindow(private val windowMs: Long = 2_000L) {
    private val samples = ArrayDeque<TimerSample>()

    fun record(nowMs: Long, tokensSent: Int) {
        val tokens = tokensSent.coerceAtLeast(0)
        if (samples.isNotEmpty() && tokens < samples.last().tokensSent) {
            samples.clear()
        }
        if (samples.isNotEmpty() && nowMs <= samples.last().nowMs) {
            if (tokens > samples.last().tokensSent) {
                samples.removeLast()
                samples.addLast(TimerSample(nowMs, tokens))
            }
            return
        }
        samples.addLast(TimerSample(nowMs, tokens))
        while (samples.size > 2 && nowMs - samples[1].nowMs >= windowMs) {
            samples.removeFirst()
        }
    }

    fun currentRateTps(): Float? {
        if (samples.size < 2) return null
        val firstTokens = samples.first().tokensSent
        var stallEndIndex = 0
        for (i in 1 until samples.size) {
            if (samples[i].tokensSent == firstTokens) {
                stallEndIndex = i
            } else {
                break
            }
        }
        val anchorIndex = if (
            stallEndIndex > 0 &&
            stallEndIndex < samples.lastIndex &&
            samples[stallEndIndex].nowMs - samples.first().nowMs >= 1_000L
        ) {
            stallEndIndex
        } else {
            0
        }
        val anchor = samples[anchorIndex]
        val newest = samples.last()
        val deltaTokens = newest.tokensSent - anchor.tokensSent
        val deltaMs = newest.nowMs - anchor.nowMs
        if (deltaTokens <= 0 || deltaMs <= 0L) return 0f
        return TurnPhases.displayedTps(deltaTokens, deltaMs)
    }
}
