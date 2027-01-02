package com.nobetci.app

import android.app.job.JobParameters
import android.app.job.JobService
import android.util.Log

/**
 * Kalıcı yeniden başlatma işi (Electro RestarterJobService mantığı).
 * JobScheduler bu işi ~60-70 sn içinde çalıştırır; cihaz yeniden başlasa bile kayıtlı kalır.
 * Çalışınca açık bayraklara göre AutoGuardService / GuardService'i geri başlatır ve kendini
 * yeniden planlar. Hiçbir ayrıcalıklı izin istemez.
 */
class RestarterJobService : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        try {
            val ok = KeepAlive.ensureStarted(applicationContext, "job")
            KeepAlive.scheduleRestarter(applicationContext)
            if (!ok) {
                // Kısıt nedeniyle başlatılamadıysa kısa süre sonra alarm yoluyla bir daha dene.
                KeepAlive.scheduleQuickRestart(applicationContext, 5000L)
            }
        } catch (t: Throwable) {
            Log.w("RestarterJob", "İş çalışırken hata", t)
        }
        try {
            jobFinished(params, false)
        } catch (_: Throwable) {
        }
        return false
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        // İş kesilirse yeniden planla.
        KeepAlive.scheduleRestarter(applicationContext)
        return false
    }
}
