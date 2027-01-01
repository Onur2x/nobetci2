# Nöbetci

BYD SEAL (DiLink) aracı için **araç üstü nöbetçi** Android uygulaması ve telefonda **PWA** kontrol/uyarı paneli.

> Durum: erken sürüm (`0.3.0`). Bu aşamada araç uygulaması; kalıcı ön plan servisi, ntfy uyarıları, **TFLite kişi algılama + yakınlık tetiği**, kamera seçici, fotoğrafın seçili klasöre (SD kart) kaydedilmesi ve uygulama içi otomatik güncelleme içerir.

## Yol haritası

| Aşama | Kapsam |
|---|---|
| **0.1** | Kurulum/ayarlar ekranı, ntfy konusu, test bildirimi, ön plan servisi, pil muafiyeti, açılışta yeniden başlama, hareket algılama, fotoğraf kaydı, ntfy'ye fotoğraflı uyarı |
| **0.2** | Uygulama içi güncelleme (GitHub sürümünden otomatik kontrol, APK indirip kurulum ekranı açma), imzalı release APK |
| **0.3 (bu sürüm)** | TFLite (EfficientDet-Lite0) kişi algılama, kutu boyutuna göre yakınlık eşiği (%4/%8/%15), kişi tetiği; kamera seçiciyle araçtaki diğer kamera kimliklerini deneme |
| **0.4** | 360° (ön/arka/sağ/sol) eşzamanlı kamera analizi, video klip (ön tampon + sonrası), SD kart yönetimi |
| **0.5** | Araç kapalıyken otomatik nöbet (araç sinyalleri), yerel alarm |
| **1.0** | VPS + tam PWA: uzaktan klip izleme, canlı yayın, Web Push |
| **0.3** | BYD araç sinyalleriyle otomatik nöbet (araç kapanınca başla, açılınca bitir), yerel alarm |
| **0.4** | Telefon PWA: eşleştirme, olay listesi, klip izleme; ntfy ile uyarı |
| **Sonra** | Ücretsiz VPS: PWA push, uzaktan klip izleme, isteğe bağlı canlı yayın |

## Kurulum

İlk kurulum: [son sürüm APK'yı indir](https://github.com/Onur2x/nobetci2/releases/latest/download/nobetci.apk) (Releases: https://github.com/Onur2x/nobetci2/releases).

**Uygulama içi güncelleme:** Bir kez kurduktan sonra APK indirmene gerek yok. Nöbetci açılışta GitHub'daki en son sürümü kendisi kontrol eder; **Güncelleme** kartında "Yeni sürüm mevcut" yazarsa **İndir ve kur**'a dokun. İlk seferde Android "Bilinmeyen kaynaklardan uygulama yüklemeye izin ver" derse izni aç ve uygulamaya geri dön. APK uygulama içinde indirilir ve kurulum ekranı açılır; mevcut uygulamanın üzerine güncellenir.

> Not: İlk APK'lar farklı bir anahtarla imzalanmıştı (v0.1.0 debug). Bu yüzden ilk imzalı sürümü kurmadan önce eski Nöbetci'yi bir kez kaldırman gerekebilir; sonraki tüm güncellemeler aynı anahtarla imzalandığından doğrudan üzerine kurulur.

Her push'ta GitHub Actions imzalı release APK üretir, `nobetci.apk` adıyla sürüme ekler:

- Sürüm etiketi: `v<versionName>-b<build>` (build = uygulamanın versionCode'u = GitHub çalışma numarası)
- İmza anahtarı: `keystore/nobetci-release.jks` (ayrıntılar `app/build.gradle.kts` içinde)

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
