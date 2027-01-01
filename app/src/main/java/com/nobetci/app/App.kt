package com.nobetci.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.RingtoneManager

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        createChannels(this)
    }

    companion object {
        const val CHANNEL_GUARD = "guard_status"
        const val CHANNEL_ALERTS = "guard_alerts"

        fun createChannels(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return

            val guard = NotificationChannel(
                CHANNEL_GUARD,
                context.getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = context.getString(R.string.notification_channel_desc)
                setShowBadge(false)
            }
            manager.createNotificationChannel(guard)

            val alerts = NotificationChannel(
                CHANNEL_ALERTS,
                context.getString(R.string.alert_channel_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.alert_channel_desc)
                enableVibration(true)
                val sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                setSound(sound, attrs)
            }
            manager.createNotificationChannel(alerts)
        }
    }
}
