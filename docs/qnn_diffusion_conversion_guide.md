# Qualcomm QNN / QAIRT Diffusion Model Conversion Guide

This guide details the complete end-to-end workflow to export, quantize, and compile text-to-image diffusion models (e.g. Stable Diffusion 1.5, SD-Turbo, SDXS, LCM) into Ahead-Of-Time (AOT) Qualcomm Hexagon Tensor Processor (HTP) context binaries (`.bin`) for Qualcomm Snapdragon mobile chipsets using Qualcomm AI Runtime (QAIRT) SDK 2.50+.

---

## 1. Architecture & Execution Overview

On Snapdragon mobile devices, the BindX platform runs diffusion models directly on the Hexagon NPU using native QNN APIs (`QnnContext_createFromBinary`).

The diffusion pipeline is partitioned into three independent neural network context binaries:
1. **`text_encoder.bin`**: CLIP ViT Text Encoder (Tokens $[1, 77] \rightarrow$ Text Embeddings $[1, 77, 768]$).
2. **`unet.bin`**: Latent Denoising Network (Timestep $[1]$, Latent $[1, 4, 64, 64]$, Text Embeddings $[1, 77, 768] \rightarrow$ Output Latent $[1, 4, 64, 64]$).
3. **`vae.bin`**: Autoencoder Decoder (TAESD or standard VAE: Latents $[1, 4, 64, 64] \rightarrow$ RGB Image $[1, 3, 512, 512]$).

---

## 2. Chipset & SoC Target Matrix

Qualcomm QNN context binaries contain serialized machine code specific to the Hexagon Tensor Processor (HTP) microarchitecture generation.

| Qualcomm Marketing Name | Part Number | HTP Version | `--htp_socs` | `--soc_model` (Compiler Flag) | VTCM Cache |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Snapdragon 8 Elite Extreme Gen 6** | `SM8975` | **HTP v85** | `sm8975` | `103` *(WSL2 Linux QAIRT 2.52.1)* | 8 MB+ |
| **Snapdragon 8 Elite Gen 5** | `SM8850` | **HTP v81** | `sm8850` | `87` | 8 MB |
| **Snapdragon 8 Elite** (Galaxy S25) | `SM8750` / `SM8750-AC` | **HTP v79** | `sm8750` | `69` | 8 MB |
| **Snapdragon 8 Gen 3** (Galaxy S24) | `SM8650` | **HTP v75** | `sm8650` | `57` | 8 MB |
| **Snapdragon 8 Gen 2** (Galaxy S23) | `SM8550` | **HTP v73** | `sm8550` | `43` | 8 MB |
| **Snapdragon 8 Gen 1** (Galaxy S22) | `SM8450` | **HTP v69** | `sm8450` | `36` | 4 MB |
| **Snapdragon X Elite** (Windows PC) | `SC8380XP` | **HTP v73** | `sc8380xp` | `60` | 8 MB |

### Cross-SoC QDC Benchmark Results (2026-11-25, QAIRT 2.52.1)

| Model | Config | `SM8850` (Gen 5, V81) | `SM8975` (Gen 6, V85) |
| :--- | :--- | :---: | :---: |
| **`sdxs_512_dreamshaper`** | 1-step W8A16 | `178 ms` NPU / `334 ms` e2e (`731 MB` RSS) | `218 ms` NPU / `309 ms` e2e (`736 MB` RSS) |
| **`stable_diffusion_v1_5`** | 20 steps, CFG 7.5 W8A16 | `20.93 s` NPU / `21.17 s` e2e (`1,313 MB` RSS) | `29.05 s` NPU / `29.15 s` e2e (`1,327 MB` RSS) |
| **`dreamshaper8_lcm`** | 4 steps, CFG 1.5 W8A16 | `6.05 s` NPU / `6.15 s` e2e (`1,311 MB` RSS) | `7.58 s` NPU / `7.70 s` e2e (`1,327 MB` RSS) |
| **`realvis51_inpaint`** | 10 steps, `0.65` img2img FP16 EPContext | `2.05 s` UNet NPU (`173 ms` VAE enc, `176 ms` dec) | `1.53 s` UNet NPU (`140 ms` VAE enc, `129 ms` dec) |

> [!TIP]
> **Multi-SoC Binaries:** To produce a single binary that runs across multiple device generations (e.g., both S24 and S25), pass multiple targets:
> `--htp_socs="sm8650,sm8750"`
> The compiler will embed serialized sections for both architectures into the `.bin` file.

---

## 3. Step 1: Exporting PyTorch Models to ONNX

### Critical Export Settings
1. **Eager Attention (`_attn_implementation="eager"`)**:
   Modern Hugging Face Transformers defaults to PyTorch SDPA (Scaled Dot-Product Attention). When exported to ONNX opset 17, SDPA generates `IsNaN` and conditional mask operators that are unsupported on Hexagon DSP. Always load the CLIP model with `_attn_implementation="eager"`.
2. **Fixed Tensor Dimensions (No Dynamic Axes)**:
   HTP operates with maximum throughput and zero runtime memory reallocation when shapes are statically fixed.
3. **NHWC / NCHW Layouts**:
   Keep PyTorch's native NCHW layout in ONNX; `qairt-converter` automatically converts internal convolutions to Hexagon-native NHWC.

### Reference Python Script
```python
import torch
from transformers import CLIPTextModel
from diffusers import StableDiffusionPipeline

# 1. Text Encoder
text_encoder = CLIPTextModel.from_pretrained(
    "path/to/model/text_encoder",
    _attn_implementation="eager",
    torch_dtype=torch.float32
).eval()

class TextEncoderWrapper(torch.nn.Module):
    def __init__(self, te):
        super().__init__()
        self.te = te
    def forward(self, tokens):
        return self.te(tokens.long())[0]

torch.onnx.export(
    TextEncoderWrapper(text_encoder),
    (torch.ones((1, 77), dtype=torch.int32),),
    "text_encoder.onnx",
    input_names=["tokens"],
    output_names=["text_embedding"],
    opset_version=17,
    do_constant_folding=True
)

# 2. VAE Decoder (TAESD or standard VAE)
class VaeWrapper(torch.nn.Module):
    def __init__(self, vae):
        super().__init__()
        self.vae = vae
    def forward(self, latent):
        return self.vae.decode(latent).sample

torch.onnx.export(
    VaeWrapper(pipe.vae),
    (torch.randn(1, 4, 64, 64, dtype=torch.float32),),
    "vae.onnx",
    input_names=["latent"],
    output_names=["image"],
    opset_version=17,
    do_constant_folding=True
)

# 3. UNet
class UNetWrapper(torch.nn.Module):
    def __init__(self, unet):
        super().__init__()
        self.unet = unet
    def forward(self, timestep, latent, text_emb):
        return self.unet(latent, timestep, encoder_hidden_states=text_emb).sample

torch.onnx.export(
    UNetWrapper(pipe.unet),
    (torch.tensor([999], dtype=torch.int64), torch.randn(1, 4, 64, 64), torch.randn(1, 77, 768)),
    "unet.onnx",
    input_names=["timestep", "latent", "text_emb"],
    output_names=["output_latent"],
    opset_version=17,
    do_constant_folding=True
)
```

---

## 4. Step 2: Preparing Calibration Datasets

Quantizing to fixed point requires 5 to 20 realistic input samples to calculate accurate activation scales and zero points.

Create a folder `calibration/` with three subdirectories:
1. `calibration/text_encoder/`:
   - Dump tokenized prompt arrays: `tokens_{i}.raw` (dtype: `int32`, shape: `[1, 77]`).
   - Create `input_list.txt`: `tokens:=/abs/path/tokens_0.raw`
2. `calibration/vae/`:
   - Dump latent arrays: `latent_{i}.raw` (dtype: `float32`, shape: `[1, 4, 64, 64]`).
   - Create `input_list.txt`: `latent:=/abs/path/latent_0.raw`
3. `calibration/unet/`:
   - Dump `timestep_{i}.raw`: **Crucial:** Must be 4-byte `int32` (shape `[1]`), e.g. `999`.
   - Dump `latent_{i}.raw`: (dtype: `float32`, shape: `[1, 4, 64, 64]`).
   - Dump `text_emb_{i}.raw`: (dtype: `float32`, shape: `[1, 77, 768]`).
   - Create `input_list.txt`: `timestep:=/abs/path/timestep_0.raw latent:=/abs/path/latent_0.raw text_emb:=/abs/path/text_emb_0.raw`

---

## 5. Step 3: Converting ONNX to Qualcomm DLC

Set the environment variables pointing to your local Qualcomm AI Runtime (QAIRT) SDK directory:
```powershell
# Point to your unpacked Qualcomm AI Runtime SDK root (folder containing bin/, lib/, and include/):
$env:QAIRT_SDK_ROOT = "C:\path\to\qualcomm\qairt\<version>"

$env:PATH = "$env:QAIRT_SDK_ROOT\bin\x86_64-windows-msvc;$env:QAIRT_SDK_ROOT\lib\x86_64-windows-msvc;$env:PATH"
$env:PYTHONPATH = "$env:QAIRT_SDK_ROOT\lib\python;$env:PYTHONPATH"
```

Run `qairt-converter`:
```powershell
# Text Encoder
python $env:QAIRT_SDK_ROOT\bin\x86_64-windows-msvc\qairt-converter `
  -i text_encoder.onnx -o text_encoder_float.dlc `
  --target_backend HTP -s tokens 1,77

# VAE Decoder
python $env:QAIRT_SDK_ROOT\bin\x86_64-windows-msvc\qairt-converter `
  -i vae.onnx -o vae_float.dlc `
  --target_backend HTP -s latent 1,4,64,64

# UNet
python $env:QAIRT_SDK_ROOT\bin\x86_64-windows-msvc\qairt-converter `
  -i unet.onnx -o unet_float.dlc `
  --target_backend HTP -s timestep 1 -s latent 1,4,64,64 -s text_emb 1,77,768
```

---

## 6. Step 4: Quantizing Models to W8A16

Run `qairt-quantizer`:
```powershell
# Text Encoder
python $env:QAIRT_SDK_ROOT\bin\x86_64-windows-msvc\qairt-quantizer `
  --input_dlc text_encoder_float.dlc `
  --output_dlc text_encoder_quant.dlc `
  --input_list calibration\text_encoder\input_list.txt `
  --act_bitwidth 16 --weights_bitwidth 8 `
  --target_backend HTP

# VAE Decoder
python $env:QAIRT_SDK_ROOT\bin\x86_64-windows-msvc\qairt-quantizer `
  --input_dlc vae_float.dlc `
  --output_dlc vae_quant.dlc `
  --input_list calibration\vae\input_list.txt `
  --act_bitwidth 16 --weights_bitwidth 8 `
  --target_backend HTP

# UNet
python $env:QAIRT_SDK_ROOT\bin\x86_64-windows-msvc\qairt-quantizer `
  --input_dlc unet_float.dlc `
  --output_dlc unet_quant.dlc `
  --input_list calibration\unet\input_list.txt `
  --act_bitwidth 16 --weights_bitwidth 8 `
  --target_backend HTP
```

---

## 7. Step 5: Compiling Context Binaries for the Target SoC

Run `qnn-context-binary-generator.exe` with the target SoC flags:
```powershell
# Example targeting Snapdragon 8 Elite (SM8750 / Galaxy S25):
$BACKEND = "$env:QAIRT_SDK_ROOT\lib\x86_64-windows-msvc\QnnHtp.dll"
$EXT_LIB = "$env:QAIRT_SDK_ROOT\lib\x86_64-windows-msvc\QnnHtpNetRunExtensions.dll"

# Text Encoder
qnn-context-binary-generator.exe `
  --backend=$BACKEND --backend_extensions_lib_path=$EXT_LIB `
  --dlc_path=text_encoder_quant.dlc --output_dir=. `
  --binary_file=text_encoder.bin --htp_socs=sm8750 --soc_model=85

# UNet
qnn-context-binary-generator.exe `
  --backend=$BACKEND --backend_extensions_lib_path=$EXT_LIB `
  --dlc_path=unet_quant.dlc --output_dir=. `
  --binary_file=unet.bin --htp_socs=sm8750 --soc_model=85

# VAE
qnn-context-binary-generator.exe `
  --backend=$BACKEND --backend_extensions_lib_path=$EXT_LIB `
  --dlc_path=vae_quant.dlc --output_dir=. `
  --binary_file=vae.bin --htp_socs=sm8750 --soc_model=85
```

The generator produces:
- `text_encoder.bin.SM8750.bin` $\rightarrow$ rename to `text_encoder.bin`
- `unet.bin.SM8750.bin` $\rightarrow$ rename to `unet.bin`
- `vae.bin.SM8750.bin` $\rightarrow$ rename to `vae.bin`

---

## 8. Step 6: Extracting Quantization Parameters & Metadata

Use `qairt-dlc-info` to inspect tensor scale and zero point offsets:
```powershell
qairt-dlc-info -i unet_quant.dlc
```

Create `metadata.json` in the destination model directory:
```json
{
    "model_id": "<model_id>",
    "model_name": "<Model Name>",
    "runtime": "qnn_context_binary",
    "precision": "w8a16",
    "architecture": "sdxs_1step",
    "model_files": {
        "text_encoder.bin": {
            "inputs": { "tokens": { "shape": [1, 77], "dtype": "int32" } },
            "outputs": {
                "text_embedding": {
                    "shape": [1, 77, 768],
                    "dtype": "uint16",
                    "quantization_parameters": { "scale": 0.000931239687, "zero_point": 30108 }
                }
            }
        },
        "unet.bin": {
            "inputs": {
                "timestep": { "shape": [1], "dtype": "int32" },
                "latent": {
                    "shape": [1, 4, 64, 64],
                    "dtype": "uint16",
                    "quantization_parameters": { "scale": 0.000135999115, "zero_point": 32001 }
                },
                "text_emb": {
                    "shape": [1, 77, 768],
                    "dtype": "uint16",
                    "quantization_parameters": { "scale": 0.000144715290, "zero_point": 32023 }
                }
            },
            "outputs": {
                "output_latent": {
                    "shape": [1, 4, 64, 64],
                    "dtype": "uint16",
                    "quantization_parameters": { "scale": 0.000193674103, "zero_point": 31841 }
                }
            }
        },
        "vae.bin": {
            "inputs": {
                "latent": {
                    "shape": [1, 4, 64, 64],
                    "dtype": "uint16",
                    "quantization_parameters": { "scale": 0.000142551959, "zero_point": 28896 }
                }
            },
            "outputs": {
                "image": {
                    "shape": [1, 3, 512, 512],
                    "dtype": "uint16",
                    "quantization_parameters": { "scale": 0.000047650286, "zero_point": 36022 }
                }
            }
        }
    },
    "chipset_attributes": {
        "aliases": ["qualcomm-snapdragon-8-elite-for-galaxy", "sm8750-ac", "sm8750"],
        "marketing_name": "qualcomm-snapdragon-8-elite-for-galaxy",
        "world": "Mobile",
        "supports_fp16": true,
        "htp_version": 79,
        "soc_model": 69,
        "reference_device": "Samsung Galaxy S25 (Family)",
        "supports_weight_sharing": true,
        "name": "qualcomm-snapdragon-8-elite-for-galaxy"
    },
    "use_case": "Image Generation"
}
```

Deploy the directory containing `text_encoder.bin`, `unet.bin`, `vae.bin`, and `metadata.json` to the target device under `/sdcard/Documents/LLM Models/`.
