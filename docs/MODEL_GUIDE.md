# BindX Mobile Model Acquisition & Direct Download Guide (`MODEL_GUIDE.md`)

This guide provides **direct, 1-click download links** for verified, mobile-optimized neural models designed to run locally on Android devices without internet access.

Every model in this suite is curated to execute reliably on devices with **2.5 GB to 4 GB RAM** and collectively consumes under **1 GB total storage**.

---

## 1. Curated Mobile Starter Suite (<500 MB Each)

| Modality | Recommended Model | File Size | Direct Download URL | Format | Target Engine |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Text LLM** | **Qwen 2.5 0.5B Instruct** | 398 MB | [Download Qwen 2.5 0.5B GGUF](https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf) | GGUF (`Q4_K_M`) | `llama.cpp` |
| **Text LLM (Ultra-light)** | **SmolLM2 360M Instruct** | 240 MB | [Download SmolLM2 360M GGUF](https://huggingface.co/HuggingFaceTB/SmolLM2-360M-Instruct-GGUF/resolve/main/smollm2-360m-instruct-q4_k_m.gguf) | GGUF (`Q4_K_M`) | `llama.cpp` |
| **Text-to-Image** | **BK-SDM-Tiny LCM** | 320 MB | [Download BK-SDM-Tiny UNet](https://huggingface.co/nota-ai/bk-sdm-tiny-lcm/resolve/main/unet/diffusion_pytorch_model.safetensors) | GGUF / Safetensors | `stable_diffusion.cpp` |
| **Image VAE Decoder** | **TAESD (Tiny AutoEncoder)** | 10.5 MB | [Download TAESD VAE](https://huggingface.co/madebyollin/taesd/resolve/main/diffusion_pytorch_model.safetensors) | Safetensors | Native VAE |
| **Speech-to-Text (Batch)** | **Whisper Tiny English** | 75 MB | [Download Whisper Tiny](https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.en.bin) | GGML / GGUF | `whisper.cpp` |
| **Speech-to-Text (Batch Q5)**| **Whisper Tiny Q5_1** | 39 MB | [Download Whisper Tiny Q5](https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.en-q5_1.bin) | GGML (`Q5_1`) | `whisper.cpp` |
| **Speech-to-Text (Streaming)** | **Sherpa-ONNX Zipformer (pack)** | ~65 MB | See §4 Sherpa pack layout (encoder+decoder+joiner+tokens) | ONNX pack | `SherpaSttEngine` |
| **Text-to-Speech (TTS)** | **Piper en_US Lessac Medium** | 35 MB | [Download Piper Lessac Model](https://huggingface.co/rhasspy/piper-voices/resolve/main/en/en_US/lessac/medium/en_US-lessac-medium.onnx) | ONNX | `PiperTtsEngine` |
| **TTS Voice Config** | **Piper en_US Config** | 5 KB | [Download Piper Lessac JSON](https://huggingface.co/rhasspy/piper-voices/resolve/main/en/en_US/lessac/medium/en_US-lessac-medium.onnx.json) | JSON Sidecar | `PiperTtsEngine` |

---

## 2. Installation & Ingestion Methods

### Method A: Automated 1-Click via `install-and-run.bat` (Recommended for PC / Emulator)
1. Open a PowerShell / terminal session in the repository root.
2. Run `install-and-run.bat`.
3. Select option `[15] Download & Push Curated Mobile Starter Pack`.
4. The script automatically downloads verified binaries via `curl`, mints JSON metadata sidecars, and pushes them directly to `/sdcard/Android/data/org.bindx.runtime/files/models/` via ADB.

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
> * **Sherpa STT packs:** No Piper-style mandatory `.onnx.json`. Keep the pack folder complete (`AST-01.5`); an optional BindX JSON may set display name / tier only (`AST-02.2.3`).

BindX automatically detects and indexes `.gguf` and `.litertlm` models even without sidecars. However, you can attach an adjacent `.json` file matching the model file stem to configure capabilities, context windows, and execution engines:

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

### Example: `bk-sdm-tiny-lcm.json`
```json
{
  "id": "bk-sdm-tiny-lcm",
  "display_name": "BK-SDM-Tiny LCM (Image Gen)",
  "modality": "TEXT_TO_IMAGE",
  "tier": "SMALL",
  "context_window": 77,
  "engine": "STABLE_DIFFUSION_CPP",
  "ram_required_mb": 400,
  "hardware_target": "GPU"
}
```

---

## 4. Operational References
*   **Physical Deployment & Sideloading:** [`DEVICE_DEPLOY.md`](DEVICE_DEPLOY.md)
*   **Asset Management Specification:** [`spec/SPEC_AST.md`](spec/SPEC_AST.md)
*   **Master Architectural Specification:** [`spec/SPEC_MAIN.md`](spec/SPEC_MAIN.md)


---

## 4. Sherpa-ONNX Streaming STT Pack Layout (`AST-01.5`, `ENG-03.4`)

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

