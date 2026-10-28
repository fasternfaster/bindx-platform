package org.bindx.runtime.engine

import org.bindx.runtime.engine.ResidencyEviction.IMAGE
import org.bindx.runtime.engine.ResidencyEviction.STT
import org.bindx.runtime.engine.ResidencyEviction.TEXT
import org.bindx.runtime.engine.ResidencyEviction.TTS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** ENG-07.3: text is kept longest; image goes first. */
class ResidencyEvictionTest {
    @Test
    fun orderIsImageThenVoiceThenText() {
        assertEquals(listOf(IMAGE, STT, TTS, TEXT), ResidencyEviction.ordered(setOf(TEXT, TTS, IMAGE, STT)))
    }

    @Test
    fun unknownKindFailsFast() {
        assertThrows(IllegalArgumentException::class.java) { ResidencyEviction.ordered(listOf(TEXT, "ALL")) }
    }

    @Test
    fun textStaysWhenUnloadingTheImageWasEnough() {
        val unloaded = mutableListOf<String>()
        val done = ResidencyEviction.releaseUntil(setOf(TEXT, IMAGE), { unloaded += it }) { true }
        assertEquals(listOf(IMAGE), done)
        assertEquals(listOf(IMAGE), unloaded)
    }

    @Test
    fun textGoesLastWhenTheOthersWereNotEnough() {
        val done = ResidencyEviction.releaseUntil(setOf(TEXT, IMAGE, TTS), {}) { false }
        assertEquals(listOf(IMAGE, TTS, TEXT), done)
    }

    @Test
    fun aTextOnlyResidentIsReleased() {
        assertEquals(listOf(TEXT), ResidencyEviction.releaseUntil(setOf(TEXT), {}) { true })
    }

    @Test
    fun enoughIsAskedAfterEachUnload() {
        val unloaded = mutableListOf<String>()
        val done = ResidencyEviction.releaseUntil(setOf(TEXT, IMAGE, STT), { unloaded += it }) { unloaded.size >= 2 }
        assertEquals(listOf(IMAGE, STT), done)
    }
}
