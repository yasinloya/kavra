#!/usr/bin/env python3
"""Turn a text/code corpus into uint16 token shards for training.

Inputs: directories or files with .txt/.md/.jsonl. For .jsonl each line is either
{"text": "..."} or {"content": "..."}. Documents are filtered, deduplicated by
content hash, tokenized with the project tokenizer and split into train/val.

Output:
  data/train.bin   uint16 token stream
  data/val.bin     uint16 token stream
  data/meta.json   counts
"""
import argparse
import hashlib
import json
import os
import random

import numpy as np
from tokenizers import Tokenizer

MIN_CHARS = 200
MAX_CHARS = 2_000_000
MAX_DOC_TOKENS = 8192
VAL_RATIO = 0.005


def iter_docs(paths):
    for path in paths:
        if os.path.isdir(path):
            for root, _, names in os.walk(path):
                for name in sorted(names):
                    yield from iter_docs([os.path.join(root, name)])
            continue
        ext = os.path.splitext(path)[1].lower()
        if ext == ".jsonl":
            with open(path, "r", encoding="utf-8", errors="ignore") as f:
                for line in f:
                    line = line.strip()
                    if not line:
                        continue
                    try:
                        obj = json.loads(line)
                    except Exception:
                        continue
                    text = obj.get("text") or obj.get("content")
                    if isinstance(text, str):
                        yield text
        elif ext in (".txt", ".md"):
            with open(path, "r", encoding="utf-8", errors="ignore") as f:
                yield f.read()


def normalize(text: str) -> str:
    return " ".join(text.split())


def keep(text: str) -> bool:
    n = len(text)
    if n < MIN_CHARS or n > MAX_CHARS:
        return False
    sample = text[:4000]
    if sample.count("\x00") > 0:
        return False
    # Drop obvious spam/repetition: one line repeated or no whitespace.
    if n > 1000 and len(set(sample)) < 12:
        return False
    return True


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--input", nargs="+", required=True)
    ap.add_argument("--tokenizer", default="tokenizer/tokenizer.json")
    ap.add_argument("--out", default="data")
    ap.add_argument("--val-ratio", type=float, default=VAL_RATIO)
    ap.add_argument("--limit-tokens", type=int, default=0,
                    help="stop after this many tokens (0 = no limit)")
    args = ap.parse_args()

    tok = Tokenizer.from_file(args.tokenizer)
    os.makedirs(args.out, exist_ok=True)
    train_path = os.path.join(args.out, "train.bin")
    val_path = os.path.join(args.out, "val.bin")

    seen = set()
    train_tokens = 0
    val_tokens = 0
    docs = 0
    skipped = 0
    batch = []

    def flush_train(ids):
        nonlocal train_tokens
        if not ids:
            return
        arr = np.asarray(ids, dtype=np.uint16)
        assert int(arr.max(initial=0)) < 65536, "token id does not fit uint16"
        with open(train_path, "ab") as f:
            arr.tofile(f)
        train_tokens += int(arr.size)

    def flush_val(ids):
        nonlocal val_tokens
        if not ids:
            return
        arr = np.asarray(ids, dtype=np.uint16)
        with open(val_path, "ab") as f:
            arr.tofile(f)
        val_tokens += int(arr.size)

    rng = random.Random(1234)

    eos_id = tok.token_to_id("</s>")
    if eos_id is None:
        eos_id = 2

    def process(batch_docs):
        nonlocal docs, skipped
        encodings = tok.encode_batch(batch_docs)
        for enc in encodings:
            # Keep the document's own whitespace: indentation is signal in code.
            ids = enc.ids[:MAX_DOC_TOKENS]
            if len(ids) < 32:
                skipped += 1
                continue
            if eos_id is not None:
                ids = ids + [eos_id]
            docs += 1
            if rng.random() < args.val_ratio:
                flush_val(ids)
            else:
                flush_train(ids)

    for text in iter_docs(args.input):
        clean = text.replace("\r\n", "\n").replace("\r", "\n").strip()
        if not keep(clean):
            skipped += 1
            continue
        # Hash the whitespace-collapsed form so reformatted copies dedupe.
        h = hashlib.sha1(normalize(clean)[:4096].encode("utf-8", "ignore")).digest()
        if h in seen:
            skipped += 1
            continue
        seen.add(h)
        batch.append(clean)
        if len(batch) >= 512:
            process(batch)
            batch = []
            print(f"docs={docs} train_tokens={train_tokens} val_tokens={val_tokens}",
                  flush=True)
            if args.limit_tokens and train_tokens >= args.limit_tokens:
                break
    if batch:
        process(batch)

    meta = {
        "train_tokens": train_tokens,
        "val_tokens": val_tokens,
        "docs": docs,
        "skipped": skipped,
        "tokenizer_vocab": tok.get_vocab_size(),
    }
    with open(os.path.join(args.out, "meta.json"), "w", encoding="utf-8") as f:
        json.dump(meta, f, indent=2)
    print(json.dumps(meta, indent=2))


if __name__ == "__main__":
    main()
