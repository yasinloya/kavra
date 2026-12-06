#!/usr/bin/env bash
# Export the finished 650M training output to Q4_K_M GGUF on Kaggle.
#
# The notebook uses the previous kernel output as a kernel source, so the HF
# safetensors do not have to be downloaded to the phone and uploaded again.
# Conversion + quantisation are CPU-only; GPU is intentionally disabled.
#
# Usage: bash training/kaggle/push-export.sh
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
BUILD="$ROOT/build"
NB="$BUILD/kaggle-export"

USER="${KAGGLE_USER:-}"
if [ -z "$USER" ]; then
  for f in "${KAGGLE_CONFIG_DIR:-$HOME/.kaggle}/kaggle.json" "$HOME/.kaggle/kaggle.json"; do
    if [ -f "$f" ]; then
      USER="$(python3 -c "import json,sys;print(json.load(open(sys.argv[1]))['username'])" "$f")"
      break
    fi
  done
fi
if [ -z "$USER" ]; then
  echo "Kaggle kullanıcı adı bulunamadı (KAGGLE_USER=... ver)" >&2
  exit 1
fi

NB_ID="$USER/kavra-export-650m"
SOURCE_ID="$USER/kavra-code-650m"

rm -rf "$NB"; mkdir -p "$NB"
cp "$ROOT/training/kaggle/kavra-export.ipynb" "$NB/notebook.ipynb"
cat > "$NB/kernel-metadata.json" <<EOF
{
  "id": "$NB_ID",
  "title": "Kavra Export 650M",
  "code_file": "notebook.ipynb",
  "language": "python",
  "kernel_type": "notebook",
  "is_private": true,
  "enable_gpu": false,
  "enable_internet": true,
  "dataset_sources": [],
  "competition_sources": [],
  "kernel_sources": ["$SOURCE_ID"]
}
EOF

echo "==> $NB_ID başlatılıyor (kaynak: $SOURCE_ID)"
kaggle kernels push -p "$NB"
echo "Durum: kaggle kernels status $NB_ID"
echo "Log:   python3 training/kaggle/watch.py $NB_ID 20"
