# Kavra Sorun Giderme (Troubleshoot)

Uygulama içindeki **🩺 Sorun Giderme** ekranı cihazı, modeli, ağı ve eğitimi
denetler. Her bulgu sabit bir hata kodu taşır; rapor otomatik olarak
`/sdcard/Download/Kavra/` altına yazılır:

- `troubleshoot-latest.txt` — insan tarafından okunur metin
- `troubleshoot-latest.json` — makine tarafından okunur rapor
- son 5 çalıştırmanın zaman damgalı kopyaları

Rapor paylaşılmadan önce Kaggle anahtarı (`KGAT_…`), 32 karakterlik eski API
anahtarları, `Authorization` başlıkları, e-posta adresleri ve **genel** IP
adresleri gizlenir (redacted). Özel ağ IP'leri (10.x, 192.168.x, 127.x)
olduğu gibi kalır.

Akış: **🩺 → kontroller → rapor dosyası**. Sorun varsa dosyadaki kodu ara,
kaynağı bul, düzelt. "Sorun yok" ise yapılacak bir şey yok.

## Derin motor testi (deep engine test)

Ekranın altındaki **Motoru test et** düğmesi modeli gerçekten yükler ve 8 token
üretir; yükleme süresi, ilk bayt gecikmesi, tok/s ve RSS/PSS ölçülür. Model
zaten yüklüyse aynı motor kullanılır. Bu bir hız/RAM ölçümüdür, taklit değildir.

## Hata kodları (error codes)

| Kod | Anlamı | Tipik düzeltme |
| --- | --- | --- |
| `APP-ABI-001` | arm64 yok veya `libkavra.so` yüklenemiyor | APK'yı arm64 cihaza yeniden kur; `.so` derlemesini kontrol et |
| `APP-MEM-001` | Bellek yetmiyor / katman akışı kapalı | Katman akışını `auto` veya `on` yap; RAM boşalt |
| `APP-BATT-001` | Pil optimizasyonu açık | Kavra için "Kısıtlanmamış" seç |
| `APP-PERM-001` | Klasör izni kayboldu | Model düğmesinden klasörü yeniden seç |
| `APP-STORE-001` | Depolama az / dolu | Yer aç; yarım indirmeleri sil |
| `APP-CRASH-001` | Son çökme kaydı var | `last_crash.txt` yığın izini incele |
| `APP-BUILD-001` | Hata ayıklama derlemesi | Release APK kullan |
| `APP-DEVICE-001` | Uygulama verisi başka cihazdan taşınmış | Uygulama verisini temizleyip yeniden bağla; Kaggle paneli kilitli |
| `MODEL-GGUF-001` | GGUF yok veya başlığı bozuk | Dosyayı yeniden indir; `tools/gguf_check.py` ile doğrula |
| `MODEL-SPLIT-001` | Çok parçalı modelde eksik parça | Tüm `-0000N-of-0000M.gguf` dosyalarını aynı klasöre koy |
| `MODEL-SLOT-001` | Fast/Repus slotu olmayan dosyayı gösteriyor | Modeli yeniden seç, slotu ata |
| `MODEL-HASH-001` | GGUF SHA-256 değeri kayıtlı değerle eşleşmiyor | Dosyayı kaynağından yeniden indir; Kaggle indirmesi kilitli |
| `MODEL-CTX-001` | Ayar bağlamı modelden büyük | Bağlamı modelin değerine indir (eğitim: 2048) |
| `MODEL-MMAP-001` | Dosya mmap edilemiyor / yerel kopya değil | Modeli uygulama deposuna içe aktar |
| `ENGINE-INFO-001` | `llama_print_system_info` alınamadı | JNI/kütüphane bağlantısını kontrol et |
| `NET-HTTP-001` | kaggle.com / github.com erişilemiyor | Ağ/proxy kontrolü |
| `KGL-CRED-001` | Kaggle bilgisi yok veya anahtar biçimi bozuk | 🎓 panelinden yeniden kaydet |
| `KGL-STAT-001` | Notebook durumu okunamadı / hata verdi / GGUF yok | Kaggle logları; notebook quantize adımı |
| `TRN-CACHE-001` | Eğitim ilerlemesi eski | 🎓 panelini açıp canlı durumu yenile |

## Notlar

- Ağ yoksa ağ/Kaggle kontrolleri **atlandı** olarak işaretlenir; hata sayılmaz.
- `MODEL-GGUF-001` taraması tüm paylaşılan depolamayı gezebilir; ilk çalıştırma
  birkaç saniye sürebilir.
- Rapor JSON'u `checks[]` dizisinde `code`, `status`, `detail`, `data` alanlarını
  taşır; otomasyon veya hata ayıklama için doğrudan okunabilir.
