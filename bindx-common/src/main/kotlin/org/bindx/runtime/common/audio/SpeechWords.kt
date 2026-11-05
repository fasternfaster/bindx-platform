package org.bindx.runtime.common.audio

import android.content.Context
import java.util.zip.GZIPInputStream

/**
 * CMUDict word list used to leave real words alone when spelling initialisms.
 * The file is the same asset English G2P reads. Only the word is kept.
 */
object SpeechWords {
    private val words = HashSet<String>(140_000)

    @Volatile private var ready = false

    fun ensure(context: Context) {
        if (ready) return
        synchronized(words) {
            if (ready) return
            try {
                context.assets.open("cmudict_ipa.txt.gz").use { raw ->
                    GZIPInputStream(raw).bufferedReader(Charsets.UTF_8).useLines { lines ->
                        for (line in lines) {
                            val space = line.indexOf(' ')
                            if (space > 0) words.add(line.substring(0, space))
                        }
                    }
                }
            } catch (_: Exception) {
            }
            ready = words.isNotEmpty()
        }
    }

    fun isReady(): Boolean = ready

    fun isWord(token: String): Boolean = words.contains(token.lowercase())

    /** Unit tests install a tiny list. Production loads [ensure]. */
    internal fun installForTest(entries: Set<String>) {
        synchronized(words) {
            words.clear()
            words.addAll(entries.map { it.lowercase() })
            ready = true
        }
    }

    internal fun resetForTest() {
        synchronized(words) {
            words.clear()
            ready = false
        }
    }
}
