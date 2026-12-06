#!/usr/bin/env bash
# Repus / Kavra: upload the training kit + corpus to Kaggle, start the GPU
# notebook and fetch the produced GGUF back to the phone.
#
# Requires ~/.kaggle/kaggle.json (Kaggle -> Account -> Create New API Token).
# Enable GPU + Internet on kaggle.com (phone verification) before the first run.
#
# Usage:  bash training/kaggle/push.sh
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
TRAIN="$ROOT/training"
BUILD="$ROOT/build"
KAGGLE_JSON="${KAGGLE_CONFIG_DIR:-$HOME/.kaggle}/kaggle.json"

# Credentials can come from env (KAGGLE_USERNAME + KAGGLE_KEY) instead of a file.
if [ -n "${KAGGLE_USERNAME:-}" ] && [ -n "${KAGGLE_KEY:-}" ]; then
  mkdir -p "$(dirname "$KAGGLE_JSON")"
  chmod 700 "$(dirname "$KAGGLE_JSON")"
  python3 - "$KAGGLE_JSON" <<'PYEOF'
import json, os, sys
json.dump({"username": os.environ["KAGGLE_USERNAME"], "key": os.environ["KAGGLE_KEY"]},
          open(sys.argv[1], "w"))
os.chmod(sys.argv[1], 0o600)
PYEOF
fi

if [ ! -f "$KAGGLE_JSON" ] && [ ! -f "$HOME/.kaggle/access_token" ]; then
  echo "Kaggle kimliği yok: $KAGGLE_JSON veya ~/.kaggle/access_token" >&2
  echo "Ya dosyayı koy ya da KAGGLE_USERNAME + KAGGLE_KEY / KAGGLE_API_TOKEN ver." >&2
  exit 1
fi
if [ ! -f "$TRAIN/data/corpus.jsonl" ]; then
  echo "korpus yok: training/data/corpus.jsonl" >&2
  echo "önce: python3 training/fetch_starter_repos.py --out training/data --total-mb 300" >&2
  exit 1
fi

USER="$(kaggle config view 2>/dev/null | awk -F': ' '/username:/{print $2}' | tr -d '[:space:]')"
if [ -z "$USER" ] && [ -f "$KAGGLE_JSON" ]; then
  USER="$(python3 -c "import json;print(json.load(open('$KAGGLE_JSON'))['username'])")"
fi
if [ -z "$USER" ]; then
  echo "Kaggle kullanıcı adı bulunamadı" >&2
  exit 1
fi
KIT_ID="$USER/kavra-training-kit"
CORPUS_ID="$USER/kavra-corpus"
NB_ID="$USER/kavra-code-650m"

echo "Kaggle kullanıcısı: $USER"

# ---- 1) training kit dataset ----
KIT="$BUILD/kaggle-kit"
rm -rf "$KIT"; mkdir -p "$KIT"
(cd "$TRAIN" && tar --exclude=data --exclude=kaggle --exclude=__pycache__ -cf - .) | (cd "$KIT" && tar -xf -)
cp "$ROOT/tools/gguf_check.py" "$KIT/gguf_check.py"
cat > "$KIT/dataset-metadata.json" <<EOF
{
  "title": "Kavra Training Kit",
  "id": "$KIT_ID",
  "licenses": [{"name": "other"}]
}
EOF

echo "==> kit dataset yükleniyor"
if kaggle datasets status "$KIT_ID" >/dev/null 2>&1; then
  kaggle datasets version -p "$KIT" -m "kit update $(date -u +%Y-%m-%dT%H:%M:%SZ)" -r zip
else
  kaggle datasets create -p "$KIT" -r zip
fi

# ---- 2) corpus dataset ----
CORPUS="$BUILD/kaggle-corpus"
rm -rf "$CORPUS"; mkdir -p "$CORPUS"
cp "$TRAIN/data/corpus.jsonl" "$CORPUS/"
[ -f "$TRAIN/data/corpus-stats.json" ] && cp "$TRAIN/data/corpus-stats.json" "$CORPUS/"
cat > "$CORPUS/dataset-metadata.json" <<EOF
{
  "title": "Kavra Corpus",
  "id": "$CORPUS_ID",
  "licenses": [{"name": "other"}]
}
EOF

echo "==> korpus dataset yükleniyor ($(du -h "$TRAIN/data/corpus.jsonl" | cut -f1))"
if kaggle datasets status "$CORPUS_ID" >/dev/null 2>&1; then
  kaggle datasets version -p "$CORPUS" -m "corpus update $(date -u +%Y-%m-%dT%H:%M:%SZ)" -r zip
else
  kaggle datasets create -p "$CORPUS" -r zip
fi

# ---- 3) notebook ----
NB="$BUILD/kaggle-nb"
rm -rf "$NB"; mkdir -p "$NB"
cp "$TRAIN/kaggle/kavra-code-650m.ipynb" "$NB/notebook.ipynb"
cat > "$NB/kernel-metadata.json" <<EOF
{
  "id": "$NB_ID",
  "title": "Kavra Code 650M",
  "code_file": "notebook.ipynb",
  "language": "python",
  "kernel_type": "notebook",
  "is_private": true,
  "enable_gpu": true,
  "enable_internet": true,
  "dataset_sources": ["$KIT_ID", "$CORPUS_ID"],
  "competition_sources": [],
  "kernel_sources": []
}
EOF

echo "==> notebook başlatılıyor"
kaggle kernels push -p "$NB"

echo "==> durum izleniyor (12 saat üst sınır)"
for i in $(seq 1 720); do
  sleep 60
  STATUS="$(kaggle kernels status "$NB_ID" 2>&1 || true)"
  echo "[$(date +%H:%M)] $STATUS"
  case "$STATUS" in
    *complete*|*COMPLETE*) break ;;
    *error*|*ERROR*|*failed*|*FAILED*) echo "eğitim hata verdi" >&2; break ;;
  esac
done

# ---- 4) çıktıyı indir ----
OUT="$BUILD/kaggle-out"
rm -rf "$OUT"; mkdir -p "$OUT"
kaggle kernels output "$NB_ID" -p "$OUT" || true

GGUF="$(find "$OUT" -iname '*.gguf' -size +50M | head -1 || true)"
if [ -z "$GGUF" ]; then
  echo "GGUF bulunamadı; çıktı klasörü: $OUT" >&2
  exit 1
fi

DEST="/sdcard/Download/Kavra"
mkdir -p "$DEST"
cp "$GGUF" "$DEST/"
echo "==> GGUF telefona kopyalandı: $DEST/$(basename "$GGUF")"
echo "Kavra -> model rozeti -> Yeniden tara"
