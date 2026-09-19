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

## 2. Lane 1: Control Lane (`IPC-01`)
*   **Scope:** Client connection lifecycle, capability queries (`getSystemCapabilityManifest`), model metadata queries, cancellation signals, and error status handshakes.
*   **Protocol:** Synchronous AIDL interfaces defined in `:core-aidl` and consumed via `:hub-client-sdk`.
*   **Payload Constraint:** Strict payload budget of < 1 KB per transaction.
*   **Execution Target:** Bounded execution latency (< 5ms); control operations must never block on native engine inference execution threads or long-lived locks.

---

## 3. Lane 2: Text Streaming Lane (`IPC-02`)
*   **Scope:** Large prompt submissions, multi-turn conversational history, system prompt overrides, and continuous real-time LLM token generation streaming.
*   **POSIX Pipe Abstraction:**
    *   The client SDK or daemon establishes an anonymous unidirectional POSIX pipe via `ParcelFileDescriptor.createPipe()`.
    *   The reading file descriptor (`AutoCloseInputStream`) is passed across the Binder transaction boundary as a single 4-byte integer descriptor, bypassing the transaction buffer entirely.
    *   The writing file descriptor (`AutoCloseOutputStream`) pumps data chunks asynchronously using a lightweight framing protocol: a 4-byte big-endian length prefix followed by raw UTF-8 bytes.
*   **Adaptive Micro-Batching:** Token emissions are flushed individually or in adaptive 25ms micro-batches during high-throughput generation (e.g., 80+ tok/s on Qwen 0.5B) to minimize context switching between reader and writer threads.
*   **Stress Verification:** Handles synthetic payloads exceeding 50,000 tokens (multi-megabyte prompts) without consuming Binder transaction memory.

---

## 4. Lane 3: Vision Frame Lane (`IPC-03`)
*   **Scope:** High-resolution camera captures, screen frames from the agentic action harness, and document image ingestion for multimodal vision projectors (`mmproj`).
*   **Shared Memory Abstraction:**
    *   Bitmaps are mapped directly into an anonymous Linux shared memory region via `android.os.SharedMemory.create("bindx_frame", sizeBytes)`.
    *   Before passing the file descriptor across Binder, write permissions are permanently revoked via `SharedMemory.setProtect(OsConstants.PROT_READ)`.
    *   The daemon maps the shared memory directly into native memory space (`mmap`), allowing computer vision kernels and projector decoders to access raw pixel arrays with zero Java heap copying.
*   **Performance:** Enables zero-copy 4K image and video frame ingestion without memory thrashing or GC pressure.

---

## 5. Lane 4: Audio Chunk Lane (`IPC-04`)
*   **Scope:** Live speech-to-text microphone ingestion and streaming neural text-to-speech PCM delivery.
*   **Streaming Protocol:**
    *   Defined via `IAudioStreamCallback` in `:core-aidl`.
    *   Audio is chunked into 500ms sliding windows of raw linear PCM (16 kHz sampling rate, 16-bit signed mono, ~32 KB/sec bandwidth).
    *   Because 500ms chunks occupy only ~16 KB of buffer space, sequential chunk transmission across Binder remains well below Android's IPC limits while ensuring sub-20ms transfer latency.
*   **Edge Gating:** Client-side Silero VAD filters mic silence before chunks enter the IPC lane, preventing inactive audio from consuming CPU, memory, or Binder channels.