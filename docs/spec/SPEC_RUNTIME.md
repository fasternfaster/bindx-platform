# Specification: Runtime Process & Scheduling (`RT`)

How the daemon runs inference work as an Android process: the private inference worker process, workload priority scheduling and preemption, execution wake locks and watchdog throttling. Engines, backends and memory budgets stay in [`SPEC_ENG.md`](SPEC_ENG.md).

## RT-01 Workload Priority Scheduler & Preemption Engine
###### req-rt-01
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-rt-01) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-004`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** 3-tier preemption & task priority[cite: [10](../TRACE.md#cite-10)]
**Cites:** [cite: [7](../TRACE.md#cite-7), [10](../TRACE.md#cite-10)]
Workloads are governed by three hard scheduling tiers:

### RT-01.1 3-Tier Scheduling Hierarchy (`REALTIME` > `INTERACTIVE` > `BATCH`)
###### req-rt-01-1
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-rt-01-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-004`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Enforces QoS execution order
1.  `STREAMING_REALTIME` ([`RT-01.1`](#req-rt-01-1)): Live STT audio chunk processing, VAD, and live vision camera frames.
2.  `INTERACTIVE_UI` ([`RT-01.1`](#req-rt-01-1)): Active conversational LLM token generation, syntax highlighting, and UI state.
3.  `BATCH_BACKGROUND` ([`RT-01.1`](#req-rt-01-1)): Offline vector indexing, background document ingestion, and image diffusion.

### RT-01.2 Cooperative Preemption
###### req-rt-01-2
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-rt-01-2) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-004`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Prevents audio starvation during LLM gen
**Summary:** Cooperative Token Preemption (~4 token / 20ms slices)
*   **Cooperative Preemption ([`RT-01.2`](#req-rt-01-2)):** Long-running text inference operates in short token chunks (~4 tokens), yielding ~20ms execution slices to allow real-time STT to drain sliding PCM audio buffers.

### RT-01.3 Hardware / CPU Affinity
###### req-rt-01-3
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-rt-01-3) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-004`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Pins STT to NEON; demotes background
**Summary:** Hardware & CPU Affinity with Swipe-Away Demotion
*   **Hardware / CPU Affinity ([`RT-01.3`](#req-rt-01-3)):** If the target NPU/GPU driver does not support hardware context switching, non-preemptible matrix workloads remain on GPU/NPU while streaming STT is pinned to high-efficiency CPU cores (ARM NEON).
*   **Foreground Affinity & Swipe-Away ([`RT-01.3`](#req-rt-01-3)):** Foreground spoke applications receive interactive priority. Tapping recent apps or swiping away demotes running tasks to batch background priority.

### RT-01.4 Client-Selectable Inference Lifecycle
###### req-rt-01-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-rt-01-4) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-009`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** One lifecycle mode per SDK request. Default `STOP_WHEN_BACKGROUNDED` holds the [`RT-02`](#req-rt-02) lease and cancels on swipe-away. `FINISH_IN_BACKGROUND` does not take the lease and does not work around the freezer.
**Summary:** Client-Selectable Inference Lifecycle (stop when backgrounded vs finish in background)
*   **Client-Selectable Inference Lifecycle ([`RT-01.4`](#req-rt-01-4)):** Each SDK request carries one lifecycle mode, chosen by the client through `BindXClient`. This is the only production flag for "background or not." The code field is `executionMode`: `INTERACTIVE` is this default, and `BACKGROUND_BATCH` is `FINISH_IN_BACKGROUND`. Those strings are this mode, not a second flag.
    *   **`STOP_WHEN_BACKGROUNDED` (default):** The daemon holds the [`RT-02`](#req-rt-02) foreground lease and wake lock for that turn. Spoke Chat uses this by default for chat, speech-to-text, text-to-speech, barge-in, and image turns (unless the user enables background generation in [`SPOKE-27`](SPEC_SPOKE.md#req-spoke-27)). Smart Notes uses it for the notes prompt. When the client app is swiped away or goes to the background, or the client binder dies, the daemon cancels that client's running and queued turns and frees the accelerator. The client gets a cancelled status, not a silent stall.
    *   **`FINISH_IN_BACKGROUND`:** The client declares a long-running job that the user expects to finish without waiting in the app, such as a batch image or a long document summary. Spoke Chat sends this mode when its Chat-tab background-generation setting ([`SPOKE-27`](SPEC_SPOKE.md#req-spoke-27)) is enabled (default off). The turn may keep running after the app leaves the foreground. It does not take the [`RT-02`](#req-rt-02) lease and the daemon does not elevate. BindX does not work around the OS app freezer, Doze, or background-execution limits. If the OS freezes or kills the process, the turn ends with a clear status that the client can retry. Battery and thermal throttling ([`RT-03`](#req-rt-03)) still apply. These turns run at `BATCH_BACKGROUND` priority ([`RT-01.1`](#req-rt-01-1)) and may be slower or stopped by the OS.
    *   **SDK guidance:** The SDK documents how to choose. Use the default for interactive chat, voice, notes, and anything the user watches. Use `FINISH_IN_BACKGROUND` only for a job whose result is still wanted after the user leaves, and show the user that the job will continue.

---

## RT-02 Execution Wake Locks
###### req-rt-02
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-rt-02) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-009`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Foreground lease and wake lock for a default `STOP_WHEN_BACKGROUNDED` turn. A `FINISH_IN_BACKGROUND` turn does not take the lease ([`RT-01.4`](#req-rt-01-4)). The test harness may elevate for that test only.[cite: [10](../TRACE.md#cite-10)]
**Cites:** [cite: [10](../TRACE.md#cite-10)]
**Summary:** Foreground Lease for a Default Turn
*   **Execution Wake Locks ([`RT-02`](#req-rt-02)):** A default [`RT-01.4`](#req-rt-01-4) turn (`STOP_WHEN_BACKGROUNDED`) acquires `PARTIAL_WAKE_LOCK` (`bindx:inference_wakelock`) in `LifecycleManager` so the screen turning off does not freeze that turn. A `FINISH_IN_BACKGROUND` turn does not take this lock.
*   **Heartbeat Foreground Lease ([`RT-02`](#req-rt-02)):** `BindXService` holds its foreground state through a `ForegroundLease` for a default turn. That lease keeps the inference worker off the cached-app kill list while Spoke Chat or Smart Notes is waiting on the turn. While such a turn is active or queued, worker progress events (routing, status/load stage, token, params ack, diffusion step and preview) act as heartbeats that reset the timer. The timer only counts down once heartbeats stop: 5 s idle linger after the last turn ends, or 120 s without a heartbeat during an active turn (dead or hung worker). `ACTION_DROP_FOREGROUND` is ignored while a default turn is active, and evicting a model mid-turn (e.g. the LLM release before an image turn) never drops the foreground. A `FINISH_IN_BACKGROUND` turn does not take the lease ([`RT-01.4`](#req-rt-01-4)).
*   **Test harness:** `ACTION_TEST_INFERENCE` is not an SDK call and has no client app, so it carries no lifecycle mode. The harness may send `ACTION_ELEVATE_FOREGROUND` for that test only. Production SDK callers do not send that action.

---

## RT-03 Watchdog Throttling
###### req-rt-03
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-rt-03) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-011`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Thermal and frequency loop guard[cite: [10](../TRACE.md#cite-10)]
**Cites:** [cite: [10](../TRACE.md#cite-10)]
**Summary:** Quota & Battery Guard Watchdog
*   **Watchdog Throttling ([`RT-03`](#req-rt-03)):** Monitors device thermal envelopes and battery draw, asserting throttle limits if rogue spoke apps initiate continuous inference loops.

---

## RT-04 Private Inference Worker Process
###### req-rt-04
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-rt-04) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-015`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Multi-gigabyte compute runtimes isolated in :inference_worker; daemon hosts public AIDL and auth.
**Summary:** Private Inference Worker Process Boundary
To isolate core platform coordination from native runtime crashes, memory fragmentation, and GPU/NPU driver faults, all heavy neural inference executes in an isolated private sub-process: `org.bindx.runtime:inference_worker`.

### Architecture & Responsibility Separation

```mermaid
flowchart TD
    subgraph Client["Calling App (Spoke / Client SDK)"]
        SpokeUI["Spoke Client / UI"]
    end

    subgraph DaemonProcess["Main Daemon Process: org.bindx.runtime"]
        Service["BindXService (Public AIDL)"]
        Auth["App Identity & Cert Auth (SEC-02)"]
        Consent["Modality Consent Engine (SEC-03)"]
        Audit["Room Audit Database (AuditLogEntity)"]
        Lifecycle["Lifecycle & WakeLock Manager (RT-02)"]
        DaemonNotif["Foreground Notification Manager (ID: 1001)"]
    end

    subgraph WorkerProcess["Worker Process: org.bindx.runtime:inference_worker"]
        WorkerService["InferenceWorkerService (Internal AIDL)"]
        NativeLlama["llama.cpp (CPU / KleidiAI)"]
        NativeLiteRT["LiteRT-LM (Adreno OpenCL)"]
        NativeQNN["QnnEngine (Hexagon NPU)"]
        NativeSherpa["Sherpa-ONNX STT (Zipformer / RNN-T)"]
        NativePiper["Piper TTS (ONNX Runtime)"]
        NativeSD["Stable Diffusion Engine"]
    end

    SpokeUI -->|"Lane 1: AIDL Control"| Service
    Service --> Auth
    Auth --> Consent
    Consent --> Lifecycle
    Lifecycle -->|"bindService(BIND_AUTO_CREATE | BIND_IMPORTANT)"| WorkerService
    WorkerService --> NativeLlama
    WorkerService --> NativeLiteRT
    WorkerService --> NativeQNN
    WorkerService --> NativeSherpa
    WorkerService --> NativePiper
    WorkerService --> NativeSD

    Service -->|"Lane 2: Returns Read FD (Pipe_Client)"| SpokeUI
    WorkerService -->|"Lane 2: Writes Pipe_Worker"| Service
    Service -.->|"Kernel splice() Bridge"| SpokeUI
    SpokeUI -->|"Lane 3: Ashmem Direct Buffer"| WorkerService
    SpokeUI -->|"Lane 4: Ashmem Ring Buffer (Write)"| Service
    Service -->|"Lane 4: Ashmem Ring Buffer (Read-Only)"| WorkerService

    WorkerService -->|"workerFinished (stats & bytes)"| Audit
```

| Responsibility Dimension | Main Daemon Process (`org.bindx.runtime`) | Private Worker (`:inference_worker`) |
| --- | --- | --- |
| **OS Role & Visibility** | Coordinates lifecycle; holds Foreground Notification `1001`. | Headless helper; bound via `BIND_IMPORTANT`. |
| **Android Permissions** | Holds system permissions (No `INTERNET`). | Inherits app domain; opens device nodes (`/dev/kgsl-3d0`, `/dev/adsprpc-smd`). |
| **Persistence & Auth** | Room DB, App Authenticator, Modality Consent, Settings. | **Zero DB access**. Pure compute slave. |
| **Memory Ceiling** | Base ART runtime baseline (~80–110 MB PSS; measured ~104 MB PSS, 217 MB RSS on emulator). | Hosts multi-gigabyte resident weight graphs and scratch buffers. |
| **Crash Blast Radius** | Survives native SEGV / driver faults; reports status to Spoke. | Discarded and recycled on hardware/driver panic. |

### Scheduling & Preemption Rules

*   **Serialization Trap Defense:** Audio at 16 kHz cannot sit in a naive FIFO queue behind a 7B parameter text job; doing so causes unrecoverable buffer lag or dropped frames.

### RT-04.1 Process Guard & Initialization
###### req-rt-04-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-rt-04-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-015`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** API 27/28 cmdline detection; daemon dynamic foreground elevation during turns and cached idle process discipline.
**Summary:** Process Guard, Manifest Quarantine & Notification Linkage
* **Manifest Declaration:**
`InferenceWorkerService` is declared with `android:process=":inference_worker"` and `android:exported="false"`.

* **Early Process Detection:**
In `BindXApplication.onCreate()`, the process identity is resolved before initializing Room databases, notification channels, or background daemon coroutine pools:
* *API 28+:* Resolved via `Application.getProcessName()`.
* *API 26–27:* Resolved via `/proc/self/cmdline` (stripping trailing NUL bytes).

* **Startup Bypass:**
If execution is occurring within `:inference_worker`, initialization returns early, bypassing all daemon coordinator subsystems.

* **OS Priority & Foreground Binding:**
* The daemon binds the worker using `Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT`.
* **Execution-Scoped Dynamic Elevation (Android 14+ / API 34+):** The daemon elevates to `startForeground()` under `FOREGROUND_SERVICE_TYPE_DATA_SYNC` displaying Notification ID `1001` with the active calling app's icon *strictly during active generation*.
* *Text during active generation:* `"Preparing your answer for <App>…"`.
* **Idle Cached Process Discipline:** Upon turn completion (or cancellation), the daemon invokes `stopForeground(STOP_FOREGROUND_DETACH)`, removing the active notification. The idle daemon and `:inference_worker` sit as standard cached processes, allowing Android's memory management to discard clean pages from `mmap(MAP_PRIVATE)` without pinning foreground services.

### RT-04.2 Data Transport & Lane Handoff
###### req-rt-04-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-rt-04-2) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-015`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Kernel-brokered splice() Lane 2 pipe supervisor; zero-copy FD transfer, SIGPIPE immunity, 5s write timeout, and out-of-band audit verification.
**Summary:** Lane 2/3/4 Pipe & SharedMemory Cross-Process Forwarding
The daemon coordinates pipe and memory descriptors as a **Kernel-Brokered Supervisor**, preserving zero-trust audit custody without paying user-space proxying overhead:

* **Lane 2 Kernel Pipe Splicing:**
  1. The client invokes `IBindXService.streamInference()`.
  2. The daemon provisions two pipe pairs: `Pipe_Worker` and `Pipe_Client`.
  3. The daemon returns the read end of `Pipe_Client` to the Spoke client and passes the write end of `Pipe_Worker` to `:inference_worker`.
  4. In the daemon, a kernel-level bridge forwards pages using the `splice()` / `tee()` system calls. Pages move directly between kernel page caches without entering the daemon's user-space heap.
  5. The daemon monitors descriptor boundaries, tracking real-time byte counts and detecting native EOF or crash events instantly.
  6. The native engine in the worker writes pure payload bytes ([`IPC-02.3`](SPEC_IPC.md#req-ipc-02-3)). Out-of-band completion metrics are sent directly to the daemon via `workerFinished()`.

* **Native SIGPIPE Immunity & 5-Second Write Guard ([`IPC-02.3`](SPEC_IPC.md#req-ipc-02-3)):** Native worker execution runtimes explicitly invoke `signal(SIGPIPE, SIG_IGN)` to prevent worker exit 141 if a client process dies mid-stream. Descriptor writes in `TokenPipeWriter` enforce non-blocking `poll()` bounded by a 5-second timeout, aborting stalled turns with `ERROR_TIMEOUT` (408) and preventing engine deadlock.

* **Lane 4 Ashmem Audio Ring Buffer ([`IPC-04.1`](SPEC_IPC.md#req-ipc-04-1)):**
  Audio is streamed through a circular `android.os.SharedMemory` ring buffer (~64 KB, ~2 seconds of 16 kHz 16-bit mono PCM) shared between Spoke and Daemon, with a read-only descriptor forwarded to `:inference_worker`. Spoke writes PCM into the ring buffer and pings the daemon via lightweight index updates (<1 KB synchronous AIDL), eliminating double-hop Binder parcel forwarding.

* **Out-of-Band Audit Verification:**
  Upon turn termination, the worker signals the daemon with execution metrics (`chunks`, `promptTokens`, `completionTokens`, `durationMs`). The daemon validates that the worker's reported byte count matches the kernel pipe descriptor's tracked bytes, writes the authoritative Room audit record ([`RT-04.5`](#req-rt-04-5)), and dispatches `IInferenceCallback.onComplete(stats)` to the client. If the worker crashes, the daemon detects pipe closure, writes a crash record, and emits `onError(510)`.

* **Large Inbound Prompts:**
Prompts $\ge 800\text{ KB}$ are transmitted over `largePromptPipe` using framed chunks ([`IPC-02.1`](SPEC_IPC.md#req-ipc-02-1)), bypassing Binder parcel size limitations.

* **Lane 3 SharedMemory Forwarding:**
`InferenceRequest.frameMemories` (an ordered list, one `BXF1` region per image) is forwarded to the worker over AIDL. The worker invokes `SharedMemory.mapReadOnly()` on each region, obtaining one direct `ByteBuffer` per image mapped directly to native tensors without heap copies. The worker refuses a list over 10 images or 42 MiB with `ERROR_BAD_REQUEST`.

* **One-Shot & Session Cache:**
The worker keeps a RAM slot for the canonical session ([`RT-04.6`](#req-rt-04-6)). A second turn on that slot prefills only the new user suffix. Unload, idle eviction, a model swap, and memory trim drop every slot from RAM and do not write `session_kv/`. A request with no `sessionId` stays one-shot: the cache is cleared before the prompt and nothing is written. A Gemma 4 audio recording longer than 30 seconds is the exception in [`STT-03.14.1`](SPEC_STT.md#req-stt-03-14-1): its segments share one turn and the cache is not cleared between those segments (not implemented).

### RT-04.3 Lifecycle Status Passthrough
###### req-rt-04-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-rt-04-3) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-015`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Passes phase codes 0-4 and percent-encoded detail string across process boundary.
**Summary:** Structured Lifecycle Status Relay (`onStatusUpdate`)
The worker dispatches granular execution milestones to the daemon via `IInferenceWorkerCallback.onStatusUpdate()`, and the daemon forwards them to `IInferenceCallback.onStatusUpdate()` (logging `TEST_IPC_01_2_STATUS`):

```mermaid
sequenceDiagram
    autonumber
    participant Spoke as Spoke Client
    participant Daemon as Daemon (BindXService)
    participant Worker as Worker (:inference_worker)

    Worker->>Daemon: onStatusUpdate(STATUS_LOADING_WEIGHTS, details, elapsed)
    Daemon-->>Spoke: onStatusUpdate(STATUS_LOADING_WEIGHTS, details, elapsed)
    Worker->>Daemon: onStatusUpdate(STATUS_WARMING_UP, details, elapsed)
    Daemon-->>Spoke: onStatusUpdate(STATUS_WARMING_UP, details, elapsed)
    Worker->>Daemon: onStatusUpdate(STATUS_GENERATING, details, elapsed)
    Daemon-->>Spoke: onStatusUpdate(STATUS_GENERATING, details, elapsed)
    Worker->>Daemon: onStatusUpdate(STATUS_IDLE, details, elapsed)
    Daemon-->>Spoke: onStatusUpdate(STATUS_IDLE, details, elapsed)
```

* **Payload Invariants:**
Status updates follow the exact structured format: `v=1;modality=;modelId=;swapFrom=;swapTo=` with UTF-8 percent-encoded values.

* **Deduplication & Order:**
Each status code (`0` through `4`) is dispatched at most once per turn. Downward status regressions during an active turn are suppressed.

### RT-04.4 Failure Handling & Process Recycling
###### req-rt-04-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-rt-04-4) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-015`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Unexpected death emits 510; RECYCLING state suppresses duplicate error; daemon connection stays up. A text model swap kills `:inference_worker` before the next load so the kernel reclaims GPU and native allocations. Closing the engine in-process does not. A text preload waits for that kill, including when the next model fails classification.
**Summary:** Crash Containment, Error 510 & Hardware Recycle Engine
```mermaid
stateDiagram-v2
    [*] --> DISCONNECTED
    DISCONNECTED --> BINDING: Inference Request
    BINDING --> IDLE_WARM: Service Connected
    IDLE_WARM --> RUNNING: executeInference()
    RUNNING --> IDLE_WARM: Generation Complete (0x03)

    RUNNING --> WORKER_CRASHED: Unexpected Death / SIGSEGV
    RUNNING --> RECYCLING: Hardware Delegate Fault (NPU/GPU)

    WORKER_CRASHED --> DISCONNECTED: Emit 510 on Lane 2 -> Unbind
    RECYCLING --> DISCONNECTED: Suppress 510 -> Kill PID -> Unbind

    DISCONNECTED --> BINDING: User Retry / Next Turn
```

#### Unexpected Worker Crash (Native SEGV / LMK Kill)

1. Worker terminates abruptly.
2. The daemon detects disconnection via `IBinder.DeathRecipient`.
3. The daemon writes in-band frame `0x04` (`ERROR_WORKER_CRASHED`, code `510`) to the Lane 2 pipe.
4. The daemon emits `STATUS_IDLE` across AIDL, closes the pipe write-end, and unbinds the dead service so Android does not keep `:inference_worker` alive.
5. Every registered turn listener is notified of the unexpected death.
6. The public client connection to `BindXService` remains **`CONNECTED`**.
7. The Spoke app catches `WorkerCrashedException` and renders an interactive retry card without dropping the IPC session. Tapping Retry binds a fresh worker process.

#### Controlled Hardware Failure Recycle (Delegate Fault)

1. If an OpenCL shader compilation fails or Qualcomm QNN driver faults with `HARDWARE_DELEGATE_FAULT`, the worker reports `onHardwareFailure` to the daemon.
2. The daemon transitions internal state to `RECYCLING`.
3. The worker writes `ERROR_WORKER_CRASHED` (510) and closes the pipe.
4. The daemon invokes `Process.killProcess(workerPid)` via `recycleWorker(forceKill = true)` and awaits binder death.
5. Because the daemon is in `RECYCLING` state, duplicate `510` errors and spurious crash logs are suppressed.
6. The dead worker is released, transitioning to `DISCONNECTED`; the next inference request spawns a clean worker process.
7. **Affordance Invariant:** A failed hardware delegate attempt terminates the turn immediately and does **not** silently fall back to CPU within that same turn. A RAM affordance skip still selects CPU. Same-backend LiteRT greedy sampler retry is not a CPU load.
8. **Verification Evidence:** Emulator verification used `ACTION_TEST_WORKER_SELF_TERMINATE` because `run-as` cannot signal the worker on that image. Real Adreno and Hexagon delegate fault traces remain [`ENG-01.3.1`](SPEC_ENG.md#req-eng-01-3-1) on physical SM-S938U.

#### Model Swap Recycle

Loading a different text model kills `:inference_worker` with `recycleWorker(forceKill = true)` before the new load, then binds a fresh process. The kill is the memory release. `Engine.close()` inside the old process does not return Adreno or Hexagon allocations to the kernel. The same model keeps the living worker. The recycle is not a turn failure: state is `RECYCLING`, so the death does not emit 510.

A text preload does not start until that kill has finished. The check uses the loaded model id, or the id of a load that has entered the worker and not finished. A worker that is up with neither id still dies before the next text preload. The kill runs before a classification failure is returned, so a model that cannot load still releases the previous worker. Cancelling a text preload releases the worker when that preload is the model the worker is loading or holding. Cancelling speech-in or speech-out does not. Two releases wait on one lock, and a second release finds the worker already gone.

#### Load-Death Context Retry

When the worker dies before any Lane 2 byte is spliced, the daemon follows [`ENG-07.5.3`](SPEC_ENG.md#req-eng-07-5-3). It does not emit 510 and does not close the client write end. It acks the next context, 2048 tokens below the context that died and never below 512, and binds a fresh worker. Each further pre-token death repeats that step. A death after tokens have moved, or a death at 512, closes the client pipe and emits 510. The one-shot cut to two thirds of the failed peak is withdrawn. STT, TTS, and image engines share this one worker process. A text load does not start a second worker for them. Only `:inference_worker` dies. The daemon stays up.

### RT-04.5 Database & Audit Isolation
###### req-rt-04-5
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-rt-04-5) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-015`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Worker contains zero SQLite/Room dependencies; JSON execution payload persisted by daemon.
**Summary:** Database Isolation & Asynchronous Audit Relay
* **Zero Database Footprint in Worker:**
`:inference_worker` never instantiates Room databases, SQLite drivers, or local preferences.

* **Audit Handoff Contract:**
Upon execution termination, the worker invokes:
```kotlin
onExecutionFinished(
    chunksWritten: Int,
    promptTokens: Int,
    durationMs: Long,
    auditJson: String
)
```

* **Daemon Persistence:**
The daemon receives `auditJson` (carrying response text and completion count), unmarshals performance metrics, injects caller UID/package provenance, and executes the database insert into `InferenceAuditLog` asynchronously on its I/O dispatcher. For image runs, `auditJson` names the PNG file under `generated_images/`; the daemon stores a `![prompt](file://...)` reference to that PNG in Room (never inline Base64), and completion tokens stay 4.

### RT-04.6 Cross-Process Session State & Zero-Wear Room Audit Recovery
###### req-rt-04-6
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-rt-04-6) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-015`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** In-memory KV cache retention during active sessions; clean RAM discard on cold unload; turn reconstruction via Room audit transcript replay without flash disk wear.
**Summary:** Cross-Process Session Recovery via Room Audit Replay
To prevent cold-load re-tokenization delays across turns while completely eliminating NAND flash wear and disk I/O latency spikes (avoiding raw 400 MB–1 GB KV cache serialization to disk):

* **Session Slot Key & In-Memory Isolation:**
Conversations are isolated per slot using the canonical composite session key: `(callingUid, callingPackage, clientSessionId, loadedModelId)` ([`IPC-01.8`](SPEC_IPC.md#req-ipc-01-8)). Two conversations in the same app are two slots. Another app cannot continue this conversation, and distinct callers sharing a package name or Linux UID remain strictly partitioned.

* **Warm In-Memory Cache Retention:**
* *Active / Resident Sessions:* The raw KV cache tensors (`llama.cpp`) or live conversation states (`LiteRT`) remain warm in system RAM during active resident sessions. An ongoing conversation appends newly generated and user tokens directly without re-tokenization.
* *Token-Level LCP Prefix Reuse (Structured & Tool Turns):* On `llama.cpp` non-media text turns (including multi-round tool calls and follow-up tool turns), the native engine retains the resident KV token sequence (`g_kv_tokens`), computes the longest common prefix with the newly templated `prompt_tokens`, trims only the diverging suffix via `llama_memory_seq_rm(mem, 0, lcp, -1)`, and prefills only the remaining suffix tokens. Hybrid/recurrent models that refuse partial `seq_rm` fall back cleanly to a full KV clear and prefill.
* *Switched Session:* When switching between active conversation sessions within the same model, in-memory KV slots are rotated if memory budgets allow.

* **Cold Unload & Zero-Flash-Wear Discard:**
* When a model is unloaded (due to idle timeout, modal swap, or memory trim), raw KV cache tensors are **discarded cleanly from RAM**. The engine does *not* serialize 400 MB–1 GB KV cache blobs to non-volatile flash storage (`session_kv/` is eliminated), protecting NAND flash endurance and preventing heavy I/O freezes.

* **Turn Reconstruction via Room Audit Log Replay:**
* When a previously dropped or evicted session resumes, the daemon reconstructs the prompt context deterministically by querying the persisted tokenized turn history and partial completions stored in the daemon's Room `InferenceAuditEntity` / `AuditLogDao`. Rows whose `routeUsed` starts with `Tool / ` are left out of that replay. Spoke Chat sends its own history in the prompt, and the tool result stays in that conversation.
* The client or engine replays the canonical transcript turns to re-prime the KV state, seamlessly restoring context without disk-persisted tensor cache dependencies.

* **Silent Requests:**
Requests flagged with `InferenceRequest.silent = true` evaluate without mutating session turn history or displacing resident conversation states. Skipping Inspector audit records (`InferenceRequest.writesInspectorRow() == false`) is restricted strictly to `ExecutionMode.PRELOAD` and silent voice detection/transcription turns (`silent && audioMemories.isNotEmpty()`); any other request—even if `silent = true`—still writes an Inspector audit row so apps cannot evade audit logging.

### RT-04.7 Auxiliary Modalities in Worker
###### req-rt-04-7
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-rt-04-7) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-015`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Audio and image execution moved into worker; pre-diffusion TEXT eviction verified.
**Summary:** Auxiliary Modality Migration (Sherpa, Piper, SD, QNN)
All native auxiliary runtimes are instantiated strictly inside `:inference_worker`:

| Engine Target | Modality Tag | Implementation Class | Native Libraries Loaded |
| --- | --- | --- | --- |
| **Streaming STT** | `SPEECH_TO_TEXT` | `SherpaSttEngine` | `libbindx_stt.so`, `libonnxruntime.so` |
| **Batch STT** | `SPEECH_TO_TEXT` | `WhisperEngine` | `libwhisper.so` |
| **Neural TTS** | `TEXT_TO_SPEECH` | `PiperTtsEngine` | `libpiper.so`, `libonnxruntime.so` |
| **Image Diffusion** | `TEXT_TO_IMAGE` | `QnnEngine` / `StableDiffusionEngine` | `libbindx_qnn.so`, `libcdsprpc.so`, `libQnnHtpV79Skel.so` |

* **Daemon Purity & Pure Transform Boundary:**
The daemon brokers the public AIDL call, consent, and Room audit, but never constructs auxiliary engines or loads their native libraries. Diagnostic probes invoke internal `runDiagnostic` in the worker. Furthermore, both `:bindx-service` and `:inference_worker` maintain zero imports of Android hardware audio APIs (`android.media.AudioRecord`, `android.media.AudioTrack`, `android.media.AudioManager`, `android.media.audiofx.AcousticEchoCanceler`, `android.media.audiofx.NoiseSuppressor`). Engines interact strictly with raw `ByteBuffer` memory-mapped buffers or standard I/O streams.

* **Audio Streaming Handshake (Lane 4):**
On `startAudioSession(sessionId)`, the daemon allocates a circular `SharedMemory.create("bindx_audio_ring", 65536)` (~64 KB) ring buffer. The daemon provides read/write access to `:audio-duplex` and passes a read-only descriptor (`PROT_READ`) to `:inference_worker`. The client library signals audio delivery via atomic index pings (`advanceAudioWritePointer(bytesWritten)`, <1 KB AIDL), eliminating double-hop `AudioChunk` Binder parcel forwarding. The daemon tracks audit byte metrics and writes `stt_audio/session_*.wav` files when Keep User Voice is enabled without copying audio parcels across process boundaries.

* **Streaming Transcripts:**
Interim recognition tokens emit across `onPartialTranscript()` to the daemon, which forwards them directly to the spoke's `onPartialToken()` callback. A Sherpa load failure invokes `onError` and does not fall back to Whisper.

* **Batch STT Transport:**
Batch STT executes via `executeInference` with modality `STT`: Whisper writes transcripts on Lane 2, and prompts $\ge 800\text{ KB}$ use `largePromptPipe`.

* **Diffusion Mutual Exclusion & Progress:**
Prior to launching Hexagon NPU image diffusion, the daemon evaluates dynamic headroom via `PermissibleFootprint` and pre-flight graph size queries: if the candidate diffusion footprint exceeds permissible headroom, the daemon issues an explicit `unloadResident("TEXT")` to guarantee that text LLM weights and multi-graph UNet binaries never collide in memory ([`ENG-07.1`](SPEC_ENG.md#req-eng-07-1), [`ENG-07.2`](SPEC_ENG.md#req-eng-07-2), [`TTS-03.2`](SPEC_TTS.md#req-tts-03-2)). Complete image generation, token delivery, and preview specifications are canonically defined in [`SPEC_IMAGE.md`](SPEC_IMAGE.md).

* **Neural TTS Warm Sessions:**
TTS maintains a warm `OrtSession` across sentence chunks of the same voice ([`TTS-03.2`](SPEC_TTS.md#req-tts-03-2)), requires the adjacent `.onnx.json` sidecar, and reports the synthesized WAV in `auditJson` (`audioFile`, `audioBytes`), which the daemon stores as the typed `audioUri` / `audioBytes` audit columns (no bracketed audio text in `responseText`). Switching voices triggers `unloadResident("TTS")`. Frame tag `0x03 COMPLETE` sets `completionTokens` to the number of `0x01` chunks written.

* **Memory Trimming & Native Flags:**
On `ComponentCallbacks2.onTrimMemory()` at `TRIM_MEMORY_RUNNING_LOW` or above, the daemon calls `unloadResident("ALL")` and `trimMemory` only if the worker is bound. `stable-diffusion.cpp` stays gated behind `bindx.buildSd=false` ([`INFRA-10`](SPEC_INFRA.md#req-infra-10)).

* **Verification Evidence:**
Slice 3 phone-checked on physical Samsung Galaxy S25 Ultra (SM-S938U) on 2026-10-02: Piper cold-loaded `en_US-ryan-medium` and subsequent sentences reused the warm session; Sherpa NeMo returned live partial transcripts; QNN SD 1.5 generated imagery after text LLM eviction without daemon engine logs; Whisper Tiny verified in worker. Full JVM regression suite (`:bindx-service:testDebugUnitTest --tests org.bindx.runtime.*`) passes (161 tests, 0 failures).
