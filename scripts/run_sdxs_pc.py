#!/usr/bin/env python3
"""Run SDXS-512-DreamShaper locally on PC to generate ground truth images and exported latents."""

import argparse
import os
import sys
import time
from pathlib import Path
import numpy as np
import torch
from diffusers import StableDiffusionPipeline
from PIL import Image


def main() -> None:
    parser = argparse.ArgumentParser(description="Generate ground truth images using local SDXS-512-DreamShaper on PC.")
    parser.add_argument("prompt", type=str, nargs="?", default="a close-up picture of an old man standing in the rain",
                        help="Text prompt for image generation.")
    parser.add_argument("--seed", "-s", type=int, default=42, help="Random seed for reproduction (default: 42).")
    parser.add_argument("--output", "--path", "--out", "-o", type=Path, default=None,
                        dest="output", help="Output PNG file path (aliases: --path, --out, -o).")
    parser.add_argument("--negative-prompt", "-n", "--neg", type=str, default=None,
                        help="Negative prompt to guide generation away from unwanted concepts.")
    parser.add_argument("--cfg", "--guidance-scale", type=float, default=None,
                        dest="guidance_scale", help="Classifier-free guidance scale (default: 0.0 for pure 1-step, 1.5 if negative prompt is set).")
    parser.add_argument("--steps", type=int, default=1, help="Inference steps (default: 1 for SDXS).")
    parser.add_argument("--width", "-W", type=int, default=512, help="Output width in pixels (default: 512).")
    parser.add_argument("--height", "-H", type=int, default=512, help="Output height in pixels (default: 512).")
    repo_root = Path(__file__).resolve().parent.parent if Path(__file__).resolve().parent.name == "scripts" else Path(__file__).resolve().parent
    default_model_dir = repo_root / "models" / "sdxs-512-dreamshaper"
    default_samples_dir = repo_root / "samples" / "sdxs-512-dreamshaper"
    default_samples_dir.mkdir(parents=True, exist_ok=True)

    parser.add_argument("--model-dir", type=Path, default=default_model_dir,
                        help="Path to downloaded SDXS model directory.")
    parser.add_argument("--dump-latents", action="store_true", default=True,
                        help="Export initial noise latents (.npy and .bin for phone alignment).")
    parser.add_argument("--device", type=str, default="cuda" if torch.cuda.is_available() else "cpu",
                        help="Device to use ('cuda' or 'cpu').")
    args = parser.parse_args()

    if not args.model_dir.exists():
        print(f"Error: Model directory not found: {args.model_dir}", file=sys.stderr)
        sys.exit(1)

    # Determine resolved guidance scale
    if args.guidance_scale is None:
        cfg_scale = 1.15 if args.negative_prompt else 0.0
    else:
        cfg_scale = args.guidance_scale

    if args.negative_prompt and cfg_scale <= 1.0:
        print(f"\n[i] INFO: guidance_scale={cfg_scale} is <= 1.0. At scale=1.0, the negative term mathematically cancels out (uncond*(1-s)=0).")
        print(f"    For 1-step SDXS, the sweet spot for negative prompts without image degradation is --cfg 1.1 to 1.25.")

    if args.output is None:
        sanitized_prompt = "".join(c if c.isalnum() else "_" for c in args.prompt[:25]).strip("_")
        neg_suffix = ""
        if args.negative_prompt:
            sanitized_neg = "".join(c if c.isalnum() else "_" for c in args.negative_prompt[:15]).strip("_")
            neg_suffix = f"_neg_{sanitized_neg}"
        timestamp = time.strftime("%H%M%S")
        output_image_path = (default_samples_dir / f"ground_truth_seed{args.seed}_{sanitized_prompt}{neg_suffix}_{timestamp}.png").resolve()
    else:
        output_image_path = args.output.resolve()
        output_image_path.parent.mkdir(parents=True, exist_ok=True)

    device = torch.device(args.device)
    dtype = torch.float16 if device.type == "cuda" else torch.float32

    print(f"Loading SDXS pipeline from: {args.model_dir}")
    print(f"Device: {device} ({torch.cuda.get_device_name(0) if device.type == 'cuda' else 'CPU'}), Dtype: {dtype}")

    t0 = time.time()
    pipe = StableDiffusionPipeline.from_pretrained(
        str(args.model_dir),
        torch_dtype=dtype,
        local_files_only=True,
        safety_checker=None
    ).to(device)
    print(f"Pipeline loaded in {time.time() - t0:.2f}s")

    def print_token_breakdown(tokenizer, text, label="Prompt"):
        if not text:
            return
        raw_ids = tokenizer.encode(text, truncation=False)
        content_tokens = max(0, len(raw_ids) - 2)
        max_content = 75  # 77 total slots minus <|startoftext|> and <|endoftext|>

        print(f"\n--- {label} Token Breakdown ---")
        percent = (content_tokens / max_content) * 100.0
        print(f"Token Count: {content_tokens} / {max_content} slots ({percent:.1f}% context used, {len(raw_ids)}/77 total slots)")

        token_strings = [tokenizer.decode([i]).strip() for i in raw_ids]
        if len(raw_ids) > 77:
            print(f"  [!] WARNING: Prompt exceeds the CLIP 77-token ceiling!")
            print(f"  Active Tokens (Processed): {token_strings[1:76]}")
            truncated_str = tokenizer.decode(raw_ids[77:])
            print(f"  [X] TRUNCATED (Ignored by model): \"{truncated_str}\"")
        else:
            print(f"Tokens: {token_strings[1:-1]}")

    print_token_breakdown(pipe.tokenizer, args.prompt, "Prompt")
    if args.negative_prompt:
        print_token_breakdown(pipe.tokenizer, args.negative_prompt, "Negative Prompt")

    print("\n--- Generating Ground Truth ---")
    print(f"Prompt:          '{args.prompt}'")
    if args.negative_prompt:
        print(f"Negative Prompt: '{args.negative_prompt}'")
    print(f"Seed:            {args.seed}")
    print(f"Steps:           {args.steps}")
    print(f"Guidance Scale:  {cfg_scale}")
    print(f"Resolution:      {args.width}x{args.height}")

    generator = torch.Generator(device=device).manual_seed(args.seed)

    if device.type == "cuda":
        torch.cuda.synchronize()
    infer_start = time.time()

    pipe_kwargs = {
        "prompt": args.prompt,
        "num_inference_steps": args.steps,
        "guidance_scale": cfg_scale,
        "width": args.width,
        "height": args.height,
        "generator": generator,
        "output_type": "pil"
    }
    if args.negative_prompt:
        pipe_kwargs["negative_prompt"] = args.negative_prompt

    result = pipe(**pipe_kwargs)

    if device.type == "cuda":
        torch.cuda.synchronize()
    latency_ms = (time.time() - infer_start) * 1000.0

    image: Image.Image = result.images[0]
    image.save(output_image_path)
    print(f"\n[DONE] Image saved: {output_image_path}")
    print(f"Resolution:    {image.width}x{image.height}")
    print(f"Inference:     {latency_ms:.1f} ms")

    if args.dump_latents:
        # Create reproducible CPU generator for the initial noise latent
        cpu_gen = torch.Generator(device="cpu").manual_seed(args.seed)
        init_latent_nchw = torch.randn((1, 4, 64, 64), generator=cpu_gen, dtype=torch.float32).numpy()
        init_latent_nhwc = np.transpose(init_latent_nchw, (0, 2, 3, 1))

        stem = output_image_path.stem
        npy_path = output_image_path.parent / f"{stem}_latent_nhwc.npy"
        bin_path = output_image_path.parent / f"{stem}_latent_nhwc.bin"

        np.save(npy_path, init_latent_nhwc)
        init_latent_nhwc.astype(np.float32).tofile(bin_path)
        print(f"Dumped Latents: {npy_path} & {bin_path.name} (raw float32 for phone matching)")


if __name__ == "__main__":
    main()
