package com.aihub.core;

import com.aihub.core.InferenceRequest;
import com.aihub.core.IInferenceCallback;

interface IHubAiService {
    int getServiceVersion();
    boolean hasCapability(String modality, String minTier);
    String getAvailableModelsJson(String modality);
    void streamInference(in InferenceRequest request, in IInferenceCallback callback);
    void cancelInference(String requestId);

    /**
     * Client-side audit hook. Spoke apps (e.g. Chat using platform SpeechRecognizer)
     * can persist an STT-shaped row with the chat sessionId without running Hub STT.
     * Caller must already be an authorized app; no extra modality consent is required.
     */
    oneway void recordSpokeAudit(
        in InferenceRequest request,
        String responseText,
        String routeUsed,
        long durationMs,
        int promptTokens,
        int completionTokens,
        long timestampMs
    );
}

