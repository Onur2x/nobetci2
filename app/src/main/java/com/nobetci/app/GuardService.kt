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
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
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
import java.util.concurrent.Executors

/**
 * Nöbetin kalıcı servisi: ön planda bildirimle yaşar, ekran kapansa da çalışır.
 * Şimdilik tek kamera ile hareket algılar; tetiklenince fotoğrafı kaydedip ntfy'ye gönderir.
 * Çoklu kamera, video klip, otomatik nöbet ve araç sinyalleri sonraki adımlarda eklenecek.
 */
class GuardService : Service(), LifecycleOwner {

    companion object {
        private const val TAG = "GuardService"
        const val ACTION_START = "com.nobetci.app.action.START"
        const val ACTION_RELOAD_CAMERA = "com.nobetci.app.action.RELOAD_CAMERA"
        const val ACTION_EVENT = "com.nobetci.app.action.EVENT"
        const val NOTIF_ID = 1001
        const val ALERT_NOTIF_ID = 1002
        private const val COOLDOWN_MS = 30_000L

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private lateinit var lifecycleRegistry: LifecycleRegistry
    override val lifecycle: Lifecycle get() = lifecycleRegistry

    private var wakeLock: PowerManager.WakeLock? = null
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val detector = MotionDetector()

    private var cameraProvider: ProcessCameraProvider? = null
    private var cameraBound = false
    private var lastTriggerAt = 0L

    override fun onCreate() {
        super.onCreate()
        App.createChannels(this)
        lifecycleRegistry = LifecycleRegistry(this)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)

        isRunning = true
        acquireWakeLock()
        ensureForeground()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_RELOAD_CAMERA -> {
                stopCamera()
                if (Prefs.motionEnabled(this)) startCamera() else updateNotification("Hareket algılama kapalı")
            }
            else -> {
                Prefs.setGuardEnabled(this, true)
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
        stopCamera()
        cameraExecutor.shutdown()
        scope.cancel()
        releaseWakeLock()
        try {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }

    // ----- Kalıcılık -----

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
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Throwable) {
        }
        wakeLock = null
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
        try {
            ServiceCompat.startForeground(this, NOTIF_ID, notification, foregroundType())
        } catch (t: Throwable) {
            Log.w(TAG, "startForeground türle başarısız, türsüz deneniyor", t)
            try {
                ServiceCompat.startForeground(this, NOTIF_ID, notification, 0)
            } catch (t2: Throwable) {
                Log.e(TAG, "startForeground başarısız", t2)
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
                .build()
            val nm = getSystemService(NotificationManager::class.java)
            nm?.notify(ALERT_NOTIF_ID, notification)
        } catch (_: Throwable) {
        }
    }

    // ----- Kamera / algılama -----

    private fun startCamera() {
        if (cameraBound) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            Prefs.addEvent(this, "Kamera izni yok; hareket algılama başlatılamadı")
            broadcastEvent()
            updateNotification("Kamera izni yok")
            return
        }
        updateNotification("Nöbet aktif • hareket algılama çalışıyor")

        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider

                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                    .build()

                analysis.setAnalyzer(cameraExecutor) { proxy ->
                    processFrame(proxy)
                }

                provider.unbindAll()
                provider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    analysis
                )
                cameraBound = true
                detector.reset()
            } catch (t: Throwable) {
                Log.e(TAG, "Kamera başlatılamadı", t)
                Prefs.addEvent(this, "Kamera başlatılamadı: ${t.javaClass.simpleName}")
                broadcastEvent()
                updateNotification("Kamera başlatılamadı")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun processFrame(proxy: ImageProxy) {
        try {
            val now = SystemClock.elapsedRealtime()
            if (detector.analyze(proxy) && now - lastTriggerAt > COOLDOWN_MS) {
                lastTriggerAt = now
                val jpeg = proxy.toJpeg(78)
                onDetection(jpeg)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Kare işlenemedi", t)
        } finally {
            proxy.close()
        }
    }

    private fun stopCamera() {
        cameraBound = false
        try {
            cameraProvider?.unbindAll()
        } catch (_: Throwable) {
        }
        detector.reset()
    }

    private fun onDetection(jpeg: ByteArray?) {
        updateNotification("Hareket algılandı • kayıt alınıyor")
        scope.launch {
            val savedPath = if (jpeg != null) Storage.saveJpeg(this@GuardService, jpeg, "hareket") else null
            val topic = Prefs.topic(this@GuardService)

            val summary = if (savedPath != null) {
                "Hareket algılandı; fotoğraf kaydedildi: $savedPath"
            } else {
                "Hareket algılandı; fotoğraf kaydedilemedi"
            }
            Prefs.addEvent(this@GuardService, summary)
            broadcastEvent()
            showAlertNotification("Nöbetci: Hareket algılandı", summary)

            val result = if (jpeg != null) {
                NtfyClient.sendImage(
                    topic = topic,
                    title = "Nobetci: Hareket algilandi",
                    message = "Hareket algilandi. Fotograf ekte; kayit aractaki klasorde.",
                    jpeg = jpeg,
                    filename = "hareket.jpg"
                )
            } else {
                NtfyClient.sendText(
                    topic = topic,
                    title = "Nöbetci: Hareket algılandı",
                    message = summary
                )
            }
            if (result.isFailure) {
                Prefs.addEvent(this@GuardService, "ntfy gönderilemedi: ${result.exceptionOrNull()?.message ?: "bilinmeyen hata"}")
                broadcastEvent()
            }
            updateNotification("Nöbet aktif • hareket algılama çalışıyor")
        }
    }

    private fun broadcastEvent() {
        sendBroadcast(Intent(ACTION_EVENT).setPackage(packageName))
    }
}
