package com.nobetci.app

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Otomatik nöbet gözcüsü. Hafif bir ön plan servisidir; kamera açmaz.
 *
 * BYD araç verileri (kapı kilidi, kontak) üçüncü taraf uygulamalara kapalı olduğundan
 * standart Android sinyali kullanılır: baş ünitenin ekranı kapanınca (araç kapanıp
 * kilitlenince) bekleme süresi sonunda GuardService'i başlatır; ekran yanınca
 * (araç açılınca) yalnızca otomatik başlamış nöbeti durdurur. Elle başlatılmış nöbete dokunmaz.
 */
class AutoGuardService : Service() {
    companion object {
        private const val TAG = "AutoGuardService"
        const val NOTIF_ID = 1000
        const val ACTION_START = "com.nobetci.app.action.AUTO_START"

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private val handler = Handler(Looper.getMainLooper())
    private var pendingStart: Runnable? = null

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> onScreenOff()
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> onScreenOn()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        App.createChannels(this)
        KeepAlive.scheduleRestarter(this)
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        try {
            ContextCompat.registerReceiver(this, screenReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        } catch (t: Throwable) {
            Log.w(TAG, "Ekran alıcısı kaydedilemedi", t)
        }
        ensureForeground("Otomatik nöbet izleniyor")
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Prefs.autoGuard(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (isInteractive()) {
            onScreenOn()
            // Uygulama ön plandayken (anahtarı açma anı) nöbet servisini kamera ön plan türüyle
            // beklemede başlat. Böylece ekran kapanınca arka planda yeni ön plan servisi başlatmak
            // gerekmez (Android 12+ kamera türü için arka plandan başlatmayı reddeder).
            try {
                ContextCompat.startForegroundService(
                    this,
                    Intent(this, GuardService::class.java).setAction(GuardService.ACTION_START_STANDBY)
                )
            } catch (t: Throwable) {
                Log.w(TAG, "Nöbet servisi beklemede başlatılamadı", t)
                Prefs.addEvent(this, "Nöbet servisi beklemede başlatılamadı: ${t.javaClass.simpleName}")
            }
        } else {
            onScreenOff()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        pendingStart?.let { handler.removeCallbacks(it) }
        pendingStart = null
        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Throwable) {
        }
        try {
            KeepAlive.onServiceDestroyed(this, false, Prefs.autoGuard(this))
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }

    private fun isInteractive(): Boolean =
        (getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true

    private fun onScreenOff() {
        if (!Prefs.autoGuard(this)) return
        if (Prefs.guardEnabled(this)) {
            update("Nöbet aktif")
            return
        }
        if (pendingStart != null) return
        val delaySec = Prefs.autoDelaySec(this)
        Prefs.addEvent(this, "Ekran kapandı sinyali; ${delaySec} sn içinde nöbet başlayacak")
        sendBroadcast(Intent(GuardService.ACTION_EVENT).setPackage(packageName))
        update("Ekran kapandı — $delaySec sn içinde nöbet başlıyor")
        val runnable = Runnable {
            pendingStart = null
            if (!Prefs.autoGuard(this) || isInteractive() || Prefs.guardEnabled(this)) {
                update("Otomatik nöbet beklemede")
                return@Runnable
            }
            startGuard()
        }
        pendingStart = runnable
        handler.postDelayed(runnable, delaySec * 1000L)
    }

    private fun onScreenOn() {
        pendingStart?.let { handler.removeCallbacks(it) }
        pendingStart = null
        if (Prefs.autoGuard(this) && Prefs.guardSource(this) == Prefs.SOURCE_AUTO) {
            val wasActive = Prefs.guardEnabled(this) || GuardService.isRunning
            if (wasActive) {
                Prefs.setGuardEnabled(this, false)
                Prefs.setGuardSource(this, "")
                try {
                    if (GuardService.isRunning) {
                        // ACTION_STOP: panel için "Nöbet bitti" mesajı gönderip servisi kapatır.
                        startService(Intent(this, GuardService::class.java).setAction(GuardService.ACTION_STOP))
                    } else {
                        stopService(Intent(this, GuardService::class.java))
                    }
                } catch (_: Throwable) {
                    try {
                        stopService(Intent(this, GuardService::class.java))
                    } catch (_: Throwable) {
                    }
                }
                Prefs.addEvent(this, "Ekran yandı (araç açıldı) — otomatik nöbet bitti")
                sendBroadcast(Intent(GuardService.ACTION_EVENT).setPackage(packageName))
            }
        }
        update(
            if (Prefs.guardEnabled(this)) "Nöbet aktif" else "Otomatik nöbet beklemede — ekran kapanınca başlar"
        )
    }

    private fun startGuard() {
        Prefs.setGuardSource(this, Prefs.SOURCE_AUTO)
        Prefs.setGuardEnabled(this, true)
        try {
            ContextCompat.startForegroundService(
                this,
                Intent(this, GuardService::class.java).setAction(GuardService.ACTION_START_AUTO)
            )
            Prefs.addEvent(this, "Otomatik nöbet başladı (ekran kapandı)")
            sendBroadcast(Intent(GuardService.ACTION_EVENT).setPackage(packageName))
            update("Nöbet başlatıldı • araç nöbeti devrede")
        } catch (t: Throwable) {
            Log.w(TAG, "Otomatik nöbet başlatılamadı", t)
            Prefs.setGuardEnabled(this, false)
            Prefs.setGuardSource(this, "")
            Prefs.addEvent(this, "Otomatik nöbet başlatılamadı: ${t.javaClass.simpleName}: ${t.message ?: ""}".trim())
            sendBroadcast(Intent(GuardService.ACTION_EVENT).setPackage(packageName))
            update("Otomatik nöbet başlatılamadı")
        }
    }

    // ----- Bildirim -----

    private fun contentIntent(): PendingIntent {
        val launch = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this, 1, launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildNotification(text: String): Notification =
        NotificationCompat.Builder(this, App.CHANNEL_GUARD)
            .setSmallIcon(R.drawable.ic_stat_guard)
            .setContentTitle("Nöbetci otomatik nöbet")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(contentIntent())
            .build()

    private fun ensureForeground(text: String) {
        val notification = buildNotification(text)
        try {
            ServiceCompat.startForeground(this, NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (t: Throwable) {
            Log.w(TAG, "startForeground türle başarısız, türsüz deneniyor", t)
            try {
                ServiceCompat.startForeground(this, NOTIF_ID, notification, 0)
            } catch (t2: Throwable) {
                Log.e(TAG, "startForeground başarısız", t2)
            }
        }
    }

    private fun update(text: String) {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.notify(NOTIF_ID, buildNotification(text))
        } catch (_: Throwable) {
        }
    }
}
