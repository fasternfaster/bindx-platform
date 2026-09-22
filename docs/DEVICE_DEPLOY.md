# BindX Device Deployment, Sideloading & Hardware Guide (`DEVICE_DEPLOY.md`)

Deploy BindX and spoke client applications to physical Android devices via USB, verify 16 KB page size alignment, configure shared debug signing, push neural model weights, and monitor real-time execution.

---

## 1. Prerequisites & USB Debugging Setup

1.  **Enable Developer Options:** Settings -> About phone -> Software information -> Tap **Build number** 7 times until developer mode is confirmed.
2.  **Enable USB Debugging:** Settings -> Developer options -> USB debugging -> **ON**.
3.  **Authorize Workstation:** When prompted on the phone display, tap **Allow** (check *"Always allow from this computer"*).
4.  **Verify Target Connectivity:**
    ```bash
    adb devices -l
    # Your target device must appear as "device" (not "unauthorized" or "offline")
    ```

---

## 2. Building & Sideloading APKs

```bash
# 1. Compile test suite and debug targets
./gradlew assembleDebug

# 2. Find target device serial
adb devices -l

# 3. Install BindX Service (Daemon) and Spoke Chat (Client)
adb -s <SERIAL> install -r bindx-service/build/outputs/apk/debug/bindx-service-debug.apk
adb -s <SERIAL> install -r apps/spoke-chat/build/outputs/apk/debug/spoke-chat-debug.apk
```

---

## 3. Android 15+ 16 KB Page Alignment Verification

Modern Android 15 kernels (e.g., Samsung Galaxy S25 Ultra) enforce 16 KB virtual memory pages. Binaries compiled with 4 KB page boundaries fail to load at runtime.

The system checker flags two distinct failure modes:
1.  **`LOAD segment not aligned`:** ELF `LOAD` alignment is `0x1000` (4 KB). Fix the linker configuration (`-Wl,-z,max-page-size=16384`) or drop the unaligned library.
2.  **`Unknown error`:** The ELF binary is 16 KB aligned, but the `.so` zip entry in the APK container is not 16 KB aligned. Set uncompressed JNI packaging (`android.packagingOptions.jniLibs.useLegacyPackaging = false` in AGP 8.5+) so `zipalign -P 16 -v 4` applies.

### Pre-Ship Verification Commands
Before shipping native changes, inspect every shared object in `lib/arm64-v8a/*.so` and test APK zip alignment:

```bash
# 1. Check ELF LOAD segment alignment (must be 0x4000)
llvm-readelf -l libbindx_native.so | grep -E "LOAD|Align"
# Assertion: LOAD Align must report 0x4000 (16384). 0x1000 (4096) is an immediate ship blocker.

# 2. Check APK zip entry 16KB alignment
zipalign -c -P 16 -v 4 bindx-service-debug.apk
# Assertion: Verification must report "Verification successful"
```

### NDK OpenMP Trap
NDK `libomp.so` defaults to 4 KB alignment and triggers system loader crashes. BindX CMake sets `-DGGML_OPENMP=OFF`; `llama.cpp` uses its own internal thread pool. Do not re-enable OpenMP unless shipping an explicitly 16 KB-aligned runtime.

---

## 4. Shared Debug Signing Architecture

Debug APKs (local `./gradlew assembleDebug` and GitHub Actions Alpha workflows) are signed with the **same committed keystore** under `keystore/` (`bindx-debug.keystore` + `debug.properties`).

*   Local builds pick up signing configuration automatically via `keystore/debug-signing.gradle` applied in each app module (`:bindx-service`, `:apps:spoke-chat`, `:bindx-ui`, `:apps:smart-notes`).
*   Ensures that local developer workstations, Minisforum build boxes, and GitHub Actions CI VMs produce APKs with identical cryptographic certificates, enabling smooth `-r` updates without signature collision.
*   **DEBUG ONLY:** Never use this keystore for Google Play Store production distribution.

### One-Time Uninstall When Switching Certificates
If a device has previously installed apps signed with Android's default debug key (or any other certificate), updates will fail with `"App not installed"` due to certificate mismatch. Perform a one-time uninstall:

```bash
adb -s <SERIAL> uninstall org.bindx.runtime
adb -s <SERIAL> uninstall org.bindx.chat
# If previously installed:
adb -s <SERIAL> uninstall org.bindx.manager
adb -s <SERIAL> uninstall org.bindx.notes
```
Once uninstalled, reinstall the Alpha or local debug APKs. Subsequent `-r` updates will succeed cleanly.

---

## 5. GitHub Releases & Distribution Workflows

### Alpha Releases (Rolling)
*   **Trigger:** Automatically on merge to `master`, or manual trigger via **Actions -> Release Alpha APKs -> Run workflow**.
*   **Asset Names (Soft-Replaced Prerelease):**
    1.  `bindx-service-alpha-debug.apk` -- BindX Daemon (`org.bindx.runtime`)
    2.  `sample-spoke-chat-alpha-debug.apk` -- Sample Spoke Chat (`org.bindx.chat`)
*   *Note:* BindX Manager and Smart Notes are temporarily excluded from Alpha builds during core engine stabilization.

### Stable Releases (Versioned)
*   **Trigger:** Push a version tag (e.g. `git tag v1.0.0 && git push origin v1.0.0`) or manual trigger with version string.
*   **Assets Published (All 4 Apps):**
    1.  `bindx-service-vX.Y.Z-debug.apk`
    2.  `sample-spoke-chat-vX.Y.Z-debug.apk`
    3.  `bindx-ui-vX.Y.Z-debug.apk`
    4.  `sample-smart-notes-vX.Y.Z-debug.apk`

### Sideloading via Phone Browser
1.  On device, open GitHub in a browser while logged in.
2.  Navigate to **Releases** -> select **Alpha (rolling)** or **Stable vX.Y.Z**.
3.  Download and install `bindx-service` first, then `sample-spoke-chat`.
4.  Launch **BindX** once before starting Spoke Chat.

---

## 6. Model File Staging & ADB Push Workflows

BindX loads neural weights from app-specific external storage (preferred for reliable `file://` native memory mapping):

```bash
# 1. Create target directory
adb -s <SERIAL> shell mkdir -p /sdcard/Android/data/org.bindx.runtime/files/models/

# 2. Push GGUF text model (e.g. Qwen 2.5 0.5B, ~398 MB)
adb -s <SERIAL> push path/to/qwen2.5-0.5b-instruct-q4_k_m.gguf \
    /sdcard/Android/data/org.bindx.runtime/files/models/
```

### Staging Piper Neural TTS (ONNX + JSON Sidecar)
Piper voices require **both** the `.onnx` weight binary and the matching `.onnx.json` configuration sidecar (containing `phoneme_id_map` and sample rate) in the same directory:

```bash
adb -s <SERIAL> push en_US-ryan-medium.onnx \
    /sdcard/Android/data/org.bindx.runtime/files/models/
adb -s <SERIAL> push en_US-ryan-medium.onnx.json \
    /sdcard/Android/data/org.bindx.runtime/files/models/
```

> [!WARNING]
> SAF `content://` URIs can load the ONNX weights via `ContentResolver`, but historically failed to deserialize the JSON sidecar, leading to an empty `phoneme_id_map` and an unusable 0.5s audio chirp. Storing voices under `/sdcard/Android/data/org.bindx.runtime/files/models/` (`file://`) guarantees direct filesystem sidecar resolution.

---

## 7. Recommended Models by Device Hardware Tier

| Device Tier | Device Examples | RAM | Max Model Size | Recommended Models |
| :--- | :--- | :--- | :--- | :--- |
| **Flagship** | Samsung Galaxy S25 Ultra, Pixel 9 Pro | 12+ GB | ~4 GB | Qwen 2.5 0.5B (`Q4_K_M`), Gemma 4 E2B LiteRT / GGUF |
| **Mid-Range** | Galaxy A54, Pixel 7a | 6-8 GB | ~1.5 GB | Qwen 2.5 0.5B (`Q4_K_M`), BK-SDM-Tiny LCM |
| **Budget** | Devices with 4 GB RAM | 4 GB | ~500 MB | SmolLM2 360M (`Q4_K_M`), Bonsai 1.7B (`Q1_0`) |

*For direct 1-click model download links and sidecar schemas, see [`MODEL_GUIDE.md`](MODEL_GUIDE.md).*

---

## 8. Application Launch & Verification

```bash
# 1. Launch BindX Daemon first
adb -s <SERIAL> shell am start -n org.bindx.runtime/.ui.MainActivity

# 2. Launch Spoke Chat
adb -s <SERIAL> shell am start -n org.bindx.chat/.MainActivity

# 3. Check model files staged on device
adb -s <SERIAL> shell ls -la /sdcard/Android/data/org.bindx.runtime/files/models/

# 4. Watch real-time native inference logs
adb -s <SERIAL> logcat -s "BindX" "NativeEngine" "PiperTtsEngine" "OnnxEngine" "EnglishG2P" "LiteRtLlmEngine"
```

---

## 9. Streaming TTS & Memory Overlap Overrides (ADB)

BindX defaults to **SERIAL** mode for Gemma-sized models (~3 GB GGUF) to prevent low-memory killer (LMKD) events. To force mid-generation **OVERLAP** mode for experimental evaluation:

```bash
adb shell "mkdir -p /sdcard/Android/data/org.bindx.chat/files"
adb shell "echo overlap > /sdcard/Android/data/org.bindx.chat/files/tts_stream_mode"
# Supported values: auto | overlap | serial | degraded
```

To monitor warm `OrtSession` reuse and sentence prefetching:
```bash
adb logcat -s SpokeAudioAssistant:I StreamingTtsBudget:I InferencePipeline:I OnnxEngine:I PiperTtsEngine:I
```
*Assertion:* Logcat should report one `Successfully loaded ONNX session` per multi-sentence speak session, never per sentence. Chunk $N+1$ synthesizes while chunk $N$ plays.

---

## 10. Troubleshooting Guide

*   **Device Not Detected:** Ensure USB cable supports data transfer (not charge-only). Reset the ADB server: `adb kill-server && adb start-server`.
*   **"Unauthorized" Status:** Unlock device display and tap "Allow" on the USB debugging authorization modal. If persistent: Settings -> Developer options -> Revoke USB debugging authorizations, then reconnect cable.
*   **Model Not Recognized:** Verify `.gguf` file exists in `/sdcard/Android/data/org.bindx.runtime/files/models/`. Open BindX and tap **[ ↻ Rescan ]**.
*   **Samsung File Transfer Mode:** On Samsung devices, set USB mode to "File Transfer / MTP" in Developer options -> Default USB configuration.
*   **No Sound on TTS Playback:** Confirm that both `.onnx` and `.onnx.json` exist with matching filenames in the models folder.
