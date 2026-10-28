package org.bindx.runtime.engine

/**
 * Which resident model goes first when BindX must free memory, keep-warm ends, or a load needs
 * room (SPRINT_22 Task 14, ENG-07.3). Text is kept longest: image first, then the idle voice
 * engines, then text. Text goes only when unloading the others did not free enough.
 */
object ResidencyEviction {
    const val TEXT = "TEXT"
    const val IMAGE = "IMAGE"
    const val STT = "STT"
    const val TTS = "TTS"

    /** Unload order, first to last. */
    val ORDER: List<String> = listOf(IMAGE, STT, TTS, TEXT)

    /** [resident] kinds in unload order. An unknown kind fails fast. */
    fun ordered(resident: Collection<String>): List<String> {
        val unknown = resident.filterNot { it in ORDER }
        require(unknown.isEmpty()) { "Unknown resident kind(s) $unknown" }
        return ORDER.filter { it in resident }
    }

    /**
     * Unloads [resident] in [ORDER]. The first one always goes; after each one [enough] is asked
     * and the rest stay once it says true. Returns the kinds unloaded, in order.
     */
    fun releaseUntil(
        resident: Collection<String>,
        unload: (String) -> Unit,
        enough: () -> Boolean,
    ): List<String> {
        val done = mutableListOf<String>()
        for (kind in ordered(resident)) {
            if (done.isNotEmpty() && enough()) break
            unload(kind)
            done += kind
        }
        return done
    }
}
