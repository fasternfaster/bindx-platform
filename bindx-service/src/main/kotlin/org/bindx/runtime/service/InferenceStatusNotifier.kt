package org.bindx.runtime.service

import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.runtime.engine.AccelerationPreference

/**
 * One emit per phase for a single inference request (IPC-01.2 / IPC-01.9).
 * Consecutive duplicates of the same code are dropped.
 * Same-modality model changes leave swap fields empty.
 */
class InferenceStatusNotifier(
    private val requestStartMs: Long,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val emit: (code: Int, detail: String, elapsedMillis: Long) -> Unit,
) {
    private var lastCode: Int = Int.MIN_VALUE
    private var modality: String = ""
    private var modelId: String = ""

    fun onColdLoad(
        modality: String,
        modelId: String,
        previousModality: String?,
        previousModelId: String?,
        expectShaderCompile: Boolean,
    ) {
        this.modality = modality
        this.modelId = modelId
        val (from, to) = swapFields(
            previousModality = previousModality,
            previousModelId = previousModelId,
            nextModality = modality,
            nextModelId = modelId,
        )
        send(InferenceStatus.LOADING_WEIGHTS, from, to)
        if (expectShaderCompile) {
            send(InferenceStatus.COMPILING_SHADERS, "", "")
        }
    }

    fun onWarmup(modality: String, modelId: String?) {
        remember(modality, modelId)
        send(InferenceStatus.WARMING_UP, "", "")
    }

    fun onFirstOutput(modality: String, modelId: String?) {
        remember(modality, modelId)
        send(InferenceStatus.GENERATING, "", "")
    }

    fun onTerminal() {
        send(InferenceStatus.IDLE, "", "")
    }

    /**
     * Forward a code the worker already chose. [detail] is sent as-is.
     * Code 5 may repeat and does not reopen or replace codes 0–4.
     * A beat after idle is dropped.
     */
    fun forward(code: Int, detail: String, elapsedMillis: Long) {
        if (code == InferenceStatus.WORKER_ALIVE) {
            if (lastCode == InferenceStatus.IDLE) return
            emit(code, detail, elapsedMillis)
            return
        }
        if (lastCode == code) return
        lastCode = code
        emit(code, detail, elapsedMillis)
    }

    private fun remember(modality: String, modelId: String?) {
        if (modality.isNotBlank()) this.modality = modality
        if (!modelId.isNullOrBlank()) this.modelId = modelId
    }

    private fun send(code: Int, swapFrom: String, swapTo: String) {
        if (lastCode == code) return
        lastCode = code
        val detail = InferenceStatusDetail.encode(
            modality = modality,
            modelId = modelId,
            swapFrom = swapFrom,
            swapTo = swapTo,
        )
        val elapsed = (clock() - requestStartMs).coerceAtLeast(0L)
        emit(code, detail, elapsed)
    }

    companion object {
        /**
         * Cross-modality replacement only. A different model in the same modality
         * is code 1 with empty swap fields so Spoke does not morph a slot into itself.
         */
        fun swapFields(
            previousModality: String?,
            previousModelId: String?,
            nextModality: String,
            nextModelId: String,
        ): Pair<String, String> {
            val from = previousModality?.trim().orEmpty()
            val to = nextModality.trim()
            if (from.isEmpty() || to.isEmpty()) return "" to ""
            if (from.equals(to, ignoreCase = true)) return "" to ""
            if (previousModelId.isNullOrBlank() || previousModelId == nextModelId) return "" to ""
            return from to to
        }

        /**
         * Code 2 only when a cold LiteRT load may compile GPU/NPU kernels and the
         * GPU program cache for this model is absent. Aggregate cache bytes are
         * not a signal: a CPU `.xnnpack_cache` can be huge with no OpenCL shaders.
         */
        fun shouldCompileShaders(
            fileUri: String,
            acceleration: AccelerationPreference,
            hasProgramCache: Boolean,
        ): Boolean {
            val litert = fileUri.endsWith(".litertlm", ignoreCase = true) ||
                fileUri.endsWith(".tflite", ignoreCase = true)
            if (!litert) return false
            if (acceleration == AccelerationPreference.CPU_ONLY) return false
            return !hasProgramCache
        }
    }
}
