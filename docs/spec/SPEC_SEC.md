# Specification: Security, Authentication & Isolation (`SEC`)

## SEC-01 Zero-Internet Daemon Boundary
###### req-sec-01
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-01) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SEC-001`](../TESTING.md#1-security--authentication-test-cases-sec)
**Notes:** Manifest omits `INTERNET` permission[cite: [3](../TRACE.md#cite-3)]
**Cites:** [cite: [2](../TRACE.md#cite-2), [3](../TRACE.md#cite-3)]
The inference engine daemon (`org.bindx.runtime` / `:bindx-service`) operates under an ironclad zero-trust network isolation model:
*   **Manifest Hardening:** The Android manifest completely omits `android.permission.INTERNET`.
*   **Kernel Enforcement:** Linux kernel-level sandbox controls physically block socket creation (`AF_INET`, `AF_INET6`) at the process UID level. Any attempt by native code or Java libraries to open a network socket triggers an immediate kernel fault (`EACCES` / Permission denied).
*   **Verification Guarantee:** Auditors, security researchers, and client apps can verify daemon isolation dynamically or statically via `aapt dump permissions bindx-service.apk` or OS App Info settings.
*   **No Dynamic Proxies or Code Loading:** The daemon cannot load external executable code, dynamic feature modules across the network, or unverified remote dex files. All compute runtimes (`.so`) are pre-compiled and packaged inside the signed APK.

---

## SEC-02 Calling App Authentication & Identity Verification
###### req-sec-02
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-02) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SEC-002`](../TESTING.md#1-security--authentication-test-cases-sec)
**Notes:** SHA-256 fingerprint validation[cite: [3](../TRACE.md#cite-3)]
**Cites:** [cite: [3](../TRACE.md#cite-3)]
**Summary:** Calling App UID & Cert Authentication
Third-party spoke applications binding to `BindXService` must be authenticated cryptographically before any IPC transaction is processed:
*   **UID Verification:** The daemon captures the caller UID via `Binder.getCallingUid()` on the incoming transaction thread.
*   **Cryptographic Certificate Pinning:** `AppAuthenticator` queries `PackageManager` for the caller's signing certificates via `GET_SIGNING_CERTIFICATES` (or `GET_SIGNATURES` on API < 28), calculates the cryptographic SHA-256 fingerprint, and validates it against registered trust stores.
*   **Replay & Impersonation Defense:** Any caller attempting package spoofing, process hijacking, or UID manipulation is immediately dropped with a `SecurityException`, and the event is recorded in the daemon's local Room security audit database (`AuditLogEntity`).
*   **Calling Package Attribution:** Verified package names and fingerprints are bound to active IPC sessions, ensuring token quotas and modality grants cannot be accessed by unauthorized co-located apps.

---

## SEC-03 Dynamic Modality Consent Escalation & Quota Management
###### req-sec-03
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-03) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SEC-003`](../TESTING.md#1-security--authentication-test-cases-sec)
**Notes:** Full-width translucent bottom sheet[cite: [10](../TRACE.md#cite-10)]
**Cites:** [cite: [2](../TRACE.md#cite-2), [10](../TRACE.md#cite-10)]
Permissions to run inference are granular, modality-specific, and granted dynamically:
*   **Modality Granularity:** Approvals are separated into explicit capability kill-switches:
    *   `TEXT_LLM`: Conversational reasoning and text generation.
    *   `TEXT_TO_SPEECH`: Neural voice synthesis (`Piper`).
    *   `SPEECH_TO_TEXT`: Audio transcription (`Sherpa-ONNX` / `Whisper`).
    *   `TEXT_TO_IMAGE`: Local diffusion image generation. Checkpoints and task order are in [`IMAGE_ROADMAP.md`](../IMAGE_ROADMAP.md). They are not starter-pack models. An image-to-image edit uses a Lane 3 frame ([`IMG-01.3`](SPEC_IMAGE.md#req-img-01-3)).
    *   `VISION`: Multimodal image and document evaluation (`mmproj`).
    *   `SYSTEM_1`: On-device typed decisions ([`ENG-14`](SPEC_ENG.md#req-eng-14)). Not a chat model. The result is a choice, a score, or a calibrated yes/no.
*   **Upfront Multi-Modality Scoping Handshake:** Spoke applications declare their required capabilities upfront in the initial connection handshake:
    ```kotlin
    bindxClient.connect(requestedModalities = setOf(TEXT_LLM, SPEECH_TO_TEXT, TEXT_TO_SPEECH))
    ```
*   **Instantaneous Batch Consent Presentation:** The daemon evaluates declared capabilities immediately upon connection. If authorization is required, it displays a single, instantaneous permission bottom sheet covering all declared modalities at once, completely removing artificial sleep or debounce delay timers.
*   **Dynamic Modality Consent Escalation:** If an application already authorized for an initial set of capabilities requests an unapproved modality post-connect (e.g. initiating dynamic image generation via `TEXT_TO_IMAGE`), the daemon automatically surfaces an incremental runtime consent prompt with Hugging Face task taxonomy badges and merges newly approved permissions into the caller's record.
*   **Foreground Consent Dialog Prompting:**
    *   *Interactive Foreground Popup:* BindX launches `ConsentActivity` in the foreground immediately upon bind evaluation, displaying both the requesting spoke app icon and the BindX icon (`Spoke <-> BindX`) in the header like the onboarding flow (Decision 2026-12-02: dialog-only; no duplicate heads-up consent notification).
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
    *   **Client UX is SDK-owned ([`SEC-07`](#req-sec-07)):** After a prior grant is revoked, the BindX client SDK—not each spoke app—detects the loss, surfaces the re-ask popup, and fail-stops active turns. See [`SEC-07`](#req-sec-07).

---

## SEC-04 Web API Access & Gateway Isolation
###### req-sec-04
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-04) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SEC-004`](../TESTING.md#1-security--authentication-test-cases-sec)
**Notes:** Secured by `BIND_CLOUD` permission. HTTP stays in the manager. Web API access is allowed by default per app and acts as a visibility and routing filter.[cite: [3](../TRACE.md#cite-3)]
**Cites:** [cite: [3](../TRACE.md#cite-3)]
**Summary:** Signature Web API Gateway Bridge & Per-App Access Filter
Web API inference is physically isolated from the runtime daemon and governed as an explicit model access filter. All network I/O is delegated entirely to the internet-enabled manager application (`org.bindx.manager` / `:bindx-ui`), while the daemon has zero network permissions.

### SEC-04.1 Gemini Adapter
###### req-sec-04-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-04-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SEC-006`](../TESTING.md#1-security--authentication-test-cases-sec)
**Notes:** Google AI free tier with cumulative monthly token cap; key stays in manager vault. Phone verified (2026-11-25) in Model Manager Playground and Spoke Chat (thinking + answer streamed; tools HTTP 400 additionalProperties fix, Playground follow-up fix, and 503 retry covered by JVM tests; phone re-check open).
**Summary:** Gemini generateContent Adapter
*   **Gemini Adapter ([`SEC-04.1`](#req-sec-04-1)):** The manager maps `InferenceRequest` prompt, system prompt, multi-turn history, temperature, topP, topK, max tokens, and thinking budget (`generationConfig.thinkingConfig.thinkingBudget` / `includeThoughts`) onto Gemini `streamGenerateContent` and streams text and `<think>`-wrapped thought parts back as `onToken`, extracting candidate `finishReason` from SSE chunks. Tool schemas in `functionDeclarations[].parameters` are sanitized to Gemini-supported `Schema` fields (stripping unsupported JSON Schema keywords such as `additionalProperties`), and transient HTTP `503` responses perform one bounded retry without invalidating endpoint liveness. The Google AI free-tier key stays in the manager keystore. The daemon does not open a socket. The manager enforces a strict, configurable cumulative token cutoff counter (`gemini_free_tier_token_cap`, default enabled) tracking total monthly tokens in local encrypted preferences; once reached, requests fail fast with `ERROR_QUOTA_EXCEEDED` (429) to prevent unintended billing.

### SEC-04.2 OpenAI-Compatible Adapter
###### req-sec-04-2
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-sec-04-2) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SEC-006`](../TESTING.md#1-security--authentication-test-cases-sec)
**Notes:** Configurable base URL (`https://` required for non-LAN hosts; `http://` allowed for local LAN).
**Summary:** OpenAI-Compatible Chat Completions Adapter
*   **OpenAI-Compatible Adapter ([`SEC-04.2`](#req-sec-04-2)):** The manager posts `{baseUrl}/v1/chat/completions` with structured `messages`, `temperature`, `top_p`, `max_tokens`, thinking controls (`reasoning_effort`, `thinking_budget_tokens`, `chat_template_kwargs.enable_thinking`), and `stream_options: {"include_usage": true}`. `baseUrl` is the public OpenAI host (`https://`) or a user-entered LAN address (`http://` or `https://`) running an OpenAI-compatible server. A key is optional when the base URL is a local LAN host. Streamed `content` and `<think>`-wrapped `reasoning_content` chunks become `onToken`, and usage metrics populate `InferenceStats`. When the completion includes llama.cpp `timings`, the finished Read is `prompt_n` over `prompt_ms` and the finished Gen is `predicted_n` over `predicted_ms`. Gen tok/s is `predicted_per_second` (the first generated token comes from the prompt batch, so the rate uses one fewer token). The finished pill shows that turn's time to first token as TTFT. A server that omits `timings` keeps the client wall clock. The route is recorded as Web API / Cloud, with the amber privacy badge.
*   **Subtle Privacy Badging:** Client applications must visually display source provenance:
    *   `🛡️ On-Device 100% Private`: Green chip (`#1B3828` background, `#81C784` text).
    *   `☁️ Internet / Cloud`: Amber chip (`#3E2723` background, `#FFB74D` text).

### SEC-04.3 OpenAI Responses Adapter
###### req-sec-04-3
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-sec-04-3) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SEC-006`](../TESTING.md#1-security--authentication-test-cases-sec)
**Notes:** OpenAI `/v1/responses` streaming endpoint adapter (`https://` required for non-LAN hosts).
**Summary:** OpenAI Responses API Protocol Adapter
*   **OpenAI Responses Adapter ([`SEC-04.3`](#req-sec-04-3)):** The manager maps `InferenceRequest` (`instructions`, structured multi-turn `input`, `temperature`, `top_p`, `max_output_tokens`, and optional `reasoning.effort` mapped from thinking tier) to the OpenAI `/v1/responses` API endpoint (`POST {baseUrl}/v1/responses`). Streams SSE `response.output_text.delta` events to `onToken` callbacks and `response.completed` usage counts to `InferenceStats` while maintaining client-side cloud provenance badging.

### SEC-04.4 Anthropic Messages Adapter
###### req-sec-04-4
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-sec-04-4) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SEC-006`](../TESTING.md#1-security--authentication-test-cases-sec)
**Notes:** Anthropic `/v1/messages` streaming endpoint adapter (`https://` required for non-LAN hosts).
**Summary:** Anthropic Messages Protocol Adapter
*   **Anthropic Messages Adapter ([`SEC-04.4`](#req-sec-04-4)):** The manager transforms `InferenceRequest` payloads into Anthropic Messages API format (`POST {baseUrl}/v1/messages` with `x-api-key` and `anthropic-version`), including top-level `system` prompt separation, structured `messages`, `max_tokens`, `temperature`, `top_p`, `top_k`, optional extended `thinking.budget_tokens`, and SSE `content_block_delta` / `message_delta` streaming event mapping into `onToken` and `InferenceStats`. Routes through the signature-protected `CloudGatewayService` with cloud privacy badging.

### SEC-04.5 Signature Permission Bridge & Process Isolation
###### req-sec-04-5
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-04-5) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SEC-004`](../TESTING.md#1-security--authentication-test-cases-sec)
**Notes:** Protected by `BIND_CLOUD` signature permission. Third-party direct binding prohibited.
**Summary:** Signature Permission Bridge & Process Isolation
*   **Process & Package Separation ([`SEC-04.5`](#req-sec-04-5)):** All network I/O is delegated entirely to the internet-enabled manager application (`org.bindx.manager` / `:bindx-ui`). The daemon process (`org.bindx.runtime` / `:bindx-service`) has zero network permissions.
*   **Signature Permission Bridge:** `CloudGatewayService` in `:bindx-ui` is exposed via a signature-level permission: `org.bindx.manager.permission.BIND_CLOUD`.
*   **Prohibited Third-Party Direct Binding:** Third-party spoke apps cannot bind to `CloudGatewayService` directly. Only `bindx-service`, signed with the identical developer certificate, can broker Web API requests.

### SEC-04.6 Keystore Credential Vault
###### req-sec-04-6
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-04-6) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SEC-004`](../TESTING.md#1-security--authentication-test-cases-sec)
**Notes:** Encrypted in EncryptedSharedPreferences backed by hardware Keystore.
**Summary:** Keystore Credential Vault
*   **Keystore Credential Vault ([`SEC-04.6`](#req-sec-04-6)):** Third-party API keys and bearer tokens (Gemini, Anthropic, OpenAI, custom endpoints) are encrypted in `EncryptedSharedPreferences` backed by the hardware-backed Android Keystore. Raw keys are never stored in plaintext and never shared with spoke applications.

### SEC-04.7 Per-App Web API Access Filter
###### req-sec-04-7
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-04-7) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SEC-006`](../TESTING.md#1-security--authentication-test-cases-sec)
**Notes:** Replaces cloud fallback; allowed by default per app; acts as visibility and routing filter.
**Summary:** Per-App Web API Access Filter (`allowWebApi`)
*   **Per-App Web API Access Filter ([`SEC-04.7`](#req-sec-04-7)):**
    *   Replaces the legacy "Cloud Fallback" concept with **Web API Access** (`allowWebApi`, defaulting to `true` when an app is authorized).
    *   Acts as a visibility and routing filter per connected application in BindX Hub's **Apps** tab (laying the foundation for future per-app model allowlists and per-app tuning/system prompt overrides).
    *   When **Web API Access** is enabled for a spoke app, registered Web API models are included in `getAvailableModelsJson` / `hasCapability` and can be requested by that app.
    *   When **Web API Access** is disabled (`false`) for a spoke app, all Web API models are filtered out of `getAvailableModelsJson` and `hasCapability` for that caller (invisible to the spoke app), and any direct `streamInference` request targeting a Web API model from that caller is rejected with `ERROR_FORBIDDEN`.

### SEC-04.8 Transport Security & HTTPS LAN Exemption
###### req-sec-04-8
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-04-8) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SEC-006`](../TESTING.md#1-security--authentication-test-cases-sec)
**Notes:** HTTPS mandatory outside local LAN / loopback addresses.
**Summary:** Transport Security & HTTPS LAN Exemption
*   **Transport Security ([`SEC-04.8`](#req-sec-04-8)):**
    *   Public and remote internet Base URLs must use `https://`.
    *   Plaintext `http://` is permitted strictly for local LAN / loopback addresses (`localhost`, `127.0.0.1`, RFC 1918 private IPv4 ranges `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`, link-local `169.254.0.0/16`, IPv6 loopback/unique-local, and `.local` mDNS hosts). Non-LAN `http://` URLs are rejected in the Model Manager form and inside `CloudGatewayService`.

### SEC-04.9 Identical Hub Audit Logging & Multi-Turn Context Replay
###### req-sec-04-9
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-sec-04-9) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SEC-006`](../TESTING.md#1-security--authentication-test-cases-sec)
**Notes:** Room InferenceAuditLog parity and multi-turn structured turn forwarding.
**Summary:** Room Audit Logging & Multi-Turn Replay Parity
*   **Identical Hub Audit Logging & Multi-Turn Context Replay ([`SEC-04.9`](#req-sec-04-9)):**
    *   Every Web API inference turn brokered through `BindXService` writes an `InferenceAuditLog` row in the daemon's Room database identically to local native models (`routeUsed = "☁️ <API Name> (<Model Name>)"`, prompt/completion tokens from API usage metadata, duration, session/branch IDs, and applied parameters), governed by the same user privacy/Inspector retention settings.
    *   Multi-turn conversation history is reconstructed by `BindXService` from `SessionCache` / `AuditReplayRow` and forwarded as structured turns (`system`, `user`, `assistant`) across the `BIND_CLOUD` bridge so protocol adapters format native `messages` / `input` arrays rather than raw local chat-template strings.

### SEC-04.10 Non-Evicting Status Lifecycle & Cancellation Propagation
###### req-sec-04-10
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-04-10) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SEC-006`](../TESTING.md#1-security--authentication-test-cases-sec)
**Notes:** No RAM staging and no native execution mutex. A Web API text model releases the local text worker. HTTP cancel propagation.
**Summary:** Non-Evicting Status Lifecycle & Cancellation Propagation
*   **Non-Evicting Lifecycle & Status Events ([`SEC-04.10`](#req-sec-04-10)):**
    *   Invoking or preloading a Web API model never runs on-device RAM staging (`InferenceMemoryStaging`), never acquires the local native `executionMutex`, and never lists the Web API model in Keep-Warm foreground notifications. A Web API text model does not keep the local text worker: that worker is killed and the text residency is cleared before the Web API call, including a preload that then fails classification ([`RT-04.4`](SPEC_RUNTIME.md#req-rt-04-4)). Speech-in and speech-out do not kill the text worker. Virtual residency for the active Web API model is reported via `getResidentModalities()` using the `WEB_API:<modality>` prefix (e.g. `WEB_API:TEXT_LLM`) so client frontends can display residency state with distinct Web API chrome styling (e.g. blue outline).
    *   `BindXClient.load()` / `loadModel()` on a Web API model succeeds immediately as a fast no-op (`IDLE` + `InferenceStats("STOP", 0, 0, 0)`).
    *   During `streamInference`, Web API turns skip `LOADING_WEIGHTS (1)` and `COMPILING_SHADERS (2)`, emitting `WARMING_UP (3)` while awaiting HTTP Time-To-First-Token (TTFT), `onPrefill(promptTokens, ttftMs)` and `GENERATING (4)` on the first streamed token, and `IDLE (0)` on completion. That live line stays. When the completion published `timings`, the finished TTFT, Read, and Gen replace it: Read and Gen are the server times, and TTFT is the time to the first token.
    *   `cancelInference(requestId)` propagates across `CloudGatewayService` to cancel the in-flight OkHttp call immediately.

---

## SEC-05 Hub Modality Permission Defaults & Master Kill Switches
###### req-sec-05
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-05) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SEC-005`](../TESTING.md#1-security--authentication-test-cases-sec)
**Notes:** Settings toggle: grant-all vs ask-each[cite: [5](../TRACE.md#cite-5)]
**Cites:** [cite: [5](../TRACE.md#cite-5)]
*   **Default Grant-All vs Prompt-Each:** BindX Settings provides a configuration toggle (`consent_default_grant_all`) determining whether all requested modalities are checked by default during first-time authorization, or if users must opt-in to each modality individually.
*   **Master Hardware Kill Switches:** Users can toggle master kill switches (`ModalitySwitchesCard`) to disable entire pipelines globally (`Text LLM`, `Audio STT/TTS`, `Vision`, `Image Gen`).
*   **Immediate Reclamation:** Disabling a modality immediately unmaps resident native model memory from RAM and causes subsequent requests for that modality to be rejected with `ERROR_MODALITY_DISABLED` (405).

---

## SEC-06 Install-Time Opt-In Anonymous Telemetry & Hardened Model Manager Bridge
###### req-sec-06
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-sec-06) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SEC-007`](../TESTING.md#1-security--authentication-test-cases-sec)
**Notes:** Anonymized perf metrics/crashes; zero prompt/response leakage; strictly sent via Model Manager.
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
*   **Hardened Transmission Path:** Telemetry can ONLY be sent through BindX Model Manager (`bindx-ui`). The core daemon (`:bindx-service`) maintains its Zero-Internet boundary ([`SEC-01`](#req-sec-01)) and exposes an internal signature-gated metric collector (`IMetricsBridge`) exclusively to the manager. No third-party application can request, read, or exfiltrate these telemetry records.

---

## SEC-07 SDK-Owned Permission Revoke & Re-Ask Across Modalities
###### req-sec-07
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-sec-07) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SEC-008`](../TESTING.md#1-security--authentication-test-cases-sec)
**Notes:** SDK owns revoke detect + re-ask popup + hadGrantedThenRevoked; apps degrade via callback; not first-launch. See [`SPEC_SEC.md`](SPEC_SEC.md#req-sec-07).
**Summary:** SDK-Owned Permission Revoke & Re-Ask (All Modalities)
Permission revoke handling for **every modality** lives in the BindX client SDK (`:hub-client-sdk` / `BindXClient`). Spoke apps must not reimplement revoke detection, re-ask popups, or `hadGrantedThenRevoked` tracking.

> **Decision (2026-10-06):** First-launch onboarding stays smooth and is **not** SDK-owned. After a prior grant is revoked, the SDK owns revoke detection and the re-ask popup. Apps handle degraded capability only via the regular SDK callback (for example switching to platform STT/TTS while BindX access is unavailable).

### Ownership Boundary

*   **SDK owns:** Detecting that a previously granted OS runtime permission or BindX modality consent is no longer held; persisting `hadGrantedThenRevoked` per modality (and per required OS permission); showing a consistent "access was lost — send a request again" popup; providing an easy ask-again path when the user switches from platform STT/TTS onto a BindX engine; fail-stopping active streams so the UI is never stuck in Transcribing / Generating / Speaking.
*   **SDK does not own:** First-launch / never-granted smooth onboarding (app UX, Hub recipes [`AST-04`](SPEC_AST.md#req-ast-04), Sprint 12). Cold first grant remains the onboarding path.
*   **App owns (via SDK callback only):** Reacting to the degraded-capability callback—for example falling back to platform `SpeechRecognizer` / `TextToSpeech`, disabling a BindX-only control, or waiting for the user to approve the re-ask. Apps must not invent their own revoke dialogs or re-ask state machines.

### Grant / Revoke Distinctions (All Modalities)

Applies uniformly to `TEXT_LLM`, `SPEECH_TO_TEXT`, `TEXT_TO_SPEECH`, `TEXT_TO_IMAGE`, `VISION`, and `SYSTEM_1`, covering both:
*   **OS runtime permissions** required by that modality's client path (e.g. `RECORD_AUDIO` for BindX STT / duplex voice, `CAMERA` for vision capture).
*   **BindX Hub modality consent** ([`SEC-03`](#req-sec-03)) for that package.

| Situation | Who owns UX | Required behavior |
| :--- | :--- | :--- |
| **First launch / never granted** | App / Hub onboarding | Smooth onboarding. SDK may expose helpers to *request* permission, but must not treat this as the revoke/re-ask popup path. |
| **Had granted, then revoked** | **SDK** | Detect loss (resume, bind, or pre-flight before a BindX turn). Persist `hadGrantedThenRevoked = true` for that modality/permission. Show popup: access was lost and the app needs to send a request again. Offer primary **Request again** (and settings deep-link when OS permanently denied). |
| **On platform STT/TTS, then switch to BindX engine** | **SDK** | Easy ask-again path using the same revoke/re-ask machinery when BindX mic/consent is missing—not a dead end and not first-launch onboarding chrome. |

### SEC-07.1 Never Stuck in Transcribing / Generating
###### req-sec-07-1
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-sec-07-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SEC-008`](../TESTING.md#1-security--authentication-test-cases-sec)
**Notes:** Never stuck Transcribing/Generating/Speaking after OS or Hub revoke mid-turn.
**Summary:** Fail-Stop Active Turns on Revoke
*   If OS permission or BindX modality consent is revoked (or discovered missing after a prior grant) **during** an active turn, the SDK must immediately:
    *   Cancel / close the active inference or audio stream (pipes, Lane 4 session, capture).
    *   Emit a typed fail-fast error / `InferenceEvent` (or dedicated permission callback) so chrome leaves Transcribing / Generating / Speaking.
    *   Leave the connection in a usable degraded state rather than spinning or retry-looping permission prompts mid-stream.
*   Permanent "Transcribing…", "Generating…", or mute mic-on without progress is a spec violation.

### SEC-07.2 `hadGrantedThenRevoked` Tracking
###### req-sec-07-2
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-sec-07-2) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SEC-008`](../TESTING.md#1-security--authentication-test-cases-sec)
**Notes:** Per modality/OS permission; selects re-ask copy vs first-launch.
**Summary:** Persist hadGrantedThenRevoked
*   The SDK persists, per calling app install (and per modality / OS permission key), whether the user previously granted and later revoked.
*   That flag selects **re-ask / access-lost** copy and flow instead of first-launch onboarding copy.
*   Clearing app data may reset the flag; a fresh install is first-launch again.

### SEC-07.3 Regular SDK Callback for Degraded State
###### req-sec-07-3
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-sec-07-3) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SEC-008`](../TESTING.md#1-security--authentication-test-cases-sec)
**Notes:** Apps fall back (e.g. platform STT/TTS) via regular SDK callback only.
**Summary:** Degraded-State SDK Callback
*   After revoke detection (and alongside or after the re-ask popup), the SDK notifies the app through the **normal** client callback / Flow surface (capability or permission state)—not a one-off ad-hoc channel each app invents.
*   Apps use that callback to degrade gracefully (e.g. switch Speech-In to platform STT, Speech-Out to platform TTS, or disable BindX-only actions) until the user grants again.
*   Cross-ref: platform vs BindX engine selection in [`SPEC_STT.md`](SPEC_STT.md) §5.2 ([`STT-03.15`](SPEC_STT.md#req-stt-03-15)).

#### Implementation Notes / Sprint Hook

*   **Future sprint item:** Implement [`SEC-07`](#req-sec-07) in `:hub-client-sdk` (and wire Spoke Chat as the reference consumer). Track in the Permissions epic backlog / next SDK hardening sprint; do not leave revoke UX in spoke-only code.
*   Hub-side record deletion and `ERROR_UNAUTHORIZED` remain [`SEC-03`](#req-sec-03); this requirement is the **client SDK** half of the same revoke story.

---

## SEC-08 Local & LAN OpenAI-Compatible API Server (`llama-router` Gateway)
###### req-sec-08
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-08) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SEC-009`](../TESTING.md#1-security--authentication-test-cases-sec)
**Notes:** Hosted in `org.bindx.manager` (`:bindx-ui`) FGS; preserves `SEC-01` zero-internet daemon boundary. Supports loopback and LAN with HTTPS/TLS, per-client API keys (viewable/copyable from the client card) with BindX consent, all OpenAI modality endpoints, opt-in audit-only Web API proxy, and self-loopback rejection.
**Summary:** Local & LAN OpenAI-Compatible API Server (BindX Manager Gateway)
BindX exposes on-device multi-modality inference over an OpenAI-compatible HTTP(S) router (`llama-router` semantics: dynamic on-demand model loading/eviction by `model` ID) so local tools and third-party apps that do not integrate the `bindx-open` SDK can consume BindX safely without granting network permissions to `:bindx-service` ([`SEC-01`](#req-sec-01)).

### SEC-08.1 Server Lifecycle, FGS Hosting, Bind Modes & HTTPS/TLS Transport
###### req-sec-08-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-08-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SEC-009`](../TESTING.md#1-security--authentication-test-cases-sec)
**Notes:** User-started FGS in `:bindx-ui` (`FOREGROUND_SERVICE_SPECIAL_USE`); loopback (`127.0.0.1`) or LAN (`0.0.0.0`) with HTTPS/TLS and 1-tap URL copy.
**Summary:** OpenAI Server FGS Lifecycle, Loopback/LAN Bind & HTTPS/TLS
*   **Manager-Only Hosting (`SEC-01` Safe):** The HTTP(S) server runs exclusively inside `org.bindx.manager` (`:bindx-ui`) and brokers requests to `org.bindx.runtime` (`:bindx-service`) over signature-verified AIDL. `:bindx-service` retains zero `INTERNET` permission.
*   **User-Started Foreground Service:** The server is OFF by default. Users start it explicitly in BindX Manager; while running, a dedicated Foreground Service (`FOREGROUND_SERVICE_SPECIAL_USE`, optional `WAKE_LOCK`) keeps the listener alive with a persistent notification displaying the active bind address/port, connected client count, and a **Stop** action.
*   **Loopback & LAN Bind Modes:** Configurable port and bind scope:
    *   **Loopback (`127.0.0.1:<port>`):** Default mode for local on-device processes and apps. Supports both `https://` and plaintext `http://`.
    *   **LAN (`0.0.0.0:<port>` / active LAN IP):** Allows other devices on the local network or Tailnet to reach BindX. Enforces **HTTPS/TLS** by default using a locally generated self-signed X.509 certificate stored in app-private Keystore storage (with SAN entries covering `localhost`, `127.0.0.1`, and active LAN interface IPs, plus certificate fingerprint display and `.crt` export for client trust).
*   **One-Tap URL Copy & Endpoint Info:** BindX Manager surfaces the base server origin URL (`https://<host>:<port>` or `http://127.0.0.1:<port>`, without `/v1`, since most OpenAI-compatible apps append `/v1/...` automatically) with a prominent one-tap copy button on both the server status card and the client creation sheet, alongside an info tooltip listing the full URLs for every modality endpoint (`models`, `chat/completions`, `responses`, `audio/transcriptions`, `audio/speech`, `images/generations`, and `health`).

### SEC-08.2 Named Web Client Provisioning, API Key Management & BindX Consent Handshake
###### req-sec-08-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-08-2) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SEC-009`](../TESTING.md#1-security--authentication-test-cases-sec)
**Notes:** Form with unique App Name + modalities; triggers BindX `ConsentActivity`; `bx_...` key stored encrypted in Keystore vault and viewable/copyable from the client card; duplicate name prompts Revoke/Renew.
**Summary:** Named Web Client Provisioning, API Key View/Copy & Consent
*   **Add Client Form (BindX Manager):** Users add a new API client by filling out a form with a unique **App Name** and selecting the **Requested Modalities** (`TEXT_LLM`, `VISION`, `SPEECH_TO_TEXT`, `TEXT_TO_SPEECH`, `TEXT_TO_IMAGE`).
*   **BindX Authorization Handshake:** Submitting the form triggers a BindX authorization request (`ConsentActivity` / [`SEC-03`](#req-sec-03)) over the signature-protected bridge for that named client and requested modalities. Once approved, the client appears in BindX's Connected Apps (distinguished with a Web API Client badge rather than a kernel-verified Android package UID) with full per-modality switches, access duration, and instant revocation.
*   **API Key Issuance & Card View/Copy:** A cryptographically random bearer token (`bx_<random>`) is generated upon initial authorization (or explicit key renewal) and stored encrypted in the hardware-backed Keystore vault ([`SEC-04.6`](#req-sec-04-6)). Upon creation, BindX Manager presents copy buttons for both the API key and the full server URL/port. Afterward, the client's app card in BindX / BindX Manager keeps the key masked by default and provides **View** (reveal) and **Copy** controls alongside URL copy so users can reuse the key without being forced to revoke or renew it.
*   **Duplicate App Name Handling (Revoke / Renew Prompt):** Submitting an App Name that already exists does not create a duplicate client; instead, BindX Manager prompts the user to **Revoke** or **Renew** the existing client's API key (renewing immediately invalidates the old token and replaces it with a new encrypted key).
*   **Per-Client Attribution & Enforcement:** Every incoming HTTP request requires `Authorization: Bearer <key>` (401 on missing/invalid/revoked key; 403 on ungranted modality). Inference turns are recorded in BindX's `InferenceAuditLog` attributed to that named client.

### SEC-08.3 Opt-In Audit Proxy Toggle & Self-Loopback Detection
###### req-sec-08-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-08-3) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SEC-009`](../TESTING.md#1-security--authentication-test-cases-sec)
**Notes:** On-device models only by default; opt-in toggle for auditing external Web APIs; active + static self-loopback guard (including Tailnet/proxies).
**Summary:** Audit-Only Upstream Proxy Toggle & Self-Loopback Prevention
*   **On-Device Models Only by Default:** Registered external Web API models ([`SEC-04`](#req-sec-04)) are excluded from `GET /v1/models` and rejected by the local OpenAI server by default (`allowUpstreamWebApiProxy = false`).
*   **Opt-In Audit Proxy Toggle:** An explicit, default-off toggle allows proxying registered external Web API models through BindX's OpenAI server. Both the UI helper text and specification note that **centralized BindX auditing/logging is the sole intended use case**—otherwise proxying remote APIs through the device adds unnecessary latency and processing overhead.
*   **Self-Loopback Detection & Blocking (Loopback, LAN, Tailnet & Proxy Hops):** BindX must never allow adding its own OpenAI API server as an external Web API endpoint ([`SEC-04`](#req-sec-04)), even when addressed via a Tailscale/Tailnet IP, LAN IP, `.local` mDNS hostname, port-forward, or reverse proxy that loops back to the same device:
    *   *Static Local Address Check:* Rejects URLs whose host matches any local `NetworkInterface` IP (`127.0.0.1`, `::1`, LAN IPv4/IPv6, `tun`/`tailscale` interface IPs) on the active server port.
    *   *Active Instance Probe & Hop Header:* Each BindX Manager install persists a random `serverInstanceId` (UUID). The OpenAI server responds to `GET /health` and `GET /v1/models` with `X-BindX-Instance-Id: <serverInstanceId>` (and echoes any `X-BindX-Probe-Nonce` header). When adding or testing an external Web API endpoint—and on every outbound `CloudGatewayService` call via `X-BindX-Origin-Instance`—any match against the local `serverInstanceId` (or recursive origin hop) is rejected immediately with a clear self-loopback error.

### SEC-08.4 OpenAI Text & Vision Endpoints (`models`, `chat/completions`, `responses`)
###### req-sec-08-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-08-4) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SEC-009`](../TESTING.md#1-security--authentication-test-cases-sec)
**Notes:** `GET /v1/models`, `POST /v1/chat/completions`, `POST /v1/responses` for `TEXT_LLM` and `VISION` (base64 `image_url` / `input_image`).
**Summary:** OpenAI Text & Vision Router Endpoints
*   **`GET /v1/models`:** Returns OpenAI `list` envelope containing BindX models permitted for the authenticated API key's granted modalities (and respecting the [`SEC-08.3`](#req-sec-08-3) proxy toggle).
*   **`POST /v1/chat/completions` (`TEXT_LLM`, `VISION`):** Supports streaming SSE (`stream: true`, `data: [DONE]`) and non-streaming JSON; structured `messages`, sampling (`temperature`, `top_p`, `max_tokens`, `stop`), tool calling (`tools`, `tool_choice`, `tool_calls`), thinking/reasoning (`reasoning_content` / `<think>`), and `usage` stats. Multimodal `image_url` base64 data URIs require `VISION` grant and are decoded onto Lane 3 SharedMemory (`IPC-03`).
*   **`POST /v1/responses` (`TEXT_LLM`, `VISION`):** Supports `instructions`, structured `input` (text + `input_image`), `max_output_tokens`, `reasoning.effort`, tool calling, and streaming SSE (`response.output_text.delta`, `response.completed`).
*   **`llama-router` Model Switching:** Routes each request by `model` ID through `IBindXService`, leveraging BindX's on-demand model loading, KV cache, and additive residency/eviction (`ENG-07`). Client disconnects propagate `cancelInference`.

### SEC-08.5 OpenAI Speech-to-Text Endpoint (`POST /v1/audio/transcriptions`)
###### req-sec-08-5
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-08-5) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SEC-009`](../TESTING.md#1-security--authentication-test-cases-sec)
**Notes:** Gated on `SPEECH_TO_TEXT`; multipart audio upload decoded to 16 kHz mono PCM and routed through BindX STT.
**Summary:** OpenAI Audio Transcriptions Endpoint (STT)
*   **`POST /v1/audio/transcriptions` (`SPEECH_TO_TEXT`):** Accepts OpenAI Whisper-compatible `multipart/form-data` (`file`, `model`, optional `language`, `response_format`: `json` / `text` / `verbose_json`). Decodes uploaded audio to 16 kHz 16-bit mono PCM, routes through BindX's STT pipeline (`STT-02` / `STT-05`), and returns the transcript in the requested format.

### SEC-08.6 OpenAI Text-to-Speech Endpoint (`POST /v1/audio/speech`)
###### req-sec-08-6
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-08-6) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SEC-009`](../TESTING.md#1-security--authentication-test-cases-sec)
**Notes:** Gated on `TEXT_TO_SPEECH`; JSON request routed through Piper/Phonon returning WAV or raw PCM audio bytes.
**Summary:** OpenAI Audio Speech Endpoint (TTS)
*   **`POST /v1/audio/speech` (`TEXT_TO_SPEECH`):** Accepts OpenAI-compatible JSON (`model`, `input`, optional `voice`, `response_format`: `wav` / `pcm`, `speed`). Routes through BindX's TTS engines (`TTS-03` Piper / `TTS-06` Phonon) and streams or returns audio bytes with matching `Content-Type` (`audio/wav`, `audio/pcm`).

### SEC-08.7 OpenAI Image Generation Endpoint (`POST /v1/images/generations`)
###### req-sec-08-7
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-sec-08-7) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SEC-009`](../TESTING.md#1-security--authentication-test-cases-sec)
**Notes:** Gated on `TEXT_TO_IMAGE`; JSON prompt routed through BindX diffusion returning `b64_json` PNG data.
**Summary:** OpenAI Images Generations Endpoint (Image Gen)
*   **`POST /v1/images/generations` (`TEXT_TO_IMAGE`):** Accepts OpenAI-compatible JSON (`model`, `prompt`, optional `size`, `n`, `response_format`: `b64_json`). Routes through BindX's on-device diffusion pipeline (`IMG-01`) and returns standard OpenAI `{ "created": <unix>, "data": [{ "b64_json": "<png-base64>" }] }` responses.

---

## Architectural Invariant: Strict Single-Hub Routing

A core architectural law of the BindX platform:
> *"If an app uses AI, it must do it all through BindX so everything can be logged, audited, and controlled. Direct client-side bypass to cloud models is strictly prohibited."*

*   **Anti-Pattern (Cloud Bypass):** A spoke application embedding its own cloud API keys or network client to query external cloud LLMs directly. This evades daemon consent, bypasses token quotas, breaks audit logging, and destroys offline guarantees.
*   **Authorized Web API Routing:** Web API inference must route through `BindXService`, which delegates to `CloudGatewayService` across signature AIDL only when the calling application has **Web API Access** enabled (`allowWebApi = true`, allowed by default). When disabled for an app, Web API models are invisible to that app and cannot be requested. All prompt, token usage, and route metadata are recorded in the local Room audit log (`InferenceAuditLog`) identically to on-device models.
*   **Permissible Edge Exception (<5 MB):** Ultra-compact micro-models running locally inside the spoke client process strictly for pre-IPC sensor gating (such as Silero VAD for silence suppression) are permitted without routing through the daemon.
*   **Zero Incentive for Private Runtimes:** The client SDK and daemon APIs are designed to be as simple as cloud clients (`prompt(text)` + collect tokens) while offering full parameter overrides, eliminating any motivation for spoke developers to bundle duplicate `llama.cpp` binaries or redundant GGUF weights.

## Google Play Compliance Safeguards

To protect apps across the ecosystem from store friction and compliance penalties:
*   **No Dynamic Code Loading (DCL):** Native shared objects (`.so`) are pre-compiled and packaged inside application APKs. Downloaded files from Hugging Face or user SAF folders are strictly static neural weights (`.gguf`, `.onnx`, `.safetensors`).
*   **No Broad Storage Permissions:** All model discovery operates via the Android Storage Access Framework (`ACTION_OPEN_DOCUMENT_TREE`) or internal app storage (`/sdcard/Android/data/...`), completely avoiding Google Play restricted permissions such as `MANAGE_EXTERNAL_STORAGE`.
*   **No `QUERY_ALL_PACKAGES`:** The daemon determines calling application identity dynamically via `Binder.getCallingUid()` and package manager UID resolution, requiring zero broad package visibility declarations.
*   **Zero Background Runaway:** Workloads run within on-demand bound service lifecycles (`BIND_AUTO_CREATE`) and standard foreground services with `FOREGROUND_SERVICE_DATA_SYNC` for active model downloads.
