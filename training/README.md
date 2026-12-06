# Kavra / Repus — Eğitim Kiti

Sıfırdan **650M** parametreli, **kod + ajan** odaklı bir Llama modeli eğitir ve
GGUF üretir. Hiçbir hazır model yüklenmez.

## Dosyalar

| Dosya | İş |
|---|---|
| `configs/kavra-650m.json` | Model mimarisi (24 katman / 1536 / 12 kafa / 4 KV / 4096 FFN / 16K) |
| `build_corpus.py` | Lisans filtreli, dil dengeli korpus toplayıcı (JSONL) |
| `train_tokenizer.py` | 16K BPE sözlük (kod + Türkçe), ChatML özel tokenları |
| `prepare_data.py` | Temizlik, tekrar ayıklama, uint16 token shard'ları |
| `train.py` | Ön eğitim: fp16 + GradScaler, 8-bit AdamW, checkpoint/resume, `metrics.json`, STOP |
| `sft.py` | Talimat + araç çağrısı eğitimi (prompt maskeli) |
| `export_hf.py` | Checkpoint'i HF safetensors klasörüne çevirir (varsa `ckpt_best.pt`) |
| `convert_gguf.sh` | GGUF (f16) + Q4_K_M + Q8_0 nicemleme |
| `patch_llama_cpp.py` | ByteLevel BPE hash'ini llama.cpp dönüştürücüsüne tanıtır |
| `kaggle/kavra-code-650m.ipynb` | Uçtan uca Kaggle notebook |
| `kaggle/kavra-export.ipynb` | Biten koşudan yalnızca Q4_K_M GGUF üretir |
| `requirements.txt` | Bağımlılıklar |

## Akış

```
repo'lar → build_corpus.py → corpus.jsonl
         → prepare_data.py → train.bin/val.bin
       → train.py (aşama 1: 300M token)
       → train.py (aşama 2: +2B token, resume)
       → sft.py (talimat + araç)
       → export_hf.py → convert_gguf.sh → model-Q4_K_M.gguf
```

## Korpus hazırlama

`build_corpus.py` repo köklerini gezer; **lisans dosyası permissive değilse o repoyu
tamamen atlar**. Varsayılan olarak MIT / Apache-2.0 / BSD-2 / BSD-3 / ISC / Unlicense /
0BSD / CC0 kabul edilir; GPL/LGPL/AGPL/MPL atlanır. SPDX başlıkları da okunur.

```bash
python3 build_corpus.py --input ~/repos/python ~/repos/cpp \
    --out data/corpus.jsonl --total-mb 800 --stats data/corpus-stats.json
```

- Dil karışımı: Python %33, C++ %13, C %9, JS %10, TS %8, Java/Kotlin %6, SQL %4,
  Bash %3, HTML/CSS %4, JSON/Markdown %4
- `--quota "python=0.5,cpp=0.2,c=0.3"` ile değiştirilir
- Tekrar (sha1), üretilmiş dosya, minified, binary, `node_modules`/`vendor`/`build` atılır
- `--allow-unknown-license` ve `--allow-copyleft` bilinçli kullanım içindir; varsayılan kapalı

Öneri: korpusu **The Stack v2**'nin yalnızca permissive lisanslı alt kümesinden topla
veya kendi repolarını kullan. Lisanssız kod **kullanma**.

## Kaggle'da çalıştırma

1. Bu `training/` klasörünü **Kaggle Dataset** olarak yükle (`kavra-training-kit`)
2. Korpusu ayrı bir dataset yap (`kavra-corpus`): `.txt` / `.jsonl`
   - Ya `build_corpus.py` çıktısını yükle (önerilen, lisans filtresi hazır)
   - Ya da ham repo dataset'i (`kavra-repos`) yükle; notebook korpusu kendisi üretir
   - Dil: Python birincil, C/C++ ikincil; lisanssız kod kullanma
3. `kaggle/kavra-code-650m.ipynb` dosyasını Kaggle'a yükle, GPU T4 seç
4. Hücreleri sırayla çalıştır
5. Aşama 1 bitince notebook'u tekrar çalıştır (checkpoint'ten devam eder),
   `MAX_TOKENS`'ı `2_300_000_000` yap

## GGUF export (eğitim bitince)

Eğitim koşusu `session_limit` ile bitse bile çıktıda `kavra/hf/model.safetensors`
varsa ayrı export notebook'u yeterlidir:

```bash
bash training/kaggle/push-export.sh
```

Bu notebook önceki koşuyu **kernel source** olarak bağlar; F16 GGUF üretir,
Q4_K_M'ye nicemler ve `llama / 24 katman / 16384 vocab / Q4_K_M` doğrulamasını
geçmeden çıktı bırakmaz. Tokenizer'ın ByteLevel BPE hash'i tokenizer'dan
hesaplanıp llama.cpp dönüştürücüsüne geçici olarak eklenir (`patch_llama_cpp.py`).

## Süre ve kota

| Aşama | Token | T4 süresi |
|---|---|---|
| 1 | 300M | ~9 saat |
| 2 | +2B | ~55 saat (Kaggle'da ~2 hafta, 30 saat/hafta) |
| SFT | 80K + 20K örnek | ~6 saat |

Kaggle oturumu **12 saatte** kesilir; `--session-hours 11.5` ile eğitim kendini
temiz kapatır ve `ckpt_last.pt` yazar.

## Durdurma

`runs/<stage>/STOP` dosyası oluşturulursa eğitim bir sonraki adımda durur ve
checkpoint yazar. Uygulama paneli (v0.5) bu dosyayı yönetecek.

## İzleme

`runs/<stage>/metrics.json` her 10 adımda güncellenir:

```json
{
  "state": "running",
  "step": 1420,
  "total_steps": 2290,
  "tokens": 124500000,
  "loss": 2.14,
  "lr": 0.00021,
  "tokens_per_sec": 9800,
  "eta_sec": 64000,
  "session_remaining_sec": 28000
}
```

`metrics.csv` aynı veriyi satır satır tutar.

## GGUF

`convert_gguf.sh` çıktıları:

- `model-f16.gguf` (~1,3 GB)
- `model-Q4_K_M.gguf` (~370–400 MB) — telefon için
- `model-Q8_0.gguf` (~690 MB)

Telefonda: `Download/Kavra/` içine at → Kavra → model rozeti → **Yeniden tara**.

## Dürüst beklenti

- 650M + 2B token = parametre başına ~3 token; Chinchilla ölçeğinin çok altında.
- Kısa fonksiyon, tamamlama, tek dosya düzeltmede iyi; büyük mimari tasarımda zayıf.
- 300M token'lık aşama 1 sadece “öğreniyor mu” kontrolüdür; kalite beklenmez.
- Kalite için aşama 2'yi 5B token'a çıkarmak gerekir (kota/para).
