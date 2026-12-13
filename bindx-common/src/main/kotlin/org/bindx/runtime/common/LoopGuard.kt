package org.bindx.runtime.common

import java.util.zip.Deflater

enum class LoopGuardMode {
    OFF,
    BALANCED,
    STRICT,
    ;

    companion object {
        fun fromStored(raw: String?): LoopGuardMode = when (raw?.trim()?.uppercase()) {
            "OFF" -> OFF
            "STRICT" -> STRICT
            else -> BALANCED
        }
    }
}

enum class LoopKind {
    EXACT_PERIOD,
    FUZZY_COMPRESSION,
    FUZZY_NGRAM,
}

data class LoopDetection(
    val kind: LoopKind,
    val periodTokens: Int = 0,
    val inThinking: Boolean = false,
    val detail: String = "",
)

/**
 * Universal stream-level repetition detector (`ENG-01.10`).
 * Combines fast token-slice periodicity checks with periodic fuzzy zlib compression ratio
 * and 4-gram uniqueness checks, plus `<think>` state tracking for truncate-and-close recovery.
 */
class LoopGuard(
    val mode: LoopGuardMode = LoopGuardMode.BALANCED,
) {
    private val checkInterval = if (mode == LoopGuardMode.STRICT) 8 else 16
    private val minPeriod = if (mode == LoopGuardMode.STRICT) 6 else 8
    private val maxPeriod = 128
    private val minRepeats = 3
    private val longPeriodThreshold = if (mode == LoopGuardMode.STRICT) 16 else 32
    private val minTotalTokens = if (mode == LoopGuardMode.STRICT) 48 else 64
    private val fuzzyInterval = if (mode == LoopGuardMode.STRICT) 48 else 64
    private val compressionThreshold = if (mode == LoopGuardMode.STRICT) 0.26 else 0.22
    private val ngramThreshold = if (mode == LoopGuardMode.STRICT) 0.38 else 0.30

    private val tokenHashes = ArrayList<Int>(256)
    private val tokenEndOffsets = ArrayList<Int>(256)
    private val decoded = StringBuilder()

    var inThinking: Boolean = false
        private set
    var detection: LoopDetection? = null
        private set
    var recoveredFromThinking: Boolean = false

    fun onToken(token: String): LoopDetection? {
        if (mode == LoopGuardMode.OFF || detection != null) return detection
        if (token.isEmpty()) return null

        val wasInThinking = inThinking
        decoded.append(token)
        updateThinkingState()
        if (wasInThinking && !inThinking) {
            val closeIdx = decoded.lastIndexOf("</think>")
            val suffix = if (closeIdx >= 0) decoded.substring(closeIdx + "</think>".length) else ""
            tokenHashes.clear()
            tokenEndOffsets.clear()
            decoded.setLength(0)
            if (suffix.isNotEmpty()) {
                decoded.append(suffix)
                tokenHashes.add(suffix.hashCode())
                tokenEndOffsets.add(decoded.length)
            }
            return null
        }

        tokenHashes.add(token.hashCode())
        tokenEndOffsets.add(decoded.length)

        val n = tokenHashes.size
        if (n >= minTotalTokens && n % checkInterval == 0) {
            val period = findExactPeriod(n)
            if (period > 0) {
                val req = if (period >= longPeriodThreshold) 2 else minRepeats
                val hit = LoopDetection(
                    kind = LoopKind.EXACT_PERIOD,
                    periodTokens = period,
                    inThinking = inThinking,
                    detail = "period=$period repeats=$req",
                )
                detection = hit
                return hit
            }
        }

        if (n >= 64 && n % fuzzyInterval == 0) {
            checkFuzzy(n)?.let { hit ->
                detection = hit
                return hit
            }
        }

        return null
    }

    fun cleanThoughtPrefix(): String {
        val full = decoded.toString()
        val thinkStart = full.indexOf("<think>")
        val afterThinkStart = if (thinkStart >= 0) thinkStart + "<think>".length else 0
        val cutTokenIdx = when {
            detection?.kind == LoopKind.EXACT_PERIOD && (detection?.periodTokens ?: 0) > 0 -> {
                (tokenEndOffsets.size - (detection?.periodTokens ?: 0)).coerceAtLeast(1)
            }
            else -> {
                (tokenEndOffsets.size - 64).coerceAtLeast(tokenEndOffsets.size / 2).coerceAtLeast(1)
            }
        }
        val cutOffset = tokenEndOffsets.getOrElse(cutTokenIdx - 1) { decoded.length }
            .coerceIn(afterThinkStart, decoded.length)
        return full.substring(afterThinkStart, cutOffset).trimEnd()
    }

    private fun updateThinkingState() {
        val tailStart = (decoded.length - 64).coerceAtLeast(0)
        val tail = decoded.substring(tailStart)
        val openIdx = tail.lastIndexOf("<think>")
        val closeIdx = tail.lastIndexOf("</think>")
        if (openIdx >= 0 && openIdx > closeIdx) {
            inThinking = true
        } else if (closeIdx >= 0 && closeIdx > openIdx) {
            inThinking = false
        }
    }

    private fun findExactPeriod(n: Int): Int {
        val maxP = minOf(maxPeriod, n / 2)
        for (p in minPeriod..maxP) {
            val requiredRepeats = if (p >= longPeriodThreshold) 2 else minRepeats
            val span = p * requiredRepeats
            if (n < span) continue
            if (slicesEqual(n - span, n - span + p, span - p)) {
                return p
            }
        }
        return 0
    }

    private fun slicesEqual(startA: Int, startB: Int, length: Int): Boolean {
        for (i in 0 until length) {
            if (tokenHashes[startA + i] != tokenHashes[startB + i]) return false
        }
        return true
    }

    private fun checkFuzzy(n: Int): LoopDetection? {
        val windowStartChar = (decoded.length - 512).coerceAtLeast(0)
        val bytes = decoded.substring(windowStartChar).toByteArray(Charsets.UTF_8)
        if (bytes.size >= 256) {
            val ratio = compressionRatio(bytes)
            if (ratio < compressionThreshold) {
                return LoopDetection(
                    kind = LoopKind.FUZZY_COMPRESSION,
                    inThinking = inThinking,
                    detail = "zlib=${"%.2f".format(ratio)}",
                )
            }
        }

        val sliceStart = (n - 256).coerceAtLeast(0)
        val sliceLen = n - sliceStart
        if (sliceLen >= 64) {
            val total4Grams = sliceLen - 3
            val unique = HashSet<Long>(total4Grams)
            for (i in sliceStart until (n - 3)) {
                val h = ((tokenHashes[i].toLong() and 0xFFFFL) shl 48) or
                    ((tokenHashes[i + 1].toLong() and 0xFFFFL) shl 32) or
                    ((tokenHashes[i + 2].toLong() and 0xFFFFL) shl 16) or
                    (tokenHashes[i + 3].toLong() and 0xFFFFL)
                unique.add(h)
            }
            val uniqueness = unique.size.toDouble() / total4Grams.toDouble()
            if (uniqueness < ngramThreshold) {
                return LoopDetection(
                    kind = LoopKind.FUZZY_NGRAM,
                    inThinking = inThinking,
                    detail = "ngram=${"%.2f".format(uniqueness)}",
                )
            }
        }
        return null
    }

    private fun compressionRatio(input: ByteArray): Double {
        val deflater = Deflater(Deflater.BEST_SPEED)
        return try {
            deflater.setInput(input)
            deflater.finish()
            val out = ByteArray(input.size + 64)
            val compressedLen = deflater.deflate(out)
            compressedLen.toDouble() / input.size.toDouble()
        } finally {
            deflater.end()
        }
    }
}
