# BindX Platform: The On-Device AI Daemon & Ecosystem

[![License](https://img.shields.io/badge/License-GPL--3.0-blue.svg)](LICENSE)
[![Zero Network Permission](https://img.shields.io/badge/Network_Access-ZERO_PERMISSIONS-00E676.svg)](docs/spec/SPEC_SEC.md)
[![Platform](https://img.shields.io/badge/Platform-Android_8.1+_(API_27+)-00B0FF.svg)](https://developer.android.com)
[![16KB Page Aligned](https://img.shields.io/badge/Android_15-16KB_Aligned-blueviolet.svg)](docs/DEVICE_DEPLOY.md)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0+-7C4DFF.svg)](https://kotlinlang.org)

> **"One AI model, shared by every Android app — local by default."**  
> *`org.bindx.runtime` has zero `INTERNET` permission. Optional web APIs route only through BindX Manager.*  
> Website & Developer Guide: **[www.bindx.dev](https://www.bindx.dev/)** · Client SDK: **[`bindx-open`](https://github.com/fasternfaster/bindx-open)**

---

### Join the Google Play Closed Beta

1. **Join the tester group:** [bindx-testers on Google Groups](https://groups.google.com/g/bindx-testers) *(required to unlock Play Store beta access)*.
2. **Opt in & install on Google Play:** [BindX](https://play.google.com/apps/testing/org.bindx.runtime) · [BindX Manager](https://play.google.com/apps/testing/org.bindx.manager) · [Spoke Chat](https://play.google.com/apps/testing/org.bindx.chat)

---

### What, Why and How?
BindX delivers local, privacy-first neural inference to Android applications by architecturally decoupling computation from network access. The local inference daemon (`org.bindx.runtime`) runs completely without `android.permission.INTERNET`, ensuring that raw prompts, microphone audio, camera frames, and vector embeddings cannot physically leave the device at the Linux kernel level. High-throughput streaming is achieved via a dedicated 4-lane Binder IPC architecture utilizing POSIX pipes and shared memory.

---

### High-Level Architecture Diagram

```mermaid
flowchart TD
    spoke["<b>Third-Party Spoke Apps &amp; Spoke Chat</b><br/>(Dependency: dev.bindx:client:1.0.0 / org.bindx.chat)"]

    service["<b>BindX Service (Daemon)</b><br/>Package: org.bindx.runtime<br/>Manifest: ZERO INTERNET PERMISSION<br/><br/>• Local Gatekeeper &amp; App Consent Engine<br/>• Modality Kill-Switches (Text, Audio, Vision, Tool)<br/>• Storage Access Framework (SAF) Folder Parser<br/>• Native Engines (llama.cpp, Sherpa-ONNX, Piper, LiteRT, QNN)<br/>• OOM &amp; Idle Cache Lifecycle Manager (Additive RAM Formula)"]

    manager["<b>BindX Manager (UI)</b><br/>Package: org.bindx.manager<br/>Manifest: HAS INTERNET<br/><br/>• Model Catalog &amp; Hugging Face Downloader<br/>• Keystore API Vault<br/>• Optional Cloud / Web API Bridge<br/>• SAF Storage Writer"]

    spoke -->|"1. AIDL (4-Lane Binder IPC)"| service
    service -->|"2. Protected Signature AIDL Bridge"| manager
```
---

### Ecosystem Component & Licensing Map

| Component | Module Identifier | Repository | Visibility | License | Description |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **BindX SDK & Spec** | `:spec`, `:sdk` | `bindx-open` | Public | Apache 2.0 | AIDL contracts, IPC stubs, and Kotlin client library for 3rd-party integration. |
| **BindX Chat Sample** | `:sample-chat` | `bindx-open` | Public | Apache 2.0 | Minimal reference implementation demonstrating client connection in < 200 lines. |
| **BindX Service Daemon** | `:bindx-service` | `bindx-platform` | Public | GPL-3 | System daemon, AIDL service, GGUF scheduler, mmap engine, and audit database. |
| **BindX Manager UI** | `:bindx-ui` | `bindx-platform` | Public | GPL-3 | Model management console, HuggingFace marketplace, background downloader, and cloud bridge. |
| **Spoke Chat (Flagship)** | `:apps:spoke-chat` | `bindx-platform` | Public | GPL-3 | Flagship consumer app with multi-turn vector memory, conversation branching, and neural TTS. |
| **Smart Notes** | `:apps:smart-notes` | `bindx-platform` | Public | GPL-3 | Ambient smart note-taking spoke app demonstration. |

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

See [`CONTRIBUTING.md`](CONTRIBUTING.md) for full prerequisites (including fetching `libsherpa-onnx-c-api.so` via `scripts/fetch_native_prerequisites.py` and placing licensed Qualcomm QAIRT headers/libraries for `:bindx-service`).

```bash
# 1. Clone both repositories into the same parent directory and initialize submodules
git clone https://github.com/fasternfaster/bindx-platform.git
git clone https://github.com/fasternfaster/bindx-open.git
cd bindx-platform
git -C ../bindx-open checkout $(cat bindx-open.rev)
git submodule update --init --recursive

# 2. Run JVM unit tests and assemble debug APKs
./gradlew :bindx-service:testDebugUnitTest :apps:spoke-chat:testDebugUnitTest
./gradlew :apps:spoke-chat:assembleDebug :bindx-ui:assembleDebug

# 3. (Requires QAIRT SDK prerequisites) Build the daemon APK and sideload all three
./gradlew :bindx-service:assembleDebug
adb install -r bindx-service/build/outputs/apk/debug/bindx-service-debug.apk
adb install -r bindx-ui/build/outputs/apk/debug/bindx-ui-debug.apk
adb install -r apps/spoke-chat/build/outputs/apk/debug/spoke-chat-debug.apk
```
---

## Reference Documentation

| Source Document | Primary Subject & Scope |
| :--- | :--- |
| [`docs/spec/SPEC_MAIN.md`](docs/spec/SPEC_MAIN.md) | Master Architecture, System Topology & 4-Lane IPC Strategy |
| [`docs/spec/SPEC_SEC.md`](docs/spec/SPEC_SEC.md) | Zero-Internet Daemon Boundary & Security Isolation |
| [`docs/TESTING.md`](docs/TESTING.md) | Automated Test Matrix & Verification Strategy |
| [`docs/DEVICE_DEPLOY.md`](docs/DEVICE_DEPLOY.md) | Physical Hardware Deployment, 16KB ELF Alignment & Keystore Signing |
| [`docs/MODEL_GUIDE.md`](docs/MODEL_GUIDE.md) | Mobile Model Starter Suite Acquisition & Sidecar Metadata |
| [`docs/spec/SPEC_ENG.md#req-eng-07`](docs/spec/SPEC_ENG.md#req-eng-07) | Additive Memory Residency & Streaming TTS Budget |
| [`docs/releases.md`](docs/releases.md) | Release Signing, Play Publishing & In-App Updates |
