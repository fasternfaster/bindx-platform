# BindX Platform: The On-Device AI Daemon & Ecosystem

[![License](https://img.shields.io/badge/License-Proprietary_Commercial-red.svg)](LICENSE)
[![Zero Network Permission](https://img.shields.io/badge/Network_Access-ZERO_PERMISSIONS-00E676.svg)](SECURITY.md)
[![Platform](https://img.shields.io/badge/Platform-Android_8.0+_(API_26+)-00B0FF.svg)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0+-7C4DFF.svg)](https://kotlinlang.org)

> **"Your Phone. Your AI. Zero Cloud."**  
> *True on-device intelligence. Never leaves your pocket.*

---

## Overview

**BindX** provides standardized, private, on-device neural inference for third-party Android applications.

By separating the **Zero-Permission Inference Daemon (`org.bindx.runtime`)** from the **Internet-Enabled Asset & Cloud Manager (`org.bindx.manager`)**, BindX offers an ironclad, kernel-verified guarantee that user prompts, audio recordings, and images never leave the device without user consent.

```
┌────────────────────────────────────────────────────────────────────────┐
│                          Third-Party Spoke Apps                        │
│                   (Dependency: org.bindx:client:1.0.0)                 │
└───────────────────────────────────┬────────────────────────────────────┘
                                    │ 1. AIDL (High-Speed Binder IPC)
                                    ▼
┌────────────────────────────────────────────────────────────────────────┐
│                        App 1: BindX Service (Daemon)                   │
│                      Package: org.bindx.runtime                         │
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
┌──────────────────────────────┐        ┌────────────────────────────────┐
│ App 2: BindX Manager (UI)    │        │ App 3: Agentic Action Harness  │
│ Package: org.bindx.manager   │        │ Package: org.bindx.harness     │
│ Manifest: HAS INTERNET       │        │ Manifest: ACCESSIBILITY / ADB  │
│                              │        │                                │
│ • Model Catalog & Downloader │        │ • Floating Overlay Pill (Alert)│
│ • Keystore API Vault         │        │ • Accessibility Tree Parser    │
│ • Cloud Inference Fallback   │        │ • MediaProjection Screenshot   │
│ • SAF Storage Writer         │        │ • ADB / Shizuku Touch/Key Inject│
└──────────────────────────────┘        └────────────────────────────────┘
```

> 📖 **Platform Documentation:**  
> - **[Architecture specification](docs/SPECIFICATION.md)** — topology, Binder, RAM, consent, models, Inspector.  
> - **[Device deployment](docs/DEVICE_DEPLOY.md)** — build, sideload, models, 16 KB pages.  
> - **[Engineering roadmap](docs/ROADMAP.md)** — phased backlog (pipes, engines, harness, multimodal).

---

## Architectural Guarantees

1. **Zero Internet Daemon:** `org.bindx.runtime` completely omits `android.permission.INTERNET`. Outbound socket creation is physically blocked by the Linux kernel.
2. **Zero-Copy Memory Mapping (`mmap`):** Large model weights (`.gguf`) are mapped directly from user storage into native virtual memory via detached file descriptors, avoiding duplicate multi-gigabyte RAM copies.
3. **App Consent & Quota Vault:** Spoke apps must be approved by the user via a translucent bottom-sheet consent dialog with built-in expiration options (*"Session"*, *"24 Hours"*, or *"Always"*).
4. **4-Lane 1MB IPC Transport Strategy:**
   - *Control Lane:* Standard synchronous AIDL (< 1 KB) for state handshakes.
   - *Text Streaming Lane:* Asynchronous Binder token pipes (`ParcelFileDescriptor.createPipe()`).
   - *Vision Frame Lane:* Read-only ashmem/`SharedMemory` for 4K frames without Binder parcel bloat.
   - *Audio Chunk Lane:* 500ms sliding raw PCM Binder streams with edge Silero VAD filtering.
5. **Separation of Risk (App 3 Harness):** Quarantines elevated permissions (`BIND_ACCESSIBILITY_SERVICE`, `SYSTEM_ALERT_WINDOW`, `PROJECT_MEDIA`) inside `org.bindx.harness`, safeguarding `bindx-service` and `bindx-ui` from Play Store policy conflicts.

---

## Ecosystem Component & Licensing Map

| Component | Repository | Visibility | License | Description |
| :--- | :--- | :--- | :--- | :--- |
| **BindX SDK & Spec** (`:spec`, `:sdk`) | `bindx-open` | Public | Apache 2.0 | AIDL contracts, IPC stubs, and Kotlin client library for 3rd-party integration. |
| **BindX Chat Sample** (`:sample-chat`) | `bindx-open` | Public | Apache 2.0 | Minimal reference implementation demonstrating client connection in < 200 lines. |
| **BindX Service Daemon** (`:bindx-service`) | `bindx-platform` | Private | Proprietary / Dual (AGPLv3/OEM) | System daemon, AIDL service, GGUF resource scheduler, mmap engine, and audit database. |
| **BindX Manager UI** (`:bindx-ui`) | `bindx-platform` | Private | Proprietary Commercial | Model management console, HuggingFace marketplace, background downloader, and cloud bridge. |
| **Spoke Chat (Flagship)** (`:apps:spoke-chat`) | `bindx-platform` | Private | Proprietary Commercial | Flagship consumer app with multi-turn vector memory, conversation branching, and neural TTS. |
| **Smart Notes** (`:apps:smart-notes`) | `bindx-platform` | Private | Proprietary Commercial | Ambient smart note-taking spoke app demonstration. |

---

## Quickstart (Building the Platform)

### 1. Build and Test All Modules
```bash
./gradlew testDebugUnitTest
./gradlew assembleDebug
```

### 2. Sideload to Device
```bash
./install-and-run.bat
```
