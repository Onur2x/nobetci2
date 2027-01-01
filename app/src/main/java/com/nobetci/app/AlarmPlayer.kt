package com.nobetci.app

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log

/**
 * Yerel alarm: tetikte alarm sesini (cihazın alarm zil sesi) döngüde çalar ve titretir,
 * belirtilen süre sonunda kendiliğinden susar. Bildirimdeki "Alarmı sustur" ile de durdurulur.
 */
object AlarmPlayer {
    private const val TAG = "AlarmPlayer"
    private val handler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var pendingStop: Runnable? = null

    val isPlaying: Boolean
        get() = synchronized(this) { player != null }

    @Suppress("DEPRECATION")
    fun start(context: Context, seconds: Int = 20) {
        stop()
        val app = context.applicationContext
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val mp = MediaPlayer()
            mp.setAudioAttributes(attrs)
            mp.setDataSource(app, uri)
            mp.isLooping = true
            mp.setVolume(1f, 1f)
            mp.prepare()
            mp.start()
            synchronized(this) { player = mp }
        } catch (t: Throwable) {
            Log.w(TAG, "Alarm sesi çalınamadı", t)
        }
        try {
            val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (app.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                app.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vib != null && vib.hasVibrator()) {
                val pattern = longArrayOf(0, 600, 400, 600, 400)
                vib.vibrate(VibrationEffect.createWaveform(pattern, 0))
                synchronized(this) { vibrator = vib }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Titreşim başlatılamadı", t)
        }
        val stop = Runnable { stop() }
        pendingStop = stop
        handler.postDelayed(stop, seconds.coerceAtLeast(1) * 1000L)
    }

    fun stop() {
        pendingStop?.let { handler.removeCallbacks(it) }
        pendingStop = null
        val mp: MediaPlayer?
        val vib: Vibrator?
        synchronized(this) {
            mp = player
            vib = vibrator
            player = null
            vibrator = null
        }
        try {
            mp?.stop()
        } catch (_: Throwable) {
        }
        try {
            mp?.release()
        } catch (_: Throwable) {
        }
        try {
            vib?.cancel()
        } catch (_: Throwable) {
        }
    }
}
