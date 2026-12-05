#!/usr/bin/env bash
# Convert an exported HF model into GGUF and quantize it.
# Usage: convert_gguf.sh <hf_model_dir> <out_dir> [llama.cpp_dir]
set -euo pipefail

HF_DIR="${1:?hf model dir}"
OUT_DIR="${2:?output dir}"
LLAMA="${3:-llama.cpp}"

mkdir -p "$OUT_DIR"

python3 "$LLAMA/convert_hf_to_gguf.py" "$HF_DIR" \
  --outfile "$OUT_DIR/model-f16.gguf" --outtype f16

QUANT="$LLAMA/build/bin/llama-quantize"
if [ ! -x "$QUANT" ]; then
  echo "llama-quantize not found at $QUANT" >&2
  exit 1
fi

"$QUANT" "$OUT_DIR/model-f16.gguf" "$OUT_DIR/model-Q4_K_M.gguf" Q4_K_M
"$QUANT" "$OUT_DIR/model-f16.gguf" "$OUT_DIR/model-Q8_0.gguf" Q8_0

ls -lh "$OUT_DIR"
