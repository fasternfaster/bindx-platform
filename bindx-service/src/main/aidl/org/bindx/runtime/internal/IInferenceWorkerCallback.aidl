package org.bindx.runtime.internal;

oneway interface IInferenceWorkerCallback {
    void onStatusUpdate(int statusCode, String detailMessage, long elapsedMillis);
    void onPartialTranscript(String requestId, String text);
    void onError(int errorCode, String errorMessage);
    void onExecutionFinished(int chunksWritten, int promptTokens, long durationMs, String auditJson);
}
