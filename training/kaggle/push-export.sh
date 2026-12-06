#!/usr/bin/env bash
# Export the finished 650M training output to Q4_K_M GGUF on Kaggle.
#
# Preferred path: the previous kernel output is mounted as a kernel source.
# Kaggle only accepts successful kernels as sources; if the run stopped at
# session_limit/error, pass a JSON file of signed output URLs instead:
#
#   KAVRA_HF_URLS_FILE=hf_urls.json bash training/kaggle/push-export.sh
#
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

SOURCES="[\"$SOURCE_ID\"]"
URLS_FILE="${KAVRA_HF_URLS_FILE:-}"
if [ -n "$URLS_FILE" ]; then
  python3 "$ROOT/training/kaggle/inject_signed_urls.py" \
    "$NB/notebook.ipynb" "$URLS_FILE" "$NB/notebook.ipynb"
  SOURCES="[]"
fi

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
  "kernel_sources": $SOURCES
}
EOF

echo "==> $NB_ID başlatılıyor (kaynak: ${URLS_FILE:-$SOURCE_ID})"
kaggle kernels push -p "$NB"
echo "Durum: kaggle kernels status $NB_ID"
echo "Log:   python3 training/kaggle/watch.py $NB_ID 20"
