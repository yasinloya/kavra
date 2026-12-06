# Kavra — Durum Özeti

Son güncelleme: 2026-12-06
Proje: `/data/user/0/ai.antigem/files/home/projects/kavra`

## Ürün

Tamamen cihazda çalışan Android sohbet + ajan uygulaması.
İki profil: **Kavra Fast** (sohbet) ve **Repus** (kod + ajan).
Model: 650M, sıfırdan kullanıcı tarafından eğitilecek, hazır **GGUF** olarak teslim edilecek.
Açık model kullanımı yok (test dahil); sahte/rastgele ağırlıklı test modeli yok.
Uygulama model içermez; GGUF'u bulur, doğrular, yükler.

## Model sözleşmesi

- Llama mimarisi, 24 katman, 1536 gizli, 12 kafa, 4 KV kafa (GQA), 4096 FFN
- 16K BPE sözlük, bağlam 2048–4096, ChatML
- Araç çağrısı: `<tool_call>{"name":…,"arguments":{…}}</tool_call>`
- RAM: Q4 ~0,6 GB · Q8 ~0,9 GB · hedef cihaz Galaxy S23 FE (1 GB alt sınır)

## Güncel sürüm

**0.9.3** (versionCode 18) — İlk gerçek GGUF'u üretme ve çalıştırma sürümü:
GGUF indirme filtresi, net dönüşüm hataları, `MODEL-ARCH-001` mimari/sözlük
denetimi, token tabanlı ilerleme ve model başına ilk çıkarım ölçümü.
APK: `build/kavra-0.9.3.apk` (~6,6 MB), kopya `/sdcard/Download/Kavra/` ·
md5 `5bb085e519d6889f454d7dd85c210f76`.
Kod: https://github.com/yasinloya/kavra (public).

İçerik:
- **0.9.3:** 🎓 GGUF indirmesi artık yalnızca gerçek model dosyasını seçer;
  `llama.cpp/**/ggml-vocab-*.gguf` test dosyaları elenir, `kavra/` altındaki
  Q4_K_M önceliklidir. Koşu `running/error/complete` ise ayrı ve dürüst hata
  mesajı verilir; `error` durumunda Kaggle logundan BPE/tokenizer/quant ipucu
  okunur. İndirilen dosya 50 MB'tan küçükse ya da mimari uymuyorsa silinir.
  Yükleme öncesi **MODEL-ARCH-001**: `llama`, 16384 vocab, 16–64 katman;
  Kavra Fast slotu ayrıca 24 katman ister. Sorun Giderme'ye 20. kontrol eklendi.
  Canlı ilerlemede `step > total_steps` ise adım satırı "toplam adım geçersiz"
  olur ve yüzde/ETA token hedefine göre hesaplanır. Model ilk kez yüklenince
  8 tokenlık **gerçek ilk çıkarım testi** çalışır: yükleme ms, ilk bayt, tok/s,
  RSS/PSS sohbete yazılır (dosya başına bir kez).
- **0.9.3 eğitim hattı:** `training/patch_llama_cpp.py` ByteLevel BPE hash'ini
  llama.cpp dönüştürücüsüne tanıtır; `training/kaggle/kavra-export.ipynb` yalnızca
  GGUF üretir (F16 → Q4_K_M) ve `llama / 24 katman / 16384 vocab` doğrular.
  `train.py` val loss iyileştiğinde `ckpt_best.pt` yazar; `export_hf.py` varsa
  en iyi checkpoint'i kullanır. `metrics.json`'a `best_val`, `epoch`,
  `train_tokens` yazılır.
- **0.9.2:** 🎓 panelinde **Eğitim kalitesi** bölümü: canlı logdan train loss, val loss,
  epoch, en iyi val; val loss 2 ölçüm üst üste artarsa **overfitting uyarısı**.
  Eğitim bitince **Metrikleri getir** ile çıktıdaki `metrics.json` okunur (Kaggle çalışırken
  çıktı yayınlamaz; panel bunu açıkça söyler, uydurma değer göstermez). `training/train.py`
  artık `val_loss`, `best_val`, `epoch` ve `train_tokens` alanlarını hem loga hem
  `metrics.json`'a yazar. Model seçicide **Kavra Fast · Hızlı AI · 650M** ve
  **Repus · Kod & Ajan · 1.5B** kartları: tahmini RAM, bağlam, hız, atanmış dosya ve
  Repus için 8 GB önerisi. Not: val loss'un canlı logda görünmesi için Kaggle'daki
  `kavra-training-kit` veri setinin yeni `train.py` ile güncellenmesi gerekir; mevcut
  koşu eski scripti kullandığı için yalnızca train loss/epoch gösterir.
- **0.9.1:** Cihaz bağlama (`DeviceGuard`): `ANDROID_ID` + `Build` alanları + imza
  sertifikasından SHA-256. IMEI/seri/telefon numarası **okunmaz**. Parmak izi değişirse
  Kaggle paneli kilitlenir (`APP-DEVICE-001`). GGUF parmak izi (`ModelIntegrity`):
  ilk yüklemede SHA-256 kaydedilir; dosya değişirse `MODEL-HASH-001` ve Kaggle indirmesi
  kilitlenir. Çekmecede **sohbet ara**, uzun basınca **yeniden adlandır / sil**.
  Sorun Giderme artık 19 kontrol ve İngilizce ayrıntılarla çalışır. Bu bir caydırıcıdır,
  DRM değildir; GGUF dosyasını kopyalayan biri tamamen durdurulamaz.
- **0.9.0:** üst çubuğun solundaki **uzun çizgi** sohbet çekmecesini açar. Çekmecede
  **＋ Yeni sohbet** ve kayıtlı sohbetler (başlık, mesaj sayısı, tarih) listelenir;
  sohbete dokununca geçmiş yüklenir, uzun basınca silinir. Oturumlar `files/sessions.json`
  içinde tutulur; eski `files/chat.json` bir kez taşınır. 🎓 panelinde **haftalık GPU
  kotası (30 saat)**, bu koşunun yaklaşık süresi, **Cumartesi 00:00 UTC sıfırlanma** geri
  sayımı ve oturum sınırı (10,5 saat) gösterilir. Ayarlarda **Dil / Language** satırı:
  Türkçe ↔ English; seçim anında uygulanır (aktivite yeniden kurulur). Ana sohbet,
  model seçici, ayarlar, eğitim ve sorun giderme ekranları iki dilli.
- **0.8.1:** üst çubukta 🩺 **Sorun Giderme** (ayarların içinde değil). 17 gerçek kontrol:
  ABI/motor, bellek + katman akışı kararı, pil optimizasyonu, depolama izni/alanı, çökme
  kaydı, sürüm, GGUF/parça/slot/bağlam/mmap, motor bilgisi, ağ, Kaggle kimliği/durumu,
  eğitim ilerlemesi. Her bulgu sabit kod (`APP-*`, `MODEL-*`, `NET-*`, `KGL-*`, `TRN-*`) taşır; rapor bitince otomatik
  `/sdcard/Download/Kavra/troubleshoot-latest.{txt,json}` (+ son 5 kopya) yazılır.
  **Motoru test et** modeli gerçekten yükleyip 8 token üretir (yükleme ms, ilk bayt, tok/s,
  RSS/PSS). Rapor paylaşımı anahtar/e-posta/genel IP gizler. Kod kataloğu:
  `docs/TROUBLESHOOT.md`. Çökme yakalayıcı: `CrashStore` → `files/last_crash.txt`.
  Ayarlar penceresi artık tam ekran ve **kaydırılabilir** (içerik taşmıyor); üst çubukta
  **＋ yeni sohbet** düğmesi sohbeti temizleyip karşılama mesajı bırakır.
- Koyu sohbet arayüzü; model rozeti mesaj kutusunun altında
- Gerçek llama.cpp JNI motoru (`libkavra.so`, arm64-v8a, 16 KB hizalı)
- Token token akış (bayt tabanlı, UTF-8 sınır güvenli), durdur, tok/s + RAM
- GGUF keşfi: uygulama içi “Modeller” penceresi; tüm dosyalara erişimle /sdcard taraması
  (5 seviye, Android/obb hariç), doğrudan yoldan yükleme (kopyasız)
- SAF klasörü isteğe bağlı (“Klasör ekle”), “Dosya aç…” ile herhangi dosya
- Geçersiz GGUF: listede kırmızı “geçersiz”, kopya doğrulanır ve silinir
- Android 15 edge-to-edge: durum çubuğu / navigasyon / klavye inset yönetimi
- **0.8.0:** GGUF çıktısını **kaldığı yerden indirme** (Range/`.part`, 3 deneme) + doğrulama;
  iki model slotu (Fast/Repus, ata/aktifleştir/sil/yeniden adlandır); bağlam sınırı, KV Q8,
  katman akışı (otomatik/açık/kapalı) ayarları; gerçek RSS/PSS/tepe bellek; kod blokları
  (dil etiketi + kopyala, yatay kaydırma); çevrimdışı ilerleme önbelleği (zaman damgalı);
  ilerleme çubuğu artık 100M token hedefine göre; GGUF'tan vocab/katman/parça doğrulaması;
  `n_ctx` modelden okunur (ayarla sınırlanır). Katman akışı: mmap + katman başına
  `MADV_WILLNEED` / `MADV_DONTNEED` + `MADV_PAGEOUT` + `POSIX_FADV_DONTNEED`,
  düşük RAM'de repack kapalı. Önemli: `madvise` **llama.cpp'nin kendi** mmap'ine
  uygulanır (`/proc/self/maps`'ten inode+offset ile bulunur); aksi hâlde sayfalar
  yerleşik kalır ve akış hiç RAM boşaltmaz. Ayrıca bilinmeyen sohbet şablonunda
  yerleşik `chatml`'e düşülür (tokenizer ChatML ile eğitildi).
- **0.7.0:** 🎓 panelinde **canlı ilerleme** — Kaggle log akışı (`/kernels/logs/stream`) okunur,
  `step/tokens/loss/tps` ayrıştırılır, oturum kalanı token/hızdan hesaplanır, ilerleme çubuğu.
- **0.6.1:** Kaggle durum endpoint'i düzeltildi (`/kernels/status?userName=&kernelSlug=`);
  kullanıcı adı/slug normalizasyonu (boşluk sil, küçük harf); `KGAT_` token için Bearer auth.
- **0.6.0:** Kaggle eğitim paneli (🎓): kullanıcı adı + API anahtarı (Keystore AES-GCM ile şifreli),
  bağlantı testi, notebook durum sorgusu, tarayıcıda açma; INTERNET izni. Canlı loss/ETA yok
  (Kaggle API çıktıyı checkpointlerle birlikte zip indirir), başlat/durdur yok.
- **0.5.1:** mesaja uzun basınca kopyala; ayarlarda sürüm bilgisi
- **0.5.0:** sohbet kalıcılığı (`files/chat.json`, atomik yazma, açılışta geri yükleme),
  bağlam kırpma (yerel token sayacı + `n_ctx` rezervi; eski turlar düşer, hata yerine devam),
  ayarlar penceresi (sıcaklık, top-p, maks. token, sistem istemi, sohbeti temizle)

## Derleme

- Araçlar: JDK 21, kotlinc 2.5, d8, apksigner, cmake, ninja, aapt2, android.jar (platform-35)
- NDK sysroot: `$PREFIX/var/lib/proot-distro/containers/ubuntu/rootfs/root/android-sdk/ndk/28.2.13676358`
- Motor: `engine/llama.cpp` (017c3a7), statik kütüphaneler `build/llama`
- `build/build-engine.sh` → `libkavra.so` + `libc++_shared.so`
- `build/build.sh` → aapt2 → R.java → kotlinc (`src/**/*.kt`) → d8 → zip + jniLibs → apksigner
- Keystore: `build/kavra.keystore` (parola `kavra123`)
- zipalign yok (Termux paketi yok); sideload'da sorun çıkarmıyor

## Dosyalar

| Yol | İçerik |
|---|---|
| `app/src/com/kavra/app/MainActivity.kt` | Arayüz, sohbet, model akışı, izinler |
| `app/src/com/kavra/app/ModelStore.kt` | Tarama, GGUF başlık okuyucu, önbellek, kopyalama |
| `app/src/com/kavra/app/ModelSheet.kt` | Uygulama içi model seçici penceresi |
| `app/src/com/kavra/app/SettingsSheet.kt` | Sohbet ayarları penceresi |
| `app/src/com/kavra/app/TrainingSheet.kt` | Kaggle eğitim paneli |
| `app/src/com/kavra/app/KaggleClient.kt` | Kaggle REST istemcisi (Basic auth) |
| `app/src/com/kavra/app/KaggleStore.kt` | Kaggle kimlik bilgileri, Keystore şifreleme |
| `app/src/com/kavra/app/Llama.kt` | JNI köprüsü (KavraEngine) |
| `app/src/com/kavra/app/kavra_engine.cpp` | llama.cpp JNI motoru |
| `docs/PLAN-v0.3.md` | Otomatik keşif planı + v0.4 notları |
| `training/build_corpus.py` | Lisans filtreli, dil dengeli korpus toplayıcı (test edildi) |
| `docs/DURUM.md` | Bu dosya |

## Eğitim kiti (hazır)

`training/` altında:

| Dosya | İş |
|---|---|
| `configs/kavra-650m.json` | 24 katman / 1536 / 12 kafa / 4 KV / 4096 FFN / 16K sözlük / 4096 bağlam |
| `train_tokenizer.py` | 16K BPE, kod + Türkçe, ChatML özel tokenları |
| `prepare_data.py` | Temizlik, sha1 tekrar ayıklama, uint16 train/val shard |
| `train.py` | Ön eğitim: fp16 + GradScaler, 8-bit AdamW, grad checkpointing, resume, `metrics.json`, STOP dosyası |
| `sft.py` | Talimat + `<tool_call>` eğitimi, prompt maskeli |
| `export_hf.py` | Checkpoint → HF safetensors + config + tokenizer |
| `convert_gguf.sh` | f16 GGUF → Q4_K_M + Q8_0 |
| `kaggle/kavra-code-650m.ipynb` | Uçtan uca notebook (25 hücre) |
| `README.md` | Akış, süre, kota, dürüst beklenti |

Dil kararı: **Python birincil, C/C++ ikincil** (C/C++ sözlükte şimdi, veri ağırlığı Aşama 2'de artar).

## Eksikler (2026-12-06 envanteri)

### Model / veri
- İlk Q4_K_M GGUF üretildi (365,4 MB · 24 katman · 16384 vocab · sha256 `b94d782c…`).
  `tools/gguf_check.py` yapısal doğrulamayı geçti; uygulamada yükleme ve gerçek
  çıkarım ölçümü ilk kez denenecek. Ağırlıklar depoda yayınlanmaz.
- Korpus toplayıcı var (`training/build_corpus.py`); ilk korpus 16,3M token (bootstrap).
  Kaliteli model için çok daha büyük permissive korpus gerekli (Chinchilla ~13B token).
- Tokenizer eğitildi (16K BPE); ilk ön eğitim koşusu 68,4M tokenda oturum sınırıyla durdu;
  checkpoint var, GGUF yok; SFT verisi ve değerlendirme seti yok

### Uygulama
- ~~Eğitim sekmesi yok~~ (0.6.0; 0.7.0 canlı ilerleme; 0.8.0 GGUF indirme)
- ~~Bağlam taşması~~ (0.5.0), ~~sohbet kalıcı değil~~ (0.5.0), ~~ayar ekranı yok~~ (0.5.0)
- ~~Kod bloğu kopyalama yok~~ (0.8.0), ~~iki model slotu yok~~ (0.8.0),
  ~~indirme ilerlemesi yok~~ (0.8.0), ~~RAM ön kontrolü yok~~ (0.8.0 katman akışı otomatiği)
- 0.9.3 kurulum onayı bekliyor; başlat/durdur yok (Kaggle API'de iptal uç noktası yok)

### Ajan
- `<tool_call>` ayrıştırma, GBNF zorunlu JSON, plan→araç→gözlem, onay,
  MCP, skill, RAG, kalıcı bellek: hiçbiri yok

## Sıradaki

1. ~~Eğitim kiti + Kaggle notebook~~ (bitti)
1b. ~~Uygulama sağlamlaştırma: kalıcılık, bağlam kırpma, ayarlar~~ (0.5.0)
1c. ~~Korpus toplayıcı~~ (bitti; ilk korpus 16,3M token)
2. **İlk GGUF** — üretildi ve doğrulandı; sırada uygulamada yükleme + 0.9.3 ilk
   çıkarım ölçümü (yükleme ms, ilk bayt, tok/s, RSS/PSS) ve sohbet kalitesi gözlemi
3. **Hız/RAM karşılaştırması** — aynı modelde katman akışı açık vs kapalı: tok/s, RSS/PSS
4. **Aşama 2 korpus + SFT** — çok daha büyük permissive korpus, talimat/tool_call verisi
5. **v0.10.0 ajan** — tek adımlı GBNF zorunlu tool JSON + onay; çok adımlı döngü 650M'de güvenilir değil
6. **v1.0** — daha büyük model/korpus, MCP/skill/RAG/bellek

## Eğitim durumu (2026-12-05)

- Kaggle hesabı: `yasintakhirov`; erişim anahtarı `~/.kaggle/access_token` (depoya yazılmadı).
- Datasetler: `yasintakhirov/kavra-training-kit`, `yasintakhirov/kavra-corpus`.
- Notebook: `yasintakhirov/kavra-code-650m` (v3), **T4 x2**, 2026-12-05 15:36 UTC'de başladı,
  **2026-12-06 02:06 UTC'de oturum sınırında durdu** (`state: session_limit`).
- Korpus: **16.297.887** eğitim tokenı, 78.762 doğrulama, 11.592 doküman (16K BPE).
- Model: 629,2M parametre; **68.403.200 token (~4,2 epoch)**, ~**1.815 token/s**.
  Son train loss ~3,3; val loss **6,95 → 3,31** (16 değerlendirme, kesintisiz düşüş).
  **Overfitting işareti yok**; val loss hâlâ düşüyordu.
- İlk koşu **seq_len 2048** ile eğitildi (Aşama 2'de 4096). Uygulamanın varsayılan bağlamı bu yüzden
  2048; ayarlardan 4096'ya çıkarılabilir (model GGUF'u daha yüksek bağlam bildirse bile).
- Not: Kaggle'daki eski `train.py` `total_steps`'i optimizer adımı sanıyordu (763); gerçekte
  mikro-adım 8350. LR 763. adımdan sonra tabanda (3e-5) sabitlendi. Düzeltme bu depoda;
  sonraki koşu için `kavra-training-kit` dataset'inin güncellenmesi gerekir.
- Çıktı: `runs/stage1/ckpt_last.pt` ve `metrics.{json,csv}`. Oturum sınırı nedeniyle notebook'un
  export/quant hücresi çalışmadı; **GGUF henüz üretilmedi**. Sonraki adım: checkpoint'ten
  HF export + Q4_K_M dönüşümü (ya da notebook'u düzeltip yeniden çalıştırmak).
- Val loss geçmişi `metrics.csv` içinde; 0.9.2 kalite paneli bu dosyayı okuyup en iyi val ve
  overfitting uyarısını gösterebilir.
- Aşama 2 korpus betiği hazır: `training/collect_stage2.sh` (32 permissive depo, hedef MB ayarlı;
  henüz çalıştırılmadı, birkaç GB indirir).
- Doğrulama aracı: `tools/gguf_check.py` (başlık + tensör tablosu; arch/katman/vocab/quant denetimi,
  `--expect-arch llama --expect-layers 24 --expect-vocab 16384`). 03:10 UTC otomasyonu bunu kullanır.
- Düzeltmeler: `prepare_data.py` artık kod girintisini koruyor (yalnızca hash için sıkıştırıyor)
  ve belgeler arasına `</s>` ekliyor; notebook dataset yollarını `/kaggle/input` altında otomatik buluyor.

## Dürüst notlar

- Cihazda henüz `.gguf` yok; uygulama model yokken “bulunamadı” diyor.
- 16,3M tokenlık korpus 650M model için çok küçük (Chinchilla ~13B token ister); bu ilk çalıştırma
  boru hattını kanıtlar, kaliteli model değildir. Sonraki adım: çok daha büyük permissive korpus.
- GGUF başlık okuyucusu gerçek modelle test edilmedi (test modeli kullanılmıyor).
- Arka plandan uygulama başlatılamıyor; kurulum ve açılış telefonda elle yapılıyor.
