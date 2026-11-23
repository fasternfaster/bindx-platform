package org.bindx.chat.viewmodel

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.bindx.chat.data.MessageNode
import org.bindx.client.BindXException
import org.bindx.core.BindXError
import org.bindx.core.Modality

internal fun stoppedAnswer(modality: String, node: MessageNode, answer: String): String {
    // A stopped image turn has no file to keep. Drop the preview link before those files are deleted.
    if (modality == Modality.TEXT_TO_IMAGE && node.generatedImageUri == null) {
        return GENERATION_STOPPED_MARK
    }
    return textAfterUserStop(answer)
}

internal fun InferenceStream.onIdleTimeout(idleTimeoutMs: Long) {
    // If the final image already landed (ImageReady), treat as success even when
    // Complete raced the turn timeout.
    val hasImage = effectiveModality == Modality.TEXT_TO_IMAGE && aiNode.generatedImageUri != null
    if (hasImage) {
        if (aiNode.latencyMs <= 0L) {
            aiNode.latencyMs = (System.currentTimeMillis() - startTime).coerceAtLeast(1)
        }
        gotComplete = true
        completeAnswer()
    } else {
        gotError = true
        lastErrorCode = 408
        lastErrorMessage =
            "Inference timed out after ${idleTimeoutMs / 1000}s with no worker heartbeat, token, or diffusion step"
    }
}

internal fun InferenceStream.recordBindXException(e: BindXException) {
    gotError = true
    lastErrorCode = e.errorCode
    lastErrorMessage = e.message ?: lastErrorMessage
}

internal fun InferenceStream.recordStreamException(e: Exception) {
    val bx = generateSequence(e as Throwable?) { it.cause }
        .filterIsInstance<BindXException>()
        .firstOrNull()
    if (bx != null) {
        gotError = true
        lastErrorCode = bx.errorCode
        lastErrorMessage = bx.message ?: lastErrorMessage
    } else {
        gotError = true
        lastErrorCode = 500
        lastErrorMessage = e.message ?: "Unexpected inference failure"
    }
}

internal fun InferenceStream.freezeWorkClock() {
    val started = aiNode.workStartedAtMs
    if (started <= 0L || aiNode.workDurationMs > 0L) return
    aiNode.workDurationMs = askWorkedMs(started, startTime, System.currentTimeMillis())
}

/** Wall time of the assistant turn that just ended, at least 1 ms. */
internal fun askWorkedMs(workStartedAtMs: Long, turnStartedAtMs: Long, nowMs: Long): Long {
    val started = if (workStartedAtMs > 0L) workStartedAtMs else turnStartedAtMs
    return (nowMs - started).coerceAtLeast(1L)
}

/** Ask the user ends this assistant turn. Working stops and reads Worked while the card is up. */
internal fun InferenceStream.finishAskTurn() {
    if (aiNode.workStartedAtMs == 0L) {
        aiNode.workStartedAtMs = workOriginMs
    }
    freezeWorkClock()
    aiNode.isGenerating = false
    setGenerating(false)
    onDisplayRefresh()
}

internal fun InferenceStream.applyUnsuccessfulTurn() {
    if (!succeeded) {
        freezeWorkClock()
        aiNode.isGenerating = false
        if (lastErrorCode == BindXError.ERROR_CANCELLED) {
            aiNode.isError = false
            aiNode.text = stoppedAnswer(effectiveModality, aiNode, aiNode.text)
        } else {
            aiNode.isError = true
            if (aiNode.text.isBlank() || aiNode.text.startsWith("Retrying") ||
                // Failed image turn: drop the cache-backed preview link (files deleted below).
                (effectiveModality == Modality.TEXT_TO_IMAGE && aiNode.generatedImageUri == null)
            ) {
                aiNode.text = "Inference Error ($lastErrorCode): $lastErrorMessage"
            }
        }
        setGenerating(false)
        onDisplayRefresh()
        if (nativeFrames.isNotEmpty()) {
            android.util.Log.w("SpokeChat", "TEST_VISION_TURN_ERROR code=$lastErrorCode msg=$lastErrorMessage")
        }
        if (lastErrorMessage.isNotBlank()) {
            onInferenceFailed?.invoke(lastErrorCode, lastErrorMessage)
        }
    }
}

internal fun InferenceStream.applyCancellation() {
    freezeWorkClock()
    aiNode.isGenerating = false
    aiNode.isError = false
    // Image turns drop the cache-backed preview link; those files are deleted below.
    aiNode.text = stoppedAnswer(effectiveModality, aiNode, aiNode.text)
    setGenerating(false)
    onDisplayRefresh()
}

internal fun InferenceStream.finishTurn(scope: CoroutineScope) {
    if (!succeeded) {
        aiNode.isGenerating = false
        setGenerating(false)
        onDisplayRefresh()
    }
    if (effectiveModality == Modality.TEXT_TO_IMAGE) {
        val turnId = imageTurnRequestId
        if (turnId != null) {
            scope.launch(Dispatchers.IO) { GeneratedImageFiles.deletePreviews(context.cacheDir, turnId) }
        }
    }
}
