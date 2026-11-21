package org.bindx.runtime.internal;

import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SharedMemory;
import org.bindx.core.InferenceRequest;
import org.bindx.runtime.internal.IInferenceWorkerCallback;

interface IInferenceWorker {
    oneway void executeInference(
        in InferenceRequest request,
        in ParcelFileDescriptor outboundTokenPipe,
        in ParcelFileDescriptor largePromptPipe,
        in IInferenceWorkerCallback callback,
        in String loadSpecJson
    );

    oneway void startAudioSession(
        in InferenceRequest request,
        in SharedMemory audioBuffer,
        in IInferenceWorkerCallback callback
    );

    oneway void advanceAudioWritePointer(String requestId, long bytesWritten);

    oneway void endAudioSession(String requestId);

    oneway void cancel(String requestId);

    String runDiagnostic(String probeType, in Bundle args);

    void unloadResident(String kind);

    void unloadActiveModel();

    void trimMemory(int level);

    int getWorkerPid();

    /**
     * Vocabulary count of text that has not been prefilled.
     * -1 when no GGUF is resident or a turn holds the model.
     */
    int countContextSuffix(String text);

    /**
     * 1 when the resident GGUF template can call tools, 0 when it cannot,
     * -1 when no template is resident or a turn holds the model.
     */
    int templateSupportsTools();

    /**
     * Latest playback backlog from the client. Negative values mean "not reporting".
     */
    oneway void reportSpeechPace(int queuedAudioMs, int unsentChars);

    /**
     * Non-blocking JSON snapshot of resident native llama contexts (KV + compute bytes and threads).
     */
    String getResidentContextsJson();

    /**
     * Frees idle auxiliary llama contexts (speech_out, live_asr) and returns freed bytes.
     */
    long releaseAuxiliaryContexts();
}
