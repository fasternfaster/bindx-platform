package org.bindx.runtime.service

/**
 * Pure outcome for TEXT_LLM generate results.
 * Guarantees every request maps to success or a client-visible error (no silent drop).
 */
data class TextInferenceOutcome(
    val isSuccess: Boolean,
    val responseText: String,
    val errorMessage: String?,
    /** Text stored in inference_audit_logs when the turn fails. */
    val auditFailureText: String?,
) {
    companion object {
        const val EMPTY_TOKENS_MESSAGE =
            "Inference engine failed to produce tokens for prompt."

        fun fromGenerate(
            success: Boolean,
            rawResponse: String,
        ): TextInferenceOutcome {
            val text = rawResponse
            if (success && text.isNotEmpty()) {
                return TextInferenceOutcome(
                    isSuccess = true,
                    responseText = text,
                    errorMessage = null,
                    auditFailureText = null,
                )
            }
            return TextInferenceOutcome(
                isSuccess = false,
                responseText = text,
                errorMessage = EMPTY_TOKENS_MESSAGE,
                auditFailureText = "[ERROR] $EMPTY_TOKENS_MESSAGE",
            )
        }
    }
}
