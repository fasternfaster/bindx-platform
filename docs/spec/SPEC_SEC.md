# Specification: Security, Authentication & Isolation (`SEC`)

## 1. Zero-Internet Daemon Boundary ([`SEC-01`](#req-sec-01)) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-01)
###### req-sec-01
The inference engine daemon (`org.bindx.runtime` / `:bindx-service`) operates under an ironclad zero-trust network isolation model:
*   **Manifest Hardening:** The Android manifest completely omits `android.permission.INTERNET`.
*   **Kernel Enforcement:** Linux kernel-level sandbox controls physically block socket creation (`AF_INET`, `AF_INET6`) at the process UID level. Any attempt by native code or Java libraries to open a network socket triggers an immediate kernel fault (`EACCES` / Permission denied).
*   **Verification Guarantee:** Auditors, security researchers, and client apps can verify daemon isolation dynamically or statically via `aapt dump permissions bindx-service.apk` or OS App Info settings.
*   **No Dynamic Proxies or Code Loading:** The daemon cannot load external executable code, dynamic feature modules across the network, or unverified remote dex files. All compute runtimes (`.so`) are pre-compiled and packaged inside the signed APK.

---

## 2. Calling App Authentication & Identity Verification ([`SEC-02`](#req-sec-02)) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-02)
###### req-sec-02
Third-party spoke applications binding to `BindXService` must be authenticated cryptographically before any IPC transaction is processed:
*   **UID Verification:** The daemon captures the caller UID via `Binder.getCallingUid()` on the incoming transaction thread.
*   **Cryptographic Certificate Pinning:** `AppAuthenticator` queries `PackageManager` for the caller's signing certificates via `GET_SIGNING_CERTIFICATES` (or `GET_SIGNATURES` on API < 28), calculates the cryptographic SHA-256 fingerprint, and validates it against registered trust stores.
*   **Replay & Impersonation Defense:** Any caller attempting package spoofing, process hijacking, or UID manipulation is immediately dropped with a `SecurityException`, and the event is recorded in the daemon's local Room security audit database (`AuditLogEntity`).
*   **Calling Package Attribution:** Verified package names and fingerprints are bound to active IPC sessions, ensuring token quotas and modality grants cannot be accessed by unauthorized co-located apps.

---

## 3. Dynamic Modality Consent Escalation & Quota Management ([`SEC-03`](#req-sec-03)) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-03)
###### req-sec-03
Permissions to run inference are granular, modality-specific, and granted dynamically:
*   **Modality Granularity:** Approvals are separated into explicit capability kill-switches:
    *   `TEXT_LLM`: Conversational reasoning and text generation.
    *   `TEXT_TO_SPEECH`: Neural voice synthesis (`Piper`).
    *   `SPEECH_TO_TEXT`: Audio transcription (`Sherpa-ONNX` / `Whisper`).
    *   `TEXT_TO_IMAGE`: Local diffusion image generation. Checkpoints and task order are in [`IMAGE_ROADMAP.md`](../IMAGE_ROADMAP.md). They are not starter-pack models. An image-to-image edit uses a Lane 3 frame (`IMG-01.3`).
    *   `VISION`: Multimodal image and document evaluation (`mmproj`).
    *   `SYSTEM_1`: On-device typed decisions (`ENG-14`). Not a chat model. The result is a choice, a score, or a calibrated yes/no.
*   **Upfront Multi-Modality Scoping Handshake:** Spoke applications declare their required capabilities upfront in the initial connection handshake:
    ```kotlin
    bindxClient.connect(requestedModalities = setOf(TEXT_LLM, SPEECH_TO_TEXT, TEXT_TO_SPEECH))
    ```
*   **Instantaneous Batch Consent Presentation:** The daemon evaluates declared capabilities immediately upon connection. If authorization is required, it displays a single, instantaneous permission bottom sheet covering all declared modalities at once, completely removing artificial sleep or debounce delay timers.
*   **Dynamic Modality Consent Escalation:** If an application already authorized for an initial set of capabilities requests an unapproved modality post-connect (e.g. initiating dynamic image generation via `TEXT_TO_IMAGE`), the daemon automatically surfaces an incremental runtime consent prompt with Hugging Face task taxonomy badges and merges newly approved permissions into the caller's record.
*   **Dual-Channel User Prompting:**
    *   *Interactive Foreground Popup:* BindX launches `ConsentActivity` in the foreground immediately upon bind evaluation.
    *   *Heads-Up System Notification:* High-priority notification (`IMPORTANCE_HIGH`) displaying the **spoke launcher icon** (large icon) and **friendly app label** first--never leading with raw package names.
*   **Factual Have / Need Inventory:**
    *   For each requested modality, the consent sheet surfaces BindX's installed-model inventory:
        *   **Ready -- {model display name}** when a matching available model exists.
        *   **Needs download -- add from Models** when none is installed.
    *   Primary Action: **Approve**. When any modality requires a download: **Approve & add missing models** (grants permission, then opens the BindX Models wishlist and BindX Manager if installed).
*   **Actions-First Full-Width Dialog Layout:**
    *   `Theme.BindX.Dialog` uses `android:Theme.Material.NoActionBar` with a translucent window, eliminating 320dp width restrictions and text wrapping.
    *   Primary actions (**Deny / Approve**) sit at the **top** of the sheet directly below the app header; the modality Have/Need inventory and duration selector scroll below so primary actions are never obscured by bottom system navigation.
*   **Granular Access Durations:**
    *   *Always (Default):* Persistent trust recorded in the Room database until explicitly revoked.
    *   *24 Hours:* Persisted with a timestamp; auto-revoked after 86,400 seconds.
    *   *7 Days:* Access remains valid for one week, then prompts again.
    *   *Current Session:* Access expires when the spoke app unbinds, dies, or after 15 minutes of inactivity.
    *   *UI Order:* Always -> 24h -> 7d -> Session.
*   **Instantaneous Revocation Semantics:**
    *   Users can revoke authorization per package name in BindX Settings ("Connected Applications").
    *   Revocation immediately deletes the database record, terminates active POSIX streaming pipes, invalidates tokens, and rejects subsequent IPC calls with `ERROR_UNAUTHORIZED` (401).
    *   **Client UX is SDK-owned (`SEC-07`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-sec-07) After a prior grant is revoked, the BindX client SDK—not each spoke app—detects the loss, surfaces the re-ask popup, and fail-stops active turns. See [`SEC-07`](#7-sdk-owned-permission-revoke--re-ask-across-modalities-sec-07).

---

## 4. Cloud Fallback & Gateway Isolation ([`SEC-04`](#req-sec-04)) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-04)
###### req-sec-04
Cloud fallback inference is completely physically isolated from the runtime daemon:
*   **Process & Package Separation:** Cloud networking is delegated entirely to the internet-enabled manager application (`org.bindx.manager` / `:bindx-ui`).
*   **Signature Permission Bridge:** `CloudGatewayService` in `:bindx-ui` is exposed via a signature-level permission: `org.bindx.manager.permission.BIND_CLOUD`.
*   **Prohibited Third-Party Cloud Binding:** Third-party spoke apps cannot bind to `CloudGatewayService` directly. Only `bindx-service`, signed with the identical developer certificate, can broker fallback requests when explicitly configured by the user.
*   **Keystore Credential Vault:** Third-party API keys (Gemini, Claude, OpenAI) are encrypted in `EncryptedSharedPreferences` backed by the hardware-backed Android Keystore.
###### req-sec-04-1
*   **Gemini Adapter ([`SEC-04.1`](#req-sec-04-1)):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-sec-04-1) The manager maps `InferenceRequest` prompt, system prompt, temperature, and max tokens onto Gemini `generateContent` and streams text back as `onToken`. The Google AI free-tier key stays in the manager keystore. The daemon does not open a socket. The manager enforces a strict, configurable cumulative token cutoff counter (`gemini_free_tier_token_cap`, default enabled) tracking total monthly tokens in local encrypted preferences; once reached, requests fail fast with `ERROR_QUOTA_EXCEEDED` (429) to prevent unintended billing.
###### req-sec-04-2
*   **OpenAI-Compatible Adapter ([`SEC-04.2`](#req-sec-04-2)):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-sec-04-2) The manager posts `{baseUrl}/v1/chat/completions`. `baseUrl` is the public OpenAI host or a user-entered LAN address running an OpenAI-compatible server. A key is optional when the base URL is not the public host. Streamed chunks become `onToken`. The route is recorded as cloud, with the amber privacy badge.
*   **Subtle Privacy Badging:** Client applications must visually display source provenance:
    *   `🛡️ On-Device 100% Private`: Green chip (`#1B3828` background, `#81C784` text).
    *   `☁️ Internet / Cloud`: Amber chip (`#3E2723` background, `#FFB74D` text).

---

## 5. Hub Modality Permission Defaults & Master Kill Switches ([`SEC-05`](#req-sec-05)) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-sec-05)
###### req-sec-05
*   **Default Grant-All vs Prompt-Each:** BindX Settings provides a configuration toggle (`consent_default_grant_all`) determining whether all requested modalities are checked by default during first-time authorization, or if users must opt-in to each modality individually.
*   **Master Hardware Kill Switches:** Users can toggle master kill switches (`ModalitySwitchesCard`) to disable entire pipelines globally (`Text LLM`, `Audio STT/TTS`, `Vision`, `Image Gen`).
*   **Immediate Reclamation:** Disabling a modality immediately unmaps resident native model memory from RAM and causes subsequent requests for that modality to be rejected with `ERROR_MODALITY_DISABLED` (405).

---

## 6. Install-Time Opt-In Anonymous Telemetry & Hardened Model Manager Bridge ([`SEC-06`](#req-sec-06)) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-sec-06)
###### req-sec-06
*   **First-Run Opt-In Consent:** When BindX is installed, an onboarding consent dialog explicitly asks user permission to collect anonymous performance metrics and crash logs. The default state is strictly OFF until opted in.
*   **Zero Prompt or Response Leakage:** Under no circumstances are prompt texts, system instructions, completion texts, generated images, or audio snippets ever collected, persisted for transmission, or transmitted to any remote server.
*   **Permitted Anonymized Metric Dimensions:**
    *   Model identity uniquely identified by cryptographic hash (SHA-256 of weights/manifest envelope)
    *   Device hardware attributes: phone manufacturer, model identifier, and chipset (SoC)
    *   Runtime acceleration target: CPU, GPU, NPU
    *   Average tokens/second segmented by modality (text-only, text+image, text+sound)
    *   Aggregate usage counters: total prompts, total tokens, average tokens per session
    *   Connected client applications: package names / identifiers and total count
    *   Coarse geographic region / country and session frequency
*   **Hardened Transmission Path:** Telemetry can ONLY be sent through BindX Model Manager (`bindx-ui`). The core daemon (`:bindx-service`) maintains its Zero-Internet boundary (`SEC-01`) and exposes an internal signature-gated metric collector (`IMetricsBridge`) exclusively to the manager. No third-party application can request, read, or exfiltrate these telemetry records.

---

## 7. SDK-Owned Permission Revoke & Re-Ask Across Modalities ([`SEC-07`](#req-sec-07))
###### req-sec-07
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-sec-07)

Permission revoke handling for **every modality** lives in the BindX client SDK (`:hub-client-sdk` / `BindXClient`). Spoke apps must not reimplement revoke detection, re-ask popups, or `hadGrantedThenRevoked` tracking.

> **Lev (2026-10-06):** First-launch onboarding stays smooth and is **not** SDK-owned. After a prior grant is revoked, the SDK owns revoke detection and the re-ask popup. Apps handle degraded capability only via the regular SDK callback (for example switching to platform STT/TTS while BindX access is unavailable).

### 7.1 Ownership Boundary
*   **SDK owns:** Detecting that a previously granted OS runtime permission or BindX modality consent is no longer held; persisting `hadGrantedThenRevoked` per modality (and per required OS permission); showing a consistent "access was lost — send a request again" popup; providing an easy ask-again path when the user switches from platform STT/TTS onto a BindX engine; fail-stopping active streams so the UI is never stuck in Transcribing / Generating / Speaking.
*   **SDK does not own:** First-launch / never-granted smooth onboarding (app UX, Hub recipes `AST-04`, Sprint 12). Cold first grant remains the onboarding path.
*   **App owns (via SDK callback only):** Reacting to the degraded-capability callback—for example falling back to platform `SpeechRecognizer` / `TextToSpeech`, disabling a BindX-only control, or waiting for the user to approve the re-ask. Apps must not invent their own revoke dialogs or re-ask state machines.

### 7.2 Grant / Revoke Distinctions (All Modalities)
Applies uniformly to `TEXT_LLM`, `SPEECH_TO_TEXT`, `TEXT_TO_SPEECH`, `TEXT_TO_IMAGE`, `VISION`, and `SYSTEM_1`, covering both:
*   **OS runtime permissions** required by that modality's client path (e.g. `RECORD_AUDIO` for BindX STT / duplex voice, `CAMERA` for vision capture).
*   **BindX Hub modality consent** (`SEC-03` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-03)) for that package.

| Situation | Who owns UX | Required behavior |
| :--- | :--- | :--- |
| **First launch / never granted** | App / Hub onboarding | Smooth onboarding. SDK may expose helpers to *request* permission, but must not treat this as the revoke/re-ask popup path. |
| **Had granted, then revoked** | **SDK** | Detect loss (resume, bind, or pre-flight before a BindX turn). Persist `hadGrantedThenRevoked = true` for that modality/permission. Show popup: access was lost and the app needs to send a request again. Offer primary **Request again** (and settings deep-link when OS permanently denied). |
| **On platform STT/TTS, then switch to BindX engine** | **SDK** | Easy ask-again path using the same revoke/re-ask machinery when BindX mic/consent is missing—not a dead end and not first-launch onboarding chrome. |

### 7.3 Never Stuck in Transcribing / Generating ([`SEC-07.1`](#req-sec-07-1)) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-sec-07-1)
###### req-sec-07-1
*   If OS permission or BindX modality consent is revoked (or discovered missing after a prior grant) **during** an active turn, the SDK must immediately:
    *   Cancel / close the active inference or audio stream (pipes, Lane 4 session, capture).
    *   Emit a typed fail-fast error / `InferenceEvent` (or dedicated permission callback) so chrome leaves Transcribing / Generating / Speaking.
    *   Leave the connection in a usable degraded state rather than spinning or retry-looping permission prompts mid-stream.
*   Permanent "Transcribing…", "Generating…", or mute mic-on without progress is a spec violation.

### 7.4 `hadGrantedThenRevoked` Tracking ([`SEC-07.2`](#req-sec-07-2)) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-sec-07-2)
###### req-sec-07-2
*   The SDK persists, per calling app install (and per modality / OS permission key), whether the user previously granted and later revoked.
*   That flag selects **re-ask / access-lost** copy and flow instead of first-launch onboarding copy.
*   Clearing app data may reset the flag; a fresh install is first-launch again.

### 7.5 Regular SDK Callback for Degraded State ([`SEC-07.3`](#req-sec-07-3)) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-sec-07-3)
###### req-sec-07-3
*   After revoke detection (and alongside or after the re-ask popup), the SDK notifies the app through the **normal** client callback / Flow surface (capability or permission state)—not a one-off ad-hoc channel each app invents.
*   Apps use that callback to degrade gracefully (e.g. switch Speech-In to platform STT, Speech-Out to platform TTS, or disable BindX-only actions) until the user grants again.
*   Cross-ref: platform vs BindX engine selection in [`SPEC_STT.md`](SPEC_STT.md) §5.2 (`STT-03.15`).

### 7.6 Implementation Notes / Sprint Hook
*   **Future sprint item:** Implement `SEC-07` in `:hub-client-sdk` (and wire Spoke Chat as the reference consumer). Track in the Permissions epic backlog / next SDK hardening sprint; do not leave revoke UX in spoke-only code.
*   Hub-side record deletion and `ERROR_UNAUTHORIZED` remain `SEC-03` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-03); this requirement is the **client SDK** half of the same revoke story.

---

## 8. Architectural Invariant: Strict Single-Hub Routing
A core architectural law of the BindX platform:
> *"If an app uses AI, it must do it all through BindX so everything can be logged, audited, and controlled. Direct client-side bypass to cloud models is strictly prohibited."*

*   **Anti-Pattern (Cloud Bypass):** A spoke application embedding its own cloud API keys or network client to query external cloud LLMs directly. This evades daemon consent, bypasses token quotas, breaks audit logging, and destroys offline guarantees.
*   **Authorized Fallback:** Cloud fallback must route through `BindXService`, which delegates to `CloudGatewayService` across signature AIDL only if user policy allows it. All prompt and route metadata are recorded in the local Room audit log (`AuditLogEntity`).
*   **Permissible Edge Exception (<5 MB):** Ultra-compact micro-models running locally inside the spoke client process strictly for pre-IPC sensor gating (such as Silero VAD for silence suppression) are permitted without routing through the daemon.
*   **Zero Incentive for Private Runtimes:** The client SDK and daemon APIs are designed to be as simple as cloud clients (`prompt(text)` + collect tokens) while offering full parameter overrides, eliminating any motivation for spoke developers to bundle duplicate `llama.cpp` binaries or redundant GGUF weights.

---

## 9. Google Play Compliance Safeguards
To protect apps across the ecosystem from store friction and compliance penalties:
*   **No Dynamic Code Loading (DCL):** Native shared objects (`.so`) are pre-compiled and packaged inside application APKs. Downloaded files from Hugging Face or user SAF folders are strictly static neural weights (`.gguf`, `.onnx`, `.safetensors`).
*   **No Broad Storage Permissions:** All model discovery operates via the Android Storage Access Framework (`ACTION_OPEN_DOCUMENT_TREE`) or internal app storage (`/sdcard/Android/data/...`), completely avoiding Google Play restricted permissions such as `MANAGE_EXTERNAL_STORAGE`.
*   **No `QUERY_ALL_PACKAGES`:** The daemon determines calling application identity dynamically via `Binder.getCallingUid()` and package manager UID resolution, requiring zero broad package visibility declarations.
*   **Zero Background Runaway:** Workloads run within on-demand bound service lifecycles (`BIND_AUTO_CREATE`) and standard foreground services with `FOREGROUND_SERVICE_DATA_SYNC` for active model downloads.
