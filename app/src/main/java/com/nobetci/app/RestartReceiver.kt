package com.nobetci.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/** Alarm ile tetiklenen hızlı geri başlatma alıcısı. */
class RestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context?.applicationContext ?: return
        try {
            KeepAlive.ensureStarted(ctx, "alarm")
            KeepAlive.scheduleRestarter(ctx)
        } catch (t: Throwable) {
            Log.w("RestartReceiver", "Geri başlatma hatası", t)
        }
    }
}
