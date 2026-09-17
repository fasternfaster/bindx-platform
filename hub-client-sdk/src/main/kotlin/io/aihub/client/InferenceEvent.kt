package io.aihub.client

import android.content.Intent

/**
 * Structured events emitted during the lifecycle of an inference request.
 */
sealed class InferenceEvent {
    /** Token delta received from the inference engine. */
    data class Token(val text: String) : InferenceEvent()

    /** Route selected by AI Hub (LOCAL_NPU, LOCAL_CPU, or CLOUD_GATEWAY). */
    data class Routing(val route: String) : InferenceEvent()

    /** User consent required; provides the intent to display the ConsentActivity modal. */
    data class ConsentRequired(val consentIntent: Intent) : InferenceEvent()

    /** Inference completed successfully. */
    data class Complete(
        val finishReason: String,
        val promptTokens: Int,
        val completionTokens: Int
    ) : InferenceEvent()

    /** Inference failed with an error code and message. */
    data class Error(val code: Int, val message: String) : InferenceEvent()
}
