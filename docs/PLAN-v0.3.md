# Kavra v0.3.0 — Otomatik Model Keşfi (motor aynen kalır)

Tarih: 2026-12-04
Durum: uygulandı (2026-12-04), 0.3.0 derlendi ve cihaza kuruldu

## Amaç

v0.2'deki gerçek llama.cpp motoru **değişmeden** kalacak. Üstüne, GGUF dosyalarını
elle seçtirmeden bulan katman eklenecek.

## Kararlar

- İzin modeli: **SAF klasör izni** (`ACTION_OPEN_DOCUMENT_TREE`, kalıcı `takePersistableUriPermission`).
  "Tüm dosyalara erişim" (MANAGE_EXTERNAL_STORAGE) kullanılmayacak.
- Depolama: bulunan model **uygulama alanına kopyalanır** (`files/models/<ad>.gguf`).
  Sıfır-kopya (`/proc/self/fd/...`) bu sürümde yok; ileride deneysel seçenek.
- Varsayılan klasör önerisi: `Download/Kavra`. Kullanıcı isterse başka klasör seçebilir.
- Ek olarak uygulamanın kendi dış klasörü (`Android/data/com.kavra.app/files/models`)
  izinsiz taranır.
- Ağ gerekmez; tamamı çevrimdışı.

## Davranış

1. İlk açılış, model yok: "Model klasörü seç" ekranı.
2. Her açılışta klasör arka planda taranır.
3. 1 model varsa sessizce yüklenir; sohbet hazır.
4. 2+ model varsa rozet "Modeller (N)" olur; dokununca liste.
5. Liste satırı: ad, boyut, nicemleme, bağlam; bozuk dosya "geçersiz" işaretli.
6. Seçim kopyalanır, motor yükler, son seçim hatırlanır.
7. İzin kaybolursa: "Klasör erişimi kayboldu, yeniden seç" + seçici.
8. Klasör boş: dürüst mesaj; sahte liste yok.
9. Menüde ayrıca "Dosya seç" (eski yol) ve "Yeniden tara" kalır.

## Tarama kuralları

- Sadece `.gguf` uzantısı.
- İlk 4 bayt `GGUF`; sihir tutmazsa listeye alınmaz (veya "geçersiz").
- 20 MB altı dosyalar atlanır.
- Sadece GGUF başlığı okunur (tüm dosya değil).
- Önbellek anahtarı: boyut + son değişim zamanı; değişmediyse başlık yeniden okunmaz.

## Değişecek dosyalar

| Dosya | İş |
|---|---|
| `app/src/com/kavra/app/MainActivity.kt` | Klasör seçici, tarama, liste diyaloğu, otomatik yükleme |
| `app/src/com/kavra/app/ModelStore.kt` (yeni) | Tarama, GGUF başlık ayrıştırma, kopyalama, önbellek |
| `app/src/com/kavra/app/Llama.kt` | Değişmez |
| `app/AndroidManifest.xml` | Değişmez (SAF ek izin istemez) |
| `build/build.sh` | Kotlin kaynaklarını `src/**/*.kt` olarak topla; sürüm 0.3.0 |

## Doğrulama

- Klasör seçilmeden eski "Model yok" davranışı korunur.
- 0 model → açık mesaj.
- 1 model → otomatik yükleme + sohbet.
- 2+ model → liste, seçim, son seçimin hatırlanması.
- Bozuk dosya → listede geçersiz, yüklenmez.
- Uçak modu → her şey çalışır.

## Sıra

1. `ModelStore.kt`
2. `MainActivity` bağlama + liste UI
3. Derle/imzala → `kavra-0.3.0.apk`
4. Telefonda kur → klasör seç → model listesi → yükle → sohbet testi

## v0.4.0 (uygulandı)

Kullanıcı geri bildirimi: sistem klasör seçici istenmiyor ("Bu klasör kullanılamıyor"),
uygulama içi, örnekteki gibi bir model seçici isteniyor; dosya aç ile herhangi dosya
seçilebilmeli, .gguf'lar otomatik bulunmalı.

- MANAGE_EXTERNAL_STORAGE (tüm dosyalara erişim) ile /sdcard taraması; klasör seçici zorunlu değil.
- Uygulama içi ModelSheet: başlık, model sayısı, ↻ yenile, ✕ kapat, model satırları
  (ad, meta, kaynak yol), seçili işareti, "Dosya aç…" birincil düğmesi,
  "Klasör ekle" / "Yeniden tara" ikincil eylemleri.
- Doğrudan yoldan yükleme: tüm dosya erişimi varsa kopyalama yok.
- SAF klasör yalnızca "Klasör ekle" ile, isteğe bağlı.
- Dosya aç: ACTION_OPEN_DOCUMENT (*/*), kopyalar, GGUF başlığını doğrular, geçersizse siler.
- Yazı tipi/renk: koyu kart, yuvarlak köşeler, seçili satırda yeşil çerçeve.
