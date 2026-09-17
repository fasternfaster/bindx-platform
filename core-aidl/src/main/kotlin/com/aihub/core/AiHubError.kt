package com.aihub.core

object AiHubError {
    const val ERROR_UNAUTHORIZED = 401
    const val ERROR_FORBIDDEN = 403
    const val ERROR_NOT_FOUND = 404
    const val ERROR_MODALITY_DISABLED = 405
    const val ERROR_QUOTA_EXCEEDED = 429
    const val ERROR_OOM = 507
    const val ERROR_INTERNAL = 500
    const val ERROR_CANCELLED = 499

    fun getMessage(code: Int): String = when (code) {
        ERROR_UNAUTHORIZED -> "Caller authentication failed or permission revoked."
        ERROR_FORBIDDEN -> "Access to the requested modality is disabled by user policy."
        ERROR_NOT_FOUND -> "No local model found matching requested modality/tier, and cloud fallback disabled."
        ERROR_MODALITY_DISABLED -> "Modality kill-switch is engaged by the user."
        ERROR_QUOTA_EXCEEDED -> "Daily quota or rate limit exceeded for this application."
        ERROR_OOM -> "Device RAM pressure prevented model from being loaded."
        ERROR_CANCELLED -> "Inference was cancelled by caller or user action."
        else -> "An unexpected AI Hub error occurred (code: $code)."
    }
}
