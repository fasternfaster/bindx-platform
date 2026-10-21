package org.bindx.chat.ui

/**
 * Aurora covers a turn from the moment Send is pressed, including image
 * renders, and the live voice sheet. An idle chat stays black.
 */
internal object AuroraVisibility {
    fun show(isGenerating: Boolean, voiceOverlay: Boolean): Boolean =
        voiceOverlay || isGenerating
}
