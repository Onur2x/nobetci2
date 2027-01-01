# Nöbetci

BYD SEAL (DiLink) aracı için **araç üstü nöbetçi** Android uygulaması ve telefonda **PWA** kontrol/uyarı paneli.

> Durum: erken sürüm (`0.1.0`). Bu aşamada araç uygulaması; kalıcı ön plan servisi, ntfy uyarıları, tek kamera ile hareket algılama ve fotoğrafın seçili klasöre (SD kart) kaydedilmesini içerir.

## Yol haritası

| Aşama | Kapsam |
|---|---|
| **0.1 (bu sürüm)** | Kurulum/ayarlar ekranı, ntfy konusu, test bildirimi, ön plan servisi, pil muafiyeti, açılışta yeniden başlama, hareket algılama, fotoğraf kaydı, ntfy'ye fotoğraflı uyarı |
| **0.2** | 360° (ön/arka/sağ/sol) kamera analizi, kişi/yakınlık tetiği, video klip (ön tampon + sonrası), SD kart yönetimi |
| **0.3** | BYD araç sinyalleriyle otomatik nöbet (araç kapanınca başla, açılınca bitir), yerel alarm |
| **0.4** | Telefon PWA: eşleştirme, olay listesi, klip izleme; ntfy ile uyarı |
| **Sonra** | Ücretsiz VPS: PWA push, uzaktan klip izleme, isteğe bağlı canlı yayın |

## Kurulum

En kolay yol: [son sürüm APK'yı indir](https://github.com/Onur2x/nobetci2/releases/latest/download/app-debug.apk).

Her push'ta GitHub Actions APK üretir ve bir sürüme ekler:

- **Releases** sayfası: https://github.com/Onur2x/nobetci2/releases
- **Actions** artefaktı: son "Android APK" çalışması → `nobetci-debug-apk`

İndirdiğin `app-debug.apk` dosyasını Android cihaza (araç ünitesi veya test telefonu) kur; bilinmeyen kaynaklardan kurulum izni gerekir.

## Kullanım

1. Uygulamayı aç. **Uyarı Kanalı** kartındaki konu adını kopyala.
2. Telefona [ntfy](https://ntfy.sh) uygulamasını kur, **+** ile abone ekle ve kopyaladığın konu adını yaz. (ntfy uygulaması yoksa tarayıcıdan `https://ntfy.sh/<konu>` adresini de açabilirsin.)
3. Uygulamada **Test bildirimi gönder** ile akışı dene.
4. **İzinler ve Kalıcılık**: bildirim izni, kamera izni, pil optimizasyonu muafiyeti ve istersen SD kart klasörünü seç.
5. **Algılama**: "Kamera ile hareket algıla" açık olsun.
6. **Nöbeti Başlat**'a bas. Servis ön plan bildirimiyle çalışır; ekran kapansa da sürer.
7. Hareket algılanınca kamera fotoğrafı seçili klasöre (yoksa uygulamanın resim klasörüne) kaydedilir, yerel uyarı bildirimi çıkar ve ntfy'ye fotoğraflı uyarı gider.

## Notlar ve sınırlar

- Sunucu gerekmez; uyarılar ücretsiz `ntfy.sh` üzerinden gider. Konu adı gizli anahtar gibidir, paylaşılmamalıdır.
- PWA'nın kapalıyken push alması, klip izleme ve canlı yayın ücretsiz VPS aşamasına bırakılmıştır.
- Bu sürümde hareket algılama deneyseldir (parlaklık değişimi); kişi/yakınlık algılama ve video kayıt sonraki sürümdedir.
- Yoldaş Araç uygulaması yazarının manifestindeki yasak nedeniyle incelenmemiştir; Electro - Car yalnızca yaklaşım/izin ve kalıcılık modeli için referans alınmıştır.

## Derleme

APK GitHub Actions ile üretilir (`.github/workflows/android.yml`). Yerel derleme için JDK 17 ve Android SDK (platform 34) gerekir:

```bash
gradle assembleDebug
```
