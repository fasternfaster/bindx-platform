package org.bindx.chat.audio

import org.bindx.chat.audio.ReadAloudPolicy.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** No silent fallback: a failed BindX voice is reported, never replaced by Android's voice. */
class ReadAloudPolicyTest {
    @Test
    fun bindxVoiceWithoutHubFails() {
        assertEquals(Route.FAIL, ReadAloudPolicy.route("LFM3-Audio-2B-Q4_K_M", isPlatformVoice = false, hasOnDeviceTts = false))
    }

    @Test
    fun bindxVoiceWithHubGoesToHub() {
        assertEquals(Route.HUB, ReadAloudPolicy.route("LFM3-Audio-2B-Q4_K_M", isPlatformVoice = false, hasOnDeviceTts = true))
        assertEquals(Route.HUB, ReadAloudPolicy.route(null, isPlatformVoice = false, hasOnDeviceTts = true))
    }

    @Test
    fun platformOnlyWhenPickedOrNothingElse() {
        assertEquals(Route.PLATFORM, ReadAloudPolicy.route("platform", isPlatformVoice = true, hasOnDeviceTts = true))
        assertEquals(Route.PLATFORM, ReadAloudPolicy.route(null, isPlatformVoice = false, hasOnDeviceTts = false))
    }

    @Test
    fun messageNamesVoiceAndCause() {
        val m = ReadAloudPolicy.message("LFM3-Omni-2B-Q4_K_M", "speech-out needs that model loaded")
        assertEquals("Read aloud with LFM3-Omni-2B-Q4_K_M failed: speech-out needs that model loaded", m)
        assertTrue(ReadAloudPolicy.message(null, null).endsWith("unknown error"))
    }
}
