package com.nobetci.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * Cihaz açıldığında / paket güncellendiğinde:
 * - Otomatik nöbet açıksa gözcü servisini başlatır (ekran durumuna göre nöbeti kendi yönetir).
 * - Değilse ve nöbet elle açık bırakılmışsa GuardService'i geri başlatır.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        try {
            // Kalıcı iş cihaz yeniden başlayınca da geri gelir; yine de bayraklar açıksa yeniden kur.
            if (Prefs.autoGuard(context) || Prefs.guardEnabled(context)) {
                KeepAlive.scheduleRestarter(context)
            }
            if (Prefs.autoGuard(context)) {
                val auto = Intent(context, AutoGuardService::class.java).setAction(AutoGuardService.ACTION_START)
                ContextCompat.startForegroundService(context, auto)
                return
            }
            if (!Prefs.guardEnabled(context)) return
            val service = Intent(context, GuardService::class.java).setAction(GuardService.ACTION_START)
            ContextCompat.startForegroundService(context, service)
        } catch (t: Throwable) {
            Log.w("BootReceiver", "Servis açılışta başlatılamadı", t)
        }
    }
}
