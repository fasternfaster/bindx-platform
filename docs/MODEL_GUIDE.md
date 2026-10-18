# BindX Mobile Model Acquisition & Direct Download Guide (`MODEL_GUIDE.md`)

This guide provides **direct, 1-click download links** for verified, mobile-optimized neural models designed to run locally on Android devices without internet access.

Every model in this suite is curated to execute reliably on devices with **2.5 GB to 4 GB RAM** and collectively consumes under **1 GB total storage**.

---

## 1. Curated Mobile Starter Suite (<500 MB Each)

| Modality | Recommended Model | File Size | Direct Download URL | Format | Target Engine |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Text LLM** | **Qwen 2.5 0.5B Instruct** | 398 MB | [Download Qwen 2.5 0.5B GGUF](https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf) | GGUF (`Q4_K_M`) | `llama.cpp` |
| **Text LLM (Ultra-light)** | **SmolLM2 360M Instruct** | 240 MB | [Download SmolLM2 360M GGUF](https://huggingface.co/HuggingFaceTB/SmolLM2-360M-Instruct-GGUF/resolve/main/smollm2-360m-instruct-q4_k_m.gguf) | GGUF (`Q4_K_M`) | `llama.cpp` |
| **Speech-to-Text (Batch)** | **Whisper Tiny English** | 75 MB | [Download Whisper Tiny](https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.en.bin) | GGML / GGUF | `whisper.cpp` |
| **Speech-to-Text (Batch Q5)**| **Whisper Tiny Q5_1** | 39 MB | [Download Whisper Tiny Q5](https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.en-q5_1.bin) | GGML (`Q5_1`) | `whisper.cpp` |
| **Speech-to-Text (Streaming)** | **Sherpa-ONNX Zipformer (pack)** | ~65 MB | See §4 Sherpa pack layout (encoder+decoder+joiner+tokens) | ONNX pack | `SherpaSttEngine` |
| **Text-to-Speech (TTS)** | **Piper en_US Lessac Medium** | 35 MB | [Download Piper Lessac Model](https://huggingface.co/rhasspy/piper-voices/resolve/main/en/en_US/lessac/medium/en_US-lessac-medium.onnx) | ONNX | `PiperTtsEngine` |
| **TTS Voice Config** | **Piper en_US Config** | 5 KB | [Download Piper Lessac JSON](https://huggingface.co/rhasspy/piper-voices/resolve/main/en/en_US/lessac/medium/en_US-lessac-medium.onnx.json) | JSON Sidecar | `PiperTtsEngine` |

Image checkpoints are not part of this starter pack. Their task order is in [`IMAGE_ROADMAP.md`](IMAGE_ROADMAP.md).

---

## 2. Installation & Ingestion Methods

### Method A: Automated 1-Click via `install-and-run.bat` (Recommended for PC / Emulator)
1. Open a PowerShell / terminal session in the repository root.
2. Run `install-and-run.bat`.
3. Select option `[15] Download & Push Curated Mobile Starter Pack`.
4. The script downloads weight files with `curl` and pushes those files to the device. It is a developer convenience. It does not write BindX metadata JSON. End users do not run this script. They install the app, put model files in a folder, and grant that folder through SAF. A layout guide or a separate helper will explain how to arrange those files. BindX Model Manager will later make that placement simpler. Whisper GGML `.bin` needs no sidecar (`AST-02.2.5`).

---

### Method B: 1-Tap In-App Download via BindX Manager (`bindx-ui`)
1. Launch **BindX Manager** on the Android device.
2. In the **Curated Starter Pack** section, tap `Download` next to any model (e.g., Qwen 2.5 0.5B or Whisper Tiny).
3. The model downloads in the background with notification progress and is indexed by the daemon.

---

### Method C: Drag & Drop via Storage Access Framework (SAF)
1. Download any `.gguf` file using a web browser directly on the Android device.
2. Open **BindX**.
3. In the **Model Storage Directories** section, tap **[ + Add Folder ]**.
4. Select your `Downloads` directory (or custom models folder) and tap **Allow Access**.
5. Tap **[ ↻ Rescan ]** -- the newly placed model will appear immediately in the models list.

---

### Method D: Sync from LM Studio on PC
If you have downloaded GGUF models via LM Studio on your computer:
1. Discovered models reside under: `C:\Users\<username>\.lmstudio\models\`
2. In `install-and-run.bat`, select option `[14] Push Local GGUF Model to Emulator`.
3. Select any discovered GGUF file to push it directly to your connected Android target.

---

## 3. Creating Metadata Sidecar Files (`.json`)

> **When is a `.json` sidecar required?**
> * **Required:** Piper ONNX voice models (`voice.onnx.json` containing phoneme mappings and sample rates).
> * **Optional:** `.gguf` and `.litertlm` models. If missing, BindX automatically extracts architecture defaults and generates local cache data under internal app storage.
> * **Not used:** whisper.cpp GGML `.bin`. The scanner reads the file header and indexes it as batch STT (`WHISPER_CPP`, format `GGML`) with no sidecar (`AST-02.2.5`). BindX does not create a JSON file for it.
> * **Sherpa STT packs:** No Piper-style mandatory `.onnx.json`. Keep the pack folder complete (`AST-01.5`); an optional BindX JSON may set display name / tier only (`AST-02.2.3`).

BindX automatically detects and indexes `.gguf`, `.litertlm`, and whisper.cpp GGML `.bin` models even without sidecars. However, you can attach an adjacent `.json` file matching the model file stem to configure capabilities, context windows, and execution engines:

### Example: `qwen2.5-0.5b-instruct-q4_k_m.json`
```json
{
  "id": "qwen2.5-0.5b-instruct-q4_k_m",
  "display_name": "Qwen 2.5 0.5B Instruct",
  "modality": "TEXT_LLM",
  "tier": "NANO",
  "context_window": 4096,
  "engine": "LLAMA_CPP",
  "ram_required_mb": 650,
  "hardware_target": "CPU_NEON"
}
```

---

## 4. Operational References
*   **Physical Deployment & Sideloading:** [`DEVICE_DEPLOY.md`](DEVICE_DEPLOY.md)
*   **Asset Management Specification:** [`spec/SPEC_AST.md`](spec/SPEC_AST.md)
*   **Master Architectural Specification:** [`spec/SPEC_MAIN.md`](spec/SPEC_MAIN.md)


---

## 4. Sherpa-ONNX Streaming STT Pack Layout (`AST-01.5`, `STT-02.4`)

Sherpa Zipformer / transducer models are **multi-file packs**. BindX indexes **one Models-tab row per pack folder**, not one row per `.onnx` component.

### Required files in one folder
```text
my-sherpa-en/
  encoder.onnx          # or encoder-epoch-*.onnx
  decoder.onnx          # or decoder-epoch-*.onnx
  joiner.onnx           # or joiner-epoch-*.onnx
  tokens.txt
```

### Catalog behavior
* **One model:** display name derived from the folder (or optional BindX sidecar).
* **Hidden components:** encoder / decoder / joiner / tokens never appear as separate Needs Setup clones.
* **Ready:** all four components present -> usable `STT` for `SherpaSttEngine.loadFromDir`.
* **Needs Setup:** incomplete pack -> single STT row listing missing parts.
* **Not Piper:** a lone `.onnx` next to `.onnx.json` remains the Piper TTS path (`AST-02.2.1`).

Place packs under app models storage or any SAF folder, then **Rescan**.

---

## 5. Candidate Evaluation Suite (Staged in `models/` for Device Profiling)

| Architecture / Model | Target Role | Key Characteristic | Format / Engine | Requirement Link |
| :--- | :--- | :--- | :--- | :--- |
| **PrismML Bonsai 2 (2B / 9B)** | Text LLM (Phone Scale) | 1.58-bit ternary quantization ({-1, 0, 1}) | GGUF / `llama.cpp` | [`ENG-01.5`](spec/SPEC_ENG.md#req-eng-01-5) |
| **Vega 0.8B** | System 1 Decision | High-accuracy structured choice/score | Native / ONNX | [`ENG-14.3`](spec/SPEC_ENG.md#req-eng-14-3) |
| **Tyger** | End-to-End Duplex Audio | Direct speech-to-speech autoregressive duplex | Native / ONNX | [`VOICE-07`](spec/SPEC_VOICE.md#req-voice-07) |

> [!NOTE]
> **Ternary Model Scale Limitation**: While 2B ternary models achieve ~20–24 tok/s on CPU, 9B ternary models achieve only 2.5–3.5 tok/s on mobile CPU (Snapdragon 8 Elite) due to per-layer Hadamard activation rotation overhead, absence of KleidiAI ternary kernels, and CPU-only execution (no GPU compute shaders for `PTQ1_0`). Ternary checkpoints are supported for research and evaluation but are explicitly excluded from the curated starter set until accelerated kernels become available.
