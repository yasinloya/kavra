#!/usr/bin/env python3
"""Inject signed Kaggle output URLs into the export notebook.

Kaggle only accepts a kernel as a `kernel_source` when that kernel finished
successfully. A run that stopped at `session_limit` (or `error`) still has
downloadable output, but it cannot be mounted. This helper inserts a small
`HF_URLS = {...}` cell so the export notebook downloads the HF files directly
from their signed URLs instead.

Usage:
    python3 inject_signed_urls.py notebook.ipynb hf_urls.json out.ipynb
"""
import json
import sys

REQUIRED = ("config.json", "model.safetensors", "tokenizer.json", "tokenizer_config.json")


def main() -> int:
    if len(sys.argv) != 4:
        print(__doc__, file=sys.stderr)
        return 2
    src, urls_path, out = sys.argv[1:]
    nb = json.load(open(src, encoding="utf-8"))
    urls = json.load(open(urls_path, encoding="utf-8"))
    missing = [k for k in REQUIRED if k not in urls]
    if missing:
        print(f"missing URLs: {missing}", file=sys.stderr)
        return 1
    cell = {
        "cell_type": "code",
        "execution_count": None,
        "id": "hf-signed-urls",
        "metadata": {},
        "outputs": [],
        "source": ("HF_URLS = " + json.dumps(urls, indent=2) + "\n").splitlines(keepends=True),
    }
    nb["cells"].insert(0, cell)
    with open(out, "w", encoding="utf-8") as f:
        json.dump(nb, f, ensure_ascii=False, indent=1)
    print(f"injected {len(urls)} URLs into {out}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
