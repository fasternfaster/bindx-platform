package org.bindx.chat.viewmodel

import org.bindx.core.Modality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpokeTurnWatchTest {
    @Test
    fun wallsStayPutAndIdleWindowsStayPut() {
        assertEquals(300_000L, SpokeTurnWatch.TEXT_WALL_MS)
        assertEquals(120_000L, SpokeTurnWatch.VISION_WALL_MS)
        assertEquals(60_000L, SpokeTurnWatch.IMAGE_WALL_MS)
        assertEquals(35_000L, SpokeTurnWatch.TEXT_IDLE_MS)
        assertEquals(35_000L, SpokeTurnWatch.VISION_IDLE_MS)
        assertEquals(120_000L, SpokeTurnWatch.IMAGE_IDLE_MS)
        assertEquals(35_000L, SpokeTurnWatch.idleTimeoutMs(Modality.TEXT_LLM))
        assertEquals(35_000L, SpokeTurnWatch.describeIdleTimeoutMs())
        assertEquals(120_000L, SpokeTurnWatch.idleTimeoutMs(Modality.TEXT_TO_IMAGE))
    }

    @Test
    fun freshLivenessOutrunsWalls_silenceCancels() {
        assertTrue(
            SpokeTurnWatch.outrunsWall(
                elapsedMs = 301_000L,
                silenceMs = 0L,
                wallMs = SpokeTurnWatch.TEXT_WALL_MS,
                idleMs = SpokeTurnWatch.TEXT_IDLE_MS,
            ),
        )
        assertTrue(
            SpokeTurnWatch.outrunsWall(
                elapsedMs = 121_000L,
                silenceMs = 9_000L,
                wallMs = SpokeTurnWatch.VISION_WALL_MS,
                idleMs = SpokeTurnWatch.VISION_IDLE_MS,
            ),
        )
        assertTrue(
            SpokeTurnWatch.outrunsWall(
                elapsedMs = 61_000L,
                silenceMs = 10_000L,
                wallMs = SpokeTurnWatch.IMAGE_WALL_MS,
                idleMs = SpokeTurnWatch.IMAGE_IDLE_MS,
            ),
        )
        assertFalse(SpokeTurnWatch.shouldCancel(34_999L, SpokeTurnWatch.TEXT_IDLE_MS))
        assertTrue(SpokeTurnWatch.shouldCancel(35_000L, SpokeTurnWatch.TEXT_IDLE_MS))
        assertTrue(SpokeTurnWatch.shouldCancel(120_000L, SpokeTurnWatch.IMAGE_IDLE_MS))
        assertFalse(
            SpokeTurnWatch.outrunsWall(
                elapsedMs = 301_000L,
                silenceMs = 35_000L,
                wallMs = SpokeTurnWatch.TEXT_WALL_MS,
                idleMs = SpokeTurnWatch.TEXT_IDLE_MS,
            ),
        )
    }
}
