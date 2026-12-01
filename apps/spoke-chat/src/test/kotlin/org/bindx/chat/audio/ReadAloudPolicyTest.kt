package org.bindx.chat.audio

import org.bindx.chat.audio.ReadAloudPolicy.Route
import org.bindx.chat.engine.SpeechInCatalog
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
    fun blankRequestUsesTheSelectedModel() {
        assertEquals(
            "LFM3-Omni-2B-Q4_K_M",
            ReadAloudPolicy.speakModelId(null, "LFM3-Omni-2B-Q4_K_M"),
        )
        assertEquals(
            "LFM3-Omni-2B-Q4_K_M",
            ReadAloudPolicy.speakModelId("  ", "LFM3-Omni-2B-Q4_K_M"),
        )
    }

    @Test
    fun explicitVoiceWinsAndPlatformStaysExplicit() {
        assertEquals("platform:voice", ReadAloudPolicy.speakModelId("platform:voice", "LFM3-Omni-2B-Q4_K_M"))
        assertEquals(null, ReadAloudPolicy.speakModelId(null, null))
        assertEquals(null, ReadAloudPolicy.speakModelId(null, "  "))
    }

    @Test
    fun messageNamesVoiceAndCause() {
        val m = ReadAloudPolicy.message("LFM3-Omni-2B-Q4_K_M", "speech-out needs that model loaded")
        assertEquals("Read aloud with LFM3-Omni-2B-Q4_K_M failed: speech-out needs that model loaded", m)
        assertTrue(ReadAloudPolicy.message(null, null).endsWith("unknown error"))
    }

    @Test
    fun nullVoiceDoesNotMatchExplicitPlatformSelection() {
        val nullVoice: String? = null
        assertEquals(
            Route.HUB,
            ReadAloudPolicy.route(
                nullVoice,
                isPlatformVoice = nullVoice == SpeechInCatalog.PLATFORM_TTS_ID,
                hasOnDeviceTts = true,
            ),
        )
        assertEquals(
            Route.PLATFORM,
            ReadAloudPolicy.route(
                SpeechInCatalog.PLATFORM_TTS_ID,
                isPlatformVoice = SpeechInCatalog.PLATFORM_TTS_ID == SpeechInCatalog.PLATFORM_TTS_ID,
                hasOnDeviceTts = true,
            ),
        )
    }
}
