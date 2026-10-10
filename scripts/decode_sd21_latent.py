#!/usr/bin/env python3
"""Decode an exported QNN SD 2.1 latent with a local Diffusers VAE checkpoint."""

import argparse
from pathlib import Path

import torch
from diffusers import AutoencoderKL
from PIL import Image


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("latent", type=Path, help="raw little-endian float32 [64,64,4] dump")
    parser.add_argument("vae", type=Path, help="local Diffusers VAE directory")
    parser.add_argument("output", type=Path, help="directory for decoded PNG comparisons")
    parser.add_argument("--subfolder", default="vae", help="VAE subfolder; use an empty string for a direct VAE directory")
    args = parser.parse_args()

    latent_bytes = args.latent.read_bytes()
    expected_bytes = 64 * 64 * 4 * 4
    if len(latent_bytes) != expected_bytes:
        raise ValueError(f"Expected {expected_bytes} latent bytes, received {len(latent_bytes)}")

    latent_nhwc = torch.frombuffer(bytearray(latent_bytes), dtype=torch.float32).reshape(1, 64, 64, 4)
    latent_nchw = latent_nhwc.permute(0, 3, 1, 2).contiguous()
    device = torch.device("cpu")
    vae = AutoencoderKL.from_pretrained(
        str(args.vae),
        subfolder=args.subfolder or None,
        local_files_only=True,
        torch_dtype=torch.float32,
    ).to(device).eval()
    scaling_factor = float(getattr(vae.config, "scaling_factor", 0.18215))
    args.output.mkdir(parents=True, exist_ok=True)

    for suffix, decoder_latent in (
        ("unscaled", latent_nchw),
        ("scaled", latent_nchw / scaling_factor),
    ):
        with torch.inference_mode():
            decoded = vae.decode(decoder_latent.to(device)).sample[0]
        pixels = decoded.add(1).div(2).clamp(0, 1).mul(255).byte()
        pixels = pixels.permute(1, 2, 0).contiguous().cpu().numpy()
        output_path = args.output / f"sd21_reference_{suffix}.png"
        Image.fromarray(pixels, mode="RGB").save(output_path)
        print(f"{output_path} ({pixels.shape[1]}x{pixels.shape[0]}), scale={suffix} factor={scaling_factor}")


if __name__ == "__main__":
    main()