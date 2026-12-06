# Kavra / Repus

Türkçe öncelikli, tamamen cihazda çalışan sohbet + ajan uygulaması.
(Turkish-first, fully on-device chat + agent app.)

Kavra, 650M parametreli Llama tabanlı iki profilli bir modelle çalışır:
**Kavra Fast** (sohbet) ve **Repus** (kod + ajan). Model telefonda llama.cpp
üzerinden çalışır; bulut model API'si yoktur.

## Durum (Status)

- Güncel sürüm: **0.9.3** (versionCode 18).
- Sohbet geçmişi çekmecesi, yeni sohbet, iki dil (Türkçe/English), Kaggle
  kota/sıfırlanma bilgisi, cihaz bağlama ve GGUF SHA-256 parmak izi.
- Eğitim kalitesi paneli (train/val loss, epoch, en iyi val, overfitting uyarısı)
  ve Kavra Fast / Repus model slot kartları (RAM, bağlam, hız tahmini).
- 0.9.3: GGUF indirme filtresi (test `ggml-vocab-*` dosyalarını atar), net
  dönüşüm hataları, `MODEL-ARCH-001` mimari/sözlük denetimi, token tabanlı
  ilerleme ve ilk gerçek çıkarım ölçümü (yükleme ms, ilk bayt, tok/s, RSS/PSS).
- Eğitim hattı Kaggle GPU'sunda çalışır; ilk Q4_K_M GGUF üretildi ve yapısal
  doğrulamadan geçti. Bu depoda **eğitilmiş GGUF yoktur** (trained GGUF weights
  are not included).
- Hedef: 1 GB RAM, Q4_K_M çıkarım bütçesi ~0,6 GB.

## Neler var? (What exists)

- `app/` — Kotlin + Android view tabanlı sohbet arayüzü ve JNI motoru.
- `app/src/com/kavra/app/kavra_engine.cpp` — llama.cpp JNI, GGUF doğrulama,
  katman akışı, önek önbelleği, gerçek RSS/PSS.
- `training/` — tokenizer, veri hazırlama, eğitim, SFT ve GGUF dönüştürme
  betikleri (data ve model ağırlıkları hariç).
- `engine/patches/` — llama.cpp için katman akışı yamaları.
- `docs/` — durum, sorun giderme ve API notları.

## Güvenlik ve gizlilik (Security & privacy)

- **IMEI, seri numarası veya telefon numarası okunmaz.** Cihaz bağlama;
  `ANDROID_ID` + `Build` alanları + uygulama imza sertifikasından üretilen
  bir SHA-256 parmak iziyle yapılır (soft device binding).
- Cihaz parmak izi değişirse Kaggle paneli kilitlenir (`APP-DEVICE-001`).
  Bu bir caydırıcıdır, DRM değildir; değiştirilmiş bir derleme kaldırabilir.
- Kaggle kullanıcı adı/API anahtarı Android Keystore ile şifrelenir.
- Her GGUF dosyasının SHA-256 değeri kaydedilir; dosya değişirse
  `MODEL-HASH-001` üretilir ve Kaggle indirmesi kilitlenir.
- Bu depoya **GGUF, eğitim verisi, keystore, API anahtarı veya log** konmaz.
  (No weights, corpus, keystore, API keys or logs in this repo.)
- Eğitilmiş model dosyasını herkese açık paylaşmak istemiyorsanız yalnızca
  kodu yayınlayın; GGUF'u cihazda/özel depoda tutun. Cihaz bağlama, dosyayı
  kopyalayan birini tamamen durduramaz.

## Derleme (Build)

Gerekenler: Termux, JDK 21, Kotlin 2.x, Android SDK platform 35, `aapt2`,
`d8`, `apksigner`, cmake, ninja.

```bash
# 1) llama.cpp kaynağını al ve yamayı uygula
git clone https://github.com/ggml-org/llama.cpp engine/llama.cpp
cd engine/llama.cpp
git checkout 017c3a785bf2118947b3593f5f7696d4225f0306
git apply ../patches/kavra-layer-streaming.patch
cd ../..

# 2) yerel imza parolası (bu dosya .gitignore içinde)
printf 'export KAVRA_STORE_PASS=...\nexport KAVRA_KEY_PASS=...\n' > build/local.env

# 3) motor + APK
bash build/build-engine.sh
bash build/build.sh
```

APK: `build/kavra-0.9.3.apk`

## Eğitim (Training)

```bash
pip install -r training/requirements.txt
python training/build_corpus.py
python training/train_tokenizer.py
python training/prepare_data.py
python training/train.py
bash training/convert_gguf.sh
```

Biten koşudan telefon boyutunda GGUF üretmek için:

```bash
bash training/kaggle/push-export.sh
```

Export notebook'u F16 üretir, Q4_K_M'ye nicemler ve `llama / 24 katman /
16384 vocab / Q4_K_M` doğrulaması geçmeden çıktı bırakmaz. ByteLevel BPE
tokenizer'ın hash'i `training/patch_llama_cpp.py` ile llama.cpp dönüştürücüsüne
tanıtılır.

Korpus yalnızca izin verici lisanslı kaynaklardan toplanır (MIT, Apache-2.0,
BSD, ISC, Unlicense, 0BSD, CC0). Copyleft/lisanssız kaynaklar atlanır.
Eğitim verisi bu depoda yer almaz.

## Lisans (License)

Uygulama kodu: MIT. llama.cpp: MIT. Eğitim korpusu: kaynak lisanslarına tabidir.
