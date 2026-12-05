#!/data/data/ai.antigem/files/usr/bin/bash
# Aşama 2 korpusu: yalnızca izin verilen lisanslara sahip büyük depolar.
#
# Kullanım:
#   bash training/collect_stage2.sh [hedef_klasör] [hedef_MB]
#
# Örnek:
#   bash training/collect_stage2.sh ~/repos-stage2 800
#
# Not: Bu betik çalıştırıldığında GitHub'dan birkaç GB indirir. Wi-Fi önerilir.
# Depo listesini küçültmek için REPOS dizisinden satır sil; lisanslar
# build_corpus.py tarafından ayrıca denetlenir (MIT/Apache/BSD/ISC/Unlicense/0BSD/CC0).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DEST="${1:-$ROOT/data/stage2-repos}"
TOTAL_MB="${2:-800}"
mkdir -p "$DEST"

# owner/repo — hepsi permissive lisanslı, büyük ve farklı dil ağırlıklı.
REPOS=(
  # Python
  pandas-dev/pandas
  scikit-learn/scikit-learn
  django/django
  apache/airflow
  huggingface/transformers
  # C / C++
  llvm/llvm-project
  openssl/openssl
  protocolbuffers/protobuf
  fmtlib/fmt
  nlohmann/json
  # JS / TS
  microsoft/vscode
  microsoft/TypeScript
  facebook/react
  nodejs/node
  axios/axios
  d3/d3
  chartjs/Chart.js
  mrdoob/three.js
  # Java / Kotlin
  spring-projects/spring-boot
  JetBrains/kotlin
  apache/kafka
  # Go
  kubernetes/kubernetes
  golang/go
  # Rust
  tokio-rs/tokio
  denoland/deno
  # SQL / Bash / HTML-CSS
  sqlfluff/sqlfluff
  dbt-labs/dbt-core
  ohmyzsh/ohmyzsh
  junegunn/fzf
  twbs/bootstrap
  jgthms/bulma
)

for repo in "${REPOS[@]}"; do
  name="${repo//\//__}"
  dir="$DEST/$name"
  if [ -d "$dir" ] && [ -n "$(ls -A "$dir" 2>/dev/null)" ]; then
    echo "atlandı (var): $repo"
    continue
  fi
  tmp="$DEST/$name.tar.gz"
  ok=0
  for branch in main master; do
    url="https://codeload.github.com/$repo/tar.gz/refs/heads/$branch"
    if curl -fL --retry 3 --connect-timeout 20 -o "$tmp" "$url"; then
      ok=1
      break
    fi
  done
  if [ "$ok" -ne 1 ]; then
    echo "İNDİRİLEMEDİ: $repo"
    rm -f "$tmp"
    continue
  fi
  mkdir -p "$dir"
  tar -xzf "$tmp" -C "$dir" --strip-components=1
  rm -f "$tmp"
  echo "$repo  $(du -sh "$dir" | cut -f1)"
done

echo "==> korpus üretiliyor (hedef ${TOTAL_MB} MB)"
python3 "$ROOT/training/build_corpus.py" \
  --input "$DEST"/* \
  --out "$ROOT/data/corpus_stage2.jsonl" \
  --total-mb "$TOTAL_MB" \
  --seed 1337

echo "==> bitti: $ROOT/data/corpus_stage2.jsonl"
