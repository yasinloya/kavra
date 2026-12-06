#!/usr/bin/env python3
"""Export a training checkpoint to a HuggingFace folder (safetensors).

convert_hf_to_gguf.py expects save_pretrained() output, not our optimizer
checkpoint. This writes model.safetensors + config + tokenizer files.
"""
import argparse
import json
import os
import shutil

import torch


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--run", required=True, help="training run folder (ckpt_last.pt)")
    ap.add_argument("--checkpoint", default="auto",
                    help="auto (ckpt_best.pt if present) or a file name in --run")
    ap.add_argument("--tokenizer", default="tokenizer")
    ap.add_argument("--out", required=True)
    args = ap.parse_args()

    from transformers import LlamaConfig, LlamaForCausalLM

    if args.checkpoint == "auto":
        best = os.path.join(args.run, "ckpt_best.pt")
        ckpt_path = best if os.path.exists(best) else os.path.join(args.run, "ckpt_last.pt")
    elif os.path.isabs(args.checkpoint):
        ckpt_path = args.checkpoint
    else:
        ckpt_path = os.path.join(args.run, args.checkpoint)
    print(f"exporting checkpoint: {ckpt_path}")
    state = torch.load(ckpt_path, map_location="cpu", weights_only=False)

    cfg_dict = None
    cfg_path = os.path.join(args.run, "config.json")
    if os.path.exists(cfg_path):
        with open(cfg_path, encoding="utf-8") as f:
            cfg_dict = json.load(f)
    if cfg_dict is None:
        cfg_dict = state.get("config")
    if cfg_dict is None:
        raise SystemExit("no config found in run folder")

    cfg = LlamaConfig(**cfg_dict)
    model = LlamaForCausalLM(cfg)
    model.load_state_dict(state["model"])
    model.eval()

    os.makedirs(args.out, exist_ok=True)
    model.save_pretrained(args.out, safe_serialization=True)
    cfg.save_pretrained(args.out)

    for name in ("tokenizer.json", "tokenizer_config.json", "special_tokens_map.json"):
        src = os.path.join(args.tokenizer, name)
        if os.path.exists(src):
            shutil.copy2(src, os.path.join(args.out, name))

    print(f"exported HF model to {args.out}")


if __name__ == "__main__":
    main()
