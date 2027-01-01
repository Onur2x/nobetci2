package com.nobetci.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat

/** Cihaz açıldığında / paket güncellendiğinde nöbet açıksa servisi geri başlatır. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (!Prefs.guardEnabled(context)) return
        try {
            val service = Intent(context, GuardService::class.java).setAction(GuardService.ACTION_START)
            ContextCompat.startForegroundService(context, service)
        } catch (t: Throwable) {
            Log.w("BootReceiver", "Nöbet servisi açılışta başlatılamadı", t)
        }
    }
}
