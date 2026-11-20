package org.bindx.chat.ui.components.mermaid

/**
 * Pure-Kotlin pan and zoom viewport state for rendered Mermaid diagrams (`SPOKE-02.13`).
 */
data class MermaidViewportState(
    val scale: Float = DEFAULT_SCALE,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
) {
    fun applyGesture(
        zoomChange: Float,
        panX: Float,
        panY: Float,
    ): MermaidViewportState {
        val safeZoom = if (zoomChange.isFinite() && zoomChange > 0f) zoomChange else 1f
        val safePanX = if (panX.isFinite()) panX else 0f
        val safePanY = if (panY.isFinite()) panY else 0f
        return copy(
            scale = (scale * safeZoom).coerceIn(MIN_SCALE, MAX_SCALE),
            offsetX = offsetX + safePanX,
            offsetY = offsetY + safePanY,
        )
    }

    fun zoomBy(factor: Float): MermaidViewportState = applyGesture(zoomChange = factor, panX = 0f, panY = 0f)

    fun reset(): MermaidViewportState = MermaidViewportState()

    companion object {
        const val DEFAULT_SCALE = 1f
        const val MIN_SCALE = 0.5f
        const val MAX_SCALE = 6.0f
    }
}
