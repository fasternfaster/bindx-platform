package org.bindx.runtime.internal;

import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import org.bindx.core.AudioChunk;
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
        in IInferenceWorkerCallback callback
    );

    oneway void pushAudioChunk(String requestId, in AudioChunk chunk);

    oneway void endAudioSession(String requestId);

    oneway void cancel(String requestId);

    String runDiagnostic(String probeType, in Bundle args);

    void unloadResident(String kind);

    void unloadActiveModel();

    void trimMemory(int level);

    int getWorkerPid();
}
