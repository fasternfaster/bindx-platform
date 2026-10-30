package org.bindx.chat.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplySpeakControlsTest {
    @Test
    fun liveReplyShowsSpeakOnceTheAnswerHasText() {
        assertTrue(liveReplySpeakVisible(isAnchor = false, isGenerating = true, rawAnswer = "Hello there."))
        assertFalse(liveReplySpeakVisible(isAnchor = false, isGenerating = true, rawAnswer = ""))
        assertFalse(liveReplySpeakVisible(isAnchor = false, isGenerating = true, rawAnswer = "   "))
        assertFalse(liveReplySpeakVisible(isAnchor = true, isGenerating = true, rawAnswer = "Hello"))
        assertFalse(liveReplySpeakVisible(isAnchor = false, isGenerating = false, rawAnswer = "Hello"))
    }

    @Test
    fun markupOnlyAnswerStaysHiddenUntilWordsRemain() {
        assertFalse(
            liveReplySpeakVisible(
                isAnchor = false,
                isGenerating = true,
                rawAnswer = "<!-- bindx:image_prompt=sunset -->",
            ),
        )
        assertTrue(liveReplySpeakVisible(isAnchor = false, isGenerating = true, rawAnswer = "**Hello**"))
    }

    @Test
    fun restartShowsOnALiveReplyAndWhilePlaybackIsActive() {
        assertTrue(speakRestartVisible(liveReply = true, playbackActive = false))
        assertTrue(speakRestartVisible(liveReply = false, playbackActive = true))
        assertFalse(speakRestartVisible(liveReply = false, playbackActive = false))
    }
}
