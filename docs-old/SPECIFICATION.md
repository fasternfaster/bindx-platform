# On-Device AI Ecosystem: Master Architecture Specification

This is the **only** product-capability spec for the monorepo (Hub, SDK, Manager, samples). Module READMEs point here; do not fork mini-specs.

**Status tags** on living rules: *Current: now | stub | broken | deferred.* **Desired** is the rule we build toward. Traceability: [`docs/TRACE.md`](TRACE.md). What to do today: [`IN_PROGRESS.md`](../IN_PROGRESS.md) + [`TODO.md`](../TODO.md).

## 1. System Topology & Separation of Concerns

The ecosystem decouples on-device AI capabilities across three distinct applications to isolate security risks, comply with strict Google Play policies, and prevent multi-gigabyte storage duplication:

```
┌────────────────────────────────────────────────────────────────────────┐
│                        Third-Party Spoke Apps                          │
│                   (Dependencies: hub-client-sdk.aar)                   │
└───────────────────────────────────┬────────────────────────────────────┘
                                    │ 1. AIDL (Binder IPC)
                                    ▼
┌────────────────────────────────────────────────────────────────────────┐
│                        App 1: BindX (Daemon)                          │
│                      Package: org.bindx.runtime                         │
│                    Manifest: ZERO INTERNET PERMISSION                  │
│                                                                        │
│ • Local gatekeeper & app consent engine (UID + Cert SHA-256)           │
│ • Master modality kill switches (Text, Audio, Vision, Image Gen)       │
│ • SAF persistent storage consumer (reads via ParcelFileDescriptor)     │
│ • In-memory native execution runtime (llama.cpp, LiteRT via mmap)      │
│ • Automatic idle unloading (45s timer) & Android OOM watchdog          │
└───────────────────────────────────┬────────────────────────────────────┘
                                    │ 2. AIDL Bridge (Cloud Route Only)
                                    ▼
┌────────────────────────────────────────────────────────────────────────┐
│                   App 2: AI Model & Cloud Manager                      │
│                      Package: org.bindx.manager                        │
│                       Manifest: HAS INTERNET                           │
│                                                                        │
│ • Catalog discovery & background downloader (WorkManager)              │
│ • Writes .gguf/.onnx + .json sidecars to User SAF folder               │
│ • Android Keystore API vault (Gemini, Claude, OpenAI keys)             │
│ • Cloud inference fallback gateway (translates AIDL to HTTPS SSE)      │
│ • Ephemeral & optional: can be uninstalled without losing models       │
└────────────────────────────────────────────────────────────────────────┘
                                    │
                                    ▼ (Optional Power Extension)
┌────────────────────────────────────────────────────────────────────────┐
│                     App 3: Agentic Action Harness                      │
│                      Package: com.bindx.harness                        │
│                                                                        │
│ • High-privilege manifest (Accessibility, Overlay, Screen Capture)     │
│ • Floating HUD with Emergency Kill Switch & action confirmation cards  │
│ • Screen inspection via VoiceInteractionService or MediaProjection     │
│ • Isolated in its own APK to protect Hub/Manager from Play Store bans  │
└────────────────────────────────────────────────────────────────────────┘
```

---

## 2. Core Application Specifications

### App 1: BindX (`org.bindx.runtime`)
* **Network Boundary:** Completely omits `android.permission.INTERNET`. Provably air-gapped; cannot leak prompt or inference data to any network socket.
* **Storage Footprint:** ~35 MB base APK. Bundles zero weights. Loads models strictly via user-granted Storage Access Framework (SAF) tree URIs.
* **Security & Auth:**
  * Uses `Binder.getCallingUid()` and package manager signature extraction (`GET_SIGNING_CERTIFICATES`) to resolve caller identity cryptographically.
  * Prompts the user with an authorization dialog on first bind with granular duration settings (*"Session"*, *"24 Hours"*, *"Always"*).
  * **Dynamic Modality Consent Escalation**: If an application already authorized for one capability (e.g. `TEXT_LLM`) requests an unapproved modality (e.g. `TEXT_TO_IMAGE`), the Hub automatically surfaces a runtime consent prompt with Hugging Face task taxonomy tags and merges granted permissions into the caller's record.
  * Manages daily token quotas, modality permissions, and historical audit logs in a local Room database. Instantaneous revocation blocks subsequent calls immediately.
* **Modality Kill-Switches:** Master hardware toggles let users disable entire pipelines (`Text LLM`, `Audio STT/TTS`, `Vision`, `Image Gen`). Disabling a modality immediately unmaps resident memory and rejects spoke requests with `ERROR_MODALITY_DISABLED` (405).
* **Native Memory Management:** Maps models into virtual memory using POSIX zero-copy `mmap(MAP_PRIVATE)` on detached native file descriptors (`pfd.detachFd()`). Automatically unmaps resident memory on `ComponentCallbacks2.onTrimMemory()`, after 45 seconds of idle inactivity, or via sequential eviction before launching heavy diffusion workloads.

### App 2: Model & Cloud Manager (`org.bindx.manager`)
* **Network Boundary:** Holds `android.permission.INTERNET` and `FOREGROUND_SERVICE_DATA_SYNC`.
* **Download Destination:** Downloads `.gguf` / `.onnx` weight binaries and metadata sidecar `.json` files directly into the user's selected SAF document tree (`/Documents/Models/`).
* **Clean Uninstallation:** Because models live in shared user storage, users can download models, configure sidecars, and uninstall this app. The BindX daemon continues running offline uninterrupted.
* **Cloud API Gateway:** Stores third-party API keys (Gemini, Claude, OpenAI) encrypted in `EncryptedSharedPreferences` backed by the Android Keystore. Exposes a private AIDL service protected by `android:protectionLevel="signature"` to stream cloud completions if local hardware is throttled or cloud routing is requested.

### App 3: Agentic Action Harness (`com.bindx.harness`)
* **Role:** Optional power extension for screen automation, UI understanding, and device actions.
* **UI Structure:** A persistent floating pill (`SYSTEM_ALERT_WINDOW`) displaying current agent status, action confidence, and human-in-the-loop approval cards (`[Approve]`, `[Skip]`, `[Abort]`).
* **Screen Ingestion:** Uses Android's official `VoiceInteractionSession` (Assistant API) for structured accessibility node capture, falling back to `MediaProjection` or `AccessibilityService` when necessary.
* **Execution:** Taps and gestures can be injected via `AccessibilityService.dispatchGesture()` or wirelessly via local Shizuku (ADB) integration.
* **Isolation Strategy:** Packaged in its own standalone APK so high-privilege accessibility permissions do not jeopardize Play Store distribution of the core Hub or BindX Manager.

---

## 3. IPC, Data Transport & 1MB Binder Handling

Standard Android Binder transactions fail with `TransactionTooLargeException` if payloads approach 1 MB. The ecosystem handles IPC data across four standardized lanes:

| Data Type | Payload Size | Transport Strategy | Implementation Details |
| :--- | :--- | :--- | :--- |
| **LLM Output** | Unbounded | Streaming AIDL Callback | `IInferenceCallback.onToken(String token)` streams individual tokens or adaptive 25ms micro-batches. |
| **Generated Images** | 20–60 KB | Base64 Data URI via Markdown | `![prompt](data:image/png;base64,...)` emitted via `onToken()`. Decoded directly by spoke UI with zero storage permissions. |
| **Streaming Audio** | ~32 KB/sec | Direct Byte Arrays or `SharedMemory` | 16 kHz 16-bit mono chunks (1–2 sec buffers) stay well under the 1 MB Binder transaction buffer. |
| **Images / Large Files** | > 1 MB | `ParcelFileDescriptor.createPipe()` | Client SDK pumps compressed data through an anonymous POSIX pipe; only the 4-byte integer descriptor crosses Binder. |
| **Raw Bitmaps (Fast)** | Multi-MB | `android.os.SharedMemory` | Zero-copy memory buffer marked `PROT_READ` before passing file descriptor across Binder to Hub. |

---

## 4. Pipeline Orchestration & Edge Boundaries

To prevent the Hub from bloating into an opinionated, unmaintainable monolithic engine, pipeline responsibilities are strictly divided:

### Spoke App Responsibilities
* Microphone hardware lifecycle and audio focus management.
* **Edge Voice Activity Detection (VAD):** Running an embedded micro-model (Silero VAD via ONNX, <2 MB) inside the client app to drop audio silence before sending bytes across IPC.
* Speaker diarization clustering (grouping speaker voice embeddings into named conversation profiles).
* User editing interface, conversation history, and domain-specific prompt engineering.

### BindX Responsibilities
* Raw compute execution runtimes (`whisper.cpp`, `llama.cpp`, `Sherpa-ONNX`, `LiteRT`).
* NPU/GPU context pooling and hardware acceleration routing.
* **Sequential Memory Staging:** Unmapping Whisper before mapping Gemma/Llama to keep peak RAM spikes within device thresholds.

**Desired — no Hub pipeline graph:** Hub does **not** manage multi-step tool DAGs. Spokes sequence calls. Hub only **schedules** those calls: parallel when resources allow, otherwise serial, using call order + RAM/CPU + priority (§25).
*Current: concurrent `Job` map; no resource queue. Interactive binder death **aborts** the job (desired swipe-away is **demote**, §25).*

**Desired — cloud-simple SDK, optional control:** After Hub is ready, a spoke needs no more code than a cloud client (`prompt(text)` + collect tokens). Optional APIs (filters, preferred model, sessions, realtime flag, event stream) exist so power users are not incentivized to ship their own runtime or weights (§9).
*Current: `prompt(text)` works after bind; Chat still owns `connect` / `isInstalled` / retry. `streamEvents(InferenceRequest)` is the control path. `ensureReady` is a stub (§6).*

---

## 5. Modality Map & RAM Composition Rules

The Hub evaluates available models across six core axes:
1. **Text Reasoning** (GGUF / LiteRT)
2. **Speech-to-Text (STT)** (Hub may index Whisper for `prompt(STT)` fixtures; **Chat live voice uses platform `SpeechRecognizer` + privacy notify**. Whisper.cpp batch encoder is **not** the voice loop. Sprint 2: streaming on-device STT — prefer sherpa-onnx Zipformer / RNN-T; not `whisper_full`.)
3. **Text-to-Speech (TTS)** (Piper ONNX — **shipped**; Sherpa-ONNX optional later)
4. **Vision / OCR** (Multimodal vision projectors / OCR engines)
5. **Embeddings** (Sentence embeddings for vector search)
6. **Tool / Action Dispatch** (Function calling / JSON schema output)

### Structured Model Metadata Profile
To make dynamic composition actionable, the Hub scans metadata sidecars (or extracts headers directly from `.gguf` binaries) and stores a structured profile in its internal SQLite registry:

```json
{
  "model_id": "whisper-tiny-q8",
  "engine": "WHISPER_CPP",
  "ram_resident_mb": 180,
  "execution_target": "CPU_NEON",
  "capabilities": {
    "stt": 85,
    "text_reasoning": 0,
    "tts": 0,
    "vision": 0,
    "embeddings": 0,
    "tool_dispatch": 0
  },
  "constraints": {
    "max_audio_seconds": 30,
    "sample_rate_hz": 16000
  }
}
```

### Composite Capability Broadcast (AIDL)
When a Spoke app connects, it queries the Hub's runtime state to determine what features can be surfaced in its own UI:

```kotlin
// In BindX Daemon Service
override fun getSystemCapabilityManifest(): CapabilityManifest {
    val activeModels = modelPool.getResidentModels()
    
    return CapabilityManifest(
        maxTextReasoningScore = activeModels.maxOfOrNull { it.capabilities.textReasoning } ?: 0,
        hasSpeechToText = activeModels.any { it.capabilities.stt > 60 },
        hasTextToSpeech = activeModels.any { it.capabilities.tts > 60 },
        hasVisionProcessing = activeModels.any { it.capabilities.vision > 50 },
        availableMemoryHeadroomMb = systemMemoryMonitor.getFreeRamMb(),
        supportedModalities = activeModels.flatMap { it.supportedModalities }.distinct()
    )
}
```
*If a voice-note Spoke app sees `hasSpeechToText == false`, it can conditionally show a subtle banner: "Voice transcription is offline. Tap to download Whisper Tiny (180 MB)."*

### Additive RAM Formula & Dynamic Dispatcher
$$\text{RAM}_{\text{active}} = \text{RAM}_{\text{OS}} + \sum_{m \in \text{Active}} \left( \text{Weights}_m + \text{KV\_Cache}_m + \text{ScratchBuffer}_m \right)$$

When an inference request arrives, the BindX does not simply query a fixed model. It executes a dynamic multi-tier routing pipeline:

```
                  Incoming InferenceRequest (Modality: TEXT_LLM, RequiresTools: true)
                                           │
                                           ▼
                 ┌──────────────────────────────────────────────────┐
                 │ 1. Filter: Candidate models matching modality    │
                 └─────────────────────────┬────────────────────────┘
                                           │
                    ┌──────────────────────┴──────────────────────┐
                    ▼                                             ▼
       [Model Already in RAM]                        [Model on Disk / Storage]
                    │                                             │
      Can it satisfy constraints?                   Is there sufficient RAM headroom
     (e.g., Tool Score >= 70)                       to mmap without OOM kill?
         /              \                                   /             \
       YES               NO                               YES              NO
        │                 │                                │                │
  [Dispatch to      [Evaluate other                  [mmap & Load     [Evict cold model
   Active Model]     candidates]                      into RAM]        or Reject/Fallback]
```

#### Dispatch Policies
* **Zero-Cost Hot Routing:** If an app requests a simple text completion and both Qwen 0.5B and Gemma 2 2B are available, but Gemma 2 is already memory-mapped from a prior task, the Hub routes to the resident model to avoid cold-start thrashing.
* **Granular Sub-System Splitting (Sequential Pipelining):** If a Spoke requests a full multimodal pipeline (e.g., *"Transcribe this audio, summarize it, and read it back"*), the Hub routes the task sequentially:
  1. `AudioWorker` maps Whisper Tiny (180 MB) $\rightarrow$ Produces string tokens $\rightarrow$ suspends.
  2. `LanguageWorker` passes tokens to Gemma 2B (1.4 GB) $\rightarrow$ Generates summary $\rightarrow$ releases context.
  3. `SpeechWorker` maps Piper TTS (120 MB) $\rightarrow$ Streams audio PCM.
  *Because models run sequentially rather than concurrently, the peak RAM spike never exceeds the single largest active model.*
* **Heavy Modality Mutual Eviction (LLM $\leftrightarrow$ Diffusion):** Generative diffusion models (e.g. BK-SDM-Tiny LCM, 320 MB weights + working tensor buffers) cannot coexist with active LLM KV-caches on 2.5 GB mobile devices. The Hub's `LifecycleManager` forces explicit resident weight eviction (`nativeEngine.unload()`, `evictModel()`) prior to launching diffusion steps. When text generation resumes, weights are remapped on demand.

---

## 6. Onboarding & The 1-Tap "Recipe" Flow

**Desired — SDK-owned, standard copy.** Notifications are handled by the SDK, not copied per spoke. When Hub (helper) and/or an intelligence package is missing, the SDK shows:

> This app uses on-device intelligence and requires a one-time installation of a helper application. You will need to authorize this app and any others once and install the required intelligence package. Continue, or use the app without intelligence.

**Continue** proceeds to install/consent/package. **Use without intelligence** is a first-class callback (degraded spoke UI). Authorize once per app (and other apps once). Hub/BindX Manager satisfy the package; the spoke does not pick a GGUF file.

*Current: stub. `HubClient.ensureReady(AiRecipe)` exists but Chat/Notes do not use it. Missing Hub → Play/toast. Missing model → `REQUEST_CAPABILITY` intent. No Continue-vs-without sheet and no canonical copy.*

The Android OS and Google Play cannot automatically resolve or install external app dependencies. Multi-app onboarding is made nearly frictionless via **Declarative Requirement Recipes** (filters or a suggested model id) passed via Android Deep Links and the Google Play Install Referrer API.

```
┌─────────────────┐       1. Lacks Model        ┌───────────────────────┐
│    Spoke App    │ ──────────────────────────► │     BindX Manager     │
│ (e.g. NotesApp) │                             │ (Modal Bottom Sheet)  │
│                 │ ◄────────────────────────── │                       │
└─────────────────┘      3. Auto-return on      └───────────────────────┘
                           Download Complete                │
                                                            │ 2. One Tap
                                                            ▼
                                                [ Download & Authorize ]
```

### 1. Declarative Recipe Specification
The client SDK exposes a declarative builder for Spoke developers:

```kotlin
val summarizerRecipe = AiRecipe(
    requiredModality = Modality.TEXT_LLM,
    minTier = Tier.MEDIUM,
    suggestedModelId = "gemma-2-2b-it-q4",
    callingAppName = "Offline Notes",
    purpose = "Enables offline meeting summaries without sending data to the cloud."
)
```

### 2. Passing the Recipe Across Apps
* **Case A: BindX Manager Is Already Installed (Direct Intent):**
  ```kotlin
  val intent = Intent("org.bindx.manager.action.FULFILL_RECIPE").apply {
      setPackage("org.bindx.manager")
      putExtra("EXTRA_RECIPE_MODALITY", recipe.requiredModality.name)
      putExtra("EXTRA_SUGGESTED_MODEL", recipe.suggestedModelId)
      putExtra("EXTRA_CALLING_APP_NAME", recipe.callingAppName)
      putExtra("EXTRA_PURPOSE", recipe.purpose)
  }
  activityResultLauncher.launch(intent)
  ```
* **Case B: BindX Manager Is NOT Installed (Google Play Referrer):**
  ```kotlin
  val encodedRecipe = URLEncoder.encode(
      "model=${recipe.suggestedModelId}&modality=${recipe.requiredModality}&app=${recipe.callingAppName}",
      "UTF-8"
  )
  val playStoreUri = Uri.parse("https://play.google.com/store/apps/details?id=org.bindx.manager&referrer=$encodedRecipe")
  context.startActivity(Intent(Intent.ACTION_VIEW, playStoreUri))
  ```
  *When installed and opened for the first time, BindX Manager queries the Google Play Install Referrer API, parses the query string, and immediately launches the setup sheet for that exact model.*

### 3. BindX Manager "Fulfill Recipe" Modal UI
Instead of dumping the user into the full catalog, the BindX Manager displays a focused dialog:

```
┌────────────────────────────────────────────────────────┐
│  Notes App Setup                                       │
│                                                        │
│  "Offline Notes" needs a language model for:           │
│  • Enables offline meeting summaries without sending   │
│    data to the cloud.                                  │
│                                                        │
│  Recommended Model:                                    │
│  📦 Gemma 2 2B (4-bit quantized)                       │
│  💾 Download Size: 1.4 GB                              │
│  ⚡ Hardware Fit: Excellent (Snapdragon 8 Gen 2)       │
│                                                        │
│  [ Download & Continue ]               [ Cancel ]      │
└────────────────────────────────────────────────────────┘
```
When the user taps **Download & Continue**:
1. Manager starts a foreground service download with a live progress bar.
2. Once the `.gguf` and `.json` sidecar land in the SAF folder, it registers approval in BindX.
3. It sets `setResult(Activity.RESULT_OK)` and calls `finish()`.
4. The user is instantly returned to the Spoke App, where the feature triggers seamlessly.

### Comparison of Onboarding Approaches

| Approach | User Steps | Friction Points | Play Store Safety |
| :--- | :--- | :--- | :--- |
| **Manual Catalog** | 7–9 steps (Search app, install, open manager, search model, pick Q4 vs Q8, return) | High drop-off; user gets lost in technical jargon. | 100% compliant |
| **Recipe via Deep Link / Referrer** | 2 taps (Install Manager $\rightarrow$ Tap "Download & Continue") | Minimal; user sees immediate context and explanation. | 100% compliant |
| **Bundled Installer / Silent APK** | 1 tap | Requires rooting or device admin permissions. | Immediate Play Store ban |

---

## 7. First-Time Setup & Storage Management

### Zero APK Weight Bloat
* The BindX APK **ships with zero model weights** to keep the base download tiny (~35 MB).
* Initial setup requires a clear user download choice:
  * **Option 1: Quick Starter Pack ("Blue Pill")**: 1-tap download of an ultra-compact, high-utility nano model (~200–300 MB, e.g. SmolLM2 360M or Qwen 2.5 0.5B). Best for fast onboarding on constrained storage.
  * **Option 2: Full Power Suite ("Red Pill / Go for broke")**: Batch downloads the complete recommended suite (Chat LLM + Whisper Audio + Embeddings) for users with ample storage who want all modalities enabled immediately.
  * **Option 3: Custom / Live Marketplaces**: Live filterable browser querying Hugging Face Hub directly.

### Model Viewing & Deletion (Both Apps)
Users have full agency over storage across both applications:
* **In BindX:** Settings $\rightarrow$ Installed Models list shows filename, tier, modality, resident state, and disk space occupied. Includes a **Delete** icon with confirmation dialog that unmaps the file and deletes it from user SAF storage.
* **In BindX Manager:** Installed Models tab displays local files with storage size, active status, and one-tap **Delete / Free Space** action.

---

## 8. Google Play Compliance Safeguards

* **No Dynamic Code Loading (DCL):** Native runtimes (`.so`) are pre-compiled in APKs; downloaded files are strictly static model weights (`.gguf`, `.onnx`, `.task`).
* **No Broad Storage Permissions:** Uses the Storage Access Framework (`ACTION_OPEN_DOCUMENT_TREE`), avoiding the restricted `MANAGE_EXTERNAL_STORAGE` permission.
* **No `QUERY_ALL_PACKAGES` in Hub:** The Hub determines caller identity on-the-fly via `Binder.getCallingUid()`.
* **No Background Runaway:** Uses on-demand bound services (`BIND_AUTO_CREATE`) and standard `FOREGROUND_SERVICE_DATA_SYNC` for downloads.

---

## 9. Architectural Invariant: Strict Single-Hub Routing & No Client-Side Cloud Bypass

A foundational architectural requirement of the BindX ecosystem is:
> **"If an app uses AI, it must do it all through BindX so everything can be logged, audited, and controlled. Direct client-side bypass to cloud models is strictly prohibited."**

1. **Anti-Pattern (Bypass):** A spoke application containing its own cloud API keys or networking logic to route prompts directly to third-party cloud LLMs (e.g. Gemini, OpenAI, Anthropic). This bypasses daemon consent, evades token quotas, violates zero-internet verification, and blinds the user audit log.
2. **Authorized Path (Hub Gateway):** If a spoke application desires or permits cloud fallback, it requests it through the BindX daemon. If the user and policy permit cloud fallback, the BindX daemon delegates the request to the BindX Manager's `CloudGatewayService` over signature-protected IPC. The prompt and route are logged by BindX in the local audit database (`AuditLogEntity`).
3. **Permissible Edge Exception:** Micro-embedded on-device models (< 5 MB) running locally inside the spoke app process strictly for pre-IPC sensor classification (such as Silero VAD or voice vs. noise detection) are permitted to operate standalone without routing through BindX.
4. **No incentive to ship a private runtime:** The user owns the device; Hub manages inference. Optional micromanage APIs (§4, §18) must be rich enough that a spoke has no reason to bundle llama.cpp / Whisper / a second copy of the same GGUF. Direct client-side engines (except the <5 MB edge exception) are an anti-pattern equal to cloud bypass.

---

## 10. Conversational State, Branching Trees & Lossless Memory Compression

To support advanced reasoning and non-linear exploration, spoke applications utilize tree-based conversational structures rather than flat linear message lists:

1. **Conversation Tree (`ConversationTree`):** Every message turn is a `MessageNode` with a `nodeId`, `parentId`, and zero or more `childrenIds`. Editing an earlier prompt does not destroy subsequent history; it spawns a new alternative branch.
2. **Branch Switching UI:** Assistant turns on branch points display an inline navigator (`< 2 / 3 >`) allowing instant switching between alternative generated branches.
3. **Context Speedometer Gauge:** Displays real-time context token usage against the model's active window limit (`maxContextTokens`, e.g. 2048).
4. **Lossless Memory Compression:** When context approaches saturation (> 70%), the user or system triggers compression. Older conversational turns are distilled into a compact `Context Memory Anchor` node (`route = "Context Memory Anchor"`), freeing 80%+ of the active context window while retaining essential semantic state.
5. **Hub session ids (SDK-owned):** The SDK assigns a `sessionId` when the client is initiated if the app omits one (new UUID per initiation). Apps may **start a new session** or **continue** an old one. Sub-sessions use a **branch id** plus a **parent session** reference on the Hub request so Inspector can group them. Spoke Chat’s local `ConversationTree` stays spoke-owned; it must pass Hub `sessionId` / parent / branch instead of leaving Inspector session empty.
   *Current: Chat mints its own UUID and passes it. SDK `sessionId` null stays null on the parcel. No `parentSessionId` / `branchId` on `InferenceRequest`.*

---

## 11. Privacy-First UI & Subtle Badging

Informing users about model privacy must be clear and reassuring without screaming:
1. **Visual Language:**
   - `🛡️ On-Device`: Green chip / badge (`#1B3828` background, `#81C784` text). Denotes 100% private, offline, zero-network inference.
   - `☁️ Internet / Cloud`: Amber chip / badge (`#3E2723` background, `#FFB74D` text). Denotes inference routed via the BindX Manager cloud gateway.
2. **Model Selector Cards:** Detail model parameters, file size, quantization level, and privacy guarantee.
3. **Assistant Turn Badges:** Every generated message displays its exact execution route (e.g., `🛡️ ModelName (CPU)` or `☁️ Cloud Gateway`).

---

## 12. Continuous Voice Mode & Multimodal Overlay

1. **Continuous Voice Pipeline:** Real-time conversational speech interface styled after Gemini Live. Features a dynamic sinusoidal multi-layer waveform rendered via Jetpack Compose `Canvas` reacting to microphone RMS levels.
2. **Interruption Protocol (interim):** Tap-to-stop only while Piper TTS is playing. Do **not** enable speak-over / barge-in cut-in until it is smooth without ongoing trial-and-error.
3. **Duplex / speak-over (deferred):** Treat as a **VoIP call to a local brain**, not platform `SpeechRecognizer` + `TextToSpeech`. Requires communication-mode PCM duplex (`MODE_IN_COMMUNICATION`, shared-session `AudioRecord`/`AudioTrack`, HW AEC ± WebRTC AEC3), always-on mic (never stop record when TTS starts), Silero VAD barge-in on post-AEC audio, streaming STT (Parakeet/Zipformer — not Whisper in the live loop), sentence-streaming Piper/Kokoro PCM, and a generation-id state machine (`LISTENING`/`THINKING`/`SPEAKING`). Full design notes: **§23** and ROADMAP Task 9.4. Schedule **after other modalities and core app stability**.
4. **Persistent HUD:** Voice overlay displays live model type pill, context speedometer, user transcript, and streaming AI transcript (thinking stays silent; answer speaks promptly).
5. **Multimodal Attachment Hooks:** Camera and document buttons remain accessible during voice mode without dropping the session.

## 13. Multi-Language Syntax Highlighting Engine

Code generated by on-device models is rendered with high-fidelity syntax highlighting:
1. **Pure Kotlin / Compose Implementation (`SyntaxHighlighter`):** Tokenizes code into `AnnotatedString` with `SpanStyle` styling with zero external library overhead or KSP requirements.
2. **VS Code Dark+ Palette:** Colored tokens for keywords, types, strings, numbers, comments, functions, constants, properties, and HTML/XML tags.
3. **Supported Languages (18+):** Kotlin, Java, Python, JavaScript, TypeScript, C, C++, Rust, Go, SQL, Bash/Shell, HTML, XML, CSS, JSON, YAML, Swift, Ruby, PHP.
4. **Interactive Code Surface:** Encased in a rounded, bordered card with uppercase language badge, 1-tap clipboard copy button, and horizontal scrolling.

---

## 14. Hierarchical Conversation Inspector (Audit Logs)

The BindX daemon provides a transparent, chat-first 3-level audit inspection interface:

1. **Level 1 (App Rollup Table):** Collapsible card of connected apps by recent activity (message counts, sessions, last used).
2. **Level 2 (Session Browser):** Distinct conversation sessions with timestamps and turn counts.
3. **Level 3 (Chat-first Transcript):** Default view mirrors Spoke Chat history — **TEXT_LLM is the main conversation log**:
   - User / assistant text bubbles from TEXT_LLM turns.
   - Consecutive TTS sentence chunks **attach** to the related assistant text turn (same Hub `sessionId` as the chat).
   - STT, when present on Hub, attaches as optional preceding voice meta on the user turn.
   - **Filter chips** (single row, visually consistent): Think · System · Voice. Selected = hide that layer (same on/off chrome for all three — no special "Voice off" label). Chip icons/colors match the Think (psychology / `#FFD54F`), System (settings / `#80D8FF`), and Voice (speaker / `#81C784`) blocks in the transcript. A short hint ("Filters — tap to hide…") explains the chips.
   - **Voice OFF (default):** hide **all** TTS/STT text chrome (model tags, details panel, meta). Keep **speak / replay controls** visible after TEXT_LLM when TTS or retained STT audio exists.
   - **Voice ON:** show all TTS/STT details **already expanded** (no extra "TTS Details" tap). Include model/route, full chunk text (no truncation), duration, and tokens/sec. If the headline rate averages multiple chunks, label it **Avg tokens/sec**.
   - **Speak controls always visible:** play / pause / restart for attached TTS (and STT when a retained WAV exists) show on TEXT_LLM turns **regardless of Voice filter state**. The Voice chip must never hide the speak bar or the text transcript.
   - Orphan TTS/STT rows (no linked text turn) are treated as details-oriented and stay hidden unless Voice details are shown (they still include a speak bar when opened).
   - **TTS details:** full spoken chunk text and file paths with wrap/scroll (no ellipsis truncation). Show durationMs and tokens/sec (from audit `completionTokens` + `durationMs`; `N/A` when missing).
   - **STT details:** model/route, durationMs, tokens/sec, transcript text, and replay on the **user turn** when Hub retained mic audio. When Keep user voice is off, still show transcript + metrics if present, but no mic WAV.
   - Session / transcript header shows the **launching app's launcher icon** (package that started the session), not a generic mark. Inspector turn chrome does **not** show a decorative shield next to model names (the Hub mesh icon already encodes on-device vs cloud).
   - Route badging, thinking traces (tolerant of mangled/unclosed Gemma tags), system prompt toggle, and multi-model ancestral context card.
4. **Session linkage requirement:** Spoke apps must pass the same `sessionId` on TEXT_LLM, TTS, and STT Hub requests so Inspector can compose one chat-like timeline. If they omit it, the SDK mints one for that client instance (§10). Parent/branch ids, when present, are stored on the audit row.
   *Current: omitted `sessionId` yields an empty Inspector session. Orphan STT/TTS rows still follow Voice-chip rules above.* Chat live voice is platform SpeechRecognizer and never hits Hub STT; Chat must submit an STT-shaped row via `HubClient.recordSpokeAudit` (transcript + optional `data:audio` WAV) with that `sessionId`. Hub stores it through `AuditRetention.retainSttAudioForAudit` when Keep user voice is on. Hub `prompt(modality=STT)` (Whisper fixture / TestControl) is audited by Hub when used. **Mic exclusivity:** do not open a parallel `AudioRecord` while `SpeechRecognizer` is listening (sidecar capture steals the mic and breaks platform STT). Prefer `onBufferReceived`, recognizer `GET_AUDIO` URI, and/or barge-in preroll captured *before* platform recognition. `recordSpokeAudit` requires an already-authorized spoke (any modality such as TEXT_LLM/TTS) — it must not demand STT in `allowedModalities`.

## 15. Zero-Trust Consent & Full-Width Security Dialog

To safeguard user privacy without degrading user experience, BindX implements a zero-trust authorization architecture:

1. **Zero Preset Default:** Fresh installations ship with zero pre-authorized packages. Any new connection attempt by a spoke application triggers an authorization challenge.
2. **Dual-Channel User Prompting (one heads-up, one dialog):**
   - **Interactive Foreground Popup:** When a spoke app requests access, BindX launches `ConsentActivity` in the foreground (coalesced ~450ms so rapid multi-modality probes become a single sheet).
   - **Heads-Up System Notification:** High-priority notification (`IMPORTANCE_HIGH`) with the **spoke launcher icon** (large icon) and **friendly app label** first — never lead with the raw package name (package may appear secondary/small).
3. **Single Multi-Modality Consent Batch:** Rapid `hasCapability` / `getAvailableModels` / inference probes for the same package accumulate into one pending modality list (e.g. `TEXT_LLM` + `TTS` + `STT` when Spoke Chat asks for them). Approving once merges **all** listed modalities into `AuthorizedApp.allowedModalities`.
4. **Factual Have / Need Inventory (not cheerleading):** For each requested modality the consent sheet shows Hub’s installed-model inventory:
   - **Ready — {model display name}** when a matching available model exists.
   - **Needs download — add from Models** when none is installed.
   - Primary CTA: **Approve**. When any modality needs a model: **Approve & add missing models** (grants access, then opens Hub Models wishlist and BindX Manager if installed).
5. **Full-Width Translucent Design + insets:** `Theme.BindX.Dialog` utilizes `android:Theme.Material.NoActionBar` with a translucent window; the card uses safe-drawing window insets and a max height so primary actions stay above system navigation. Capability badges (e.g., `Text Generation`, `Automatic Speech Recognition`) use shared color-coded `ModalityChip`s (`maxLines = 1, softWrap = false`) — same chips on Apps tab and the permissions editor.
6. **Actions-first consent (next-next-next):** **Deny / Approve** (and **Approve & add missing models** when inventory needs downloads) sit at the **top** of the sheet under the app header; modality Have/Need list and duration options scroll below so first-run auth does not bury OK behind bottom nav.
7. **Granular Access Duration** (UI order: **Always → 24h → 7d → Session**):
   - **Always:** Persistent trust recorded in Room database until explicitly revoked.
   - **24 Hours:** Access remains valid for daily workflows, automatically expiring the following day.
   - **7 Days:** Access remains valid for one week, then re-prompts.
   - **Current Session:** Access expires when the spoke app closes or after 15 minutes of inactivity.
   - **Default = Always**, tunable in Hub Settings → **Default Consent Duration** (Always / 24h / 7d / Session). Pref key `consent_default_duration_hours` in `ai_hub_prefs`.
8. **Instantaneous Revocation Semantics:** Clicking **Revoke** on any connected application in BindX immediately deletes its database record by package name. Subsequent IPC calls from that package are instantly blocked with `ERROR_UNAUTHORIZED` (401) and generate a new authorization challenge.
9. **Default grant-all:** When asking for authorization, the default is to **grant all requested modalities**. Users can uncheck. Hub Settings can change that default (alongside Default Consent Duration).
   *Current: Always duration + multi-modality batch merge on Approve. No Hub setting for “grant-all vs ask each modality.”*
10. **Modality disable:** Users can disable a whole modality **globally** (kill switches) or **per app** (`allowedModalities`).
    *Current: now — `ModalitySwitchesCard` + Apps permissions. `ERROR_MODALITY_DISABLED` (405).*

---

## 16. Consolidated Storage Architecture & External Folder Ingestion

To keep on-device storage organized and eliminate UI clutter:

1. **Consolidated Model Storage Section:** BindX replaces fragmented storage buttons with a unified **Model Storage Directories** card displaying active directory counts, internal system paths, and connected external folders.
2. **Single-Action Add & Rescan:** Users configure additional storage locations via a single **Add Model Folder** action (via Storage Access Framework `ACTION_OPEN_DOCUMENT_TREE`) accompanied by a **Rescan** trigger that discovers newly added GGUF weights.
3. **External Model Ingestion:** Quick links directly navigate to Hugging Face and LM Studio.
4. **Desktop-to-Device Push Pipeline (`install-and-run.bat`):** Option `[14] Push Local GGUF Model to Emulator` automates pushing GGUF weights and sidecar metadata from PC/LM Studio (`.lmstudio/models/...`) directly to the emulator's app storage (`/sdcard/Android/data/org.bindx.runtime/files/models/`), enabling seamless local model testing.

---

## 17. Multi-Capable Local Inference Engine Architecture (LM Studio for Mobile)

The long-term vision of BindX is to serve as a **multi-capable local inference engine**—analogous to LM Studio on desktop, but natively engineered for mobile hardware constraints:

```
┌────────────────────────────────────────────────────────────────────────┐
│                        BindX Native Engine Core                       │
│                                                                        │
│  ┌──────────────────────┐ ┌──────────────────────┐ ┌────────────────┐  │
│  │   LLM Text Engine    │ │  Whisper STT Engine  │ │  Piper TTS     │  │
│  │     (llama.cpp)      │ │    (whisper.cpp)     │ │    (ONNX)      │  │
│  └──────────┬───────────┘ └──────────┬───────────┘ └────────┬───────┘  │
│             │                        │                      │          │
│  ┌──────────┴───────────┐ ┌──────────┴───────────┐          │          │
│  │ Vision Projector     │ │ Diffusion / Image    │          │          │
│  │ (SmolVLM / Moondream)│ │ (stable-diffusion)   │          │          │
│  └──────────────────────┘ └──────────────────────┘          │          │
│                                                             │          │
│              ▼                       ▼                      ▼          │
│ ┌────────────────────────────────────────────────────────────────────┐ │
│ │          Sequential Memory Stager & Thread Governor                │ │
│ │  • Parallel multi-threaded execution for independent modalities   │ │
│ │  • Sequential RAM staging to eliminate concurrent OOM spikes       │ │
│ │  • Dynamic model switching mid-session with context preservation   │ │
│ └────────────────────────────────────────────────────────────────────┘ │
└────────────────────────────────────────────────────────────────────────┘
```


### Current Model Engine Support Matrix (Snapdragon 8 Elite / SM8750 Baseline)

| Format | Engine Implementation | Runtime Module | Primary Hardware Target | Acceleration Preference | SM8750 Throughput / Latency | Supported / Tested Models |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **`.litertlm`** | `LiteRtLlmEngine` (Google LiteRT-LM 0.17+) | `:engine-litert` | Qualcomm Adreno 830 GPU (`libOpenCL.so` / MLDrift) | `AUTO`, `PREFER_GPU`, `PREFER_NPU`, `CPU_ONLY` | **42.9 tok/s** (~23 ms/tok) on GPU; **31.7 tok/s** on CPU; **15.5 tok/s** on NPU compiler plugin | `gemma-4-E2B-it.litertlm`, `gemma-4-E4B-it.litertlm` |
| **`.gguf`** | `LlamaEngine` (native `bindx_llama` / llama.cpp) | `:bindx-service` | Multi-core ARM CPU (NEON / KleidiAI) | `AUTO`, `CPU_ONLY` | **81.8 tok/s** (Qwen 0.5B); **28–35 tok/s** (Gemma 2B Q4_0); **45 tok/s** (Bonsai 1.7B) | `qwen2.5-0.5b-instruct-q4_k_m.gguf`, `gemma-4-E2B_q4_0-it.gguf`, `Bonsai-1.7B-Q1_0.gguf` |
| **`.bin` / `.serialized.bin`** | `QnnEngine` (Qualcomm QNN 2.22 SDK) | `:bindx-service` | Qualcomm Hexagon HTP v79 NPU | `PREFER_NPU`, `AUTO` | Direct NPU execution (sub-15 ms latency) | Qualcomm AI Hub QNN Context Binaries (`part1_of_4.bin`...`part4_of_4.bin`) |
| **`.onnx` (Audio TTS)** | `SherpaOnnxEngine` / Piper | `:bindx-service` | ARM CPU / NNAPI | Default | Real-time factor < 0.15 (mid-gen streaming) | `piper-en_US-lessac-low.onnx`, `en_US-ryan-medium.onnx` |
| **`.bin` / `.onnx` (Audio STT)** | `WhisperEngine` (`whisper.cpp` / Sherpa) | `:bindx-service` | ARM CPU (NEON) | Default | Batch transcription < 1.2s per 5s audio | `whisper-tiny.en.bin` |

### Acceleration Preference & Hardware Cascade

1. **`AUTO` (Default):**
   - For `.litertlm` bundles: binary is inspected for ahead-of-time (AOT) Qualcomm subgraphs (`TF_LITE_AUX`). If present, routes directly to Hexagon NPU. If absent, routes directly to Adreno GPU via OpenCL. Falls back to multi-core CPU.
   - For `.gguf`: routes to high-efficiency NEON vector CPU (`LlamaEngine`).
   - For `.serialized.bin`: routes to Qualcomm Hexagon HTP NPU (`QnnEngine`).
2. **`PREFER_GPU`:**
   - Targets Qualcomm Adreno GPU OpenCL compute kernels directly (`libOpenCL.so` / MLDrift). Bypasses NPU. Falls back to CPU if GPU driver fails or shaders fail to compile.
3. **`PREFER_NPU`:**
   - Targets Qualcomm Hexagon Tensor Processor (HTP). Ideal for battery conservation and sustained execution without thermal throttling. Falls back to GPU, then CPU.
4. **`CPU_ONLY`:**
   - Disables all accelerator delegates. Forces execution onto CPU cores via multi-threaded NEON / KleidiAI kernels.

### Modular Engine Architecture & Isolation Boundary

1. **`:bindx-common` (Core Abstractions):**
   - Houses engine-agnostic contracts (`InferenceEngine`, `EngineConfig`, `AccelerationPreference`, `HardwareAssetMatrix`, `UriUtils`).
   - Shared across `:bindx-service`, `:engine-litert`, and feature modules.
2. **`:engine-litert` (Google LiteRT-LM Isolation):**
   - Isolates Google's `litertlm-android` AAR and native `liblitertlm_jni.so` runtime into a dedicated submodule.
   - Prevents experimental Kotlin 2.3.0 metadata versions from leaking into the core application runtime.
   - Granted direct linker access to device OpenCL (`libOpenCL.so`), achieving **42.9 tok/s** on Qualcomm Adreno 830 GPU.
3. **Single-APK Architecture & Native Qualcomm FastRPC Discovery:**
   - Evaluated and decommissioned dynamic feature split (`:feature_qnn_htp`) after verifying on-device vendor assets.
   - `QnnEngine.resolveFastRpcSearchPaths(context)` dynamically discovers pre-installed vendor drivers (`/vendor/lib64/rfs/dsp/snap/libQnnHtpV79Skel.so`).
   - Injects `ADSP_LIBRARY_PATH` strictly before `libbindx_qnn.so` initialization, enabling native Hexagon V79 NPU execution while preserving a zero-bloat, single-APK installation workflow without Play Core overhead.
4. **Dynamic Residency Switching:**
   - `InferencePipeline` and `LifecycleManager` monitor active `loadedAccelerationPreference`.
   - Modifying acceleration preferences in the Model Tuning Sheet immediately evicts the active engine and re-loads the new hardware backend without waiting for the 60-second idle timer.
5. **CEM & Background Wake Lock Protection:**
   - `LifecycleManager` acquires an Android `PARTIAL_WAKE_LOCK` (`bindx:inference_wakelock`) during active inference turns.
   - Guards multi-second token generation loops against Android Cached Execution Manager (CEM) suspension when the screen turns off or dims.


1. **Single App / Session Multi-Modality:** A single chat session can seamlessly interweave multiple models and modalities:
   - Voice input transcribed via STT (`whisper.cpp`).
   - Reasoning and conversational generation executed via quantized LLM (`llama.cpp`).
   - Responses verbalized in real time via TTS (`Piper`).
   - Image inputs analyzed via Vision Projector (`SmolVLM` / `Moondream`).
   - Image generation requests dispatched to compact local diffusion models (< 500 MB, e.g., `BK-SDM-Tiny-LCM`).
2. **Parallel Threads & Cooperative Execution:** Independent modalities execute across dedicated background worker threads, allowing continuous audio streaming while token generation is in progress.
3. **Mid-Session Model Switching:** Users can switch the active text model mid-session (e.g. from a compact 0.5B model to a 1.7B model). Spoke Chat preserves the full conversational tree, automatically constructs the ancestral prompt context for the new model, and BindX audits each turn with its corresponding model route.

---

## 18. Model Presentation, Aliasing & Status Feedback Architecture

To ensure models remain accessible to end-users without losing technical fidelity:

1. **User Model Aliasing & Display Naming:**
   - Users can assign friendly display names (e.g. `"Qwen 2.5 Mini"`) to loaded models via BindX.
   - Aliases are stored persistently in client-side key-value preferences.
   - **Technical Metadata Integrity:** Renaming affects display presentation only. Internal IPC identifiers (`modelId`), file descriptors, model architecture tags (`TEXT_LLM • NANO`), context window constraints, and tuning parameters remain completely unaltered in the Model Tuning Sheet and Conversation Inspector.
2. **Engaging Cycling Status Words & Token Stream Hygiene:**
   - Replaces static "Thinking..." indicators or raw technical step tokens (`Step 1/4`, etc.) with cycling status phrases inspired by modern LLM interfaces (*"Imagining..."*, *"Painting canvas..."*, *"Composing structure..."*, *"Refining details..."* for image generation; *"Thinking..."*, *"Reasoning..."*, *"Synthesizing..."*, *"Analyzing context..."* for text reasoning).
   - Intermediate progressive step tokens emitted by diffusion pipelines are filtered from final conversational text streams, ensuring generated media renders as pure images without markdown clutter or completion fluff strings.
3. **What apps may request vs what they get:** A spoke specifies an engine via **optional filters** (modality, family, min context, max size, min tier) and/or a **specific model name**. Hub or BindX Manager **satisfies** that as a hint. The model the user has enabled is **not 100% guaranteed**. Hub returns **model info** on assign (id, displayName, family, tier, context, size, resident, match=`EXACT|FILTER|FALLBACK`) so the app can notify the user if the on-device model is not the one it tested — reducing bad-review risk and avoiding duplicate downloads of the same family.
   *Current: `preferredModelId` or `firstOrNull()` with **silent** fallback. `minTier` is unused in routing. `onRoutingDecided(String)` is a display route, not structured info.*
4. **User-enabled model list:** Users limit which **loaded** models are presented to apps by marking them **enabled/disabled**, **globally or per app**. Disabled models never appear in `getAvailableModels` and are never assigned. `LocalModelEntity.isAvailable` remains “file is readable,” not “user enabled.”
   *Current: missing/broken — no enable flag. Kill switches and per-app modalities exist (§15); per-model allowlists do not.*
5. **Overrides:** The user may switch models or tweak Hub tuning at any time (they own the device). Hub may retune for performance (RAM/OOM). The app is **notified** and **may complain but should not block** inference.
   *Current: Hub UI can retune/switch; no `TuningChanged` / `ModelAssigned` callback to the spoke.*

---

## 19. Storage Topology & Dual-Source Discovery

BindX organizes on-device models across two distinct storage tiers:

1. **Default App Storage (Internal Scoped Directory):**
   - Path: `/Android/data/org.bindx.runtime/files/models/`
   - Purpose: Direct staging location for models pushed via developer tooling (`adb push`), automated desktop scripts (`install-and-run.bat`), and background downloads from the BindX Manager.
   - Permissions: Accessible directly by the daemon process without requiring SAF permission dialogues.
2. **External User Storage (Storage Access Framework Trees):**
   - Path: User-selected folders on internal storage or external SD cards (e.g., `/Documents/Models/`, `/Download/AI-Models/`).
   - Permissions: Persistent read access granted via `ACTION_OPEN_DOCUMENT_TREE` and preserved across device reboots via `takePersistableUriPermission`.
3. **Unified Discovery & Metrics:**
   - The daemon's model scanner simultaneously parses both Default App Storage and all active SAF tree URIs.
   - The UI surfaces active storage locations, item counts, and total disk footprint (e.g., `"1 active • 3 models (705 MB)"`), ensuring users maintain total visibility over their local AI assets.


---

## 20. Data Ownership & Retention (Spoke vs Hub)

Spoke apps and BindX **choose independently** how they keep data. They must not assume a shared media store.

### Spoke Chat (`samples/sample-spoke-chat`)
* Owns **text conversation trees** (persist transcripts / branches locally).
* **Regenerates TTS** on demand for assistant message playback (speaker icon → Hub TTS). Does **not** archive synthesized WAV as chat history.
* **Never stores user voice prompts** (no mic WAV / PCM retained in Chat session storage). User utterances become text nodes only after STT.

### BindX (`org.bindx.runtime`)
* Owns the **audit trail** for transparency and debugging: prompts, responses, routes, tokens, timing, and (when retained) TTS audio artifacts under Hub cache (`tts_audio/`).
* **Configurable retention window** (days; `0` = keep forever) prunes Room audit rows and expired TTS/STT WAV files (`tts_audio/`, `stt_audio/`).
* **Keep user voice** is an explicit opt-in setting (default **off**). When off, Hub must not persist mic/STT audio payloads in audit logs (redact `data:audio` / large PCM via `AuditRetention.sanitizeSttPromptForAudit`). Transcript text and assistant TTS may still be retained per the retention window.
* When Keep user voice is **on**, Hub STT audit rows write the mic payload to `stt_audio/` and store a TTS-style absolute `file:` path hint in `promptText` (`AuditRetention.retainSttAudioForAudit`) so Inspector can replay user voice.
* Spoke Chat live voice STT is **platform `SpeechRecognizer`** (`usesHubStt=false`). Hub Whisper `prompt(STT)` remains a batch/fixture path only (TestControl / `TEST_HUB_STT`); it is **not** the listening loop. Sprint 2 replaces this with true streaming on-device STT (sherpa-onnx Zipformer / RNN-T or equivalent — not whisper.cpp `whisper_full`).
* **Platform speech privacy notify (required):** Whenever STT and/or TTS actually uses the device platform engine (Google/Samsung), Spoke Chat must notify the user (dialog + persistent badge) that audio/transcripts may leave the device. Privacy UX follows the *routing* Chat uses (`usesHubStt` / `hasLocalTts`) — `usesHubStt` is true only when Chat actually sends recognition to Hub STT. Live voice therefore always notifies for STT until Sprint 2. Platform turns call `HubClient.recordSpokeAudit` with the chat `sessionId`, the transcript, and any captured mic WAV (`data:audio/wav;base64,…` from `onBufferReceived` / GET_AUDIO / preroll — never a competing AudioRecord during platform recognition). Keep user voice still gates whether the WAV is retained.
* Inspector playback of generated speech uses Hub-retained TTS files when still on device; user-voice replay uses retained STT files when present. Expired audio shows as unavailable while meta remains.

---

## 21. Product Priority Notes (Living Requirements)

Keep this section, [`TODO.md`](../TODO.md), [`docs/TRACE.md`](TRACE.md), and [`IN_PROGRESS.md`](../IN_PROGRESS.md) updated together. `docs/ROADMAP.md` is a phase archive — do not implement from it.

**Product law:** the user owns the device and manages inference in BindX. Apps request; Hub assigns; users override.

### Shipped behavior (must stay accurate)
1. **Alpha focus:** Hub daemon + Sample Spoke Chat only in CI/Alpha until BindX Manager / Smart Notes re-enabled.
2. **Phone installs:** Release APKs via ADB; shared debug keystore; prefer Minisforum/local assemble over GitHub Actions minutes.
3. **Hub Piper TTS (shipped):** ONNX Piper with content:// JSON sidecars, G2P prosody, warm session, mid-gen sentence streaming, audit WAVs in `tts_audio/`. Chat regenerates TTS; does not store user mic.
4. **Voice interim (shipped):** Tap-to-stop TTS; Chat STT = platform `SpeechRecognizer` + privacy dialog/badge (`usesHubStt=false`); Hub Piper TTS when available. Duplex deferred (§23). Sprint 1 Whisper live-voice experiment **closed as failed** (no partials, 30s encoder window, unusable). Sprint 2 = streaming on-device STT.
5. **Inspector + retention (shipped):** Chat-first transcript; speak bar always when audio exists; Voice chip = expanded details; Think/System/Voice filter chrome; launching-app icon; `recordSpokeAudit` + shared `sessionId`; audit retention days + Keep user voice (§14, §20).
6. **Voice prompt + think salvage (shipped):** Short spoken-only `VOICE_MODE_SYSTEM_HINT` (no think-tag coaching); mid-stream + end salvage into `textBuffer`; Hub audit stores salvaged TEXT_LLM answer for Inspector; single in-app “Preparing…” status (notification separate).
7. **Model-agnostic Chat UX (shipped):** No hardcoded product model-name defaults (`Assistant` fallback). Sample Chat does **not** show a Nano/low-tier “weak model” banner (Nano is supported). If a spoke ever surfaces tier guidance, copy must be first-person for that app (“This app expects…”), never “some apps…”.
8. **Multi-modality consent UX (shipped):** One coalesced consent sheet/notification listing all requested modalities with factual Ready / Needs-download inventory, spoke app icon + label; actions-first layout; Always default (Settings-tunable); shared modality chips on Apps / permissions (§15).
9. **Hub UI polish (shipped 2026-09-14):** Consent duration options ordered Always → 24h → 7d → Session. Apps tab title **Connected Applications** (no “Spoke”); card opens permissions (no redundant Permissions button). Apps permissions + model tuning are matching tall modal dialogs (~88% height) with scroll fade affordance. Models tab has no persistent global sidecar banner (row indicator + tuning sheet only). Model row tap opens tuning; delete keeps confirmation. Memory warning softens vs total RAM (strong ≥~75% total / free+reclaimable headroom; mild info otherwise). Context slider ticks from model-allowed steps; CPU threads default = half of cores clamped [2,8], labeled “Default: N (device)”. Tuning metadata uses `ModalityChip` and lists sidecar JSON filenames when present.
10. **Models / Model Tuning polish (shipped 2026-09-14):** Tuning sheet shows modality **once** (dropdown editor; metadata chip only — no triple “Text Generation”). Save + Cancel share one horizontal weighted row with short equal-weight labels (**Cancel** | **Save**) so text is never truncated. Context presets are **modality-aware** and must not hard-cap at a weak sidecar default of 2048: TEXT_LLM/VISION expose **512…32768** (Edge Gallery–class; higher when `context_window` / `context_length` / `n_ctx` say so) with recommended from sidecar or **4096** when metadata is absent; TTS/STT use 512–2048 (recommend 512). UI shows “Recommended: N”. STT chip label is **Speech Recognition** (compact Models rows: **STT**), not the wide HF “Automatic Speech Recognition”. **Multi-chip convention:** when sidecar has `modalities[]` or comma-separated tags, Models rows / metadata show multiple compact chips; any-to-any / omni → single distinct **Any↔Any** chip. Primary `modality` still drives routing; extras are informational until Hub supports multi-cap routing (`LocalModelEntity.modalitiesCsv`).
11. **Model Tuning sampling (shipped 2026-09-14):** TEXT_LLM/VISION tuning aims for **Edge Gallery–class flexibility**: Max tokens (`n_predict`) 256–32768 (default 2048), Top K 1–100 (default 40), Top P 0–1 (default 0.95), Temperature 0–2 (default 0.8). Persisted per-model in SharedPreferences (`ai_hub_model_tuning`, same pattern as `n_ctx` / threads). Hub `InferencePipeline` applies saved prefs for TEXT_LLM: `n_ctx` + threads on `loadModelNative` (no longer hardcoded 2048/4); temperature + maxTokens + top_k + top_p through `NativeLlamaEngine.generate` → JNI `generateTokens` (no longer hardcoded top_k=40 / top_p=0.9 / temp=0.7).
12. **Model Tuning plain-English UX (shipped 2026-09-14):** Primary knobs use everyday labels + short help (conversation memory / processing power / longest answer). Sampling knobs (Creativity / Word choice variety / Answer focus) live under collapsed **Advanced (optional)** with tiny gray technical aliases (`temperature` / `top_k` / `top_p`). Ranges, presets, prefs wiring, and Cancel|Save unchanged.

### Next priorities
See `IN_PROGRESS.md` (the one active feature) and `docs/SPRINTS.md`. One feature at a time; Lev evaluates and approves the next.

### Docs sync
New product talk from Lev folds into the matching SPEC section **in the same change**. If it contradicts this document, the agent says so **before** coding. TRACE.md Current column tracks now/stub/broken/deferred. When a feature ships, Current → now and the TODO line is **deleted** (not left `[x]`).

### Deferred wishes
§22 Inspector analytics · §23 duplex design · §24 BindX Manager benchmark · §25 scheduler/vendor/bootstrap · §26 system prompt overrides (see ROADMAP priority stack).

---

## 22. Future Wishes — Inspector Analytics, Filters & Retention (Not Started)

Product wishes recorded 2026-09-14. **Do not implement until prioritized.** Existing Audit Retention settings (§20) remain the interim space control.

1. **Time / date filters** in Conversation Inspector (filter sessions and turns by range).
2. **Scheduled log clearing** to save space — user-configurable cadence for audit text/metadata.
3. **Separate media purge schedule** — TTS/WAV and other large artifacts on a shorter/independent schedule than text audit rows.
4. **Stats & graphs** from collected Hub metadata (tokens, modality mix, latency, app usage, etc.).
5. **Stats durability:** aggregated stats/graphs data should **not** be wiped by routine audit/media purge; only cleared when the user explicitly wipes app cache (or an explicit “reset stats” action if added later).
6. **Export / import** of Inspector history (and optionally stats) for backup, debug handoff, or device migration.

---

## 23. Voice Duplex Design Notes (Deferred — v2 Audio)

Product/engineering guidance recorded 2026-09-14. **Do not implement until Task 9.4 is prioritized** (after other modalities + core stability). Interim remains tap-to-stop TTS + platform STT + Hub Piper TTS (§12).

### Why not platform speech APIs
Android `SpeechRecognizer` and `TextToSpeech` hide the audio path, so echo cancel and reliable barge-in are effectively impossible. Mic stop/restart around TTS breaks OEM AEC. Ducking volume is not AEC and false-triggers.

### Target shape
One always-on `AudioRecord` + one PCM `AudioTrack` on `USAGE_VOICE_COMMUNICATION` / `MODE_IN_COMMUNICATION`, shared `audioSessionId`, `AcousticEchoCanceler` (+ optional WebRTC AEC3 with exact playback PCM as reference), Silero VAD on post-AEC for barge-in, streaming Zipformer/Parakeet STT, 1–3B streaming LLM, Piper/Kokoro sentence PCM. Keep the mic open for the whole session.

### Barge-in rule
While SPEAKING: VAD only on post-AEC; ignore early echo tail; on trigger flush track + cancel TTS/LLM + reset ASR. Never feed pre-AEC mic into full ASR during playback.

### Build order
(1) Tone loop + residual plot after AEC → (2) VAD stop-playback → (3) streaming STT that does not hear TTS → (4) sentence TTS from canned text → (5) LLM last. Headset first if speakerphone AEC fails.

### Model / latency notes
See ROADMAP Task 9.4 tables (Silero / Parakeet-EOU / 1–3B Q / Piper; ~0.8–1.5 s to first audio; 1–3 short sentences). Reference: soniqo/speech-android. Galaxy S25 HW AEC is a practical baseline; rebuild audio session after BT/speaker route changes.

### Privacy
When any leg still uses platform STT/TTS, Spoke Chat must keep notifying the user (§21 / privacy dialog). True duplex assumes Hub on-device STT+TTS so platform fallback is the exception.

---

## 24. Future Wishes — BindX Manager Multi-Model Benchmark (Not Started)

Product wish recorded 2026-09-14. **Do not implement until BindX Manager is re-prioritized** (Alpha currently focuses Hub + Spoke Chat).

**Goal:** Fair, comparable evaluation of several installed models of the **same modality** inside BindX Manager.

1. **Multi-select** models of one modality (TEXT_LLM, TTS, STT, …).
2. Provide **one shared input** (prompt text, or audio for STT, or speak-text for TTS).
3. BindX Manager **loads each model in series** (unload between runs so RAM/thermal do not bias later candidates) and records a result list.
4. **Optional blind test** — hide model names until the user scores or reveals (A/B style), so preference is not brand-biased.
5. **Performance metrics** per run for fair comparison (at minimum: wall time, time-to-first-token / time-to-first-audio, tokens/sec or audio duration, output length; memory peak if cheap to capture).
6. **Results sortable** by length, speed (tok/s or realtime factor), time-to-answer / time-to-first-audio, and user score when blind-tested.
7. **Voice sampling:** same flow for TTS voices — play outputs side by side quickly so the user can hear Piper/Kokoro/etc. differences without manual model switching.

Keep Hub audit / Inspector in mind for capturing per-run metrics when this lands; do not require cloud.

---

## 25. Inference Scheduler, Vendor Backends & Bootstrap (Deferred)

Architecture notes recorded 2026-09-14. Full checklist: **ROADMAP Phase 10**. Do not implement until core Hub/Chat is stable.

**Desired:** Apps may **request parallel** execution; Hub may **serialize** given phone performance. **Realtime-critical** flag gets priority **only if the calling process is in the foreground**. Apps must not set UI priority in the background. If the app is **swiped away** while inferencing, Hub **reprioritizes that work lower** (does not pretend it is UI-critical). Order of calls + available resources + priority decide parallel vs serial. Still **no pipeline DAG** (§4).

*Current: stub/broken vs desired. Concurrent jobs with no RAM queue. `INTERACTIVE` vs `BACKGROUND_BATCH` only. `BIND_IMPORTANT` always. Interactive binder death **aborts** instead of demoting. No `realtimeCritical` flag.*

### Priority tiers
| Tier | Examples | Scheduling rule |
|------|----------|-----------------|
| `STREAMING_REALTIME` | Live STT, live camera | Must not wait behind long LLM generations; preemption / time-slice or CPU NEON path. Requires foreground + app flag. |
| `INTERACTIVE_UI` | Chat tokens, keyboard suggestions | Ahead of batch; may yield to realtime |
| `BATCH_BACKGROUND` | Indexing, embeddings, offline files | Hold until UI idle; serial OK vs other batch; swipe-away lands here |

### Why FIFO fails for STT
16 kHz PCM cannot queue behind a multi-second LLM hold: either buffer overrun / lag dump or dropped frames. Prefer cooperative chunked LLM decode + STT slices; if NPU cannot switch context, isolate streaming STT on CPU while LLM owns GPU/NPU.

### Vendor backends (moat vs. showcase)
Generic Vulkan/CPU runtimes alone commoditize Snapdragon/Dimensity NPUs. Ship pluggable backends (Qualcomm QNN / Hexagon, MediaTek NeuroPilot) so flagship silicon can win benchmarks Hub publishes — hardware partners champion rather than block.
- **Qualcomm Hexagon HTP / QNN:** **Shipped.** Native `libbindx_qnn.so` runtime with zero-copy SAF mmap, dynamic `libQnnHtp.so` resolution, and automated FastRPC search path discovery (`resolveFastRpcSearchPaths()`) directly targeting the device's native V79 skel (`/vendor/lib64/rfs/dsp/snap/libQnnHtpV79Skel.so`).
- **MediaTek NeuroPilot:** **Planned (Deferred).** Pending test hardware and APU toolchain integration.

### Frictionless dependency
Canonical copy and Continue vs without-intelligence: **§6**. Keep spoke APKs tiny; engines live in Hub. Never force mainstream users through manual GitHub sideload.

---

## 26. Future Wishes — System Prompt Overrides (Not Started)

Product wish recorded 2026-09-14. **Do not implement until prioritized.**

Allow **system prompt override** layered by:
1. **Per model** — Hub Model Tuning (or sidecar) can set a default system prompt for that weights file.
2. **Per app** — each authorized spoke can override (or append) for its sessions.
3. Precedence (proposed): spoke request / Chat custom instructions → per-app Hub override → per-model override → Hub/engine default. Exact merge vs replace TBD at implement time.
4. Voice mode may still apply a short spoken-style hint last (current behavior) unless the override explicitly disables it.

### Tuning defaults (current behavior — reference)
| Setting | Source today |
|---------|----------------|
| Context `n_ctx` recommended | Sidecar `context_window` / `context_length` / `n_ctx` when present; else **app** modality default (TEXT/VISION **4096**, TTS/STT **512**) |
| Context slider range | **App** presets (TEXT/VISION up to **32768**; TTS/STT smaller) |
| Max tokens / Top K / Top P / Temperature | **App** defaults in `ModelTuningPrefs` (2048 / 40 / 0.95 / 0.8) until user saves per-model prefs |
| CPU threads | **Device-derived** (half of cores, clamped 2–8), then per-model prefs |
| User overrides | SharedPreferences per `modelId` after Save |
