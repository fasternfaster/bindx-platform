# AI Hub Android: The On-Device AI Ecosystem

[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![Zero Network Permission](https://img.shields.io/badge/Network_Access-ZERO_PERMISSIONS-00E676.svg)](SECURITY.md)
[![Platform](https://img.shields.io/badge/Platform-Android_8.0+_(API_26+)-00B0FF.svg)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0+-7C4DFF.svg)](https://kotlinlang.org)

> **"Your Phone. Your AI. Zero Cloud."**  
> *True on-device intelligence. Never leaves your pocket.*

---

## Overview

**AI Hub** is an open-source system daemon and developer ecosystem that provides standardized, private, on-device neural inference for third-party Android applications.

By separating the **Zero-Permission Inference Daemon (`com.aihub.daemon`)** from the **Internet-Enabled Asset & Cloud Manager (`com.aihub.manager`)**, AI Hub offers an ironclad, mathematically and kernel-verified guarantee that user prompts, audio recordings, and images never leave the device.

```
┌────────────────────────────────────────────────────────────────────────┐
│                          Third-Party Spoke Apps                        │
│                   (Dependencies: hub-client-sdk.aar)                   │
└───────────────────────────────────┬────────────────────────────────────┘
                                    │ 1. AIDL (High-Speed Binder IPC)
                                    ▼
┌────────────────────────────────────────────────────────────────────────┐
│                        App 1: AI Hub (Daemon)                          │
│                      Package: com.aihub.daemon                         │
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
│ App 2: AI Model Manager      │        │ App 3: Agentic Action Harness  │
│ Package: com.aihub.manager   │        │ Package: com.aihub.harness     │
│ Manifest: HAS INTERNET       │        │ Manifest: ACCESSIBILITY / ADB  │
│                              │        │                                │
│ • Model Catalog & Downloader │        │ • Floating Overlay Pill (Alert)│
│ • Keystore API Vault         │        │ • Accessibility Tree Parser    │
│ • Cloud Inference Fallback   │        │ • MediaProjection Screenshot   │
│ • SAF Storage Writer         │        │ • ADB / Shizuku Touch/Key Inject│
└──────────────────────────────┘        └────────────────────────────────┘
```

> 📖 **Documentation:**  
> - **[Architecture specification](docs/SPECIFICATION.md)** — topology, Binder, RAM, consent, models, Inspector.  
> - **[Device deployment](docs/DEVICE_DEPLOY.md)** — build, sideload, models, 16 KB pages.  
> - **[Engineering roadmap](docs/ROADMAP.md)** — phased backlog (pipes, engines, harness, multimodal).

---

## Architectural Guarantees

1. **Zero Internet Daemon:** `com.aihub.daemon` completely omits `android.permission.INTERNET`. Outbound socket creation is physically blocked by the Linux kernel.
2. **Zero-Copy Memory Mapping (`mmap`):** Large model weights (`.gguf`) are mapped directly from user storage into native virtual memory via detached file descriptors, avoiding duplicate multi-gigabyte RAM copies.
3. **App Consent & Quota Vault:** Spoke apps must be approved by the user via a translucent bottom-sheet consent dialog with built-in expiration options (*"Session"*, *"24 Hours"*, or *"Always"*).
4. **4-Lane 1MB IPC Transport Strategy:**
   - *Control Lane:* Standard synchronous AIDL (< 1 KB) for state handshakes.
   - *Text Streaming Lane:* Asynchronous Binder token pipes (`ParcelFileDescriptor.createPipe()`).
   - *Vision Frame Lane:* Read-only ashmem/`SharedMemory` for 4K frames without Binder parcel bloat.
   - *Audio Chunk Lane:* 500ms sliding raw PCM Binder streams with edge Silero VAD filtering.
5. **Separation of Risk (App 3 Harness):** Risky permissions (`BIND_ACCESSIBILITY_SERVICE`, `SYSTEM_ALERT_WINDOW`, `PROJECT_MEDIA`) are quarantined inside `com.aihub.harness`, safeguarding `ai-hub` and `ai-model-manager` from Play Store rejection.

---

## Ecosystem Modules

| Module | Type | License | Status | Description |
| :--- | :--- | :--- | :--- | :--- |
| **`:core-aidl`** | Library | Apache 2.0 | Complete | Shared AIDL interfaces (`IHubAiService`, `IInferenceCallback`), parcelables, and error codes. |
| **`:hub-client-sdk`** | Library (AAR) | Apache 2.0 | Complete | Lightweight client SDK for spoke app developers with Kotlin Coroutines Flow. |
| **`:ai-hub`** | Application | Apache 2.0 | Complete | Core daemon without internet access; manages Room DB, C++ NDK mmap engine, and consent. |
| **`:ai-model-manager`** | Application | Apache 2.0 | Complete | Background model downloader (WorkManager), Android Keystore vault, and cloud fallback bridge. |
| **`:ai-harness`** | Application | Apache 2.0 | Roadmap | Agentic action runner with accessibility tree parser, screen grabber, and Shizuku/ADB execution. |
| **`:samples:sample-spoke-chat`** | Application | Apache 2.0 | Complete | Reference chatbot showing streaming, cancellation, and missing-hub onboarding. |
| **`:samples:sample-smart-notes`** | Application | Apache 2.0 | Complete | 100% offline Markdown notes app with AI summarization, grammar, and voice note transcription. |

---

## 5-Minute Developer Quickstart

Third-party Android app developers can integrate on-device AI in three simple steps:

### 1. Add Gradle Dependency

```kotlin
// build.gradle.kts
dependencies {
    implementation("io.aihub:client-sdk:1.0.0")
}
```

### 2. Declare Daemon Query in `AndroidManifest.xml`

```xml
<manifest>
    <queries>
        <package android:name="com.aihub.daemon" />
    </queries>
    <uses-permission android:name="com.aihub.daemon.permission.BIND_AI_SERVICE" />
</manifest>
```

### 3. Connect and Stream Tokens

```kotlin
import io.aihub.client.HubClient

class ChatActivity : ComponentActivity() {

    private var client: HubClient? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Check if AI Hub is installed
        if (!HubClient.isInstalled(this)) {
            HubClient.openInstallPage(this) // Redirects to Google Play
            return
        }

        // Connect to daemon
        HubClient.connect(this, onReady = { hub ->
            client = hub
        })
    }

    fun askAi(promptText: String) {
        lifecycleScope.launch {
            client?.prompt(promptText)?.collect { token ->
                // Update your UI in real time as tokens arrive
                chatTextView.append(token)
            }
        }
    }
}
```

---

## Verifying the Privacy Guarantee

You can independently verify that the AI Hub Daemon has zero internet permissions using standard Android developer tools:

```bash
# Dump all permissions declared in the AI Hub Daemon APK:
aapt dump permissions ai-hub/build/outputs/apk/debug/ai-hub-debug.apk

# Output confirms:
# package: com.aihub.daemon
# (Notice: android.permission.INTERNET is completely absent)
```

---

## Community & Contributing

We welcome contributions from the community! Check out [CONTRIBUTING.md](CONTRIBUTING.md) to get started and read our [SECURITY.md](SECURITY.md) policy.

## License

This project is licensed under the **Apache License, Version 2.0** - see the [LICENSE](LICENSE) file for details. Third-party spoke applications can link `hub-client-sdk` into closed-source or commercial apps without any viral copyleft restrictions.
