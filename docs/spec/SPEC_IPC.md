# Specification: 4-Lane High-Throughput IPC Transport (`IPC`)

## 1. Architectural Strategy: The 1 MB Binder Ceiling
The standard Android Binder transaction buffer is shared across all active IPC transactions within an entire process and is hard-capped at 1 MB. Transmitting high-frequency token streams, multi-megabyte prompts, raw 4K camera frames, or continuous 16 kHz PCM audio inside standard AIDL `Bundle` or `Parcelable` envelopes inevitably triggers `android.os.TransactionTooLargeException`.

BindX decouples the control plane from high-bandwidth data planes using a dedicated 4-lane transport architecture:

```mermaid
flowchart TD
    subgraph SpokeApp["Spoke Application (SDK Client)"]
        SpokeCtrl["Control Client"]
        SpokeText["Pipe Token Reader"]
        SpokeVision["Camera / Gallery Bitmap"]
        SpokeAudio["Microphone Audio Streamer"]
    end

    subgraph Daemon["Daemon Process (org.bindx.runtime)"]
        Service["BindXService (AIDL)"]
        StreamBroker["Pipe / Ashmem Broker"]
        AudioBroker["Audio Stream Relay"]
    end

    subgraph Worker[":inference_worker Process"]
        WorkerEngine["Native Engines"]
    end

    SpokeCtrl <-->|"Lane 1: Synchronous AIDL (<1 KB, <5ms)"| Service
    Service -.->|"Broker write FD / ashmem"| WorkerEngine
    WorkerEngine ==>|"Lane 2: POSIX Pipe (Framed Tokens, Unlimited)"| SpokeText
    SpokeVision ==>|"Lane 3: Ashmem SharedMemory (Zero-Copy direct mmap)"| WorkerEngine
    SpokeAudio ==>|"Lane 4: Binder 16 kHz PCM Chunks (IAudioStreamCallback)"| AudioBroker
    AudioBroker ==>|"Lane 4: IPC Forwarding"| WorkerEngine
```

> **Diagram Alt-Text:**  
> A 4-tier transport architecture bypassing Android's 1 MB Binder transaction buffer. Lane 1 handles lightweight synchronous control commands (<1 KB, <5ms). Lane 2 uses POSIX file descriptor pipes for streaming text generation without size limits. Lane 3 maps large vision frames directly into shared memory with read-only protection. Lane 4 streams chunked 16 kHz PCM audio for live speech recognition.

### Lane Allocation Matrix
| Lane | Transport Mechanism | Direction | Payload Budget | Primary Use Case |
| :--- | :--- | :--- | :--- | :--- |
| **Lane 1** | Synchronous AIDL | Bidirectional | $<1\text{ KB}$ ($<5\text{ms}$) | Lifecycle, manifests, state queries, param bag acks. |
| **Lane 2** | POSIX Pipe (`createPipe()`) | Bidirectional | Streaming / Unlimited | Prompt ingestion ($\ge 800\text{ KB}$), token generation. |
| **Lane 3** | `android.os.SharedMemory` | Spoke $\rightarrow$ Worker | Direct buffer ($\le 316.4\text{ MB}$) | Zero-copy RGBA bitmap frames for vision towers. |
| **Lane 4** | Chunked AIDL (`AudioChunk`) | Spoke $\rightarrow$ Worker | 500ms sliding PCM | Real-time streaming STT acoustic feature ingestion. |

---

## 2. Lane 1: Synchronous Control Lane (`IPC-01`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01)

### 2.1 AIDL Primitives & Latency Contract (`IPC-01.1`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01-1)
*   **Interface Definition:** Defined in `:core-aidl` (`IBindXService.aidl`) and consumed via `:hub-client-sdk` (`BindXClient`).
*   **Performance Budget:** Latency must remain $<5\text{ms}$ with payloads $<1\text{ KB}$.
*   **Core Responsibilities:**
    *   Capability inspection (`getSystemCapabilityManifest()`).
    *   Model discovery (`getAvailableModelsJson()`).
    *   Explicit cancellation (`cancelInference(String requestId)`).
    *   Connection health checks and authentication handshakes.

### 2.2 Parameter Bags & Asked ≠ Provided Negotiation (`IPC-01.1.1`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01-1-1)
*   **Envelope Decoupling:** `InferenceRequest` is a thin envelope carrying nested parcelable bags: `TextGenerationParams` and `ImageGenerationParams` (see [`SPEC_IMAGE.md`](SPEC_IMAGE.md)#25-sdk--aidl-diffusion-parameter-exposure-eng-0523-ipc-0111 / `ENG-05.2.3` for image bag fields and dial semantics).
*   **Resolution Precedence:** Unified hierarchical cascading config resolves as $\text{Resolved} = \text{Merge}(\text{Engine Default}, \text{Model Default}, \text{App Request}, \text{User Hub Override})$ uniformly across generation dials and system instructions (`AST-06.1`). A checked **Important!** lock in Hub Model Tuning gives Hub immutable final-say for that parameter or prompt preamble. (The User layer is specified but not wired yet; shipping resolvers implement App → Hub + Important!).
*   *Architectural Divergence & Burn-Down:* [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-ast-01) Active implementation divergence (legacy asymmetric prompt precedence vs. generation dials) is tracked in [`SPEC_GAP.md#gap-ast-01`](SPEC_GAP.md#gap-ast-01).
*   **Shield Acknowledgment (`onParamsAcknowledged`):**  
    When execution dials deviate from what the application requested, the daemon invokes:
    ```aidl
    void onParamsAcknowledged(in InferenceAck ack);
    ```
    (SDK: `InferenceEvent.ParamsAcknowledged`).  
    `InferenceAck.reasons` contains a comma-separated list of reason codes:
    *   `CLAMPED`: Parameter was accepted but bounded to safe limits (e.g., steps $150 \rightarrow 100$).
    *   `IMPORTANT_OVERRIDE`: Dial was overridden by Hub Model Tuning's Important! lock.
    *   `MODEL_SUBSTITUTION`: Requested model ID or tier was unavailable; surrogate assigned.
    *   `HUB_FINAL_SAY`: Overridden by platform safety or resource governance.
    *   `RESOURCE_CONSTRAINT`: Context or scratch buffers scaled down to prevent OOM (`ENG-07.5.1`).
*   **Developer Shielding:** The callback is primarily a **shield for app developers** so they can explain performance or quality when Hub/engine overrode a request their app cannot control. Surfacing a notice to the *end user* is **case-by-case**—not required on every ack.
*   `allowCloudFallback` stays a placeholder.

### 2.3 Lifecycle State Phase Stream (`IPC-01.2`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01-2)
The oneway `IInferenceCallback` surfaces execution phase milestones to update Spoke UI status without crossing Binder during generation (request-scoped phase callback, not a standing listener; `IPC-01.6` stays Future):
```aidl
void onStatusUpdate(int statusCode, String detailMessage, long elapsedMillis);
```

#### Status Code Registry
| Code | Constant | Meaning | Terminal? |
| :---: | :--- | :--- | :---: |
| `0` | `STATUS_IDLE` | Request finished; emitted directly before Lane 2 trailer (`0x03` / `0x04`). | Yes |
| `1` | `STATUS_LOADING_WEIGHTS` | Loading model weights or executing cross-modality swap. | No |
| `2` | `STATUS_COMPILING_SHADERS` | Cold `.litertlm` / `.tflite` GPU load; program cache is compiling (acceleration is not `CPU_ONLY`, and GPU program cache is absent: `LiteRtModelCache.hasProgramCache`; file name contains `mldrift_program_cache`, not aggregate cache bytes). | No |
| `3` | `STATUS_WARMING_UP` | Prompt ingestion, KV prefill, or latent allocation. | No |
| `4` | `STATUS_GENERATING` | First token produced; outbound pipe actively streaming. | No |

*   **Detail Message Envelope Format:** Formatted as a strict key-value string with percent-encoded values:
    ```
    v=1;modality=<MODALITY>;modelId=<ID>;swapFrom=<FROM_ID>;swapTo=<TO_ID>
    ```
    All keys are mandatory and strictly ordered. When no cross-model swap occurs (the same modality, or only one swap side), `swapFrom` and `swapTo` remain empty. `elapsedMillis` is milliseconds since the request started.
*   **Invariants & Non-AIDL States:**
    *   Each status code is dispatched at most once per turn.
    *   Regressive phase transitions (e.g., code 3 after 4) are dropped; a later explicit code 4 is a no-op, and a later lower code does not downgrade the client.
    *   Chrome `SWAPPING` and `UNLOADING` are client-side / in-process, not AIDL codes. Idle unload and a tuning reload with no request stay on the in-process bus.

### 2.4 Lifecycle-Gated Reconnection Discipline (`IPC-01.3`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01-3)
Active model memory mappings contribute heavily to daemon Proportional Set Size (PSS). When the user switches to memory-intensive foreground apps (e.g. 4K camera capture) or OEM battery killers freeze background processes (Samsung One UI, Xiaomi HyperOS), `lmkd` terminates the daemon process. The client SDK (`BindXClient`) enforces strict lifecycle discipline:
*   **Background Death (`onStop`):** If the Spoke app enters the background (`onStop`), the SDK must never trigger automatic re-binding, reconnect loops, or exponential backoff. The daemon remains unmolested to allow foreground apps (e.g., Camera) full access to system RAM.
*   **Fail-Fast Active Streams:** If `DeadObjectException` or abrupt pipe `EOF` occurs during active streaming, the SDK terminates the Flow immediately with a typed `BindXException(ERROR_SERVICE_TERMINATED)` (error 509), closes pipe file descriptors, and marks connection `DISCONNECTED`. The Spoke UI surfaces an interrupted turn card with a manual "Retry" action rather than hanging or retrying in a loop.
*   **Worker Crash Isolation (`ENG-15.4`):** If `:inference_worker` dies while the daemon lives, the active turn fails with `WorkerCrashedException` (`ERROR_WORKER_CRASHED`, 510), but the SDK keeps the bound daemon stub and leaves the connection `CONNECTED`.
*   **Lazy Foreground Recovery:** Service binding occurs strictly on-demand when the Spoke returns to `onResume` and a user action requests inference.

### 2.5 Termination Auditing & System Guidance (`IPC-01.4`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01-4)
When an active inference session is interrupted by background process termination, the daemon sentinel and client SDK persist a termination record in the local audit log:
*   **OEM Battery Freeze Guidance:** If an active stream is terminated due to OS aggressive battery restrictions, the client surfaces an actionable intent linking to `android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` directing the user to exempt BindX from OS-level power saving restrictions.
*   **Critical RAM Notification (ID 1001):** When a batch job under a Foreground Service (`bindx:inference_wakelock` / `ELEVATE_FOREGROUND`) is terminated by `lmkd` under critical system RAM starvation, the service remains terminated and Notification 1001 updates to: *"Batch inference paused due to low memory. Keep app open or close other apps to reduce RAM usage."*

### 2.6 Dynamic Context Discovery & Multicast
*   **Tuned Context Window Model Discovery (`IPC-01.5`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01-5)  
    Query-time model discovery via `IBindXService.getAvailableModelsJson(modality)` (SDK: `BindXClient.getAvailableModelsJson` / `getAvailableModels`) injects the Hub-tuned context size (`ModelTuningPrefs.resolveNCtx(..., catalogCtx)`) into each model JSON payload, so Spoke Chat's gauge/default dynamically matches Hub settings without daemon restart. Spoke `HubConnectionCoordinator.onResume` re-pulls when still bound (returning from Hub to Spoke with the process alive meets "switch back without kill"; reconnect is not required while the Binder connection remains). Phone-verified (Lev 2026-09-28): tune `n_ctx` in Hub, switch to Spoke, gauge updates.
*   **Quiet Binder Model-List Multicast (`IPC-01.6`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ipc-01-6)  
    Hub notifies bound clients of catalog/tuning changes via `IBindXClientListener` and `RemoteCallbackList` without waking background processes or broadcasting `Intent`s. Promote only if query-time + resume pull proves insufficient.

### 2.7 FIFO Multi-Client Request Dispatcher & Foreground Preemption (`IPC-01.7`) [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ipc-01-7)
To prevent native runtime context collisions and KV cache corruption across concurrent Spoke callers (e.g. Spoke Chat + Smart Notes):
*   **Centralized FIFO Queue:** All incoming calls to `streamInference()` and auxiliary execution pathways pass through a daemon-level `InferenceDispatcher`. Only one turn occupies the active native engine execution context at any time.
*   **Importance-Gated Priority:** The dispatcher queries calling application importance via `ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND`. Foreground applications take priority over background workers.
*   **Clean Preemption (`ERROR_PREEMPTED`):** When an active background turn is running and a foreground app initiates an interactive turn, the dispatcher cleanly preempts the background turn by delivering `IInferenceCallback.onError(BindXError.ERROR_PREEMPTED, "Turn preempted by foreground caller")` (error code 511), terminating its coroutine, resetting native state, and immediately scheduling the foreground caller without blocking Binder threads.
*   *Architectural Divergence & Burn-Down:* [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-ipc-03) Active implementation divergence (unsynchronized coroutine launches vs. importance-gated FIFO Request Dispatcher) is tracked in [`SPEC_GAP.md#gap-ipc-03`](SPEC_GAP.md#gap-ipc-03).

### 2.8 Authoritative UID & Package Session Namespacing (`IPC-01.8`) [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ipc-01-8)
To prevent cross-app session hijacking, uncoordinated namespace collisions, and shared one-shot audit sinkholes:
*   **Authoritative Composite Session Key:** The daemon mints a canonical session key at the Binder boundary:
    $$\text{CanonicalSessionId} = \text{CallingUid} + \text{":"} + \text{CallingPackage} + \text{":"} + (\text{ClientSessionId.takeIf { isNotBlank } } \text{ or } \text{"ephemeral-" + UUID})$$
*   **Unforgeable Identity Enforcement:** `callingUid` is resolved authoritatively from `Binder.getCallingUid()` and package identity is verified via `AppAuthenticator.authenticateCaller(callingUid)`. A client application cannot forge or spoof another application's prefix.
*   **Elimination of the Empty Sinkhole:** Requests submitted without a `sessionId` (or null/blank) are automatically minted a unique ephemeral key (`ephemeral-${UUID.randomUUID()}`) scoped strictly to that calling UID and package, preventing multiple apps or one-shot turns from pooling into a common empty string (`""`) audit record.
*   *Architectural Divergence & Burn-Down:* [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-ipc-05) Active implementation divergence (un-namespaced raw client session IDs and shared empty sinkhole) is tracked in [`SPEC_GAP.md#gap-ipc-05`](SPEC_GAP.md#gap-ipc-05).

---

## 3. Lane 2: Text Streaming Lane (`IPC-02`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-02)

### 3.1 POSIX Inbound Prompt Pipe (`IPC-02.1`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-02-1)
Prompts $\ge 800\text{ KB}$ are offloaded from Binder parcels to POSIX pipes via `InferenceRequest.promptPipe` (`ParcelFileDescriptor.createPipe()`), clearing the parcel `prompt`. A system prompt over the same threshold is placed in that frame too; a smaller one stays in the parcel. Prompts $< 800\text{ KB}$ (e.g. 250 KB) stay in the parcel.

```
┌───────────────────┬───────────────────┬───────────────────┬───────────────────┐
│  User Len (4B BE) │ User Prompt Bytes │  Sys Len (4B BE)  │ Sys Prompt Bytes  │
└───────────────────┴───────────────────┴───────────────────┴───────────────────┘
```
*   **User Len:** 32-bit big-endian unsigned integer indicating user prompt byte length.
*   **User Prompt Bytes:** Raw UTF-8 encoded user prompt text.
*   **Sys Len:** 32-bit big-endian unsigned integer indicating system prompt length (or `0x00000000`).
*   **Sys Prompt Bytes:** Raw UTF-8 encoded system instructions (if present).

#### Validation & Invariants
*   A truncated frame, payload $>10\text{ MB}$, or read timeout $>15\text{s}$ fails immediately with `ERROR_INVALID_PROMPT` on the inference callback and writes no empty audit record.
*   `applyChatTemplate = true` (default `true`) directs the native engine (`bindx_llama`) to wrap the prompt with canonical tokenizer boundaries (embedded template or architectural fallback); `false` passes raw prompt text directly for infilling.

### 3.2 Adaptive Micro-Batching Engine (`IPC-02.2`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-02-2)
To maximize throughput without causing UI stutter, generated `TEXT_LLM` tokens pass through `AdaptiveTokenMicroBatcher`:
*   **Quiet Gap Flush:** A token arriving $\ge 25\text{ms}$ after the prior flush is dispatched immediately as a lone token.
*   **Burst Aggregation:** Tokens arriving within the $25\text{ms}$ window accumulate and flush when:
    *   The $25\text{ms}$ window expires.
    *   The buffer accumulates $4$ tokens.
    *   A sentence delimiter is encountered (`\n`, `.`, `!`, `?`, ```` ` ````, `:`, `;`, and CJK punctuation marks).

### 3.3 Outbound Token Streaming Pipe Protocol (`IPC-02.3`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-02-3)
Clean-sheet decoupling of the data plane from the Binder control plane. `IBindXService.streamInference()` returns a read-end `ParcelFileDescriptor` for outbound token generation, and `onToken()` is stripped from `IInferenceCallback`. Outbound tokens stream over the POSIX pipe as **pure, unframed payload bytes**:

*   **Pure Data Payload:** The pipe carries solely generated UTF-8 text bytes (or binary preview bytes for image modalities). No in-band tag headers (`0x01`–`0x04`) or trailers are multiplexed into the byte stream.
*   **Standard POSIX EOF:** Stream completion is indicated by standard POSIX EOF (`read()` returns `0`) when the write end of the descriptor closes.
*   **Out-of-Band RPC Termination:** Terminal execution metrics (`promptTokens`, `completionTokens`, `durationMs`, `finishReason`) and error states are dispatched exclusively via Lane 1 AIDL:
    *   `IInferenceCallback.onComplete(InferenceStats stats)` delivers final token counts and timing.
    *   `IInferenceCallback.onError(int code, String message)` delivers failure conditions.
*   **Unambiguous Crash Detection:** If the pipe reaches EOF without a corresponding `onComplete()` callback, the client unambiguously classifies it as a crash or transport fault (`ERROR_WORKER_CRASHED`, 510).
*   **Kernel Backpressure & 5-Second Write Timeout:** Enforced directly by the ~64 KB Linux pipe buffer. To prevent infinite worker hangs on stalled client UIs, descriptor writes enforce non-blocking polling (`poll()` with `POLLOUT`) with a strict 5-second timeout. If a client stalls beyond 5s, the turn cleanly aborts with `ERROR_TIMEOUT` and engine context is reclaimed.
*   **Native SIGPIPE Immunity:** Native worker execution runtimes explicitly invoke `signal(SIGPIPE, SIG_IGN)`. Severed pipes (e.g. client crashed or swiped away) return `-1` with `EPIPE`, enabling clean error delivery and orphaned turn reclamation without triggering process termination (exit code 141).
*   *Architectural Divergence & Burn-Down:* [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-ipc-04) Active implementation divergence (blocking `write()` susceptible to 64 KB deadlock and unhandled `SIGPIPE` killing worker) is tracked in [`SPEC_GAP.md#gap-ipc-04`](SPEC_GAP.md#gap-ipc-04).

### 3.4 Verification & Stress Validation
*   `IpcPipeStressTest` round-trips a 2 MB payload on the JVM.
*   Emulator `TC-IPC-002` passed: a 2 MB roundtrip and a 1.1 MB `streamInference` with no `TransactionTooLargeException`. A 250 KB prompt stays in the parcel.
*   Automated verification in `scripts/test_sprint5_ipc.ps1` validated:
    *   `TC-S5-01`: Normal pipe streaming.
    *   `TC-S5-02`: Truncation detection 508.
    *   `TC-S5-03`: Token count mismatch detection.
    *   `TC-S5-04`: Mid-turn daemon death handling 509.
    *   `TC-S5-05`: Clean background termination.
    *   `TC-S5-06`: Low memory notification 1001.

---

## 4. Lane 3: Vision Frame Lane (`IPC-03`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-03)

### 4.1 SharedMemory Zero-Copy Abstraction (`IPC-03.1`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-03-1)
`FrameMemoryHelper` encapsulates `android.os.SharedMemory` allocation to stream high-resolution bitmaps to the worker without heap duplication (requires Android API 27+):
*   **Allocation:** Allocated via `SharedMemory.create("bindx_frame", sizeBytes)`. Current single-frame helper cap is $3840 \times 2160$ pixels.
*   **Protection Boundary:** The client calls `setProtect(PROT_READ)` before passing the descriptor over AIDL.
*   **Direct Tensor Ingestion (`ENG-15.2`, `ENG-12.3`):** `:inference_worker` maps the descriptor via `mapReadOnly()`, returning a direct `ByteBuffer`. The pixels are read directly into native vision tensors (`libmtmd`) without being copied to the Java heap and without being mapped in the daemon.

### 4.2 Omnimodal Frame Ingestion in InferenceRequest (`IPC-03.2`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-03-2)
`InferenceRequest.frameMemory` carries the shared memory descriptor alongside the text prompt. The daemon forwards it to `:inference_worker`, which maps it read-only and holds the direct buffer until the inference job completes (`ENG-15.2`). A vision-language model evaluates the visual features alongside the prompt. (Verified on emulator-5554 with 4K `PROT_READ` ashmem; visual answer device verification open).

### 4.3 Frame Binary Wire Layout (`BXF1` / `BXF2`) (`IPC-03.1`, `IPC-03.3`)
Frames are serialized into shared memory using a 20-byte binary header followed by tightly packed raw `RGBA_8888` pixel bytes:

#### Single Frame Header Layout (`BXF1`) (`IPC-03.1`, `IPC-03.2`)
```
 0                   1                   2                   3
 0 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9 0 1
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|                      Magic: "BXF1" (0x42584631)               |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|                       Width in Pixels (4B BE)                 |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|                      Height in Pixels (4B BE)                 |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|                       Row Stride Bytes (4B BE)                |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|                     Pixel Format (4B BE: 1=RGBA)              |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|                      Raw RGBA Pixel Data ...                  |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
```

#### Ordered Multi-Frame Batch Layout (`BXF2`) (`IPC-03.3`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-03-3)
*   **Magic Header:** `0x42584632` (`BXF2`, 4-byte big-endian), followed by `[4B Frame Count]`, followed by sequential, contiguous `BXF1` frame payloads.
*   **Dynamic Buffer Sizing & Visual Patch Ceiling:** To eliminate unified memory bus saturation and excessive mobile RAM consumption, the Spoke client downsamples image attachments to match the active model's native visual patch ceiling (max 1024px on the long edge, preserving aspect ratio) prior to buffer allocation. A $1024 \times 1024$ uncompressed RGBA frame requires ~4.19 MB (vs ~33.18 MB for 4K), capping a full 10-frame batch allocation to $\le 42\text{ MB}$ (an 87% memory reduction). The `SharedMemory` region is allocated dynamically for the exact aggregate frame size, replacing static 331.7 MB fixed allocations.
*   **Compressed Byte Stream Transport (`BXF3` / Direct Descriptors):** For high-resolution or multi-frame inputs, Lane 3 supports passing compressed image bytes (JPEG/WebP) via a read-only POSIX pipe, compressed ashmem (`BXF3`), or `ParcelFileDescriptor`. Compressed transport reduces payload sizes to ~1.5–2 MB per frame (slashing memory bandwidth by $>90\%$), allowing the native worker vision pipeline (`libmtmd`, `stb_image`) to decode directly into model tensor dimensions ($224 \times 224$ / $384 \times 384$) without intermediate high-resolution heap bitmap allocations.
*   **Multi-Turn Overflow (`ENG-15.6`):** Frames exceeding the 10-frame batch capacity are queued and dispatched in order across subsequent multi-turn requests of the same conversation.

---

## 5. Lane 4: Audio Chunk Lane (`IPC-04`) [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ipc-04)

### 5.1 Sliding PCM Streaming Protocol (`IPC-04.1`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-04-1)
*   **Audio Format:** 16 kHz, 16-bit linear mono PCM.
*   **SharedMemory (Ashmem) Circular Audio Ring Buffer:**
    *   To eliminate double-hop Binder IPC context switches and scheduling jitter, audio is streamed through a circular `android.os.SharedMemory` ring buffer (~64 KB, capacity for ~2 seconds of 16 kHz 16-bit linear PCM).
    *   The ring buffer is created by the daemon and shared with the calling Spoke app (read/write) and `:inference_worker` (read-only).
    *   **Low-Jitter Index Pings:** The client writes PCM frames directly into the shared ring buffer and dispatches lightweight atomic head/tail index updates (<1 KB synchronous AIDL) to the daemon.
    *   **Strict Custody & Audit Oversight:** The daemon maintains full custody of the stream, evaluating VAD, persisting voice retention WAV files (`stt_audio/session_*.wav` when enabled), and signaling `:inference_worker` to ingest frames.
    *   **Worker Execution (`ENG-15.7`, `ENG-03`):** The resident `SherpaSttEngine` in `:inference_worker` consumes PCM frames directly from the mapped buffer, emitting partial transcripts back through the daemon (see [`SPEC_STT.md`](SPEC_STT.md)).
*   **Control Handshake:**
    *   `startAudioSession(String sessionId)` initializes the shared ring buffer.
    *   `endAudioSession(String sessionId)` triggers trailing acoustic endpointing.
    *   `oneway cancel()` aborts active recognition immediately.

### 5.2 Edge VAD Silence Gating (`IPC-04.2`) [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ipc-04-2)
*   **Silero VAD Integration:** Client SDK executes a lightweight (<2 MB) Silero VAD classifier on post-AEC audio prior to IPC dispatch.
*   **Bandwidth Optimization:** Mic audio below the speech probability threshold is dropped client-side, reducing Binder IPC traffic and daemon CPU wakeups by $>60\%$ during user pauses.
*   **VoIP Acoustic Coupling (`SPOKE-04`):** The stream receives reference-canceled PCM from `VoipSessionManager` under `MODE_IN_COMMUNICATION` to prevent speaker loopback during duplex interaction (`SPOKE-04`), achieving low partial latency (<250ms) for interactive voice dialogue.
