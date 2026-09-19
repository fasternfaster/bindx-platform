# BindX Automated Testing Roadmap & Verification Strategy

This document outlines the testing strategy, automated test matrix, execution commands, and verification criteria across on-device inference engines, hardware backends, and model formats.

---

## 1. Test Matrix Architecture

BindX operates across four distinct inference tiers and hardware accelerators. The automated test harness validates stability, inter-token throughput, routing accuracy, and power lifecycle (wake locks) across all permutations:

```
┌────────────────────────────────────────────────────────────────────────────────────────┐
│                               Automated Test Matrix                                    │
│                                                                                        │
│   ┌─────────────────────┐   ┌───────────────────────────┐   ┌──────────────────────┐   │
│   │   Engine Tier       │   │  Acceleration Preference  │   │   Sampling Profile   │   │
│   ├─────────────────────┤   ├───────────────────────────┤   ├──────────────────────┤   │
│   │ • LiteRtLlmEngine   │   │ • AUTO (Adaptive)         │   │ • Greedy (k=1, t=0)  │   │
│   │ • LlamaEngine       │   │ • PREFER_GPU (OpenCL)     │   │ • Creative (k=40)    │   │
│   │ • QnnEngine         │   │ • PREFER_NPU (Hexagon)    │   │ • Long Context (4K)  │   │
│   │ • Sherpa/Whisper    │   │ • CPU_ONLY (NEON)         │   │ • Short Prompt (128) │   │
│   └─────────────────────┘   └───────────────────────────┘   └──────────────────────┘   │
└────────────────────────────────────────────────────────────────────────────────────────┘
```

---

## 2. Test Cases & Verification Plan

### Test Suite 1: LiteRT-LM (`.litertlm` Bundles)
* **Target Models:** `gemma-4-E2B-it.litertlm`, `gemma-4-E4B-it.litertlm`
* **Test 1.1 — GPU Acceleration (OpenCL / MLDrift):**
  - **Extra:** `--es accel PREFER_GPU`
  - **Expected Routing:** `route='gemma 4 E2B it (🟢 GPU (LiteRT))'`
  - **Throughput Benchmark (SM8750):** 40–45 tok/s (inter-token latency ~23 ms).
  - **Assertion:** Verify `libOpenCL.so` loaded in `clns-9`, shaders compiled, session cleanly closed upon completion.
* **Test 1.2 — CPU Execution (NEON):**
  - **Extra:** `--es accel CPU_ONLY`
  - **Expected Routing:** `route='gemma 4 E2B it (🔵 CPU)'`
  - **Throughput Benchmark (SM8750):** 30–35 tok/s.
  - **Assertion:** Bypasses OpenCL initialization completely.
* **Test 1.3 — NPU Execution & Compiler Plugin:**
  - **Extra:** `--es accel PREFER_NPU`
  - **Expected Routing:** `route='gemma 4 E2B it (🟢 NPU (LiteRT))'`
  - **Behavior:** Verifies fallback to LiteRT compiler plugin if `TF_LITE_AUX` is absent (~15.5 tok/s).
* **Test 1.4 — Auto Cascade Heuristic:**
  - **Extra:** `--es accel AUTO`
  - **Assertion:** Confirms `LiteRtLlmEngine` inspects `hasTfLiteAux`: routes to GPU OpenCL for standard bundles, NPU if AOT binary is embedded.

---

### Test Suite 2: LlamaEngine (`.gguf` Weights)
* **Target Models:** `qwen2.5-0.5b-instruct-q4_k_m.gguf`, `gemma-4-E2B_q4_0-it.gguf`, `Bonsai-1.7B-Q1_0.gguf`
* **Test 2.1 — Multi-Core CPU Vectorization:**
  - **Throughput Benchmark (SM8750):**
    - Qwen 0.5B: **80–85 tok/s**
    - Bonsai 1.7B: **40–45 tok/s**
    - Gemma 2B Q4_0: **28–35 tok/s**
  - **Assertion:** CEM/freezer trap prevention verified via `LifecycleManager` foreground service & `PARTIAL_WAKE_LOCK`.

---

### Test Suite 3: Audio Inference (TTS & STT)
* **Target Models:** `piper-en_US-lessac-low.onnx`, `whisper-tiny.en.bin`
* **Test 3.1 — Warm Piper TTS:**
  - **Assertion:** Mid-generation sentence streaming, RTF < 0.15, zero IPC transaction overflow.
* **Test 3.2 — Whisper STT:**
  - **Assertion:** Batch transcription of sample PCM within 1.2 seconds.

---

### Test Suite 4: Lifecycle & Memory Governance
* **Test 4.1 — Idle Unload Watchdog:**
  - **Assertion:** 60-second idle countdown terminates and unloads resident native engines; `PARTIAL_WAKE_LOCK` released.
* **Test 4.2 — Multi-Turn Session Teardown:**
  - **Assertion:** `activeConversation?.close()` terminates living sessions cleanly with zero `EngineAdvancedImpl` warnings.

---

## 3. Automated Test Execution Commands

Run these automated verification broadcasts via ADB:

### 1. Test LiteRT GPU Acceleration
```powershell
adb shell "am broadcast -a org.bindx.runtime.ACTION_TEST_INFERENCE --es modelId 'gemma-4-E2B-it' --es prompt 'Explain quantum physics in one sentence.' --es accel 'PREFER_GPU' -p org.bindx.runtime"
```

### 2. Test LiteRT CPU Fallback
```powershell
adb shell "am broadcast -a org.bindx.runtime.ACTION_TEST_INFERENCE --es modelId 'gemma-4-E2B-it' --es prompt 'Explain quantum physics in one sentence.' --es accel 'CPU_ONLY' -p org.bindx.runtime"
```

### 3. Test GGUF CPU Execution
```powershell
adb shell "am broadcast -a org.bindx.runtime.ACTION_TEST_INFERENCE --es modelId 'qwen2.5-0.5b-instruct-q4_k_m' --es prompt 'List 3 prime numbers.' -p org.bindx.runtime"
```

### 4. Monitor Real-Time Throughput & Lifecycle
```powershell
adb shell "logcat -c"
adb shell "logcat" | Select-String "LiteRtLlmEngine|Backend|TestControlReceiver|LifecycleManager|TEST_INFERENCE"
```

---

## 4. Missing Models & Future Testing Gaps

To achieve full test coverage across all planned mobile hardware pipelines, the following model assets are targeted for acquisition:

1. **Ahead-of-Time (AOT) Qualcomm NPU `.litertlm` Bundle:**
   - *Description:* A Gemma 2B/4B bundle compiled with the Qualcomm QNN converter containing embedded `TF_LITE_AUX`.
   - *Purpose:* Benchmarks peak native Qualcomm Hexagon HTP performance vs. Adreno GPU OpenCL.
2. **Unified Single-File QNN Context Binary (`.serialized.bin`):**
   - *Description:* Standalone QNN 2.22 HTP v79 context graph (replacing fragmented 4-part Genie weights).
   - *Purpose:* Validates direct `QnnEngine` execution without intermediary runtime layers.
3. **Vision / Multimodal (VLM):**
   - *Description:* SmolVLM or Moondream ONNX/LiteRT projector model.
   - *Purpose:* Exercises image decoding + interleaved token generation in `CompositeInferenceEngine`.
