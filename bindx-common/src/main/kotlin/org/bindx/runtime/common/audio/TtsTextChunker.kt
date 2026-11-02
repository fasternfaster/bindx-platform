package org.bindx.runtime.common.audio

/** Splits speech text into TTS-sized chunks (split from SpeechTextSanitizer, Sprint 26). */
internal object TtsTextChunker {
    /**
     * Chunks text into speech-friendly segments capped at [maxChars] (default 180 chars / ~30 words / ~4-6s audio).
     *
     * Hierarchy of boundaries:
     * 1. Sentence boundary (. ! ? \n) followed by whitespace
     * 2. Clause boundary (, ; : —) followed by whitespace
     * 3. Word boundary (space ' ') to safely handle unpunctuated run-on text
     * 4. Hard character boundary as last resort
     */
    fun chunkTextForTts(text: String, maxChars: Int = 180): List<String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (trimmed.length <= maxChars) return listOf(trimmed)

        val chunks = mutableListOf<String>()
        var remaining = trimmed

        while (remaining.isNotEmpty()) {
            if (remaining.length <= maxChars) {
                val lastChunk = remaining.trim()
                if (lastChunk.isNotEmpty()) {
                    chunks.add(lastChunk)
                }
                break
            }

            val window = remaining.substring(0, maxChars)
            var splitIdx = -1

            // 1. Sentence ending (. ! ? \n)
            for (i in (window.length - 1) downTo 20) {
                val c = window[i]
                if (c == '\n') {
                    splitIdx = i + 1
                    break
                }
                if (c == '.' || c == '!' || c == '?') {
                    // Avoid false positives like decimal points (e.g. 3.50)
                    val isDecimal = (i > 0 && i < window.length - 1 && window[i - 1].isDigit() && window[i + 1].isDigit())
                    if (!isDecimal) {
                        splitIdx = i + 1
                        break
                    }
                }
            }

            // 2. Clause boundary (, ; : —)
            if (splitIdx == -1) {
                for (i in (window.length - 1) downTo 20) {
                    val c = window[i]
                    if (c == ',' || c == ';' || c == ':' || c == '—') {
                        val isDecimal = (c == ',' && i > 0 && i < window.length - 1 && window[i - 1].isDigit() && window[i + 1].isDigit())
                        if (!isDecimal) {
                            splitIdx = i + 1
                            break
                        }
                    }
                }
            }

            // 3. Word boundary (space) to handle unpunctuated text safely without cutting words
            if (splitIdx == -1) {
                val lastSpace = window.lastIndexOf(' ')
                if (lastSpace >= 20) {
                    splitIdx = lastSpace
                }
            }

            // 4. Hard fallback if no spaces or punctuation found
            if (splitIdx == -1) {
                splitIdx = maxChars
            }

            val chunk = remaining.substring(0, splitIdx).trim()
            if (chunk.isNotEmpty()) {
                chunks.add(chunk)
            }
            remaining = remaining.substring(splitIdx).trim()
        }

        return chunks
    }
}
