# Nöbetci

BYD SEAL (DiLink) aracı için **araç üstü nöbetçi** Android uygulaması ve telefonda **PWA** kontrol/uyarı paneli.

> Durum: erken sürüm (`0.9.3`). Bu aşamada araç uygulaması; kalıcı ön plan servisi, ntfy uyarıları, **TFLite kişi algılama + yakınlık tetiği**, çoklu kamera 360° taraması, **olay klibi (ön 15 sn + sonra 30 sn, 1 fps kare dizisi)**, 2x2 360° mozaik fotoğraf, SD kart yönetimi, **ekran kapanınca otomatik nöbet + yerel alarm (20 sn ses + titreşim + "Alarmı sustur")**, 15 dakikalık bekçi alarmı, BYD araç sinyali yoklaması, uygulama içi otomatik güncelleme ve **sunucusuz canlı PWA paneli** (GitHub Pages) içerir.

## Yol haritası

| Aşama | Kapsam |
|---|---|
| **0.1** | Kurulum/ayarlar ekranı, ntfy konusu, test bildirimi, ön plan servisi, pil muafiyeti, açılışta yeniden başlama, hareket algılama, fotoğraf kaydı, ntfy'ye fotoğraflı uyarı |
| **0.2** | Uygulama içi güncelleme (GitHub sürümünden otomatik kontrol, APK indirip kurulum ekranı açma), imzalı release APK |
| **0.3** | TFLite (EfficientDet-Lite0) kişi algılama, kutu boyutuna göre yakınlık eşiği (%4/%8/%15), kişi tetiği; kamera seçiciyle araçtaki diğer kamera kimliklerini deneme |
| **0.4** | Çoklu kamera 360° taraması (seçilen kameralar sırayla ~2 sn), olay klibi (ön 15 sn + sonra 30 sn, 1 fps JPEG kare dizisi + clip.json), 2x2 mozaik uyarı fotoğrafı, SD kart yönetimi (en yeni 100 klip / 300 JPEG tutulur, eskiler silinir), APK arm64-v8a ile küçültüldü |
| **0.5** | Otomatik nöbet: ekran kapanınca (araç kapanıp kilitlenince) bekleme süresi sonunda nöbet kendiliğinden başlar, ekran yanınca (araç açılınca) otomatik başlamış nöbet biter; hafif gözcü servisi (`AutoGuardService`), açılışta/alarmda geri gelme, 15 dakikalık `AlarmManager` bekçisi; yerel alarm (20 sn alarm sesi + titreşim, bildirimden "Alarmı sustur"); BYD araç sinyali yoklaması (erişim varsa sonraki sürümde kapı kilidi/kontak sinyalleri) |
| **0.6** | **Sunucusuz PWA paneli** (GitHub Pages, `pwa/`): telefon tarayıcısında/ana ekranda açılır, ntfy konusuna WebSocket ile abone olur, açıkken canlı uyarı + fotoğraf/360° mozaik gösterir, nöbet durumunu (başladı / 30 dk'lık kalp atışı / bitti) gösterir. Uygulama nöbet başlarken, bitince ve 30 dakikada bir ntfy'ye kısa durum mesajı yollar. |
| **0.6.1** | **Panele tek dokunuş:** Uyarı Kanalı'ndaki "Canlı paneli aç (PWA)" butonu tarayıcıyı konu gömülü bağlantıyla açar. ntfy'ye giden tüm mesajlarda (uyarı, durum, test) `Click` alanı panel bağlantısıdır; telefonda bildirime dokununca panel açılır ve konu otomatik bağlanır; panel konuyu hatırlar. |
| **0.6.2** | **Güncelleme düzeltmesi:** Önbellekte kalan eski APK artık asla kurulmaz. İndirilen dosyanın sürüm kodu (build) GitHub'daki en son sürümle karşılaştırılır; yalnızca tam o build'e ait APK yeniden kullanılır, aksi hâlde en son sürüm baştan indirilir ve indirilen dosyanın build'i doğrulanır. |
| **0.6.3** | **Ekran kapalıyken otomatik nöbet çökme düzeltmesi (Android 12+)**: Otomatik Nöbet açılırken nöbet servisi uygulama ön plandayken kamera ön plan türüyle *bekleme modunda* başlatılır; ekran kapanınca yalnızca "başla" komutu gider, arka plandan yeni kamera türlü servis başlatılmaz (Android 12+ bunu reddeder ve uygulama çökerdi). Servis uygun türü alamazsa dataSync ile devam eder, çökmez ve olaylara nedenini yazar. Yakalanmamış çökmeler "Son Olaylar"a `ÇÖKME: ...` satırı olarak eklenir. Telefonlarda ekran kapalıyken kamera erişimi sistem tarafından kısıtlanabilir; asıl hedef araç ünitesidir. |
| **0.6.4** | **Kamera tanılama:** Araç ünitesi "Kamera bulunamadı" derse Kamera butonu artık nedenini raporlar: sistem kamera özelliği, kamera izni, CameraX sayısı, Camera2 (CameraManager) kimlik listesi ve yön/seviye, eski (legacy) API sayısı, her kamerayı Camera2 ile açma denemesi (açıldı / hata kodu / istisna / zaman aşımı). Rapor kopyalanabilir ve "Son Olaylar"a yazılır. Nöbet servisi de kamera yoksa bildirimde ve olaylarda bunu açıkça söyler. |
| 0.7.0 | **BYD AVM çevre kameraları:** DiLink'te dört çevre kamerası Camera2/CameraX'e görünmez; BYD'nin sistem kütüphanesi `/system/framework/bmmcamera.jar` → `android.hardware.AVMCamera` reflection ile yüklenir. Kanal 1 arka, 2 sol, 3 sağ, 4 ön, 5 pano (360°). Kare `SurfaceTexture` + EGL shader + `glReadPixels` ile 640x480 JPEG olarak okunur (`AvmEglReader`). **Kamera** butonu CameraX listesine ek olarak AVM kanallarını listeler; seçilenler nöbette sırayla taranır (kişi algılama, hareket, klip, mozaik aynı). CameraX hiç kamera görmezse BYD AVM kanalları otomatik denenir. **Kamera bulunamadı** durumunda tanılama artık AVM raporunu da içerir: jar yolu, sınıf yükleme, etiket→kimlik tablosu, her kanaldan kare alma denemesi (bayt/ms/slot veya hata); deneme kareleri `avm_id<N>_*.jpg` olarak kaydedilir. |
| **1.0** | VPS + tam PWA: uzaktan klip izleme, canlı yayın, Web Push |

### PWA paneli (sunucusuz)

Adres: **https://onur2x.github.io/nobetci2/**

1. Telefonda ntfy uygulamasında konuya abone ol (aşağıdaki kurulum adımları). Nöbetten gelen herhangi bir bildirime dokunduğunda telefon tarayıcısı konu gömülü bağlantıyı (`#t=<konu>`) açar, panel kendiliğinden bağlanır ve konuyu hatırlar; sonraki açılışlarda adres çubuğundan düz `https://onur2x.github.io/nobetci2/` açman yeterlidir.
2. Araçtaki uygulamada **Uyarı Kanalı → Canlı paneli aç (PWA)** da tarayıcıyı aynı bağlantıyla açar (bağlantı panoya da kopyalanır). Konuyu elle yazman gerekmez.
3. Tarayıcı menüsü → **Ana ekrana ekle** ile uygulama gibi kur.
4. Panel açıkken uyarılar canlı düşer (ses + titreşim + fotoğraf; görsele dokununca tam boy açılır). Nöbet durumu: "Nöbet aktif" (son sinyal zamanı), "Nöbet bitti" ya da 75 dk sinyal gelmezse "Durum belirsiz".
5. Panel kapalıyken bildirim gelmez; arka plan bildirimi için ntfy uygulamasında aynı konuya abone ol. ntfy görselleri yaklaşık 3 saat saklar; kalıcı kayıt araçtaki SD karttadır.

> Not: Otomatik nöbet şimdilik **ekran aç/kapa** sinyaliyle çalışır; BYD araç verileri (kapı kilidi, kontak, vites) imza/yetkili izin gerektirdiğinden üçüncü taraf uygulamalara genelde kapalıdır. Uygulamadaki **Araç sinyali yokla** cihazda `android.hardware.bydauto.*` sınıflarının/izinlerinin açık olup olmadığını raporlar; açıksa gerçek araç sinyalleri sonraki sürümde bağlanır. Ekranın araç çalışırken kapatılması (ör. ekranı kapat düğmesi) otomatik nöbeti yanlışlıkla başlatabilir; bu yüzden bekleme süresi (varsayılan 45 sn) vardır ve varsayılan olarak otomatik nöbet kapalıdır.

| 0.7.1 | **Pil optimizasyonu düzeltmesi:** IVI (araç ünitesi) pil optimizasyonu ayarını desteklemiyorsa buton artık yanıltmıyor; bilgi penceresi nöbetin kalıcı ön plan servisi + 15 dk bekçiyle bu ayar olmadan da çalıştığını anlatır, "Yine de dene" ve "Uygulama ayarları" seçenekleri sunar. **PWA canlılık testi:** panelde **Canlılık testi** butonu konuya bir test mesajı gönderir ve aynı mesajın canlı WebSocket akışından geri gelmesini bekler (10 sn); gelirse "Canlı — N ms içinde döndü" yazar, gelmezse uyarır. Durum kartı artık "bağlantı canlı mı" ile "araçtan son sinyal"i ayrı ayrı söyler (kalp atışı ~30 dk'da bir). |

| **0.7.2 (bu sürüm)** | **Gerçek canlılık testi (telefon → araç → panel):** ntfy.sh tarayıcıdan yayın yapılmasına izin vermediği için (Origin/Referer/Sec-Fetch engeli) test isteği ücretsiz genel MQTT aktarıcısı `broker.emqx.io` üzerinden gider: PWA `wss://…:8084/mqtt` ile `nobetci/cmd/<konu>` konusuna `ping:<nonce>` yayınlar; araçtaki uygulama (`PanelLink.kt`, Paho MQTT, nöbet servisi yaşadıkça bağlı) bunu alır ve ntfy kanalına `Nobetci: Panel testi` + nonce yazar; PWA aynı nonce'lu yanıtı canlı WebSocket akışından alınca "Canlı — tur N ms" gösterir. 15 sn içinde yanıt yoksa "Araçtan yanıt gelmedi (nöbet açık mı, araç internete bağlı mı?)" der. Panel test için yalnızca abonelik yapar, ntfy'ye yayın yapmaz. |

| **0.8.0 (bu sürüm)** | **Yoldaş Araç 0.15.50'nin çalışan BYD kamera yöntemi:** `bmmcamera.jar` yükleme sırası kanıtlanmış biçimde `PathClassLoader("/system/framework/bmmcamera.jar", "/system/lib64")` → uygulama sınıf yolu → `system_ext/vendor/framework` geniş lib yolu. Kamera kimliği artık kanal numarası değil, `BmmCameraInfo.getCameraId("pano_h")` ile alınır (statik çağrı; `rvs`/`rear`/`front` yedek). `pano_h` kanal 1..4 `addTexture(SurfaceTexture, kanal)`, kanal 5 ise `setPreviewSize(5120,960)` + `addPreviewSurface(Surface,0)` ("electro" yolu) ile açılır; 5120x960 şerit 4 dilime bölünüp 2x2 mozaik (640x480) okunur. `rvs` 768x480, diğerleri 1280x960 `addPreviewSurface(Surface,0)` ile açılır. Köprüye `setCameraFps`, `rmPreviewSurface`, `setEventCallback` (Proxy; ölüm olayları 8/1002/1008) eklendi; kapatma sırası `setEventCallback(null)` → `stopPreview` → `close`. Tanılama raporu pano_h/rvs/rear/front kimliklerini ve izlenen yolu (`addTexture`/`addPreviewSurface`/şerit) gösterir. Ayrıca SurfaceTexture kare dinleyicisi GL iş parçacığı beklemesindeyken ana looper'a verilerek kare gelmeme hatası giderildi. |

| **0.9.0** | **Araç kapalıyken canlılık + konum + kopuk ağ kuyruğu:** Uyarı ve "Nöbet aktif" mesajlarına araç konumu eklenir (`Konum: 41.00820, 28.97840 - https://maps.google.com/?q=...`; konum izni + cihazda konum servisi gerekir; ayarlardaki "Uyarı ve canlılık mesajına konum ekle" anahtarıyla kapatılabilir). **Canlılık aralığı** seçilebilir (5/10/15/30 dk; varsayılan 15 dk) ve her turda "Nöbet aktif" mesajı konumla gider; panelde "Araçtan son sinyal X dk önce" buna göre güncellenir, mesajdaki harita bağlantısı tıklanabilir. **Bekçi alarmı** tek atımlık `setExactAndAllowWhileIdle` (izin yoksa `setAndAllowWhileIdle`) ile uyku (Doze) sırasında da çalışacak biçimde planlanır ve her turda kendini yeniler. **ntfy erişilemezse** (araç LTE kapsama dışı vb.) metin ve fotoğraflı uyarılar 3 denemeden sonra `Outbox` kuyruğuna alınır; bekçi turunda/sonraki başarılı gönderimde sırayla iletilir (24 saat / 40 kayıt sınırı). ntfy gönderimleri geçici hatalarda 3 kez denenir. |

| **0.9.1** | **Panel canlılık testi köprüsü düzeltmesi (`PanelLink`):** 0.9.0'daki köprü, ilk bağlantı başarısız olunca (araç yeni açıldı, LTE henüz gelmedi, DNS/geçici ağ hatası) bir daha denenmiyordu; Paho'nun otomatik yeniden bağlanması yalnızca daha önce kurulmuş bağlantı kopunca çalışır. Artık kendi döngüsü ilk bağlantı hatasını ve kopmaları 4→60 sn artan beklemeyle yeniden dener; önce PWA ile aynı WSS yolu (`wss://broker.emqx.io:8084/mqtt`), olmazsa TCP (`tcp://broker.emqx.io:1883`) denenir ve abonelik tamamlanmadan "bağlı" sayılmaz. Durum değişiklikleri (`Panel köprüsü bağlandı/kurulamadı/koptu`) ve test yanıtı gönderilemezse nedeni "Son Olaylar"a yazılır; ana ekran durum satırında `Panel köprüsü: bağlı (WSS)` / `bağlanıyor` / `kapalı` görünür. Yeni konu üretilince köprü yeni konuya bağlanır. PWA test yanıtı gelmediğinde daha açıklayıcı yönlendirme gösterir (önbellek v7). |

| **0.9.2** | **Araç kapanınca bağlantıyı ayakta tutma (Electro'daki yöntemin ücretsiz karşılığı):** Nöbet sürerken `PARTIAL_WAKE_LOCK`'a ek olarak `WifiLock` (`WIFI_MODE_FULL_HIGH_PERF`, izinler `ACCESS_WIFI_STATE` + `CHANGE_WIFI_STATE`) alınır; Wi-Fi bağlıysa radyo uykuya geçmez, LTE'de etkisizdir. `PanelLink` artık `ConnectivityManager.registerDefaultNetworkCallback` ile varsayılan ağı izler: araç LTE'si kapsama dışına çıkıp geri geldiğinde (veya Wi-Fi'ye geçildiğinde) 4→60 sn'lik artan beklemeyi beklemeden ilk yoldan (WSS) hemen yeniden bağlanır; bekçi turu (5–15 dk) da köprüyü uyandırır (`PanelLink.nudge`). Servis kapanınca ağ geri çağrısı ve kilitler bırakılır. |

| **0.9.3 (bu sürüm)** | **Araç kapanınca ne olduğunu kanıtlayan tanılama + BYD otomatik başlatma:** "Son Olaylar" 8 yerine son 40 satırı tutar. Nöbet sırasında ağ izlenir (`NetWatch`): `İnternet var (LTE)`, `İnternet yok (LTE)`, `İnternet geldi (Wi-Fi)`, `Ağ koptu (LTE)` satırları yalnızca değişimde yazılır. Servis her dakika "son hayatta" anını kaydeder; süreç öldürülüp bekçi alarmıyla dönerse `Nöbet servisi arada kapalıydı (~X dk); yeniden başladı` yazar. Canlılık ("Nöbet aktif") zamanı duvar saatine göre ölçülür; gecikmişse bekçi turunda hemen gönderilir ve başarılı gönderim `Canlılık gönderildi (ağ: LTE, köprü: bağlı (WSS))` olarak kayda geçer; gönderilemezse kuyruk + hata nedeni yazılır. Otomatik nöbette ekran kapanma sinyali ve süresi de kaydedilir. **İzinler ve Kalıcılık**'a "BYD otomatik başlatma" satırı eklendi: cihazda varsa `com.byd.appstartmanagement` ekranını açar (Electro'nun kullandığı liste), yoksa uygulama ayarlarına gider. |

> Not (BYD AVM): DiLink'te çevre kameraları Camera2'ye kapalıdır; BYD'nin `bmmcamera.jar` kütüphanesi kullanılır. Bu kütüphaneye normal uygulama kimliğiyle erişim SELinux tarafından engellenebilir (bmmcameraserver binder). Bu yüzden 0.7.0'da önce tanılama vardır: Kamera butonuna basıp çıkan AVM raporuna bakılır. Rapor "open/addTexture/startPreview/kare" adımlarında hata verirse uygulama içi yol bu cihazda kapalıdır; o durumda yetkili (shell/ADB) bir yardımcı servis gerekir.

> Not: 0.4'te 360° tarama, kameraların sırayla gezilmesiyle yapılır (aynı anda dört kamera akışı Android'de cihaz/çip desteğine bağlıdır ve DiLink'te garanti değildir). Klip, oynatıcı gerektirmeyen 1 fps kare dizisidir (`Nobetci/clips/clip_<tarih>/f_0000_camX.jpg ...` + `clip.json`); ileride MP4 kodlayıcı eklenebilir.

## Kurulum

İlk kurulum: [son sürüm APK'yı indir](https://github.com/Onur2x/nobetci2/releases/latest/download/nobetci.apk) (Releases: https://github.com/Onur2x/nobetci2/releases).

**Uygulama içi güncelleme:** Bir kez kurduktan sonra APK indirmene gerek yok. Nöbetci açılışta GitHub'daki en son sürümü kendisi kontrol eder; **Güncelleme** kartında "Yeni sürüm mevcut" yazarsa **İndir ve kur**'a dokun. İlk seferde Android "Bilinmeyen kaynaklardan uygulama yüklemeye izin ver" derse izni aç ve uygulamaya geri dön. APK uygulama içinde indirilir ve kurulum ekranı açılır; mevcut uygulamanın üzerine güncellenir. İndirilen APK'nın build'i en son sürümle eşleşmezse (yarım kalmış ya da eski bir indirme) dosya yok sayılır ve en son sürüm yeniden indirilir. Sürüm indirilmişse buton "Kur (build N)" yazar ve doğrudan kurulum ekranını açar.

> Not: İlk APK'lar farklı bir anahtarla imzalanmıştı (v0.1.0 debug). Bu yüzden ilk imzalı sürümü kurmadan önce eski Nöbetci'yi bir kez kaldırman gerekebilir; sonraki tüm güncellemeler aynı anahtarla imzalandığından doğrudan üzerine kurulur.

Her push'ta GitHub Actions imzalı release APK üretir, `nobetci.apk` adıyla sürüme ekler:

- Sürüm etiketi: `v<versionName>-b<build>` (build = uygulamanın versionCode'u = GitHub çalışma numarası)
- İmza anahtarı: `keystore/nobetci-release.jks` (ayrıntılar `app/build.gradle.kts` içinde)

## Kullanım

1. Uygulamayı aç. **Uyarı Kanalı** kartındaki konu adını kopyala.
2. Telefona [ntfy](https://ntfy.sh) uygulamasını kur, **+** ile abone ekle ve kopyaladığın konu adını yaz. (ntfy uygulaması yoksa tarayıcıdan `https://ntfy.sh/<konu>` adresini de açabilirsin.)
3. Uygulamada **Test bildirimi gönder** ile akışı dene.
4. **İzinler ve Kalıcılık**: bildirim izni, kamera izni, pil optimizasyonu muafiyeti ve istersen SD kart klasörünü seç.
5. **Algılama**: "Kamera ile hareket algıla" ve "Kişi algıla ve yaklaşınca tetikle" açık olsun. **Kamera** butonundan hangi kameraların taranacağını seç (aynı anda dört yön için hepsini seç → sırayla döner). **Olay klibi** açık olsun.
6. İstersen **Otomatik Nöbet** kartında "Araç kapanınca otomatik nöbete gir" anahtarını aç ve gecikmeyi seç (15/45/90/180 sn). Açıkken uygulama ekranı kapanınca nöbeti kendisi başlatır (bildirim: "Nöbetci otomatik nöbet"), ekran yanınca durdurur. **Araç sinyali yokla** ile cihazında BYD araç verisine erişim olup olmadığına bak.
7. **Algılama** kartında istersen "Yerel alarm çal" anahtarını aç: tetikte 20 sn alarm sesi + titreşim çalar; uyarı bildirimindeki **Alarmı sustur** ile susar.
8. **Nöbeti Başlat**'a bas (otomatik nöbet açıksa buna gerek yok). Servis ön plan bildirimiyle çalışır; ekran kapansa da sürer.
9. Tetikte: tam kare fotoğraf + 2x2 mozaik `Nobetci/` klasörüne, klip `Nobetci/clips/clip_<tarih>/` altına yazılır; yerel uyarı bildirimi çıkar ve ntfy'ye ekli uyarı gider (birden fazla kamera seçiliyse ek mozaiktir).
10. Eski kayıtlar otomatik silinir: en yeni 100 klip ve 300 JPEG tutulur.

## Notlar ve sınırlar

- Sunucu gerekmez; uyarılar ücretsiz `ntfy.sh` üzerinden gider. Konu adı gizli anahtar gibidir, paylaşılmamalıdır.
- PWA paneli sunucusuzdur: yalnızca açıkken canlı çalışır. Kapalıyken Web Push, uzaktan klip izleme ve canlı yayın ücretsiz VPS aşamasına (1.0) bırakılmıştır.
- Nöbet durumu ntfy mesajlarına dayanır: "Nöbet başladı", 30 dakikada bir "Nöbet aktif" kalp atışı (günlük ~48 küçük mesaj), "Nöbet bitti". Telefon paneli bu mesajlardan durumu çıkarır.
- PWA GitHub Actions ile yayınlanır (`.github/workflows/pages.yml`, `pwa/` klasörü); Pages kaynağı ilk çalıştırmada otomatik ayarlanır (`configure-pages` enablement).
- Hareket algılama deneyseldir (parlaklık değişimi). Kişi algılama modeli EfficientDet-Lite0'dır; yakınlık eşiği sahada kalibre edilmelidir.
- Klip 1 fps kare dizisidir, MP4 değildir; kare başına yaklaşık 15-40 KB tutar (klip başına ~1-2 MB).
- Yoldaş Araç uygulaması yazarının manifestindeki yasak nedeniyle incelenmemiştir; Electro - Car yalnızca yaklaşım/izin ve kalıcılık modeli için referans alınmıştır.
- Electro'nun arka plan çalışmasının gövdesi korumalı `libelectropkg.so` içindedir; görünen iskelet ön plan servisi + WakeLock/WifiLock + AlarmManager + `RestarterJobService`/erişilebilirlik ile yeniden başlatma, Paho MQTT + Socket.IO/WebRTC istemcisi ve kendi sunucusudur (`electro.app.br`). Nöbetçi bunlardan yalnızca WakeLock/WifiLock, ağ izleme ve bekçi alarmı yöntemlerini ücretsiz altyapıyla (broker.emqx.io + ntfy.sh) uygular; `WRITE_SECURE_SETTINGS`, erişilebilirlik servisi, `MANAGE_EXTERNAL_STORAGE` gibi ayrıcalıklı izinleri kullanmaz.

## Derleme

APK GitHub Actions ile üretilir (`.github/workflows/android.yml`). Yerel derleme için JDK 17 ve Android SDK (platform 34) gerekir:

```bash
gradle assembleDebug
```
