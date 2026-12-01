# BindX Platform: The On-Device AI Daemon & Ecosystem

[![License](https://img.shields.io/badge/License-GPL--3.0-blue.svg)](LICENSE)
[![Zero Network Permission](https://img.shields.io/badge/Network_Access-ZERO_PERMISSIONS-00E676.svg)](docs/spec/SPEC_SEC.md)
[![Platform](https://img.shields.io/badge/Platform-Android_8.0+_(API_26+)-00B0FF.svg)](https://developer.android.com)
[![16KB Page Aligned](https://img.shields.io/badge/Android_15-16KB_Aligned-blueviolet.svg)](docs/DEVICE_DEPLOY.md)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0+-7C4DFF.svg)](https://kotlinlang.org)

> **"Your Phone. Your AI. Zero Cloud."**  
> *True on-device intelligence. Never leaves your pocket.*

---

### Join the Google Play Closed Beta

1. **Join the tester group:** [bindx-testers on Google Groups](https://groups.google.com/g/bindx-testers) *(required to unlock Play Store beta access)*.
2. **Opt in & install on Google Play:** [BindX](https://play.google.com/apps/testing/org.bindx.runtime) · [BindX Manager](https://play.google.com/apps/testing/org.bindx.manager) · [Spoke Chat](https://play.google.com/apps/testing/org.bindx.chat)

---

### What, Why and How?
BindX delivers local, privacy-first neural inference to Android applications by architecturally decoupling computation from network access. The local inference daemon (`org.bindx.runtime`) runs completely without `android.permission.INTERNET`, ensuring that raw prompts, microphone audio, camera frames, and vector embeddings cannot physically leave the device at the Linux kernel level. High-throughput streaming is achieved via a dedicated 4-lane Binder IPC architecture utilizing POSIX pipes and shared memory.

---

### High-Level Architecture Diagram
```
┌────────────────────────────────────────────────────────────────────────┐
│                          Third-Party Spoke Apps                        │
│                   (Dependency: org.bindx:client:1.0.0)                 │
└───────────────────────────────────┬────────────────────────────────────┘
                                    │ 1. AIDL (High-Speed Binder IPC)
                                    ▼
┌────────────────────────────────────────────────────────────────────────┐
│                        App 1: BindX Service (Daemon)                   │
│                      Package: org.bindx.runtime                        │
│                    Manifest: ZERO INTERNET PERMISSION                  │
│                                                                        │
│ • Local Gatekeeper & App Consent Engine                                │
│ • Modality Kill-Switches (Text, Audio, Vision, Tool)                   │
│ • Storage Access Framework (SAF) Folder Parser                         │
│ • Native Execution Engine (llama.cpp / whisper.cpp via mmap)           │
│ • OOM & Idle Cache Lifecycle Manager (Additive RAM Formula)            │
└──────────────┬──────────────────────────────────────────┬──────────────┘
               │ 2. Protected Signature AIDL Bridge       │ 3. Secure Action IPC
               ▼                                          ▼
┌──────────────────────────────┐        ┌─────────────────────────────────┐
│ App 2: BindX Manager (UI)    │        │ App 3: Agentic Action Harness   │
│ Package: org.bindx.manager   │        │ Package: org.bindx.harness      │
│ Manifest: HAS INTERNET       │        │ Manifest: ACCESSIBILITY / ADB   │
│                              │        │                                 │
│ • Model Catalog & Downloader │        │ • Floating Overlay Pill (Alert) │
│ • Keystore API Vault         │        │ • Accessibility Tree Parser     │
│ • Cloud Inference Fallback   │        │ • MediaProjection Screenshot    │
│ • SAF Storage Writer         │        │ • ADB / Shizuku Touch/Key Inject│
└──────────────────────────────┘        └─────────────────────────────────┘
```

> **Alt-Text:**  
> A three-app modular topology on Android. Third-party spoke applications communicate across Binder IPC to App 1 (`org.bindx.runtime`), the system daemon lacking internet permissions[cite: [2](#cite-2)]. App 1 performs local inference across native runtimes and coordinates with App 2 (`org.bindx.manager`) via signature-only AIDL for network model downloads[cite: [2](#cite-2), [3](#cite-3)]. App 1 coordinates with App 3 (`org.bindx.harness`) for privileged OS automation (Accessibility and MediaProjection)[cite: [2](#cite-2)].

```mermaid
flowchart TD
    spoke["<b>Third-Party Spoke Apps</b><br/>(Dependency: org.bindx:client:1.0.0)"]

    service["<b>App 1: BindX Service (Daemon)</b><br/>Package: org.bindx.runtime<br/>Manifest: ZERO INTERNET PERMISSION<br/><br/>• Local Gatekeeper & App Consent Engine<br/>• Modality Kill-Switches (Text, Audio, Vision, Tool)<br/>• Storage Access Framework (SAF) Folder Parser<br/>• Native Execution Engine (llama.cpp / whisper.cpp via mmap)<br/>• OOM & Idle Cache Lifecycle Manager (Additive RAM Formula)"]

    manager["<b>App 2: BindX Manager (UI)</b><br/>Package: org.bindx.manager<br/>Manifest: HAS INTERNET<br/><br/>• Model Catalog & Downloader<br/>• Keystore API Vault<br/>• Cloud Inference Fallback<br/>• SAF Storage Writer"]

    harness["<b>App 3: Agentic Action Harness</b><br/>Package: org.bindx.harness<br/>Manifest: ACCESSIBILITY / ADB<br/><br/>• Floating Overlay Pill (Alert)<br/>• Accessibility Tree Parser<br/>• MediaProjection Screenshot<br/>• ADB / Shizuku Touch/Key Inject"]

    spoke -->|"1. AIDL (High-Speed Binder IPC)"| service
    service -->|"2. Protected Signature AIDL Bridge"| manager
    service -->|"3. Secure Action IPC"| harness
```
---

### Ecosystem Component & Licensing Map

| Component | Module Identifier | Repository | Visibility | License | Description |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **BindX SDK & Spec** | `:spec`, `:sdk` | `bindx-open` | Public | Apache 2.0 | AIDL contracts, IPC stubs, and Kotlin client library for 3rd-party integration. |
| **BindX Chat Sample** | `:sample-chat` | `bindx-open` | Public | Apache 2.0 | Minimal reference implementation demonstrating client connection in < 200 lines. |
| **BindX Service Daemon** | `:bindx-service` | `bindx-platform` | Private | GPL-3 | System daemon, AIDL service, GGUF scheduler, mmap engine, and audit database. |
| **BindX Manager UI** | `:bindx-ui` | `bindx-platform` | Private | GPL-3 | Model management console, HuggingFace marketplace, background downloader, and cloud bridge. |
| **Spoke Chat (Flagship)** | `:apps:spoke-chat` | `bindx-platform` | Private | GPL-3 | Flagship consumer app with multi-turn vector memory, conversation branching, and neural TTS. |
| **Smart Notes** | `:apps:smart-notes` | `bindx-platform` | Private | GPL-3 | Ambient smart note-taking spoke app demonstration. |

BindX's own platform code is GPL-3. See [LICENSE](LICENSE). Qualcomm QNN and the other third-party components keep their own licenses. See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) and [NOTICE.txt](NOTICE.txt).

---

### Platform Documentation Chapters

*   **[Verification Matrix (`docs/TESTING.md`)](docs/TESTING.md):** Test gates for security, IPC, engines, models, and spokes.
*   **[System Specifications (`docs/spec/SPEC_MAIN.md`)](docs/spec/SPEC_MAIN.md):** Deep-dive technical specifications, algorithms, hardware adaptations, and architectural gotchas organized hierarchically by domain tag.
    *   [Security & Isolation Specification (`SPEC_SEC.md`)](docs/spec/SPEC_SEC.md)
    *   [IPC Transport Lanes Specification (`SPEC_IPC.md`)](docs/spec/SPEC_IPC.md)
    *   [Native Engine & Lifecycle Specification (`SPEC_ENG.md`)](docs/spec/SPEC_ENG.md)
    *   [Model Catalog & Asset Specification (`SPEC_AST.md`)](docs/spec/SPEC_AST.md)
    *   [Spoke UX & Observability Specification (`SPEC_SPOKE.md`)](docs/spec/SPEC_SPOKE.md)
    *   [Agentic Action Harness Specification (`SPEC_ACT.md`)](docs/spec/SPEC_ACT.md)
*   **[Device Deployment & Sideloading (`docs/DEVICE_DEPLOY.md`)](docs/DEVICE_DEPLOY.md):** ADB push, shared debug signing, 16 KB ELF page alignment, and storage layouts.
*   **[Mobile Model Acquisition Guide (`docs/MODEL_GUIDE.md`)](docs/MODEL_GUIDE.md):** Starter pack model downloads, format constraints, and sidecar metadata structures.

---

### Quickstart: Building and Installing

```bash
# 1. Compile test suite and debug targets
./gradlew testDebugUnitTest
./gradlew assembleDebug

# 2. Sideload to connected physical target or emulator
adb install -r bindx-service/build/outputs/apk/debug/bindx-service-debug.apk
adb install -r apps/spoke-chat/build/outputs/apk/debug/spoke-chat-debug.apk
```
---

## Document Citations & Reference Traceability

| Citation Key | Source Document | Primary Subject & Scope |
| :--- | :--- | :--- |
| <a id="cite-1" name="cite-1"></a>**`[1]`** | [`IN_PROGRESS.md`](IN_PROGRESS.md) | Active Sprint Status & Live Voice STT Architecture Pivot |
| <a id="cite-2" name="cite-2"></a>**`[2]`** | [`docs/spec/SPEC_MAIN.md`](docs/spec/SPEC_MAIN.md) | Master Architecture, System Topology & 4-Lane IPC Strategy |
| <a id="cite-3" name="cite-3"></a>**`[3]`** | [`docs/spec/SPEC_SEC.md`](docs/spec/SPEC_SEC.md) | Zero-Internet Daemon Boundary & Security Isolation |
| <a id="cite-4" name="cite-4"></a>**`[4]`** | [`docs/TESTING.md`](docs/TESTING.md) | Automated Test Matrix & Verification Strategy |
| <a id="cite-5" name="cite-5"></a>**`[5]`** | [`docs/SPRINTS.md`](docs/SPRINTS.md) | Master Sprint Index & Epic Backlogs |
| <a id="cite-6" name="cite-6"></a>**`[6]`** | [`docs/DEVICE_DEPLOY.md`](docs/DEVICE_DEPLOY.md) | Physical Hardware Deployment, 16KB ELF Alignment & Keystore Signing |
| <a id="cite-7" name="cite-7"></a>**`[7]`** | [`docs/MODEL_GUIDE.md`](docs/MODEL_GUIDE.md) | Mobile Model Starter Suite Acquisition & Sidecar Metadata |
| <a id="cite-8" name="cite-8"></a>**`[8]`** | [`docs/spec/SPEC_ENG.md#req-eng-07`](docs/spec/SPEC_ENG.md#req-eng-07) | Additive Memory Residency & Streaming TTS Budget |
| <a id="cite-9" name="cite-9"></a>**`[9]`** | [`docs/DEVICE_DEPLOY.md#5-github-releases--distribution-workflows`](docs/DEVICE_DEPLOY.md#5-github-releases--distribution-workflows) | GitHub Releases Workflows & Release Distribution |
| <a id="cite-10" name="cite-10"></a>**`[10]`** | [`docs/ROADMAP.md`](docs/ROADMAP.md) | Engineering Backlog & Phased Milestone History |
