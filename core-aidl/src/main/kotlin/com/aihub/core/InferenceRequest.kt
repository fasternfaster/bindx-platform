package com.aihub.core

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * Universal IPC request parcel passed across the AIDL Binder bridge.
 */
@Parcelize
data class InferenceRequest(
    val requestId: String,
    val prompt: String,
    val systemPrompt: String? = null,
    val modality: String = Modality.TEXT_LLM,
    val preferredModelId: String? = null,
    val minTier: String = ModelTier.NANO,
    val executionMode: String = ExecutionMode.INTERACTIVE,
    val temperature: Float = 0.7f,
    val maxTokens: Int = 1024,
    val allowCloudFallback: Boolean = false,
    val sessionId: String? = null
) : Parcelable
