package org.bindx.chat.audio

import org.bindx.runtime.common.ui.TtsRuleOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsSpeedPolicyTest {

    @Test
    fun autoSpeakCapsFastSpeedsAtOneXWithoutLoweringSlowSpeeds() {
        assertEquals(1.0f, TtsPlayback.autoSpeakEffectiveSpeed(1.5f), 0.0001f)
        assertEquals(1.0f, TtsPlayback.autoSpeakEffectiveSpeed(2.0f), 0.0001f)
        assertEquals(1.0f, TtsPlayback.autoSpeakEffectiveSpeed(1.0f), 0.0001f)
        assertEquals(0.75f, TtsPlayback.autoSpeakEffectiveSpeed(0.75f), 0.0001f)
        assertEquals(0.5f, TtsPlayback.autoSpeakEffectiveSpeed(0.25f), 0.0001f)
    }

    @Test
    fun utteranceCacheFileIsSharedAcrossPlaybackSpeeds() {
        val oneX = TtsRuleOptions.fromPreset("Casual", speed = 1.0f)
        val fast = TtsRuleOptions.fromPreset("Casual", speed = 1.5f)
        assertEquals(
            TtsPlayback.utteranceCacheFileName("Hello world", "phonon-31m-en", oneX),
            TtsPlayback.utteranceCacheFileName("Hello world", "phonon-31m-en", fast),
        )
    }

    @Test
    fun interSentencePauseDisabledForPhononAndLfm3() {
        assertFalse(TtsPlayback.shouldApplyInterSentencePause("phonon-31m-en"))
        assertFalse(TtsPlayback.shouldApplyInterSentencePause("LFM3-Audio-2B-Q4_K_M"))
        assertTrue(TtsPlayback.shouldApplyInterSentencePause("piper-en_US-lessac-low"))
    }
}
