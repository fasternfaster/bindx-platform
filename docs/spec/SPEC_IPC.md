# Specification: 4-Lane High-Throughput IPC Transport (`IPC`)

## 1. The Binder 1MB Ceiling & 4-Lane Strategy
The standard Android Binder transaction buffer is shared across all ongoing IPC transactions within a process and is hard-capped at 1 MB. Transmitting high-frequency LLM tokens, 4K camera frames, multi-megabyte documents, or continuous PCM audio streams directly inside standard AIDL `Bundle` or `Parcel` payloads inevitably triggers `android.os.TransactionTooLargeException`.

BindX enforces a strict 4-lane transport architecture, separating control signals from streaming data:

```
┌────────────────────────────────────────────────────────────────────────┐
│                        Lane 1: Control Lane                            │
│           Standard Synchronous AIDL (< 1 KB payloads, < 5ms)           │
├────────────────────────────────────────────────────────────────────────┤
│                     Lane 2: Text Streaming Lane                        │
│      POSIX Pipes (ParcelFileDescriptor.createPipe()) - Unlimited Tokens│
├────────────────────────────────────────────────────────────────────────┤
│                     Lane 3: Vision Frame Lane                          │
│        SharedMemory (ashmem) Zero-Copy Bitmaps (PROT_READ)             │
├────────────────────────────────────────────────────────────────────────┤
│                     Lane 4: Audio Chunk Lane                           │
│      16 kHz 16-bit Mono PCM Sliding Buffers (IAudioStreamCallback)     │
└────────────────────────────────────────────────────────────────────────┘
```

> **Diagram Alt-Text:**  
> A 4-tier transport architecture bypassing Android's 1 MB Binder transaction buffer. Lane 1 handles lightweight control commands (<1 KB). Lane 2 uses POSIX file descriptor pipes for streaming text generation. Lane 3 maps large vision frames directly into shared memory with read-only protection. Lane 4 streams chunked 16 kHz PCM audio for live speech recognition.

---

## 2. Lane 1: Control Lane (`IPC-01`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01)
*   **Synchronous AIDL Primitives (`IPC-01.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01-1) Client connection lifecycle, capability queries (`getSystemCapabilityManifest`), model metadata queries, cancellation signals, and error status handshakes. Defined in `:core-aidl` and consumed via `:hub-client-sdk`. Payload constraint < 1 KB; execution latency < 5ms.
*   **Inference Parameter Bags & Asked≠Provided Ack (`IPC-01.1.1` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01-1-1) / `ENG-05.2.3`):** Control-lane `InferenceRequest` is a thin envelope. Modality knobs ride in nested parcelables `TextGenerationParams` and `ImageGenerationParams` (see [`SPEC_ENG.md`](SPEC_ENG.md) §6 / `ENG-05.2.3` for bag fields and dial semantics).
    *   **Precedence:** Resolved dials follow **User → App → Hub**. Per-dial **Important!** in Hub Manager Model Tuning is Hub final-say for that dial. The User layer is specified but not wired yet; shipping resolvers implement App → Hub + Important!.
    *   **Asked ≠ provided:** When the value the app asked for is not what Hub provides, Hub emits `IInferenceCallback.onParamsAcknowledged(in InferenceAck ack)` (SDK: `InferenceEvent.ParamsAcknowledged`). Reason codes and examples live in SPEC_ENG `ENG-05.2.3`: `CLAMPED`, `IMPORTANT_OVERRIDE`, `MODEL_SUBSTITUTION`, `HUB_FINAL_SAY` (Future: `RESOURCE_CONSTRAINT` — `ENG-07.5.1`).
    *   **Who the ack protects:** The callback is primarily a **shield for app developers** so they can explain performance or quality when Hub/engine overrode a request their app cannot control. Surfacing a notice to the *end user* is **case-by-case**—not required on every ack.
    *   `allowCloudFallback` stays a placeholder.

*   **Lifecycle State Notifications (`IPC-01.2`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01-2) Extends the oneway `IInferenceCallback` with a request-scoped phase callback (not a standing listener; `IPC-01.6` [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ipc-01-6) stays Future):
    ```aidl
    void onStatusUpdate(int statusCode, String detailMessage, long elapsedMillis);
    ```
    *Status codes:*
    *   `STATUS_IDLE` (0): Request finished. Sent before the Lane 2 terminal trailer (`0x03` / `0x04`).
    *   `STATUS_LOADING_WEIGHTS` (1): Loading weights. A cross-modality swap uses this same code.
    *   `STATUS_COMPILING_SHADERS` (2): Cold `.litertlm` / `.tflite` load, acceleration is not `CPU_ONLY`, and the GPU program cache is absent (`LiteRtModelCache.hasProgramCache`; file name contains `mldrift_program_cache`, not aggregate cache bytes).
    *   `STATUS_WARMING_UP` (3): Prompt ingestion and prefill.
    *   `STATUS_GENERATING` (4): First output. A later explicit code 4 is a no-op, and a later lower code does not downgrade the client.
    *   `detailMessage` is `v=1;modality=;modelId=;swapFrom=;swapTo=` with UTF-8 percent-encoded values. Those keys are always present, in that order. The same modality, or only one swap side, leaves both swap fields empty. `elapsedMillis` is milliseconds since the request started. Each code is emitted at most once per request. Chrome `SWAPPING` and `UNLOADING` are not AIDL codes. Idle unload and a tuning reload with no request stay on the in-process bus.
*   **Lifecycle-Gated Lazy Reconnection & Clean Death (`IPC-01.3`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01-3) Active model memory mappings contribute heavily to daemon Proportional Set Size (PSS). When the user switches to memory-intensive foreground apps (e.g. 4K camera capture) or OEM battery killers freeze background processes (Samsung One UI, Xiaomi HyperOS), `lmkd` terminates the daemon process. The client SDK (`BindXClient`) enforces strict lifecycle discipline:
    *   *Clean Death in Background:* If the Spoke app is stopped or in the background (`onStop`), the SDK must NOT attempt automatic reconnection, exponential backoff, or service re-binding. The daemon remains terminated, preventing battery-draining "fork-kill-fork-kill" thrashing loops and allowing the foreground camera/app full access to system RAM.
    *   *Fail-Fast on Active Streams:* If `DeadObjectException` or abrupt pipe `EOF` occurs during active generation, the SDK fails the in-flight Flow immediately with a typed `BindXException(ERROR_SERVICE_TERMINATED)`, closes pipe file descriptors, and transitions connection state to `DISCONNECTED`. The Spoke UI surfaces an interrupted turn card with a manual "Retry" action rather than hanging or retrying in a loop. A death of `:inference_worker` fails that Flow with `WorkerCrashedException` (`ERROR_WORKER_CRASHED`, 510, `ENG-15.4`). The SDK keeps the bound daemon stub and leaves the connection `CONNECTED`.
    *   *Lazy Foreground Reconnection:* Re-binding to `org.bindx.runtime` occurs strictly on-demand when the Spoke app returns to the foreground (`onResume`) and the user explicitly triggers an inference turn.
*   **Background Termination Audit & Battery/RAM Optimization Guidance (`IPC-01.4`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01-4) When an active inference session is interrupted by background process termination, the daemon sentinel and client SDK persist a termination record in the local audit log:
    *   *OEM Battery Killing:* For interactive Spoke runs halted by backgrounding or OEM freezes, the client/manager surfaces an actionable intent (`android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`) directing the user to exempt BindX from OS-level power saving restrictions.
    *   *Critical LMK Under Foreground Service:* For long-running batch jobs executing under an active Foreground Service (`bindx:inference_wakelock` / `ELEVATE_FOREGROUND`), if `lmkd` terminates the process under critical system RAM starvation, the service remains terminated and the persistent system notification updates to: *"Batch inference paused due to low memory. Keep app open or close other apps to reduce RAM usage."*
*   **Tuned Context Window Model Discovery (`IPC-01.5`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01-5) Query-time model discovery via bindx-open `IBindXService.getAvailableModelsJson(modality)` (SDK: `BindXClient.getAvailableModelsJson` / `getAvailableModels`) emits Hub-tuned `contextWindow` from `ModelTuningPrefs.resolveNCtx(..., catalogCtx)` into each model JSON payload, so Spoke Chat's gauge/default matches Manager. Spoke `HubConnectionCoordinator.onResume` re-pulls when still bound — returning from Hub to Spoke with the process alive meets "switch back without kill"; reconnect is not required while the Binder connection remains. Phone-verified (Lev 2026-09-28): tune n_ctx in Hub, switch to Spoke, gauge updates. Live push to bound clients remains optional Future (`IPC-01.6` [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ipc-01-6)).
*   **Quiet Binder Model-List Multicast (`IPC-01.6`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ipc-01-6) Optional: Hub multicasts model-list / tuning changes to already-bound clients only via a Binder listener (`IBindXClientListener` + `RemoteCallbackList`) — no broadcast `Intent` wake of stopped processes. Promote only if query-time + resume pull proves insufficient.

---

## 3. Lane 2: Text Streaming Lane (`IPC-02`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-02)
*   **POSIX Pipe Abstraction (`IPC-02.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-02-1) `prompt()`, `streamEvents()`, and `recordSpokeAudit` put a prompt of at least 800 KB UTF-8 on `InferenceRequest.promptPipe` (`ParcelFileDescriptor.createPipe()`) and clear the parcel `prompt`. A system prompt over the same threshold is in that frame too; a smaller one stays in the parcel. The frame is a 4-byte big-endian prompt length, the prompt bytes, a 4-byte big-endian system length, and those bytes. The daemon reads it before inference. `InferenceRequest.applyChatTemplate` (default `true`) deterministically signals whether the daemon should apply chat/instruction boundaries (embedded template or architectural fallback) or preserve raw prompt text untouched. A truncated frame, a payload over 10 MB, or a read past 15 seconds fails the inference callback and does not store an empty audit row.
*   **Adaptive Micro-Batching (`IPC-02.2`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-02-2) TEXT_LLM `onToken` calls go through `AdaptiveTokenMicroBatcher`. A token that arrives at least 25 ms after the previous flush is sent alone. Tokens that arrive inside that window accumulate and flush when the window ends, or sooner at 4 tokens or a sentence boundary (newline, period, exclamation, question mark, backtick, colon, semicolon, and the CJK equivalents).
*   **Outbound Token Streaming Pipe & In-Band Protocol (`IPC-02.3`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-02-3) Clean-sheet decoupling of the data plane from the Binder control plane (no backwards compatibility shims needed during greenfield development). `IBindXService.streamInference` returns a read-end `ParcelFileDescriptor` for outbound token generation, and `onToken()` is stripped from `IInferenceCallback`. Outbound tokens stream over the pipe using framed multiplexing:
    `[4-byte big-endian length][1-byte tag][payload]`
    *   `0x01` (CHUNK): UTF-8 encoded text chunk from native generation.
    *   `0x02` (FLUSH): UI frame synchronization marker for smooth layout rendering.
    *   `0x03` (COMPLETE): Final in-band completion trailer containing big-endian `promptTokens` (4 bytes), `completionTokens` (4 bytes), `durationMs` (8 bytes), and UTF-8 `finishReason`.
    *   `0x04` (ERROR): In-band error record with `errorCode` (4 bytes) and UTF-8 `errorMessage`.
    *   **Worker write end (`ENG-15.2`):** The daemon creates the pipe, returns the read end to the client, and passes the write end to `:inference_worker`. The worker writes the frames. The daemon closes its write-end duplicate and does not copy token bytes.
    *   **Pipe Drain & Truncation Assertion:** The client SDK reader must read and accumulate all frames until receiving the `0x03` (COMPLETE) trailer, asserting that the accumulated completion token count strictly matches the trailer's `completionTokens`. If the pipe terminates with EOF before `0x03` or if token counts mismatch, the client immediately treats the generation as truncated (`ERROR_PIPE_TRUNCATED`) and fails loud rather than delivering an incomplete response. Native backpressure is enforced at the kernel pipe buffer (~64 KB), naturally pausing engine generation if the client UI thread stalls.
*   **Stress Verification:** `IpcPipeStressTest` round-trips a 2 MB framed payload on the JVM. Emulator `TC-IPC-002` passed: a 2 MB roundtrip and a 1.1 MB `streamInference` with no `TransactionTooLargeException`. A 250 KB prompt stays in the parcel. Automated verification in `scripts/test_sprint5_ipc.ps1` validated normal pipe streaming (`TC-S5-01`), truncation detection 508 (`TC-S5-02`), token count mismatch detection (`TC-S5-03`), mid-turn daemon death handling 509 (`TC-S5-04`), clean background termination (`TC-S5-05`), and low memory notification 1001 (`TC-S5-06`).

---

## 4. Lane 3: Vision Frame Lane (`IPC-03`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-03)
*   **Shared Memory Abstraction (`IPC-03.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-03-1) `FrameMemoryHelper` writes an RGBA_8888 frame into `SharedMemory.create("bindx_frame", sizeBytes)`, then `setProtect(PROT_READ)`. The header is 4-byte big-endian magic `BXF1`, width, height, stride, format `1`, then the pixels. The cap is 3840x2160. The daemon forwards `InferenceRequest.frameMemory` to `:inference_worker`, which calls `mapReadOnly` (`ENG-15.2`). That result is a direct `ByteBuffer`; the pixels are not copied onto the Java heap and are not mapped in the daemon. The lane requires API 27.
*   **Vision Payload Support for Omnimodal LLMs (`IPC-03.2`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-03-2) `InferenceRequest.frameMemory` carries that region beside the text prompt. The daemon forwards it to `:inference_worker`, which maps it read-only and keeps the direct buffer until the inference job ends (`ENG-15.2`). A text request reads that buffer into the resident `libmtmd` tensor (`ENG-12.3`). A visual answer has not been checked on a device.

---

## 5. Lane 4: Audio Chunk Lane (`IPC-04`) [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ipc-04)
*   **Streaming Protocol (`IPC-04.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-04-1) Defined via `AudioChunk` parcelable and `IAudioStreamCallback` interface in `:spec` and Kotlin coroutine/Flow wrappers (`streamAudio`, `streamAudioPcm`, `streamAudioEvents`) in `:sdk` (`bindx-open`). Implemented in `bindx-service` via `AudioStreamHandler` and `BindXService`, ingesting continuous 16 kHz 16-bit linear PCM chunks over Binder, buffering via non-blocking coroutine channels (`capacity = 128`), feeding resident `SherpaSttEngine` frame-by-frame, streaming real-time `onPartialToken` emissions, delivering `onFinalTranscript`, and persisting Room WAV audit hints (`stt_audio/session_*.wav`). Verified via `scripts/test_audio_stream.ps1`.
*   **Edge Gating (`IPC-04.2`):** [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ipc-04-2) Client-side Silero VAD filters mic silence before chunks enter the IPC lane, preventing inactive audio from consuming CPU, memory, or Binder channels. Active chunks are transmitted only when speech is detected.
*   **Architectural Coupling (`ENG-03`, `SPOKE-04`):** Lane 4 directly feeds the resident Sherpa-ONNX streaming STT engine (`ENG-03`), receiving clean post-AEC PCM from the paired VoIP pipeline (`SPOKE-04`) to support low-latency (<250ms partial latency) interactive voice dialogue without acoustic feedback loops.
