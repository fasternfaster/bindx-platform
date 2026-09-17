# Device Deployment Guide

Deploy AI Hub and sample apps to a physical Android device via USB.

## Prerequisites

1. **Enable Developer Options**: Settings → About phone → Software information → Tap "Build number" 7 times
2. **Enable USB Debugging**: Settings → Developer options → USB debugging → ON
3. **Authorize computer**: When prompted on the phone, tap "Allow" (check "Always allow from this computer")
4. **Verify**: Run `adb devices -l` — your device should appear as `device` (not `unauthorized`)

## Build & Install

```bash
# Build all modules
./gradlew assembleDebug

# Find your device serial
adb devices -l

# Install AI Hub (daemon) and Spoke Chat (sample client)
adb -s <SERIAL> install -r ai-hub/build/outputs/apk/debug/ai-hub-debug.apk
adb -s <SERIAL> install -r samples/sample-spoke-chat/build/outputs/apk/debug/sample-spoke-chat-debug.apk
```


## 16 KB page size (Android 15+ / S25)

The S25 Ultra kernel uses 16 KB pages. The system checker flags two different
failures:

- **`LOAD segment not aligned`** — ELF `LOAD` align is `0x1000` (4 KB). Fix
  the linker (`-Wl,-z,max-page-size=16384`) or drop the library.
- **`Unknown error`** — ELF is often already 16 KB; the `.so` zip entry in the
  APK is not 16 KB-aligned. Use uncompressed JNI packaging (`useLegacyPackaging
  = false`, AGP 8.5+) so `zipalign -P 16` applies.

Hub cmake already passes `-Wl,-z,max-page-size=16384` for
`libaihub_native.so` and `libaihub_whisper.so`.

**Before shipping native changes**, unzip the APK and check every `lib/arm64-v8a/*.so`:

```
llvm-readelf -l libfoo.so
zipalign -c -P 16 -v 4 app.apk
```

`LOAD` `Align` must be `0x4000`. `0x1000` is a ship blocker. Zip check must pass.

Hub cmake sets `GGML_OPENMP OFF` so NDK **`libomp.so`** (4 KB) is not packaged.
llama.cpp uses its own thread pool. Do not re-enable OpenMP unless you ship a
16 KB-aligned runtime. If the warning comes back, a new `.so` is unaligned —
do not package it.

See `ai-hub/src/main/cpp/CMakeLists.txt`.

## Inspector STT replay (Whisper)

Hub audit hints look like `[WAV Audio: N bytes, file: /data/user/0/…/stt_audio/….wav]`
(space after `file:`). `extractAudioPathHints` / `resolveAudioFile` must skip that
space; otherwise Inspector shows **No mic WAV** and hides Listen even when the
file is on disk.

- `ACTION_TEST_STT` **force-retains** the fixture WAV so Inspector can play it
  without turning on Settings → Keep user voice (that toggle still gates real mic).
- Standalone STT rows are user turns (transcript + Listen), not Voice-chip-only.
- Whisper **tiny.en** on ~1s Piper is lossy. Pad 500ms silence each side.
  Ryan medium transcribed `Hello from AI Hub.` exactly; lessac-low did not.
- Sideload Hub with `adb install -r -d`. Phone UI is Lev's; emulator may be script-driven (see Agents.md §5).

## Shared debug signing

Debug APKs (local `assembleDebug` and GitHub Actions **Alpha**) are signed with the
**same committed keystore** under `keystore/` (`aihub-debug.keystore` + `debug.properties`).

- Local builds pick it up automatically via `keystore/debug-signing.gradle` applied from
  each app module (`:ai-hub`, `:samples:sample-spoke-chat`, and also
  `:ai-model-manager` / `:samples:sample-smart-notes` when those are enabled).
- No extra env vars or `~/.android/debug.keystore` setup is required once you have this repo.
- **DEBUG ONLY** — never use this keystore for Play Store or release signing.

### One-time uninstall when switching keys

If a phone already has apps signed with Android's default debug key (or any other cert),
updates will fail with **"App not installed"** until you uninstall once:

```bash
adb -s <SERIAL> uninstall com.aihub.daemon
adb -s <SERIAL> uninstall io.aihub.sample.chat
# If installed:
adb -s <SERIAL> uninstall com.aihub.manager
adb -s <SERIAL> uninstall io.aihub.sample.notes
```

Then install the new Alpha or local debug APKs. After that, CI and local ADB builds
share the same cert and `-r` updates work.

## Release sideload (same cert)

Prefer `assembleRelease` when you want a non-debuggable APK (no debugger / Compose
tooling) that still updates over prior Alpha/debug installs:

```bash
export ANDROID_HOME=/home/box/Android/Sdk
./gradlew :ai-hub:assembleRelease :samples:sample-spoke-chat:assembleRelease

adb -s <SERIAL> install -r ai-hub/build/outputs/apk/release/ai-hub-release.apk
adb -s <SERIAL> install -r samples/sample-spoke-chat/build/outputs/apk/release/sample-spoke-chat-release.apk
```

Release signing uses the **same** `keystore/aihub-debug.keystore` as debug. That is
intentional for phone sideload continuity. It is **not** a Play Store upload key.
R8 minify is left off (default) so native/AIDL/Compose are not stripped without rules.

## Push Model Files

AI Hub loads models from its app-specific external storage (preferred for reliable `file://` access):

```bash
# Create models directory
adb -s <SERIAL> shell mkdir -p /sdcard/Android/data/com.aihub.daemon/files/models/

# Push a GGUF model (example: Qwen 2.5 0.5B, ~469 MB)
adb -s <SERIAL> push path/to/qwen2.5-0.5b-instruct-q4_k_m.gguf \
    /sdcard/Android/data/com.aihub.daemon/files/models/
```

### Piper neural TTS (ONNX + JSON sidecar)

Piper voices need **both** the `.onnx` weights and the adjacent Piper JSON
(`phoneme_id_map`, sample rate). Keep them in the **same folder** with matching stems, e.g.:

- `en_US-ryan-medium.onnx`
- `en_US-ryan-medium.onnx.json` (or `en_US-ryan-medium.json`)

```bash
adb -s <SERIAL> push path/to/en_US-ryan-medium.onnx \
    /sdcard/Android/data/com.aihub.daemon/files/models/
adb -s <SERIAL> push path/to/en_US-ryan-medium.onnx.json \
    /sdcard/Android/data/com.aihub.daemon/files/models/
```

Then open AI Hub and scan/re-register that folder (or restart so the file scan picks them up).

**Why this matters:** SAF `content://` picks can load the ONNX via ContentResolver but historically
failed to read the JSON sidecar (empty `phoneme_id_map` → short ~0.5s beep instead of speech).
App-storage `file://` paths (or a fixed ContentResolver sidecar load in recent builds) avoid that.
If TTS only plays a short tone after reinstall, confirm the JSON sits next to the ONNX and the
voice shows a readable config in logcat (`Loaded Piper config … N phoneme mappings`).


### Recommended Models by Device

| Device Tier | RAM | Max Model Size | Recommended Model |
|-------------|-----|---------------|-------------------|
| Flagship (S25 Ultra, Pixel 9 Pro) | 12+ GB | ~4 GB | Qwen 2.5 0.5B (Q4_K_M) or Gemma 4 E2B |
| Mid-range | 6-8 GB | ~1.5 GB | Qwen 2.5 0.5B (Q4_K_M) |
| Budget | 4 GB | ~500 MB | Bonsai 1.7B (Q1_0) |

## Launch

```bash
# Start AI Hub first (must be running to serve inference)
adb -s <SERIAL> shell am start -n com.aihub.daemon/.ui.MainActivity

# Then start Spoke Chat
adb -s <SERIAL> shell am start -n io.aihub.sample.chat/.MainActivity
```

## Verify Model Loaded

```bash
# Check model files on device
adb -s <SERIAL> shell ls -la /sdcard/Android/data/com.aihub.daemon/files/models/

# Watch inference logs
adb -s <SERIAL> logcat -s "AiHub" "NativeEngine" "PiperTtsEngine" "OnnxEngine" "EnglishG2P"
```

## Troubleshooting

- **Device not detected**: Ensure USB cable supports data (not charge-only). Try: `adb kill-server && adb start-server`
- **"Unauthorized"**: Unlock phone, accept the USB debugging dialog. Or: Developer options → Revoke USB debugging authorizations → reconnect.
- **Model not loading**: Verify `.gguf` file exists in the models directory and AI Hub app is open.
- **Samsung-specific**: Set USB mode to "File Transfer / MTP" in Developer options → USB configuration.

## Streaming TTS / model residency (ADB)

Hub keeps the last-used LLM and Piper ONNX **warm** across sentence chunks and turns,
then unloads both after **60s idle** (`model_idle_timeout_ms` in `ai_hub_prefs`, clamp 30–120s).
Piper is **not** unloaded after each sentence (that caused ~1s pauses).

Spoke default is **SERIAL** (speak after the reply) for Gemma-sized GGUFs. Mid-generation
overlap is gated; force it for experiments:

```bash
adb shell "mkdir -p /sdcard/Android/data/io.aihub.sample.chat/files"
adb shell "echo overlap > /sdcard/Android/data/io.aihub.sample.chat/files/tts_stream_mode"
# values: auto | overlap | serial | degraded
```

See [STREAMING_TTS.md](STREAMING_TTS.md) and [MODEL_RESIDENCY.md](MODEL_RESIDENCY.md).
