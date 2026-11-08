package org.bindx.runtime.internal;

import org.bindx.core.DiffusionPreview;
import org.bindx.core.DiffusionProgress;
import org.bindx.core.GeneratedImage;

oneway interface IInferenceWorkerCallback {
    void onStatusUpdate(int statusCode, String detailMessage, long elapsedMillis);
    void onPartialTranscript(String requestId, String text);
    void onError(int errorCode, String errorMessage);
    void onExecutionFinished(int chunksWritten, int promptTokens, long durationMs, String auditJson);
    /** TEXT_TO_IMAGE step progress; daemon relays to IInferenceCallback. */
    void onDiffusionProgress(in DiffusionProgress progress);
    /** TEXT_TO_IMAGE preview JPEG bytes; daemon relays to IInferenceCallback. */
    void onDiffusionPreview(in DiffusionPreview preview);
    /**
     * Final image file (imageFd is always null on this hop).
     * Fires before onExecutionFinished; the daemon attaches a read-only fd for the client.
     */
    void onImageGenerated(in GeneratedImage image);
    /** ENG-01.4 live context count. The daemon relays this to IInferenceCallback. */
    void onContextTokens(int contextTokens);
    /** ENG-01.4 prompt eval for this turn. The daemon relays this to IInferenceCallback. */
    void onPrefill(int promptTokens, long prefillMs);
    /** TTS-01.3 mixed audio chunk. Daemon relays to IInferenceCallback. */
    void onAudioChunk(in byte[] pcm, int sampleRate);
}
