package com.nobetci.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * Kalıcılık katmanı. Electro'nun arka planda ayakta kalma zincirinden (RestarterJobService,
 * 60-70 sn'lik kalıcı JobScheduler işi + AlarmManager ile hızlı geri getirme) uyarlanmıştır;
 * ayrıcalıklı izin, erişilebilirlik servisi veya anti-tamper içermez.
 *
 * - [scheduleRestarter]: JobScheduler'da kalıcı (cihaz yeniden başlasa da geri gelen) iş.
 *   Job çalışınca servisleri geri başlatmayı dener ve kendini yeniden planlar.
 * - [scheduleQuickRestart]: alarm penceresiyle birkaç saniye içinde RestartReceiver'ı tetikler.
 * - [ensureStarted]: otomatik nöbet açıksa AutoGuardService'i, nöbet elle açık bırakılmışsa
 *   GuardService'i geri başlatır. Android 12+ arka plandan ön plan servisi kısıtına takılırsa
 *   sessizce yutulur (olay günlüğüne yazmak çağıranın işidir).
 */
object KeepAlive {
    private const val TAG = "KeepAlive"
    const val JOB_ID = 4242
    private const val RESTART_REQUEST = 2004
    private const val RESTART_ACTION = "com.nobetci.app.action.RESTART"

    fun scheduleRestarter(context: Context) {
        try {
            val js = context.getSystemService(JobScheduler::class.java) ?: return
            val component = ComponentName(context, RestarterJobService::class.java)
            val info = JobInfo.Builder(JOB_ID, component)
                .setMinimumLatency(60_000L)
                .setOverrideDeadline(70_000L)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build()
            val r = js.schedule(info)
            if (r != JobScheduler.RESULT_SUCCESS) {
                Log.w(TAG, "Restarter işi planlanamadı: sonuç=$r")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Restarter işi planlanamadı", t)
        }
    }

    fun cancelRestarter(context: Context) {
        try {
            context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
        } catch (_: Throwable) {
        }
    }

    /** Kısa süre sonra RestartReceiver'ı çalıştır (alarm istisnası ön plan servisini başlatmaya izin verir). */
    fun scheduleQuickRestart(context: Context, delayMs: Long = 3000L) {
        try {
            val am = context.getSystemService(AlarmManager::class.java) ?: return
            val pending = PendingIntent.getBroadcast(
                context, RESTART_REQUEST,
                Intent(context, RestartReceiver::class.java).setAction(RESTART_ACTION),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val triggerAt = SystemClock.elapsedRealtime() + delayMs
            val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
            try {
                if (canExact) {
                    am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pending)
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pending)
                }
            } catch (t: Throwable) {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pending)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Hızlı geri başlatma planlanamadı", t)
        }
    }

    fun cancelQuickRestart(context: Context) {
        try {
            val am = context.getSystemService(AlarmManager::class.java) ?: return
            val pending = PendingIntent.getBroadcast(
                context, RESTART_REQUEST,
                Intent(context, RestartReceiver::class.java).setAction(RESTART_ACTION),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            am.cancel(pending)
        } catch (_: Throwable) {
        }
    }

    /**
     * Açık bayraklara göre servisleri geri başlatır. Dönüş: true ise en az bir başlatma denemesi
     * başarıyla kuyruğa alındı. Kısıt nedeniyle başarısız olursa false.
     */
    fun ensureStarted(context: Context, reason: String): Boolean {
        var ok = false
        val auto = Prefs.autoGuard(context)
        val guard = Prefs.guardEnabled(context)
        if (auto) {
            try {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, AutoGuardService::class.java).setAction(AutoGuardService.ACTION_START)
                )
                ok = true
            } catch (t: Throwable) {
                Log.w(TAG, "AutoGuardService geri başlatılamadı ($reason)", t)
                safeEvent(context, "Otomatik nöbet gözcüsü geri başlatılamadı: ${t.javaClass.simpleName}")
            }
        }
        if (guard) {
            try {
                val action = if (Prefs.guardSource(context) == Prefs.SOURCE_AUTO) {
                    GuardService.ACTION_START_AUTO
                } else {
                    GuardService.ACTION_START
                }
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, GuardService::class.java).setAction(action)
                )
                ok = true
            } catch (t: Throwable) {
                Log.w(TAG, "GuardService geri başlatılamadı ($reason)", t)
                safeEvent(context, "Nöbet servisi geri başlatılamadı: ${t.javaClass.simpleName}")
            }
        }
        return ok
    }

    /** Servis ölürken bayraklar hâlâ açıksa hem hızlı alarmı hem kalıcı işi yeniden kurar. */
    fun onServiceDestroyed(context: Context, guardFlag: Boolean, autoFlag: Boolean) {
        if (guardFlag || autoFlag) {
            scheduleQuickRestart(context, 3000L)
            scheduleRestarter(context)
        } else {
            cancelRestarter(context)
        }
    }

    private fun safeEvent(context: Context, message: String) {
        try {
            Prefs.addEvent(context, message)
            context.sendBroadcast(Intent(GuardService.ACTION_EVENT).setPackage(context.packageName))
        } catch (_: Throwable) {
        }
    }
}
