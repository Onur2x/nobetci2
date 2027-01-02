package com.nobetci.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Nöbetin kalıcı servisi: ön planda bildirimle yaşar, ekran kapansa da çalışır.
 *
 * - Seçilen kameralar (360° için birden fazla) sırayla taranır; her kameranın hareket
 *   sezgisi kendi ızgarasında tutulur.
 * - TFLite kişi tespiti + yakınlık eşiği ya da (kişi kapalıysa) hareket tetik üretir.
 * - Tetikte: tam kare JPEG, 360° mozaik (2x2) ve olay klibi (ön 15 sn + sonra 30 sn,
 *   1 fps kare dizisi) seçili SD kart klasörüne yazılır; eski klipler silinir.
 * - ntfy'ye mozaik/fotoğraf ekli uyarı gider, telefondaki yerel bildirim çıkar.
 */
@OptIn(ExperimentalCamera2Interop::class)
class GuardService : Service(), LifecycleOwner {

    companion object {
        private const val TAG = "GuardService"
        const val ACTION_START = "com.nobetci.app.action.START"
        const val ACTION_START_AUTO = "com.nobetci.app.action.START_AUTO"
        /** Otomatik nöbet açıkken servisi uygun (kamera) ön plan türüyle beklemede tutar; kamera açmaz. */
        const val ACTION_START_STANDBY = "com.nobetci.app.action.START_STANDBY"
        const val ACTION_STOP = "com.nobetci.app.action.STOP"
        const val ACTION_SILENCE = "com.nobetci.app.action.SILENCE"
        const val ACTION_WATCHDOG = "com.nobetci.app.action.WATCHDOG"
        const val ACTION_RELOAD_CAMERA = "com.nobetci.app.action.RELOAD_CAMERA"
        const val ACTION_EVENT = "com.nobetci.app.action.EVENT"
        const val NOTIF_ID = 1001
        const val ALERT_NOTIF_ID = 1002
        private const val WATCHDOG_REQUEST = 2003
        private const val WATCHDOG_MAX_INTERVAL_MS = 15 * 60 * 1000L
        private const val ALARM_SECONDS = 20
        private const val COOLDOWN_MS = 30_000L
        private const val CAMERA_DWELL_MS = 2_000L
        private const val PERSON_INTERVAL_MS = 1_500L
        private const val PERSON_MIN_GAP_MS = 400L
        private const val CLIP_FRAME_INTERVAL_MS = 1_000L
        private const val PRE_SECONDS = 15
        private const val POST_SECONDS = 30
        private const val CLIP_JPEG_QUALITY = 55
        private const val ALERT_JPEG_QUALITY = 78

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private class Frame(val ts: Long, val camId: String, val jpeg: ByteArray)

    private lateinit var lifecycleRegistry: LifecycleRegistry
    override val lifecycle: Lifecycle get() = lifecycleRegistry

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private val clipExecutor = Executors.newSingleThreadExecutor()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val motionDetectors = HashMap<String, MotionDetector>()
    private var personDetector: PersonDetector? = null

    private var cameraProvider: ProcessCameraProvider? = null
    private var cameraBound = false
    private var transitioning = false
    /** Taranacak kamera kimlikleri (gerçek Camera2 kimlikleri; tek elemanlıysa döngü yok). */
    @Volatile
    private var scanOrder: List<String> = emptyList()
    /** Seçim: boş liste = otomatik (tek arka kamera). Doluysa sırayla gezen kimlikler. */
    private var rotationIds: List<String> = emptyList()
    private var rotationIndex = 0
    @Volatile
    private var currentCameraLabel = "0"
    private var boundAt = 0L
    private var lastTriggerAt = 0L
    private var lastPersonCheckAt = 0L
    private var lastClipFrameAt = 0L
    @Volatile
    private var startAnnounced = false
    /** Servis kamera ön plan türüyle başlatılabildi mi (arka planda kamera erişimi için gerekir). */
    @Volatile
    private var cameraTypeAllowed = false

    private val latestByCamera = ConcurrentHashMap<String, ByteArray>()

    /** Her dakika "son hayatta" anını yazar; süreç öldürülüp geri gelirse aradaki boşluk görünür. */
    private val aliveTicker = object : Runnable {
        override fun run() {
            try {
                Prefs.setLastAliveWall(this@GuardService, System.currentTimeMillis())
            } catch (_: Throwable) {
            }
            mainHandler.postDelayed(this, 60_000L)
        }
    }

    /**
     * Saatlik iç bakım (Electro'nun 1 saatlik Handler turu): süreç ayaktayken `AlarmManager`
     * turunu beklemeden panel köprüsünü/ağ izlemeyi tazeler, kuyruğu boşaltır, kamera
     * kopmuşsa yeniden bağlar. 12 saatte bir de kalıcılık katmanını yeniden kurar ve
     * olay günlüğüne tek satır "bakım" yazar.
     */
    private val maintenanceTicker = object : Runnable {
        override fun run() {
            try {
                if (!Prefs.guardEnabled(this@GuardService)) {
                    mainHandler.postDelayed(this, 60 * 60 * 1000L)
                    return
                }
                try {
                    NetWatch.start(this@GuardService)
                } catch (_: Throwable) {
                }
                try {
                    PanelLink.start(this@GuardService, Prefs.topic(this@GuardService))
                    PanelLink.nudge()
                } catch (_: Throwable) {
                }
                flushOutbox()
                if (!cameraBound && !transitioning && Prefs.motionEnabled(this@GuardService)) {
                    startCamera()
                }
                if (wakeLock?.isHeld != true) acquireWakeLock()
                KeepAlive.scheduleRestarter(this@GuardService)
                scheduleWatchdog()
                maintenanceHours++
                if (maintenanceHours >= 12) {
                    maintenanceHours = 0
                    Prefs.addEvent(this@GuardService, "12 saatlik bakım: nöbet sürüyor (kalıcılık yenilendi)")
                    broadcastEvent()
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Bakım turu hatası", t)
            }
            mainHandler.postDelayed(this, 60 * 60 * 1000L)
        }
    }
    private var maintenanceHours = 0

    // BYD AVM (bmmcamera.jar) yolu: CameraX kamerayı görmüyorsa ya da kullanıcı "avm:N" seçtiyse.
    @Volatile
    private var avmRunning = false
    private var avmThread: Thread? = null
    private val avmLastErrorAt = ConcurrentHashMap<Int, Long>()

    // Klip durumu yalnızca clipExecutor + clipLock altında değişir.
    private val clipLock = Any()
    private val ring = ArrayDeque<Frame>()
    private var clipSink: ClipSink? = null
    private var clipEndAt = 0L
    private var clipIndex = 0
    private var clipFrames = 0
    private var clipStartedEpochMs = 0L
    private var clipTrigger = ""
    private var clipTriggerCamera = ""

    override fun onCreate() {
        super.onCreate()
        App.createChannels(this)
        lifecycleRegistry = LifecycleRegistry(this)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)

        isRunning = true
        ensureForeground()
        // Tanılama: nöbet açıkken servis (süreç) arada ölmüş mü, ne kadar süre yokmuş?
        try {
            val now = System.currentTimeMillis()
            val prevAlive = Prefs.lastAliveWall(this)
            if (Prefs.guardEnabled(this) && prevAlive > 0 && now - prevAlive > 3 * 60_000L) {
                val gapMin = ((now - prevAlive) / 60_000L).coerceAtLeast(1)
                Prefs.addEvent(this, "Nöbet servisi arada kapalıydı (~$gapMin dk); yeniden başladı")
            }
            Prefs.setLastAliveWall(this, now)
        } catch (_: Throwable) {
        }
        mainHandler.removeCallbacks(aliveTicker)
        mainHandler.postDelayed(aliveTicker, 60_000L)
        mainHandler.removeCallbacks(maintenanceTicker)
        mainHandler.postDelayed(maintenanceTicker, 60 * 60 * 1000L)
        KeepAlive.scheduleRestarter(this)
        try {
            NetWatch.start(this)
        } catch (_: Throwable) {
        }
        try {
            PanelLink.start(this, Prefs.topic(this))
        } catch (_: Throwable) {
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                Prefs.setGuardEnabled(this, false)
                Prefs.setGuardSource(this, "")
                AlarmPlayer.stop()
                // Panelin "Nöbet bitti" görebilmesi için kısa durum mesajı gönder, sonra dur.
                val topic = Prefs.topic(this)
                scope.launch {
                    NtfyClient.sendText(
                        topic = topic,
                        title = "Nobetci: Nobet bitti",
                        message = "Nobet bitti; uyarilar durduruldu.",
                        priority = 2,
                        tags = listOf("shield")
                    )
                    withContext(Dispatchers.Main) {
                        // Otomatik nöbet açıksa servis kapanmaz, bekleme moduna geçer; değilse tamamen durur.
                        if (Prefs.autoGuard(this@GuardService)) enterStandby() else stopSelf()
                    }
                }
                return START_NOT_STICKY
            }
            ACTION_START_STANDBY -> {
                // Kamera ön plan türü yalnızca uygulama ön plandayken alınabilir (Android 12+).
                // Bu yüzden otomatik nöbet açılırken servis uygun türle beklemede başlatılır; ekran
                // kapanınca yalnızca ACTION_START_AUTO gelir, yeni ön plan başlatma gerekmez.
                if (!Prefs.autoGuard(this)) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (cameraTypeAllowed) updateNotification("Otomatik nöbet beklemede — ekran kapanınca başlar")
                else Prefs.addEvent(this, "Uyarı: kamera ön plan türü alınamadı; arka planda kamera kısıtlı olabilir")
                broadcastEvent()
                return START_STICKY
            }
            ACTION_SILENCE -> {
                AlarmPlayer.stop()
                updateNotification(activeNotificationText())
                return START_STICKY
            }
            ACTION_WATCHDOG -> {
                // AlarmManager'in tekil (exact/Doze dostu) alarmı; nöbet kapalıysa bekleme moduna dön ya da dur.
                if (!Prefs.guardEnabled(this)) {
                    if (Prefs.autoGuard(this)) {
                        enterStandby()
                        return START_STICKY
                    }
                    stopSelf()
                    return START_NOT_STICKY
                }
                // Bir sonraki bekçi turunu şimdiden planla (alarm tek atımlık).
                scheduleWatchdog()
                if (!cameraBound && !transitioning && Prefs.motionEnabled(this)) startCamera()
                // Canlılık: kullanıcının seçtiği aralıkta (varsayılan 15 dk) "Nöbet aktif" + konum.
                // Zaman duvar saatinden ölçülür: süreç öldürülüp bekçi alarmıyla döndüyse ya da
                // araç kapanıp bağlantı koptuysa gecikmiş canlılık ilk turda hemen gönderilir.
                val hbMs = Prefs.heartbeatMin(this) * 60_000L
                val wallNow = System.currentTimeMillis()
                val lastWall = Prefs.lastHeartbeatWall(this)
                if (lastWall == 0L || wallNow - lastWall >= hbMs) {
                    Prefs.setLastHeartbeatWall(this, wallNow)
                    sendStatus("Nobetci: Nobet aktif", "Nobet aktif; kamera ve algilama calisiyor.", heartbeat = true)
                }
                // Ağ kopukken kuyruğa alınan uyarıları gönder.
                flushOutbox()
                // Panel köprüsü döngüsü bir sebeple durmuşsa yeniden başlat (çalışıyorsa etkisiz).
                try {
                    PanelLink.start(this, Prefs.topic(this))
                    // Köprü artan beklemedeyse uyandır: bekçi turu (5-15 dk) bağlantıyı tazeler.
                    PanelLink.nudge()
                } catch (_: Throwable) {
                }
                return START_STICKY
            }
            ACTION_RELOAD_CAMERA -> {
                stopCamera()
                if (Prefs.motionEnabled(this)) startCamera() else updateNotification("Hareket algılama kapalı")
            }
            ACTION_START_AUTO -> {
                Prefs.setGuardEnabled(this, true)
                if (Prefs.guardSource(this).isBlank()) Prefs.setGuardSource(this, Prefs.SOURCE_AUTO)
                beginActive()
                announceStart(auto = true)
                if (Prefs.motionEnabled(this)) startCamera() else updateNotification("Nöbet aktif • hareket algılama kapalı")
            }
            else -> {
                // ACTION_START (elle) ya da START_STICKY sonrası intent'siz yeniden başlatma
                if (intent?.action == ACTION_START) {
                    Prefs.setGuardSource(this, Prefs.SOURCE_MANUAL)
                    announceStart(auto = false)
                }
                Prefs.setGuardEnabled(this, true)
                beginActive()
                if (Prefs.motionEnabled(this)) startCamera() else updateNotification("Nöbet aktif • hareket algılama kapalı")
            }
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Uygulama son uygulamalardan kaydırıldıysa kısa süre içinde servisi geri getirmeyi dene.
        if (Prefs.guardEnabled(this)) {
            try {
                val restart = Intent(this, GuardService::class.java).setAction(ACTION_START)
                val pending = PendingIntent.getService(
                    this, 2002, restart,
                    PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
                )
                val am = getSystemService(AlarmManager::class.java)
                am?.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 3000, pending)
            } catch (t: Throwable) {
                Log.w(TAG, "Yeniden başlatma planlanamadı", t)
            }
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        isRunning = false
        try {
            mainHandler.removeCallbacks(aliveTicker)
            mainHandler.removeCallbacks(maintenanceTicker)
        } catch (_: Throwable) {
        }
        try {
            // Servis öldürüldüyse/çöktüyse bayraklar açıkken hızlı alarm + kalıcı işle geri getir.
            KeepAlive.onServiceDestroyed(this, Prefs.guardEnabled(this), Prefs.autoGuard(this))
        } catch (_: Throwable) {
        }
        try {
            NetWatch.stop()
        } catch (_: Throwable) {
        }
        try {
            PanelLink.stop()
        } catch (_: Throwable) {
        }
        cancelWatchdog()
        AlarmPlayer.stop()
        stopCamera()
        clipExecutor.shutdown()
        scope.cancel()
        releaseWakeLock()
        try {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }

    // ----- Kalıcılık -----

    /** Nöbet gerçekten başlarken: uyanık kal + bekçi alarmı. */
    private fun beginActive() {
        if (wakeLock?.isHeld != true) acquireWakeLock()
        scheduleWatchdog()
        KeepAlive.scheduleRestarter(this)
        flushOutbox()
    }

    /** Ağ gelince bekleyen ntfy mesajlarını gönder (sonuç olay günlüğüne yazılır). */
    private fun flushOutbox() {
        if (Outbox.count(this) == 0) return
        scope.launch {
            val n = Outbox.flush(this@GuardService)
            if (n > 0) {
                Prefs.addEvent(this@GuardService, "Bekleyen $n ntfy mesajı gönderildi")
                broadcastEvent()
            }
        }
    }

    /** Otomatik nöbet açıkken servisi kapatmadan bekleme moduna alır (kamera, alarm, uyanıklık kapalı). */
    private fun enterStandby() {
        releaseWakeLock()
        cancelWatchdog()
        AlarmPlayer.stop()
        stopCamera()
        startAnnounced = false
        updateNotification("Otomatik nöbet beklemede — ekran kapanınca başlar")
        broadcastEvent()
    }

    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nobetci:guard").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "WakeLock alınamadı", t)
        }
        // Wi-Fi bağlıysa radyonun uykuya geçmesini engelle (Electro'nun WifiLock yöntemi);
        // LTE'de etkisizdir, WifiManager sessizce yok sayar. İzin yoksa/nasılsa çökmez.
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wm != null) {
                @Suppress("DEPRECATION")
                val mode = WifiManager.WIFI_MODE_FULL_HIGH_PERF
                wifiLock = wm.createWifiLock(mode, "nobetci:guard").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "WifiLock alınamadı", t)
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Throwable) {
        }
        wakeLock = null
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Throwable) {
        }
        wifiLock = null
    }

    /** Bekçi aralığı: canlılık aralığı 15 dakikadan kısaysa o sıklıkta, değilse 15 dakikada bir. */
    private fun watchdogIntervalMs(): Long {
        val hbMin = Prefs.heartbeatMin(this).coerceIn(5, 30)
        return minOf(hbMin, 15) * 60_000L
    }

    /**
     * Bekçi alarmı (tek atımlık): nöbet sürerken AlarmManager servise ses verir; servis
     * öldürülmüşse yeniden başlar, kamera kopmuşsa yeniden bağlanır, canlılık/konum gönderir,
     * kuyruğu boşaltır. Uyku (Doze) sırasında da çalışsın diye exact + allow-while-idle kullanılır;
     * exact izin yoksa allow-while-idle'a düşer. Her turda kendini yeniden planlar.
     */
    private fun scheduleWatchdog() {
        val am = getSystemService(AlarmManager::class.java) ?: return
        val pending = PendingIntent.getService(
            this, WATCHDOG_REQUEST,
            Intent(this, GuardService::class.java).setAction(ACTION_WATCHDOG),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val triggerAt = SystemClock.elapsedRealtime() + watchdogIntervalMs()
        try {
            val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
            if (canExact) {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pending)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pending)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Bekçi alarmı exact kurulamadı, allow-while-idle deneniyor", t)
            try {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pending)
            } catch (t2: Throwable) {
                Log.w(TAG, "Bekçi alarmı kurulamadı", t2)
            }
        }
    }

    private fun cancelWatchdog() {
        try {
            val am = getSystemService(AlarmManager::class.java) ?: return
            val pending = PendingIntent.getService(
                this, WATCHDOG_REQUEST,
                Intent(this, GuardService::class.java).setAction(ACTION_WATCHDOG),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            am.cancel(pending)
        } catch (_: Throwable) {
        }
    }

    // ----- Bildirimler -----

    private fun contentIntent(): PendingIntent {
        val launch = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this, 0, launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildGuardNotification(text: String): Notification {
        return NotificationCompat.Builder(this, App.CHANNEL_GUARD)
            .setSmallIcon(R.drawable.ic_stat_guard)
            .setContentTitle("Nöbetci nöbette")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(contentIntent())
            .build()
    }

    private fun foregroundType(): Int {
        val cameraOk = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        return if (cameraOk && Prefs.motionEnabled(this)) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        }
    }

    private fun ensureForeground() {
        val notification = buildGuardNotification("Nöbet hazırlanıyor…")
        val type = foregroundType()
        try {
            ServiceCompat.startForeground(this, NOTIF_ID, notification, type)
            cameraTypeAllowed = (type and ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA) != 0
        } catch (t: Throwable) {
            // Android 12+ arka plandan kamera türlü ön plan servisi başlatmayı reddeder.
            // Çökme olmasın diye yalnızca dataSync türüyle ön plana geç; kamera sonra denenir.
            Log.w(TAG, "Kamera türlü startForeground reddedildi, dataSync ile deneniyor", t)
            cameraTypeAllowed = false
            try {
                ServiceCompat.startForeground(this, NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } catch (t2: Throwable) {
                Log.e(TAG, "startForeground başarısız", t2)
                try {
                    ServiceCompat.startForeground(this, NOTIF_ID, notification, 0)
                } catch (t3: Throwable) {
                    Log.e(TAG, "startForeground türsüz de başarısız", t3)
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun updateNotification(text: String) {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.notify(NOTIF_ID, buildGuardNotification(text))
        } catch (_: Throwable) {
        }
    }

    private fun activeNotificationText(): String =
        if (rotationIds.size > 1) "Nöbet aktif • ${rotationIds.size} kamera 360° taranıyor" else "Nöbet aktif • algılama çalışıyor"

    @SuppressLint("MissingPermission")
    private fun showAlertNotification(title: String, text: String) {
        try {
            val notification = NotificationCompat.Builder(this, App.CHANNEL_ALERTS)
                .setSmallIcon(R.drawable.ic_stat_guard)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setAutoCancel(true)
                .setContentIntent(contentIntent())
                .addAction(
                    0,
                    "Alarmı sustur",
                    PendingIntent.getService(
                        this, 1002,
                        Intent(this, GuardService::class.java).setAction(ACTION_SILENCE),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                )
                .build()
            val nm = getSystemService(NotificationManager::class.java)
            nm?.notify(ALERT_NOTIF_ID, notification)
        } catch (_: Throwable) {
        }
    }

    // ----- Kamera / algılama -----

    private fun startCamera() {
        if (cameraBound || transitioning) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            Prefs.addEvent(this, "Kamera izni yok; hareket algılama başlatılamadı")
            broadcastEvent()
            updateNotification("Kamera izni yok")
            return
        }
        // Kullanıcı BYD AVM kanalı seçtiyse doğrudan AVM yoluna git.
        val avmWanted = BydAvm.selectedIds(Prefs.cameraIds(this))
        if (avmWanted.isNotEmpty()) {
            startAvm(avmWanted)
            return
        }
        transitioning = true
        if (!cameraTypeAllowed) {
            Prefs.addEvent(this, "Kamera arka planda deneniyor ama servis kamera ön plan türünde değil (Android kısıtı)")
            broadcastEvent()
        }
        updateNotification("Nöbet aktif • kamera hazırlanıyor…")

        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider

                val available = provider.availableCameraInfos.mapNotNull { info ->
                    try {
                        Camera2CameraInfo.from(info).cameraId
                    } catch (_: Throwable) {
                        null
                    }
                }
                if (available.isEmpty()) {
                    // Cihaz standard Android kamera arayüzüne hiç kamera bildirmiyor (ör. BYD DiLink baş üniteleri).
                    // BYD'nin kendi AVM kamera kütüphanesi varsa kanalları sırayla ondan okumayı dene.
                    transitioning = false
                    if (tryStartAvmDefault()) return@addListener
                    Prefs.addEvent(this, "Kamera bulunamadı: CameraX kamera görmüyor, BYD AVM kütüphanesi de yok (uygulamada Kamera butonuyla tanıla)")
                    broadcastEvent()
                    updateNotification("Kamera bulunamadı — cihaz kamerayı uygulamaya açmıyor")
                    return@addListener
                }
                val wanted = Prefs.cameraIds(this)
                val resolved = wanted.filter { available.contains(it) }
                rotationIds = if (resolved.isNotEmpty()) resolved else listOf("")
                if (resolved.isNotEmpty()) scanOrder = resolved
                rotationIndex = 0
                transitioning = false
                if (personDetector == null) {
                    personDetector = PersonDetector(this)
                }
                bindCurrent()
            } catch (t: Throwable) {
                transitioning = false
                Log.e(TAG, "Kamera başlatılamadı", t)
                Prefs.addEvent(this, "Kamera başlatılamadı: ${t.javaClass.simpleName}: ${t.message ?: ""}".trim().take(200))
                broadcastEvent()
                updateNotification("Kamera başlatılamadı")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    /** Sıradaki kamerayı bağlar (ana iş parçacığında çağrılmalı). */
    private fun bindCurrent() {
        val provider = cameraProvider ?: run { transitioning = false; return }
        val wantedKey = rotationIds.getOrElse(rotationIndex) { "" }
        try {
            provider.unbindAll()
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .setTargetResolution(Size(640, 480))
                .build()
            analysis.setAnalyzer(cameraExecutor) { proxy ->
                processFrame(proxy, currentCameraLabel)
            }
            val camera = provider.bindToLifecycle(this, buildSelector(provider, wantedKey), analysis)
            val actualId = try {
                Camera2CameraInfo.from(camera.cameraInfo).cameraId
            } catch (_: Throwable) {
                wantedKey.ifBlank { "0" }
            }
            currentCameraLabel = actualId
            if (rotationIds.size <= 1) scanOrder = listOf(actualId)
            boundAt = SystemClock.elapsedRealtime()
            cameraBound = true
            transitioning = false
            lastPersonCheckAt = 0L
            updateNotification(activeNotificationText())
        } catch (t: Throwable) {
            transitioning = false
            Log.e(TAG, "Kamera bağlanamadı: #$wantedKey", t)
            if (rotationIds.size > 1) {
                rotationIndex = (rotationIndex + 1) % rotationIds.size
                transitioning = true
                mainHandler.postDelayed({
                    if (Prefs.guardEnabled(this)) bindCurrent() else transitioning = false
                }, 1200)
            } else {
                Prefs.addEvent(this, "Kamera başlatılamadı: ${t.javaClass.simpleName}")
                broadcastEvent()
                updateNotification("Kamera başlatılamadı")
            }
        }
    }

    private fun switchToNextCamera() {
        if (rotationIds.size <= 1) {
            transitioning = false
            return
        }
        rotationIndex = (rotationIndex + 1) % rotationIds.size
        bindCurrent()
    }

    private fun buildSelector(provider: ProcessCameraProvider, wanted: String): CameraSelector {
        if (wanted.isNotBlank()) {
            try {
                val exists = provider.availableCameraInfos.any {
                    try {
                        Camera2CameraInfo.from(it).cameraId == wanted
                    } catch (_: Throwable) {
                        false
                    }
                }
                if (exists) {
                    return CameraSelector.Builder()
                        .addCameraFilter { infos ->
                            infos.filter { info ->
                                try {
                                    Camera2CameraInfo.from(info).cameraId == wanted
                                } catch (_: Throwable) {
                                    false
                                }
                            }
                        }
                        .build()
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Seçili kamera kullanılamadı, varsayılana dönülüyor", t)
            }
        }
        return CameraSelector.DEFAULT_BACK_CAMERA
    }

    private fun processFrame(proxy: ImageProxy, camId: String) {
        var triggered = false
        var fire = false
        var personTrigger = false
        var fraction = 0f
        var jpeg: ByteArray? = null
        var now = 0L
        try {
            now = SystemClock.elapsedRealtime()
            val md = synchronized(motionDetectors) {
                motionDetectors.getOrPut(camId) { MotionDetector() }
            }
            val motion = md.analyze(proxy)
            val pd = personDetector
            val personOn = Prefs.personEnabled(this) && pd != null && pd.available
            if (personOn) {
                val due = motion && now - lastPersonCheckAt > PERSON_MIN_GAP_MS ||
                    now - lastPersonCheckAt > PERSON_INTERVAL_MS
                if (due) {
                    lastPersonCheckAt = now
                    val bitmap = proxy.toBitmap()
                    if (bitmap != null) {
                        val res = pd!!.detect(bitmap)
                        bitmap.recycle()
                        fraction = res.maxBoxFraction
                        val threshold = Prefs.proximityPercent(this) / 100f
                        if (res.persons > 0 && fraction >= threshold) {
                            triggered = true
                            personTrigger = true
                        }
                    }
                }
            } else if (motion) {
                triggered = true
            }

            // 1 fps klip karesi: döngüdeki kameralardan sırayla mozaik/klip için düşük kalite kare
            if (now - lastClipFrameAt >= CLIP_FRAME_INTERVAL_MS) {
                lastClipFrameAt = now
                val clipJpeg = proxy.toJpeg(CLIP_JPEG_QUALITY)
                if (clipJpeg != null) {
                    latestByCamera[camId] = clipJpeg
                    submitClipWork { handleClipFrameLocked(Frame(now, camId, clipJpeg)) }
                }
            }

            if (triggered && now - lastTriggerAt > COOLDOWN_MS) {
                lastTriggerAt = now
                jpeg = proxy.toJpeg(ALERT_JPEG_QUALITY)
                if (jpeg != null) latestByCamera[camId] = jpeg
                fire = true
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Kare işlenemedi", t)
        } finally {
            proxy.close()
        }

        // 360° döngüsü: her kamerada CAMERA_DWELL_MS kadar kal, sonra sıradakine geç
        if (rotationIds.size > 1 && !transitioning && now - boundAt > CAMERA_DWELL_MS) {
            transitioning = true
            mainHandler.post { switchToNextCamera() }
        }

        if (fire) {
            onDetection(jpeg, personTrigger, fraction, camId, now)
        }
    }

    // ----- BYD AVM kamera yolu -----

    /** CameraX hiç kamera görmüyorsa BYD AVM kanallarını dener; kütüphane yoksa false. */
    private fun tryStartAvmDefault(): Boolean {
        if (!BydAvm.ready()) return false
        val ids = BydAvm.resolveIds()
        if (ids.isEmpty()) return false
        Prefs.addEvent(this, "CameraX kamera görmüyor; BYD AVM kanalları deneniyor: ${ids.joinToString(", ")}")
        broadcastEvent()
        startAvm(ids)
        return true
    }

    /** AVM kanallarını (ör. 1 arka, 2 sol, 3 sağ, 4 ön) sırayla bir iş parçacığında okur. */
    private fun startAvm(ids: List<Int>) {
        val resolved = ids.distinct()
        if (resolved.isEmpty()) return
        if (personDetector == null) personDetector = PersonDetector(this)
        rotationIds = resolved.map { BydAvm.PREFIX + it }
        scanOrder = rotationIds
        rotationIndex = 0
        avmRunning = true
        transitioning = false
        cameraBound = true
        boundAt = SystemClock.elapsedRealtime()
        lastPersonCheckAt = 0L
        avmLastErrorAt.clear()
        updateNotification(activeNotificationText())
        val t = Thread({ avmLoop(resolved) }, "nobetci-avm")
        avmThread = t
        t.start()
    }

    private fun avmLoop(ids: List<Int>) {
        var lastOkAt = 0L
        while (avmRunning && Prefs.guardEnabled(this)) {
            var anyOk = false
            for (id in ids) {
                if (!avmRunning || !Prefs.guardEnabled(this)) break
                val camId = BydAvm.PREFIX + id
                currentCameraLabel = camId
                try {
                    val r = AvmEglReader.capture(id, 5000L, 72)
                    val jpg = r.jpeg
                    if (jpg != null) {
                        anyOk = true
                        lastOkAt = SystemClock.elapsedRealtime()
                        processAvmFrame(jpg, camId, lastOkAt)
                    } else {
                        noteAvmError(id, r.error ?: "bilinmiyor")
                    }
                } catch (t: Throwable) {
                    noteAvmError(id, BydAvm.brief(t))
                }
            }
            if (!anyOk) {
                // Hiçbir kanaldan kare gelmiyorsa gereksiz sıkı dönmemek için kısa bekle.
                try {
                    Thread.sleep(1500L)
                } catch (_: InterruptedException) {
                    break
                }
            } else if (ids.size == 1 && SystemClock.elapsedRealtime() - lastOkAt < 200L) {
                try {
                    Thread.sleep(200L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    private fun noteAvmError(id: Int, message: String) {
        val now = SystemClock.elapsedRealtime()
        val last = avmLastErrorAt[id] ?: 0L
        if (now - last < 60_000L) return
        avmLastErrorAt[id] = now
        Prefs.addEvent(this, "AVM kamera $id hatası: ${message.take(160)}")
        broadcastEvent()
    }

    /** AVM'den gelen JPEG kareyi CameraX yolundaki algılama/klip/uyarı akışına sokar. */
    private fun processAvmFrame(jpeg: ByteArray, camId: String, now: Long) {
        val bmp = AvmEglReader.decode(jpeg) ?: return
        var triggered = false
        var fire = false
        var personTrigger = false
        var fraction = 0f
        try {
            val md = synchronized(motionDetectors) {
                motionDetectors.getOrPut(camId) { MotionDetector() }
            }
            val motion = md.analyzeBitmap(bmp)
            val pd = personDetector
            val personOn = Prefs.personEnabled(this) && pd != null && pd.available
            if (personOn) {
                val due = motion && now - lastPersonCheckAt > PERSON_MIN_GAP_MS ||
                    now - lastPersonCheckAt > PERSON_INTERVAL_MS
                if (due) {
                    lastPersonCheckAt = now
                    val res = pd!!.detect(bmp)
                    fraction = res.maxBoxFraction
                    val threshold = Prefs.proximityPercent(this) / 100f
                    if (res.persons > 0 && fraction >= threshold) {
                        triggered = true
                        personTrigger = true
                    }
                }
            } else if (motion) {
                triggered = true
            }

            latestByCamera[camId] = jpeg
            if (now - lastClipFrameAt >= CLIP_FRAME_INTERVAL_MS) {
                lastClipFrameAt = now
                submitClipWork { handleClipFrameLocked(Frame(now, camId, jpeg)) }
            }
            if (triggered && now - lastTriggerAt > COOLDOWN_MS) {
                lastTriggerAt = now
                fire = true
            }
        } catch (t: Throwable) {
            Log.w(TAG, "AVM karesi işlenemedi", t)
        } finally {
            bmp.recycle()
        }
        if (fire) {
            onDetection(jpeg, personTrigger, fraction, camId, now)
        }
    }

    private fun stopCamera() {
        avmRunning = false
        val t = avmThread
        avmThread = null
        if (t != null && t !== Thread.currentThread()) {
            try {
                t.join(400L)
            } catch (_: InterruptedException) {
            }
        }
        cameraBound = false
        transitioning = false
        try {
            cameraProvider?.unbindAll()
        } catch (_: Throwable) {
        }
        synchronized(motionDetectors) { motionDetectors.clear() }
        personDetector?.close()
        personDetector = null
        try {
            if (!clipExecutor.isShutdown) {
                clipExecutor.execute { synchronized(clipLock) { finishClipLocked() } }
            }
        } catch (_: Throwable) {
        }
    }

    // ----- Klip (ön tampon + sonrası) -----

    private fun submitClipWork(block: () -> Unit) {
        try {
            if (!clipExecutor.isShutdown) {
                clipExecutor.execute { synchronized(clipLock) { block() } }
            }
        } catch (_: Throwable) {
        }
    }

    private fun handleClipFrameLocked(frame: Frame) {
        val sink = clipSink
        if (sink != null) {
            if (frame.ts <= clipEndAt) {
                if (sink.writeFrame(clipIndex++, frame.camId, frame.jpeg)) clipFrames++
                return
            }
            finishClipLocked()
        }
        ring.addLast(frame)
        while (ring.size > PRE_SECONDS) ring.removeFirst()
    }

    /** Tetik anında çağrılır: ön tamponu yeni klip klasörüne yazar, sonrası için süre başlatır. */
    private fun startOrExtendClipLocked(now: Long, trigger: String, cameraId: String) {
        val existing = clipSink
        if (existing != null) {
            clipEndAt = maxOf(clipEndAt, now + POST_SECONDS * 1000L)
            return
        }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val sink = Storage.beginClip(this, stamp) ?: return
        clipSink = sink
        clipIndex = 0
        clipFrames = 0
        clipStartedEpochMs = System.currentTimeMillis()
        clipTrigger = trigger
        clipTriggerCamera = cameraId
        clipEndAt = now + POST_SECONDS * 1000L
        val pre = ring.toList()
        ring.clear()
        for (f in pre) {
            if (sink.writeFrame(clipIndex++, f.camId, f.jpeg)) clipFrames++
        }
    }

    private fun finishClipLocked() {
        val sink = clipSink ?: return
        clipSink = null
        clipEndAt = 0L
        val frames = clipFrames
        val meta = try {
            JSONObject().apply {
                put("started", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(clipStartedEpochMs)))
                put("preSeconds", PRE_SECONDS)
                put("postSeconds", POST_SECONDS)
                put("frames", frames)
                put("trigger", clipTrigger)
                put("triggerCamera", clipTriggerCamera)
                put("cameras", JSONArray(scanOrder))
            }.toString()
        } catch (_: Throwable) {
            "{\"frames\":$frames}"
        }
        sink.finish(meta)
        Storage.pruneClips(this)
        if (frames > 0) {
            Prefs.addEvent(this, "Klip kaydedildi: ${sink.label} ($frames kare)")
            broadcastEvent()
        }
    }

    // ----- Tetik -----

    private fun onDetection(jpeg: ByteArray?, person: Boolean, fraction: Float, cameraId: String, now: Long) {
        val percent = (fraction * 100).toInt()
        val kind = if (person) "Kişi" else "Hareket"
        val fileBase = if (person) "kisi" else "hareket"
        val title = if (person) "Nöbetci: Kişi algılandı (%$percent yakınlık)" else "Nöbetci: Hareket algılandı"
        val ntfyTitle = if (person) "Nobetci: Kisi algilandi" else "Nobetci: Hareket algilandi"
        val detail = if (person) "Kisi algilandi (kutu alani %$percent)." else "Hareket algilandi."
        updateNotification("$kind algılandı • kayıt alınıyor")
        if (Prefs.alarmEnabled(this)) {
            AlarmPlayer.start(this, ALARM_SECONDS)
        }

        val clipOn = Prefs.clipEnabled(this)
        if (clipOn) {
            val trigger = if (person) "Kisi (%$percent)" else "Hareket"
            submitClipWork { startOrExtendClipLocked(now, trigger, cameraId) }
        }

        // Mozaik için o anki kareyi de güncelle
        if (jpeg != null) latestByCamera[cameraId] = jpeg
        val order = scanOrder
        val mosaicCells: List<Pair<String, ByteArray?>> = if (order.size >= 2) {
            order.map { it to latestByCamera[it] }
        } else {
            listOf(cameraId to jpeg)
        }

        scope.launch {
            val mosaic = if (mosaicCells.size >= 2) Mosaic.build(mosaicCells) else null
            val savedJpeg = if (jpeg != null) Storage.saveJpeg(this@GuardService, jpeg, fileBase) else null
            val savedMosaic = if (mosaic != null) Storage.saveJpeg(this@GuardService, mosaic, "mozaik") else null
            val topic = Prefs.topic(this@GuardService)
            // Konum (izin + ayar varsa): uyarı mesajına ve kuyruğa eklenir.
            val locLine = LocationHelper.forMessage(this@GuardService)

            val summary = buildString {
                append("$kind algılandı")
                if (savedJpeg != null) append("; fotoğraf: $savedJpeg") else append("; fotoğraf kaydedilemedi")
                if (savedMosaic != null) append("; 360 mozaik: $savedMosaic")
                if (clipOn) append("; klip kaydediliyor (ön ${PRE_SECONDS}sn + sonra ${POST_SECONDS}sn)")
                if (locLine != null) append("; ").append(locLine)
            }
            Prefs.addEvent(this@GuardService, summary)
            broadcastEvent()
            showAlertNotification(title, summary)

            val attachment = mosaic ?: jpeg
            val attachmentName = if (mosaic != null) "mozaik.jpg" else "$fileBase.jpg"
            // Fotoğraflı ntfy gönderimi başlıkla gider: başlıklar ASCII olmalı (LocationHelper çıktısı ASCII).
            val imageMessage = buildString {
                append("$detail Fotograf ekte; kayit aractaki SD kartta.")
                if (locLine != null) append(' ').append(locLine)
            }
            val result = if (attachment != null) {
                NtfyClient.sendImage(
                    topic = topic,
                    title = ntfyTitle,
                    message = imageMessage,
                    jpeg = attachment,
                    filename = attachmentName
                )
            } else {
                NtfyClient.sendText(
                    topic = topic,
                    title = title,
                    message = summary
                )
            }
            if (result.isFailure) {
                // Ağ kopuk olabilir: mesajı (fotoğrafla birlikte) kuyruğa al, sonraki turda gönder.
                val queued = if (attachment != null) {
                    Outbox.enqueueImage(
                        context = this@GuardService,
                        topic = topic,
                        title = ntfyTitle,
                        message = imageMessage,
                        jpeg = attachment,
                        filename = attachmentName
                    )
                } else {
                    Outbox.enqueueText(
                        context = this@GuardService,
                        topic = topic,
                        title = title,
                        message = summary
                    )
                }
                Prefs.addEvent(
                    this@GuardService,
                    "ntfy gönderilemedi${if (queued) "; kuyruğa alındı" else ""}: ${result.exceptionOrNull()?.message ?: "bilinmeyen hata"}"
                )
                broadcastEvent()
            }
            updateNotification(activeNotificationText())
        }
    }

    private fun broadcastEvent() {
        sendBroadcast(Intent(ACTION_EVENT).setPackage(packageName))
    }

    // ----- Panel (PWA) durum mesajları -----

    private fun announceStart(auto: Boolean) {
        if (startAnnounced) return
        startAnnounced = true
        Prefs.setLastHeartbeatWall(this, System.currentTimeMillis())
        sendStatus(
            "Nobetci: Nobet basladi",
            if (auto) "Nobet basladi (otomatik, arac kapandi)." else "Nobet basladi (elle)."
        )
    }

    private fun sendStatus(title: String, message: String, heartbeat: Boolean = false) {
        val topic = Prefs.topic(this)
        scope.launch {
            val locLine = LocationHelper.forMessage(this@GuardService)
            val full = if (locLine != null) "$message $locLine" else message
            val result = NtfyClient.sendText(
                topic = topic,
                title = title,
                message = full,
                priority = 2,
                tags = listOf("shield")
            )
            if (result.isFailure) {
                val queued = Outbox.enqueueText(this@GuardService, topic, title, full, priority = 2, tags = listOf("shield"))
                Prefs.addEvent(
                    this@GuardService,
                    "ntfy durum gönderilemedi${if (queued) "; kuyruğa alındı" else ""}: ${result.exceptionOrNull()?.message ?: "bilinmeyen hata"}"
                )
                broadcastEvent()
            } else if (heartbeat) {
                // Canlılık tamam: araç kapanınca hangi ağ/köprü durumuyla gönderildiği kayda geçer.
                Prefs.addEvent(
                    this@GuardService,
                    "Canlılık gönderildi (ağ: ${NetWatch.label()}, köprü: ${PanelLink.statusText()})"
                )
                broadcastEvent()
            }
        }
    }
}
