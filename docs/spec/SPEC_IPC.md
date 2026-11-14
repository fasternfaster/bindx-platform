# Specification: 4-Lane High-Throughput IPC Transport (`IPC`)

## Architectural Strategy: The 1 MB Binder Ceiling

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

## IPC-01 Lane 1: Synchronous Control Lane
###### req-ipc-01
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-IPC-001`](../TESTING.md#2-ipc-transport-test-cases-ipc)
**Notes:** Low-latency control plane (<5ms) handling manifests, lifecycle, and acks.
**Cites:** [cite: [2](../TRACE.md#cite-2)]
Lane 1 carries synchronous control calls over AIDL Binder (payloads under 1 KB, latency under 5 ms): lifecycle phase streaming, reconnection, termination auditing, model discovery and multi-client request dispatch.
**Summary:** Lane 1: Synchronous Control Lane (<1KB)

### IPC-01.1 AIDL Primitives & Latency Contract
###### req-ipc-01-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-IPC-001`](../TESTING.md#2-ipc-transport-test-cases-ipc)
**Notes:** Query system capabilities and model status under 5ms budget.
**Summary:** Synchronous AIDL Capability & Lifecycle Queries
*   **Interface Definition:** Defined in `:core-aidl` (`IBindXService.aidl`) and consumed via `:hub-client-sdk` (`BindXClient`).
*   **Performance Budget:** Latency must remain $<5\text{ms}$ with payloads $<1\text{ KB}$.
*   **Core Responsibilities:**
    *   Capability inspection (`getSystemCapabilityManifest()`).
    *   Model discovery (`getAvailableModelsJson()`).
    *   Explicit cancellation (`cancelInference(String requestId)`).
    *   Connection health checks and authentication handshakes.

#### IPC-01.1.1 Parameter Bags & Asked ≠ Provided Negotiation
###### req-ipc-01-1-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01-1-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-005`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-ast-01) [`GAP-AST-01`](SPEC_GAP.md#gap-ast-01) \|Nested parcelables; User->App->Hub precedence; onParamsAcknowledged shield. Phone verified (2026-09-28).
**Summary:** Inference Parameter Bags & Asked≠Provided Ack
*   **Envelope Decoupling:** `InferenceRequest` is a thin envelope carrying nested parcelable bags: `TextGenerationParams` and `ImageGenerationParams` (see [`SPEC_IMAGE.md`](SPEC_IMAGE.md)#25-sdk--aidl-diffusion-parameter-exposure-eng-0523-ipc-0111 / [`IMG-01.2.3`](SPEC_IMAGE.md#req-img-01-2-3) for image bag fields and dial semantics).
*   **Resolution Precedence:** Unified hierarchical cascading config resolves as $\text{Resolved} = \text{Merge}(\text{Engine Default}, \text{Model Default}, \text{App Request}, \text{User Hub Override})$ uniformly across generation dials and system instructions ([`AST-06.1`](SPEC_AST.md#req-ast-06-1)). A checked **Important!** lock in Hub Model Tuning gives Hub immutable final-say for that parameter or prompt preamble. (The User layer is specified but not wired yet; shipping resolvers implement App → Hub + Important!).
*   *Architectural Divergence & Burn-Down:* [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-ast-01) Active implementation divergence (legacy asymmetric prompt precedence vs. generation dials) is tracked in [`SPEC_GAP.md`](SPEC_GAP.md#gap-ast-01).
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
    *   `RESOURCE_CONSTRAINT`: Context or scratch buffers scaled down to prevent OOM ([`ENG-07.5.1`](SPEC_ENG.md#req-eng-07-5-1)).
*   **Developer Shielding:** The callback is primarily a **shield for app developers** so they can explain performance or quality when Hub/engine overrode a request their app cannot control. Surfacing a notice to the *end user* is **case-by-case**—not required on every ack.
*   `InferenceRequest.allowWebApi` defaults to `true` and is not yet read for routing; the enforced gate is the per-app `AuthorizedApp.allowWebApi` ([`SEC-04.7`](SPEC_SEC.md#req-sec-04-7)).

### IPC-01.2 Lifecycle State Phase Stream
###### req-ipc-01-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-IPC-001`](../TESTING.md#2-ipc-transport-test-cases-ipc)
**Notes:** Oneway callback emitting status codes 0-4 and percent-encoded detail string. Phone 2026-09-30. Code 5 heartbeat is `IPC-01.2.1`.
**Cites:** [cite: [2](../TRACE.md#cite-2)]
**Summary:** Lifecycle State Notifications (`onStatusUpdate`)
The oneway `IInferenceCallback` surfaces execution phase milestones to update Spoke UI status without crossing Binder during generation (request-scoped phase callback, not a standing listener; [`IPC-01.6`](#req-ipc-01-6) stays Future):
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
| `5` | `STATUS_WORKER_ALIVE` | Repeatable liveness heartbeat while the turn is non-terminal (`IPC-01.2.1`). | No |

*   **Detail Message Envelope Format:** Formatted as a strict key-value string with percent-encoded values:
    ```
    v=1;modality=<MODALITY>;modelId=<ID>;swapFrom=<FROM_ID>;swapTo=<TO_ID>
    ```
    All keys are mandatory and strictly ordered. When no cross-model swap occurs (the same modality, or only one swap side), `swapFrom` and `swapTo` remain empty. `elapsedMillis` is milliseconds since the request started.

#### IPC-01.2.1 Worker liveness heartbeat
###### req-ipc-01-2-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01-2-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-IPC-001`](../TESTING.md#2-ipc-transport-test-cases-ipc)
**Notes:** Code 5 repeats about every 10s during load, compile, prefill, thinking, and generate, including inside a long native call. Codes 0-4 stay once each. Does not change parking phase.
**Summary:** Worker liveness heartbeat (`STATUS_WORKER_ALIVE`)
*   **Worker liveness heartbeat ([`IPC-01.2.1`](#req-ipc-01-2-1)):** While a turn is non-terminal, the inference worker emits `STATUS_WORKER_ALIVE` (code `5`) about every 10s, including during native weight load, shader compile, prefill, thinking, and generate. The beat carries `elapsedMillis` since the request started and uses the same detail envelope. It is sent from a path that still runs when the engine thread is inside a long native call, so a live load is distinguishable from a hang. Spoke treats each beat as activity on its silence watchdog ([`SPOKE-01.8`](SPEC_SPOKE.md#req-spoke-01-8)). Code `5` does not change parking phase and must not demote `STATUS_GENERATING`.
*   **Resident modalities:** `IBindXService.getResidentModalities()` (SDK: `BindXClient.getResidentModalities()`) returns the modalities with an engine loaded in a live Hub worker: `TEXT_LLM`, `TEXT_TO_IMAGE`, `STT`, `TTS`. Empty when nothing is loaded. A caller that is not approved gets a `SecurityException`. Spoke's parking strip polls it every 2 s while on screen and when a Hub phase starts or ends.

##### Typed Diffusion Events ([`IMG-01.2.1`](SPEC_IMAGE.md#req-img-01-2-1))

TEXT_TO_IMAGE turns write nothing on Lane 2 (open, then POSIX EOF). Progress, previews, and the final image are typed oneway callbacks on the same `IInferenceCallback`:
```aidl
void onDiffusionProgress(in DiffusionProgress progress); // step (1-based), totalSteps, percent, elapsedMillis
void onDiffusionPreview(in DiffusionPreview preview);    // step, totalSteps, width, height, mimeType, byte[] bytes (JPEG, <= 256 KB)
void onImageGenerated(in GeneratedImage image);          // filePath, mimeType, width, height, byteSize, appliedParams, imageFd
```
*   **Ordering:** `onImageGenerated` fires once, after the last progress/preview and before `onComplete(stats)`. The worker → daemon hop (`IInferenceWorkerCallback`) uses the same three methods; oneway calls on one binder are serialized, so the order holds end to end.
*   **File Handoff:** `GeneratedImage.filePath` is the Hub-side path (audit/Inspector, same-UID readers). The daemon attaches `imageFd`, a read-only `ParcelFileDescriptor` of that file, for cross-app clients; the receiver must close it. `imageFd` is null on the internal worker hop.
*   **SDK Mapping:** `InferenceEvent.DiffusionStep`, `InferenceEvent.PreviewFrame`, `InferenceEvent.ImageReady`. The token-only `prompt()` Flow ignores them and closes `imageFd`.

*   **Invariants & Non-AIDL States:**
    *   Status codes `0`–`4` are dispatched at most once per turn. Code `5` may repeat.
    *   Regressive phase transitions (e.g., code 3 after 4) are dropped; a later explicit code 4 is a no-op, and a later lower code does not downgrade the client.
    *   Client parking may also promote to `STATUS_GENERATING` from the first Lane 2 token/partial when that stream races ahead of the Lane 1 code 4 callback (same rank as code 4; not an invent from Ready/mic/local playback).
    *   Chrome `SWAPPING` and `UNLOADING` are client-side / in-process, not AIDL codes. Idle unload and a tuning reload with no request stay on the in-process bus.

### IPC-01.3 Lifecycle-Gated Reconnection Discipline
###### req-ipc-01-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01-3) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-IPC-001`](../TESTING.md#2-ipc-transport-test-cases-ipc)
**Notes:** Background dead state preserved; on-demand foreground rebind; fail-fast error 509. Verified in TC-S5-04 and TC-S5-05.
**Summary:** Lifecycle-Gated Lazy Reconnection & Clean Death
Active model memory mappings contribute heavily to daemon Proportional Set Size (PSS). When the user switches to memory-intensive foreground apps (e.g. 4K camera capture) or OEM battery killers freeze background processes (Samsung One UI, Xiaomi HyperOS), `lmkd` terminates the daemon process. The client SDK (`BindXClient`) enforces strict lifecycle discipline:
*   **Background Death (`onStop`):** If the Spoke app enters the background (`onStop`), the SDK must never trigger automatic re-binding, reconnect loops, or exponential backoff. The daemon remains unmolested to allow foreground apps (e.g., Camera) full access to system RAM.
*   **Fail-Fast Active Streams:** If `DeadObjectException` or abrupt pipe `EOF` occurs during active streaming, the SDK terminates the Flow immediately with a typed `BindXException(ERROR_SERVICE_TERMINATED)` (error 509), closes pipe file descriptors, and marks connection `DISCONNECTED`. The Spoke UI surfaces an interrupted turn card with a manual "Retry" action rather than hanging or retrying in a loop.
*   **Permission revoke fail-stop ([`SEC-07`](SPEC_SEC.md#req-sec-07)):** OS runtime or BindX modality revoke mid-stream is handled inside the client SDK the same way—typed fail-fast, close pipes/sessions, leave Transcribing/Generating, and notify via the regular capability/permission callback. Apps do not reimplement revoke popups. See [`SPEC_SEC.md`](SPEC_SEC.md#req-sec-07).
*   **Worker Crash Isolation ([`RT-04.4`](SPEC_RUNTIME.md#req-rt-04-4)):** If `:inference_worker` dies while the daemon lives, the active turn fails with `WorkerCrashedException` (`ERROR_WORKER_CRASHED`, 510), but the SDK keeps the bound daemon stub and leaves the connection `CONNECTED`.
*   **Lazy Foreground Recovery:** Service binding occurs strictly on-demand when the Spoke returns to `onResume` and a user action requests inference.

### IPC-01.4 Termination Auditing & System Guidance
###### req-ipc-01-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01-4) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-IPC-001`](../TESTING.md#2-ipc-transport-test-cases-ipc)
**Notes:** Captures background termination. Notification 1001 is for a default turn under the RT-02 lease. A FINISH_IN_BACKGROUND turn uses the RT-01.4 status. Verified in TC-S5-06.
**Summary:** Background Termination Audit & Notification 1001
When an active inference session is interrupted by background process termination, the daemon sentinel and client SDK persist a termination record in the local audit log:
*   **OEM Battery Freeze Guidance:** If an active stream is terminated due to OS aggressive battery restrictions, the client surfaces an actionable intent linking to `android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` directing the user to exempt BindX from OS-level power saving restrictions.
*   **Critical RAM Notification (ID 1001):** When `lmkd` kills a default [`RT-01.4`](SPEC_RUNTIME.md#req-rt-01-4) turn (`STOP_WHEN_BACKGROUNDED`) that holds the [`RT-02`](SPEC_RUNTIME.md#req-rt-02) foreground lease, the service remains terminated and Notification 1001 updates to: *"Batch inference paused due to low memory. Keep app open or close other apps to reduce RAM usage."* A `FINISH_IN_BACKGROUND` turn is not under that lease. Its end is the [`RT-01.4`](SPEC_RUNTIME.md#req-rt-01-4) status, not this notification.

#### Dynamic Context Discovery & Multicast

### IPC-01.5 Tuned Context Window Model Discovery
###### req-ipc-01-5
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01-5) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-IPC-001`](../TESTING.md#2-ipc-transport-test-cases-ipc)
**Notes:** Emits Hub-tuned contextWindow dynamically in getAvailableModelsJson. Phone verified (2026-09-28).
*   **Tuned Context Window Model Discovery ([`IPC-01.5`](#req-ipc-01-5)):**  
    Query-time model discovery via `IBindXService.getAvailableModelsJson(modality)` (SDK: `BindXClient.getAvailableModelsJson` / `getAvailableModels`) injects the Hub-tuned context size (`ModelTuningPrefs.resolveNCtx(..., catalogCtx)`) into each model JSON payload, so Spoke Chat's gauge/default dynamically matches Hub settings without daemon restart. Spoke `HubConnectionCoordinator.onResume` re-pulls when still bound (returning from Hub to Spoke with the process alive meets "switch back without kill"; reconnect is not required while the Binder connection remains). Phone-verified (2026-09-28): tune `n_ctx` in Hub, switch to Spoke, gauge updates.

### IPC-01.6 Quiet Binder Model-List Multicast
###### req-ipc-01-6
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ipc-01-6) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-IPC-001`](../TESTING.md#2-ipc-transport-test-cases-ipc)
**Notes:** Optional Binder listener multicast to bound clients without waking background apps.
*   **Quiet Binder Model-List Multicast ([`IPC-01.6`](#req-ipc-01-6)):**  
    Hub notifies bound clients of catalog/tuning changes via `IBindXClientListener` and `RemoteCallbackList` without waking background processes or broadcasting `Intent`s. Promote only if query-time + resume pull proves insufficient.

### IPC-01.7 One Resident Weight Set, One Context Per Stream
###### req-ipc-01-7
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ipc-01-7) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-IPC-001`](../TESTING.md#2-ipc-transport-test-cases-ipc), [`TC-ENG-003`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-ipc-03) [`GAP-IPC-03`](SPEC_GAP.md#gap-ipc-03) \| Rewritten 2026-11-13 to describe the architecture the tree has: isolation comes from a context per stream, not from a dispatcher, not from a sequence id, and not from reading caller importance. State isolation across the three contexts is device-confirmed (SM8750, 2026-11-13): chat cache survives speech-out and live ASR. The open half is overlapping decode — one engine lock still spans them — and whether its wait costs anything is measured, not assumed. Debt: [`GAP-IPC-03`](SPEC_GAP.md#gap-ipc-03).

One weight set resident, several streams running against it. This requirement owns what may execute at the same time and what must not; scheduling policy and token-slice yielding belong to [`RT-01`](SPEC_RUNTIME.md#req-rt-01), and the recognizer's own context rules are stated in [`STT-05.1`](SPEC_STT.md#req-stt-05-1).

*   **Isolation is by context, never by sequence id.** A stream runs on its own `llama_context` created from the resident `llama_model`. A dedicated sequence id inside another stream's context is not isolation: one shared key-value pool, cleared by a new prompt and by every media turn, position bookkeeping that assumes it owns the only sequence, and on a hybrid model the recurrent state lives there too. Implemented: the chat context (`llama_engine_load.inc:248`), the speech-out context, cleared per sentence (`llama_speech_out.inc:471`), and the live recognition context, sized to one restart window and kept between sessions (`llama_live_asr.inc:78`). **Weights are shared, key-value state is not**, and only finished text crosses between streams — no key-value state is ever spliced. Confirmed on an SM8750 (2026-11-13): speech generates beside a text reply on the same resident weights without deleting the chat cache, and a live recognition session runs while the chat cache is retained. What is not yet true is *overlapping decode*: `g_active_mutex` spans all three contexts, so streams trade the engine and the state preservation is real while the concurrency is not.
*   **A stream is a role, not a caller.** Two Spoke apps asking for text are **one** stream: they queue on the chat context, which holds a single sequence slot, and that queue is what keeps two generations off each other's key-value state. Parallelism is between roles — recognizing while generating while speaking — never two generations on one chat context, and never two recognizers on one live session.
*   **Parallel execution where the pack hears and speaks.** For a pack whose own bytes declare speech-in and speech-out — LFM3-Audio, LFM3-Omni ([`STT-05.2`](SPEC_STT.md#req-stt-05-2)) — recognition and generation run **at the same time** against the one resident weight set: a 0.96 s recognition window does not wait for a text decode, and a spoken sentence does not wait for either. Because the contexts are already separate, the requirement left is that the engine lock follows the context. Only genuinely shared state serializes globally: loading and unloading the weights, the residency decision, the MTP draft context, and the RAM admission ledger.
*   **Contention is admitted, not queued.** Two decodes on one SoC compete for cores and for the same RAM, so a second context is a memory commitment, not a free parallelism. Each stream states its key-value size and its thread budget when its context is created; the governor refuses a stream before it starts rather than evicting another stream's context; and a real-time claim for one stream is measured **with the other running**, never carried over from a single-stream figure.
*   **What this requirement no longer claims** (measured, 2026-11-13): (i) gating on `ActivityManager` importance — since Android 8 a non-system app's `getRunningAppProcesses()` returns only its own process and there is no public read of another UID's importance, so the observable signal is the caller-declared foreground lease (`BindXService.kt:361-362`, `:373-380`) plus the authenticated calling UID; (ii) a daemon-level FIFO dispatcher as the mechanism of isolation — the contexts are the isolation; (iii) `ERROR_PREEMPTED` — code 511 is unallocated in `:spec` and `:sdk` and preemption is not how speech streams are separated, leaving it in reserve for unload and recycle decisions under [`RT-01`](SPEC_RUNTIME.md#req-rt-01); and (iv) that the hazard is callers sharing a context. It is not: same-role callers queue on one context, and the roles already hold separate ones. What is left is that a shared lock makes the separate contexts behave like one.
*   *Architectural Divergence & Burn-Down:* [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-ipc-03) `g_active_mutex` still spans all three contexts; tracked in [`SPEC_GAP.md`](SPEC_GAP.md#gap-ipc-03).

### IPC-01.8 Authoritative UID & Package Session Namespacing
###### req-ipc-01-8
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01-8) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-IPC-001`](../TESTING.md#2-ipc-transport-test-cases-ipc)
**Notes:** Prefixes callingUid and callingPackage to all session IDs; eliminates empty audit sinkhole.
To prevent cross-app session hijacking, uncoordinated namespace collisions, and shared one-shot audit sinkholes:
*   **Authoritative Composite Session Key:** The daemon mints a canonical session key at the Binder boundary:
    $$\text{CanonicalSessionId} = \text{CallingUid} + \text{":"} + \text{CallingPackage} + \text{":"} + (\text{ClientSessionId.takeIf { isNotBlank } } \text{ or } \text{"ephemeral-" + UUID})$$
*   **Unforgeable Identity Enforcement:** `callingUid` is resolved authoritatively from `Binder.getCallingUid()` and package identity is verified via `AppAuthenticator.authenticateCaller(callingUid)`. A client application cannot forge or spoof another application's prefix.
*   **Elimination of the Empty Sinkhole:** Requests submitted without a `sessionId` (or null/blank) are automatically minted a unique ephemeral key (`ephemeral-${UUID.randomUUID()}`) scoped strictly to that calling UID and package, preventing multiple apps or one-shot turns from pooling into a common empty string (`""`) audit record.

### IPC-01.9 SDK / IPC Lifecycle Event Dispatch
###### req-ipc-01-9
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01-9) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-002`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Same callback as IPC-01.2. Phone 2026-09-30.
**Summary:** SDK / IPC Lifecycle Event Dispatch (`onStatusUpdate`)
*   **SDK / IPC Lifecycle Event Dispatch ([`IPC-01.9`](#req-ipc-01-9)):** The daemon emits phase updates only through `IInferenceCallback.onStatusUpdate(int statusCode, String detailMessage, long elapsedMillis)` ([`IPC-01.2`](#req-ipc-01-2)). That callback tells the client when weights are loading, when a cross-modality swap is in progress, when LiteRT shaders are compiling, when the prompt is warming, and when generation has started. `SWAPPING` and `UNLOADING` stay chrome states, not extra status codes.

### IPC-01.10 Load-Ahead Without a Prompt
###### req-ipc-01-10
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01-10) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-IPC-001`](../TESTING.md#2-ipc-transport-test-cases-ipc)
**Notes:** `IBindXService.loadModel`, `ExecutionMode.PRELOAD`, `BindXClient.load`. Galaxy S25, 2026-11-12: the first microphone tap and the first reply stop paying the weight load.
**Summary:** Ask the Hub to load a pack and return
A client that knows which packs the next tap will need can pay for them before the tap, on the surface it already uses for a turn.

*   **The call ([`IPC-01.10`](#req-ipc-01-10)):** `loadModel(requestId, modelId, modality, voice, callback)` returns an outbound token pipe exactly as `streamInference` does ([`IPC-02.3`](#req-ipc-02-3)) and reports on the same callback and status codes ([`IPC-01.2`](#req-ipc-01-2)) — `LOADING_WEIGHTS`, `WARMING_UP`, then `IDLE` — so a client needs no second way to watch progress. `BindXClient.load(modelId, modality, voice)` is the SDK surface, and dropping the returned flow cancels the load in the daemon. `modality` is `TEXT_LLM`, `STT`, or `TTS`, and blank is `TEXT_LLM`. `voice` names a speech-out voice and travels in the field a voice already travels in; the call adds no request field.
*   **What a load warms ([`IPC-01.10`](#req-ipc-01-10)):** `TEXT_LLM` loads the pack and leaves it resident under the rules that already govern residency ([`ENG-07`](SPEC_ENG.md#req-eng-07)). `STT` on a model that hears loads those same weights and then builds its speech-in encoder, so recognition is ready before the microphone opens ([`STT-05.1`](SPEC_STT.md#req-stt-05-1)); it sends no clip and produces no transcript. `TTS` opens the voice and its warm session ([`TTS-03.2`](SPEC_TTS.md#req-tts-03-2)). A load never picks a different pack than the one it is named, and never asks for a second weight set.
*   **A load is not a turn ([`IPC-01.10`](#req-ipc-01-10)):** the request carries an empty prompt, `ExecutionMode.PRELOAD`, and `silent`. `InferenceRequest.writesInspectorRow()` is the single test the daemon applies: a load writes no Inspector row, adds no tokens to the app's tally, and retains no audio. Where a speaking GGUF has to utter something to warm its speech graph, the phrase is the runtime's own and never the caller's, and the audio it produces is deleted instead of kept ([`INSP-05.3`](SPEC_INSPECTOR.md#req-insp-05-3)). What is kept is the load itself: duration, cold or warm, and the backend that served it.
*   **A load yields to whoever is using the phone ([`IPC-01.10`](#req-ipc-01-10)):** a load takes the text turn lock, so it cannot race a generation, and it stops when the client cancels it. Stopping a load never unloads the model it was warming.

---

## IPC-02 Lane 2: Text Streaming Lane
###### req-ipc-02
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-02) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-IPC-002`](../TESTING.md#2-ipc-transport-test-cases-ipc)
**Notes:** Symmetric inbound prompt pipe and outbound framed token streaming.[cite: [10](../TRACE.md#cite-10)]
**Cites:** [cite: [2](../TRACE.md#cite-2), [10](../TRACE.md#cite-10)]
Lane 2 moves text over POSIX pipes: an inbound prompt pipe for large prompts, adaptive micro-batching, and the outbound token streaming protocol.
**Summary:** Lane 2: Asynchronous POSIX Text Pipes

### IPC-02.1 POSIX Inbound Prompt Pipe
###### req-ipc-02-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-02-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-IPC-002`](../TESTING.md#2-ipc-transport-test-cases-ipc)
**Notes:** Offloads prompts >=800 KB to length-prefixed pipe frames. Emulator: 2 MB roundtrip & >1 MB streamInference.
**Cites:** [cite: [2](../TRACE.md#cite-2)]
**Summary:** POSIX Inbound Prompt Pipe Abstraction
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

### IPC-02.2 Adaptive Micro-Batching Engine
###### req-ipc-02-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-02-2) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-IPC-002`](../TESTING.md#2-ipc-transport-test-cases-ipc)
**Notes:** 25ms quiet gap or 4-token burst aggregation for smooth UI rendering.
**Summary:** Adaptive 25ms Micro-Batching Framing Protocol
To maximize throughput without causing UI stutter, generated `TEXT_LLM` tokens pass through `AdaptiveTokenMicroBatcher`:
*   **Quiet Gap Flush:** A token arriving $\ge 25\text{ms}$ after the prior flush is dispatched immediately as a lone token.
*   **Burst Aggregation:** Tokens arriving within the $25\text{ms}$ window accumulate and flush when:
    *   The $25\text{ms}$ window expires.
    *   The buffer accumulates $4$ tokens.
    *   A sentence delimiter is encountered (`\n`, `.`, `!`, `?`, ```` ` ````, `:`, `;`, and CJK punctuation marks).

### IPC-02.3 Outbound Token Streaming Pipe Protocol
###### req-ipc-02-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-02-3) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-IPC-002`](../TESTING.md#2-ipc-transport-test-cases-ipc)
**Notes:** Pure payload streaming terminated by POSIX EOF. InferenceStats token fields are the runtime vocabulary counts ([`ENG-01.4`](SPEC_ENG.md#req-eng-01-4)). Verified pipe behavior in TC-S5-01..03.
Clean-sheet decoupling of the data plane from the Binder control plane. `IBindXService.streamInference()` returns a read-end `ParcelFileDescriptor` for outbound token generation, and `onToken()` is stripped from `IInferenceCallback`. Outbound tokens stream over the POSIX pipe as **pure, unframed payload bytes**:

*   **Pure Data Payload:** The pipe carries solely generated UTF-8 text bytes. No in-band tag headers (`0x01`–`0x04`), trailers, `<!--bindx:…-->` wire tags, or Base64 images are multiplexed into the byte stream. TEXT_TO_IMAGE turns carry zero bytes; their output is typed Lane 1 events (§ 2.3.1).
*   **Standard POSIX EOF:** Stream completion is indicated by standard POSIX EOF (`read()` returns `0`) when the write end of the descriptor closes.
*   **Out-of-Band RPC Termination:** Terminal execution metrics (`promptTokens`, `completionTokens`, `contextTokens`, `durationMs`, `finishReason`) and error states are dispatched exclusively via Lane 1 AIDL:
*   `IInferenceCallback.onComplete(InferenceStats stats)` delivers the runtime vocabulary counts and timing ([`ENG-01.4`](SPEC_ENG.md#req-eng-01-4)). Those counts are not the number of Lane 2 writes. The legacy framed drain check still compares CHUNK frames with the chunk count on that frame.
*   `IInferenceCallback.onError(int code, String message)` delivers failure conditions.
*   **Unambiguous Crash Detection:** If the pipe reaches EOF without a corresponding `onComplete()` callback, the client unambiguously classifies it as a crash or transport fault (`ERROR_WORKER_CRASHED`, 510).
*   **Kernel Backpressure & 5-Second Write Timeout:** Enforced directly by the ~64 KB Linux pipe buffer. To prevent infinite worker hangs on stalled client UIs, descriptor writes enforce non-blocking polling (`poll()` with `POLLOUT`) with a strict 5-second timeout. If a client stalls beyond 5s, the turn cleanly aborts with `ERROR_TIMEOUT` (408) and engine context is reclaimed.
*   **Native SIGPIPE Immunity:** Native worker execution runtimes explicitly invoke `signal(SIGPIPE, SIG_IGN)`. Severed pipes (e.g. client crashed or swiped away) return `-1` with `EPIPE`, enabling clean error delivery and orphaned turn reclamation without triggering process termination (exit code 141).

#### Verification & Stress Validation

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

## IPC-03 Lane 3: Vision Frame Lane
###### req-ipc-03
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-03) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-IPC-003`](../TESTING.md#2-ipc-transport-test-cases-ipc), [`TC-ENG-012`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Zero-copy SharedMemory bitmaps mapped read-only in worker.[cite: [10](../TRACE.md#cite-10)] / Status from evidence: Lane 3 SharedMemory frames shipped (`VIS-01.4`).
**Cites:** [cite: [2](../TRACE.md#cite-2), [10](../TRACE.md#cite-10)]
**Summary:** Lane 3: SharedMemory Vision Frame Streaming
Lane 3 bypasses Android's 1 MB Binder transaction ceiling by passing image descriptors via POSIX shared memory, enabling high-resolution bitmap streaming to `:inference_worker` with zero heap duplication:

### Frame Binary Wire Layout (`BXF1`)

*Requirements: [`IPC-03.1`](#req-ipc-03-1) and [`IPC-03.3`](#req-ipc-03-3).*

Every image is serialized into its own shared memory region using a 20-byte binary header followed by the pixel bytes (tightly packed `RGBA_8888`, or one compressed JPEG or PNG file):

#### Single Frame Header Layout (`BXF1`)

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
|           Pixel Format (4B BE: 1=RGBA, 2=JPEG, 3=PNG)         |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|                      Raw RGBA Pixel Data ...                  |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
```

#### Ordered Multi-Image Requests (`frameMemories`)

*   **One region per image.** A request that carries several images carries a `List<SharedMemory>`, one `BXF1` region per image, in the order the user attached them. There is no combined container format and no second magic number: the earlier unbuilt `BXF2` design (a count plus packed `BXF1` frames in one region) was dropped in favor of the list. Binder parcels carry file descriptors by reference, so the 1 MB transaction limit does not apply to the pixels, and the daemon already receives several descriptors per request.
*   **Limits, checked on every side.** At most `FrameMemoryHelper.MAX_FRAMES` = 10 images and `MAX_TOTAL_BYTES` = 42 MiB across the regions, each image within $3840 \times 2160$. The client (`FrameMemoryHelper.attachFrames`, and Spoke's and the Playground's pre-checks), the daemon (`BindXService.handleInference`), and the worker each check count, total size, and every `BXF1` header, and refuse with `ERROR_BAD_REQUEST` before any decode work. `attachFrames` itself refuses an empty list; a request with no regions is a text turn.
*   **Ownership.** `attachFrames` is the only way to build the list. Whoever receives the request closes every region (`FrameMemoryHelper.closeAll`) on every exit path, as the single region was closed before. The worker maps all regions with `mapAll`.
*   **Dynamic Buffer Sizing & Model Visual Budget ([`VIS-05`](SPEC_VISION.md#req-vis-05), [`VIS-05.1`](SPEC_VISION.md#req-vis-05-1)):** To eliminate unified memory bus saturation and excessive mobile RAM consumption, the Spoke client downsamples image attachments to match the **active model's visual budget** prior to buffer allocation, preserving aspect ratio. **Override & Supersede (2026-10-06):** the previous universal fixed 1024px long-edge ceiling does **not** apply to Gemma 4; see soft-token budgets below. Other vision towers may retain their native patch ceilings. Each region is allocated for the exact size of its image, replacing static 331.7 MB fixed allocations.
*   **Text-to-image and edit turns** take exactly one source image. `maskMemory` stays a single region.

### IPC-03.1 SharedMemory Zero-Copy Abstraction
###### req-ipc-03-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-03-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-IPC-003`](../TESTING.md#2-ipc-transport-test-cases-ipc)
**Notes:** One 4K bitmap region mapped directly into native memory (`FrameMemoryTest`); the same helper now maps a list of regions.
**Summary:** SharedMemory Direct Buffer Transfer (`PROT_READ`)
*   **Allocation Helper:** `FrameMemoryHelper` encapsulates `android.os.SharedMemory` allocation to stream high-resolution bitmaps to the worker without heap duplication (requires Android API 27+).
*   **Memory Ceiling:** Allocated via `SharedMemory.create("bindx_frame", sizeBytes)`. Current single-frame helper allocation ceiling is $3840 \times 2160$ pixels.
*   **Protection Boundary:** The client calls `setProtect(PROT_READ)` before passing the descriptor over AIDL.
*   **Direct Ingestion ([`RT-04.2`](SPEC_RUNTIME.md#req-rt-04-2), [`VIS-01.4`](SPEC_VISION.md#req-vis-01-4)):** `:inference_worker` maps the descriptor via `mapReadOnly()`, returning a direct `ByteBuffer`. The pixels are read directly into native vision tensors (`libmtmd`) without being copied to the Java heap and without being mapped in the daemon.

*Earlier SPEC_IPC wording (kept for review):*
`FrameMemoryHelper` encapsulates `android.os.SharedMemory` allocation to stream high-resolution bitmaps to the worker without heap duplication (requires Android API 27+):
*   **Allocation:** Allocated via `SharedMemory.create("bindx_frame", sizeBytes)`. Current single-frame helper cap is $3840 \times 2160$ pixels.
*   **Direct Tensor Ingestion ([`RT-04.2`](SPEC_RUNTIME.md#req-rt-04-2), [`VIS-01.4`](SPEC_VISION.md#req-vis-01-4)):** `:inference_worker` maps the descriptor via `mapReadOnly()`, returning a direct `ByteBuffer`. The pixels are read directly into native vision tensors (`libmtmd`) without being copied to the Java heap and without being mapped in the daemon.

### IPC-03.2 Omnimodal Frame Ingestion in InferenceRequest
###### req-ipc-03-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-03-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-IPC-003`](../TESTING.md#2-ipc-transport-test-cases-ipc)
**Notes:** Carries one `BXF1` region per image alongside the text for vision encoder evaluation. Single image verified on emulator-5554 with 4K `PROT_READ` ashmem. Several images in one request: JVM-tested; device verification open (Sprint 22 Task 7).
`InferenceRequest.frameMemories` (an ordered `List<SharedMemory>`) carries the shared memory descriptors alongside the text prompt. The daemon forwards them to `:inference_worker`, which maps them read-only and holds the direct buffers until the inference job completes ([`RT-04.2`](SPEC_RUNTIME.md#req-rt-04-2)). A vision-language model evaluates the visual features of all images, in order, in one pass with the prompt. The old single `frameMemory` field and the `attach` / `attachCompressed` helpers no longer exist.

### IPC-03.3 Frame Binary Wire Layouts & Visual Patch Constraints
###### req-ipc-03-3
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ipc-03-3) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-IPC-003`](../TESTING.md#2-ipc-transport-test-cases-ipc)
**Notes:** Client-side visual downsampling to the active model budget (Gemma soft tokens per `VIS-05.1`; legacy patch ceilings for other towers), <= 42 MiB across at most 10 regions, compressed JPEG frame transport, `List<SharedMemory>` multi-image requests. JVM-verified in FrameMemoryHelperTest, FrameMemoryTest, RgbaFrameTest, AuditRetentionAttachmentTest. **Status correction (2026-10-26):** this row read Shipped while only one frame could be sent; the list was not built. It was built in Sprint 22 Task 7 and stays In Progress until a multi-image turn is verified on device (LiteRT and llama.cpp). Override 2026-10-06 removed universal 1024px for Gemma.
**Summary:** Ordered Frame List (`List<SharedMemory>`, one `BXF1` region per image)

---

## IPC-04 Lane 4: Audio Chunk Lane
###### req-ipc-04
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ipc-04) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-IPC-004`](../TESTING.md#2-ipc-transport-test-cases-ipc)
**Notes:** Sliding 500ms 16 kHz mono PCM buffers.[cite: [2](../TRACE.md#cite-2)]
**Cites:** [cite: [2](../TRACE.md#cite-2), [10](../TRACE.md#cite-10)]
**Summary:** Lane 4: Chunked Audio PCM Streaming Protocol
Low-latency streaming speech recognition relies on dedicated high-throughput audio IPC decoupled from standard Android Binder payload limitations:

### IPC-04.1 Sliding PCM Streaming Protocol
###### req-ipc-04-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-04-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-IPC-004`](../TESTING.md#2-ipc-transport-test-cases-ipc)
**Notes:** AudioChunk streaming primitives and lifecycle callbacks. Phone-checked on SM-S938U on 2026-10-02.
**Summary:** `IAudioStreamCallback` Sliding Buffer Protocol
*   **Audio Format:** 16 kHz, 16-bit linear mono PCM.
*   **SharedMemory (Ashmem) Circular Audio Ring Buffer:**
    *   To eliminate double-hop Binder IPC context switches and scheduling jitter, audio is streamed through a circular `android.os.SharedMemory` ring buffer (~64 KB, capacity for ~2 seconds of 16 kHz 16-bit linear PCM).
    *   The ring buffer is created by the daemon and shared with the calling Spoke app (read/write) and `:inference_worker` (read-only).
    *   **Low-Jitter Index Pings:** The client writes PCM frames directly into the shared ring buffer and dispatches lightweight atomic head/tail index updates (<1 KB synchronous AIDL `advanceAudioWritePointer()`) to the daemon.
    *   **Strict Custody & Audit Oversight:** The daemon maintains full custody of the stream, evaluating VAD, persisting voice retention WAV files (`stt_audio/session_*.wav` when enabled), and signaling `:inference_worker` to ingest frames.
    *   **Worker Execution ([`RT-04.7`](SPEC_RUNTIME.md#req-rt-04-7), [`STT-02`](SPEC_STT.md#req-stt-02)):** The resident `SherpaSttEngine` in `:inference_worker` consumes PCM frames directly from the mapped buffer, emitting partial transcripts back through the daemon.
*   **Control Handshake:**
    *   `startAudioSession(String sessionId)` initializes the shared ring buffer.
    *   `endAudioSession(String sessionId)` triggers trailing acoustic endpointing.
    *   `oneway cancel()` aborts active recognition immediately.

*Earlier SPEC_IPC wording (kept for review):*
    *   **Low-Jitter Index Pings:** The client writes PCM frames directly into the shared ring buffer and dispatches lightweight atomic head/tail index updates (<1 KB synchronous AIDL) to the daemon.
    *   **Worker Execution ([`RT-04.7`](SPEC_RUNTIME.md#req-rt-04-7), [`STT-02`](SPEC_STT.md#req-stt-02)):** The resident `SherpaSttEngine` in `:inference_worker` consumes PCM frames directly from the mapped buffer, emitting partial transcripts back through the daemon (see [`SPEC_STT.md`](SPEC_STT.md)).

### IPC-04.2 Edge VAD Silence Gating
###### req-ipc-04-2
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ipc-04-2) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-IPC-004`](../TESTING.md#2-ipc-transport-test-cases-ipc)
**Notes:** Filters non-speech audio before Binder IPC dispatch.
**Summary:** Edge Silero VAD Audio Gating
*   **Silero VAD Integration:** Client SDK executes a lightweight (<2 MB) Silero VAD classifier on post-AEC audio prior to IPC dispatch.
*   **Bandwidth Optimization:** Mic audio below the speech probability threshold is dropped client-side, reducing Binder IPC traffic and daemon CPU wakeups by $>60\%$ during user pauses.
*   **VoIP Acoustic Coupling ([`VOICE-01`](SPEC_VOICE.md#req-voice-01)):** The stream receives reference-canceled PCM from `VoipSessionManager` under `MODE_IN_COMMUNICATION` to prevent speaker loopback during duplex interaction, achieving low partial latency (<250ms) for interactive voice dialogue.

*Earlier SPEC_IPC wording (kept for review):*
*   **VoIP Acoustic Coupling ([`VOICE-01`](SPEC_VOICE.md#req-voice-01)):** The stream receives reference-canceled PCM from `VoipSessionManager` under `MODE_IN_COMMUNICATION` to prevent speaker loopback during duplex interaction ([`VOICE-01`](SPEC_VOICE.md#req-voice-01)), achieving low partial latency (<250ms) for interactive voice dialogue.
