# Specification: 4-Lane High-Throughput IPC Transport (`IPC`)

## 1. The Binder 1MB Ceiling & 4-Lane Strategy
The standard Android Binder transaction buffer is shared across all ongoing IPC transactions within a process and is hard-capped at 1 MB. Transmitting high-frequency LLM tokens, 4K camera frames, multi-megabyte documents, or continuous PCM audio streams directly inside standard AIDL `Bundle` or `Parcel` payloads inevitably triggers `android.os.TransactionTooLargeException`.

BindX enforces a strict 4-lane transport architecture, separating control signals from streaming data:

```
┌────────────────────────────────────────────────────────────────────────┐
│                        Lane 1: Control Lane                            │
│           Standard Synchronous AIDL (< 1 KB payloads, < 5ms)           │
├────────────────────────────────────────────────────────────────────────┤
│                     Lane 2: Text Streaming Lane                        │
│      POSIX Pipes (ParcelFileDescriptor.createPipe()) - Unlimited Tokens│
├────────────────────────────────────────────────────────────────────────┤
│                     Lane 3: Vision Frame Lane                          │
│        SharedMemory (ashmem) Zero-Copy Bitmaps (PROT_READ)             │
├────────────────────────────────────────────────────────────────────────┤
│                     Lane 4: Audio Chunk Lane                           │
│      16 kHz 16-bit Mono PCM Sliding Buffers (IAudioStreamCallback)     │
└────────────────────────────────────────────────────────────────────────┘
```

> **Diagram Alt-Text:**  
> A 4-tier transport architecture bypassing Android's 1 MB Binder transaction buffer. Lane 1 handles lightweight control commands (<1 KB). Lane 2 uses POSIX file descriptor pipes for streaming text generation. Lane 3 maps large vision frames directly into shared memory with read-only protection. Lane 4 streams chunked 16 kHz PCM audio for live speech recognition.

---

## 2. Lane 1: Control Lane (`IPC-01`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01)
*   **Synchronous AIDL Primitives (`IPC-01.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01-1) Client connection lifecycle, capability queries (`getSystemCapabilityManifest`), model metadata queries, cancellation signals, and error status handshakes. Defined in `:core-aidl` and consumed via `:hub-client-sdk`. Payload constraint < 1 KB; execution latency < 5ms.
*   **Lifecycle State Notifications (`IPC-01.2`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ipc-01-2) Extends `IInferenceCallback.aidl` to broadcast fine-grained state updates:
    ```aidl
    void onStatusUpdate(int statusCode, String detailMessage, long elapsedMillis);
    ```
    *Status codes include:*
    *   `STATUS_IDLE` (0): Engine is idle or request finalized.
    *   `STATUS_LOADING_WEIGHTS` (1): Loading model weights from storage or swapping backends.
    *   `STATUS_COMPILING_SHADERS` (2): Compiling OpenCL or NPU shader kernels.
    *   `STATUS_WARMING_UP` (3): Prompt ingestion, context formatting, and KV cache prefill.
    *   `STATUS_GENERATING` (4): Actively generating and streaming output tokens.

---

## 3. Lane 2: Text Streaming Lane (`IPC-02`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-02)
*   **POSIX Pipe Abstraction (`IPC-02.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-02-1) `prompt()`, `streamEvents()`, and `recordSpokeAudit` put a prompt of at least 800 KB UTF-8 on `InferenceRequest.promptPipe` (`ParcelFileDescriptor.createPipe()`) and clear the parcel `prompt`. A system prompt over the same threshold is in that frame too; a smaller one stays in the parcel. The frame is a 4-byte big-endian prompt length, the prompt bytes, a 4-byte big-endian system length, and those bytes. The daemon reads it before inference. `InferenceRequest.applyChatTemplate` (default `true`) deterministically signals whether the daemon should apply chat/instruction boundaries (embedded template or architectural fallback) or preserve raw prompt text untouched. A truncated frame, a payload over 10 MB, or a read past 15 seconds fails the inference callback and does not store an empty audit row.
*   **Adaptive Micro-Batching (`IPC-02.2`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-02-2) TEXT_LLM `onToken` calls go through `AdaptiveTokenMicroBatcher`. A token that arrives at least 25 ms after the previous flush is sent alone. Tokens that arrive inside that window accumulate and flush when the window ends, or sooner at 4 tokens or a sentence boundary (newline, period, exclamation, question mark, backtick, colon, semicolon, and the CJK equivalents).
*   **Stress Verification:** `IpcPipeStressTest` round-trips a 2 MB framed payload on the JVM. Emulator `TC-IPC-002` passed: a 2 MB roundtrip and a 1.1 MB `streamInference` with no `TransactionTooLargeException`. A 250 KB prompt stays in the parcel.

---

## 4. Lane 3: Vision Frame Lane (`IPC-03`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-03)
*   **Shared Memory Abstraction (`IPC-03.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-03-1) `FrameMemoryHelper` writes an RGBA_8888 frame into `SharedMemory.create("bindx_frame", sizeBytes)`, then `setProtect(PROT_READ)`. The header is 4-byte big-endian magic `BXF1`, width, height, stride, format `1`, then the pixels. The cap is 3840x2160. The daemon `mapReadOnly` result is a direct `ByteBuffer`; the pixels are not copied onto the Java heap. The lane requires API 27.
*   **Vision Payload Support for Omnimodal LLMs (`IPC-03.2`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-03-2) `InferenceRequest.frameMemory` carries that region beside the text prompt. The daemon maps it before authorization and keeps the direct buffer until the inference job ends. A text request reads that buffer into the resident `libmtmd` tensor (`ENG-12.3`). A visual answer has not been checked on a device.

---

## 5. Lane 4: Audio Chunk Lane (`IPC-04`) [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ipc-04)
*   **Streaming Protocol (`IPC-04.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-04-1) Defined via `AudioChunk` parcelable and `IAudioStreamCallback` interface in `:spec` and Kotlin coroutine/Flow wrappers (`streamAudio`, `streamAudioPcm`, `streamAudioEvents`) in `:sdk` (`bindx-open`). Implemented in `bindx-service` via `AudioStreamHandler` and `BindXService`, ingesting continuous 16 kHz 16-bit linear PCM chunks over Binder, buffering via non-blocking coroutine channels (`capacity = 128`), feeding resident `SherpaSttEngine` frame-by-frame, streaming real-time `onPartialToken` emissions, delivering `onFinalTranscript`, and persisting Room WAV audit hints (`stt_audio/session_*.wav`). Verified via `scripts/test_audio_stream.ps1`.
*   **Edge Gating (`IPC-04.2`):** [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ipc-04-2) Client-side Silero VAD filters mic silence before chunks enter the IPC lane, preventing inactive audio from consuming CPU, memory, or Binder channels. Active chunks are transmitted only when speech is detected.
*   **Architectural Coupling (`ENG-03`, `SPOKE-04`):** Lane 4 directly feeds the resident Sherpa-ONNX streaming STT engine (`ENG-03`), receiving clean post-AEC PCM from the paired VoIP pipeline (`SPOKE-04`) to support low-latency (<250ms partial latency) interactive voice dialogue without acoustic feedback loops.
