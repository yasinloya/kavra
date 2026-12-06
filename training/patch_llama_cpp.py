#!/usr/bin/env python3
"""Teach llama.cpp's HF converter about the Kavra/Repus ByteLevel BPE.

llama.cpp identifies a BPE pre-tokenizer by hashing a fixed probe string and
matching the hash against a table in `conversion/base.py`. Our 16K tokenizer is
trained with `pre_tokenizers.ByteLevel(add_prefix_space=False)`, i.e. the GPT-2
pre-tokenizer, but its hash is not in upstream's table, so conversion stops
with `NotImplementedError: BPE pre-tokenizer was not recognized`.

This script inserts a tiny mapping for the actual hash:

    if chkhsh == "<hash>":
        return "gpt-2"

Nothing else is changed. The hash can be supplied with --hash or the
KAVRA_TOKENIZER_HASH environment variable (the export notebook computes it from
the tokenizer itself, so a retrained tokenizer keeps working).

Usage:
    python3 patch_llama_cpp.py /path/to/llama.cpp --hash 66c41dee...
"""
import argparse
import os
import sys
from pathlib import Path

# Hash of the current 16K tokenizer (2026-12 training run). Used only when no
# explicit hash is supplied.
DEFAULT_HASH = "66c41dee86771e613fa37cbcad9bdd905dae8445bb6eb3b0e07def3cf132e845"

ANCHORS = (
    '        logger.debug(f"chkhsh: {chkhsh}")',
    "        logger.debug(f'chkhsh: {chkhsh}')",
)


def find_converter(root: Path) -> Path | None:
    for rel in ("conversion/base.py", "convert_hf_to_gguf.py"):
        p = root / rel
        if p.is_file():
            return p
    return None


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("llama_cpp", help="llama.cpp checkout or conversion/base.py")
    ap.add_argument("--hash", default=os.environ.get("KAVRA_TOKENIZER_HASH", DEFAULT_HASH))
    args = ap.parse_args()

    target = Path(args.llama_cpp)
    converter = target if target.is_file() else find_converter(target)
    if converter is None:
        print(f"converter not found under {target}", file=sys.stderr)
        return 2

    text = converter.read_text(encoding="utf-8")
    if args.hash in text:
        print(f"already patched: {converter} ({args.hash})")
        return 0

    anchor = next((a for a in ANCHORS if a in text), None)
    if anchor is None:
        print("chkhsh debug anchor not found; converter layout changed", file=sys.stderr)
        return 3

    insert = (
        anchor
        + "\n        if chkhsh == \""
        + args.hash
        + "\":\n"
        + "            # Kavra/Repus 16K ByteLevel BPE (add_prefix_space=False)\n"
        + "            return \"gpt-2\""
    )
    converter.write_text(text.replace(anchor, insert, 1), encoding="utf-8")
    print(f"patched {converter}")
    print(f"tokenizer hash: {args.hash} -> gpt-2")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
