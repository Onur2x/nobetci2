package com.nobetci.app

import android.content.Context
import android.content.SharedPreferences
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Prefs {
    private const val FILE = "nobetci_prefs"
    private const val KEY_TOPIC = "ntfy_topic"
    private const val KEY_GUARD_ENABLED = "guard_enabled"
    private const val KEY_MOTION_ENABLED = "motion_enabled"
    private const val KEY_PERSON_ENABLED = "person_enabled"
    private const val KEY_PROXIMITY_PERCENT = "proximity_percent"
    private const val KEY_CAMERA_ID = "camera_id"
    private const val KEY_CAMERA_IDS = "camera_ids"
    private const val KEY_CLIP_ENABLED = "clip_enabled"
    private const val KEY_AUTO_GUARD = "auto_guard"
    private const val KEY_AUTO_DELAY = "auto_delay"
    private const val KEY_ALARM_ENABLED = "alarm_enabled"
    private const val KEY_GUARD_SOURCE = "guard_source"
    private const val KEY_STORAGE_TREE = "storage_tree_uri"
    private const val KEY_LOCATION_ENABLED = "location_enabled"
    private const val KEY_HEARTBEAT_MIN = "heartbeat_min"
    const val SOURCE_MANUAL = "manual"
    const val SOURCE_AUTO = "auto"
    private const val KEY_EVENTS = "events"
    private const val KEY_LAST_ALIVE = "last_alive_wall"
    private const val KEY_LAST_HEARTBEAT = "last_heartbeat_wall"
    private const val TOPIC_ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789"

    private fun p(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun topic(context: Context): String {
        val existing = p(context).getString(KEY_TOPIC, null)
        if (!existing.isNullOrBlank()) return existing
        val fresh = newTopic()
        p(context).edit().putString(KEY_TOPIC, fresh).apply()
        return fresh
    }

    fun setTopic(context: Context, value: String) {
        p(context).edit().putString(KEY_TOPIC, value).apply()
    }

    fun newTopic(): String {
        val random = SecureRandom()
        val sb = StringBuilder("nobetci-")
        repeat(20) { sb.append(TOPIC_ALPHABET[random.nextInt(TOPIC_ALPHABET.length)]) }
        return sb.toString()
    }

    fun guardEnabled(context: Context): Boolean = p(context).getBoolean(KEY_GUARD_ENABLED, false)
    fun setGuardEnabled(context: Context, value: Boolean) {
        p(context).edit().putBoolean(KEY_GUARD_ENABLED, value).apply()
    }

    fun motionEnabled(context: Context): Boolean = p(context).getBoolean(KEY_MOTION_ENABLED, true)
    fun setMotionEnabled(context: Context, value: Boolean) {
        p(context).edit().putBoolean(KEY_MOTION_ENABLED, value).apply()
    }

    fun personEnabled(context: Context): Boolean = p(context).getBoolean(KEY_PERSON_ENABLED, true)
    fun setPersonEnabled(context: Context, value: Boolean) {
        p(context).edit().putBoolean(KEY_PERSON_ENABLED, value).apply()
    }

    /** Kişi kutusunun kare alanına oranı bu yüzdeyi geçerse "yakın" sayılır. */
    fun proximityPercent(context: Context): Int = p(context).getInt(KEY_PROXIMITY_PERCENT, 8).coerceIn(1, 100)
    fun setProximityPercent(context: Context, value: Int) {
        p(context).edit().putInt(KEY_PROXIMITY_PERCENT, value.coerceIn(1, 100)).apply()
    }

    /** Boş = otomatik (varsayılan arka kamera). Doluysa Camera2 kamera kimliği. */
    fun cameraId(context: Context): String = p(context).getString(KEY_CAMERA_ID, "") ?: ""
    fun setCameraId(context: Context, value: String) {
        p(context).edit().putString(KEY_CAMERA_ID, value).apply()
    }

    /**
     * 360° tarama için sırayla gezilecek Camera2 kamera kimlikleri (virgülle ayrılmış).
     * Boş = otomatik: tek başına varsayılan arka kamera ya da eski tek kamera seçimi kullanılır.
     */
    fun cameraIds(context: Context): List<String> {
        val raw = p(context).getString(KEY_CAMERA_IDS, "") ?: ""
        val list = raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (list.isNotEmpty()) return list
        val single = cameraId(context)
        return if (single.isBlank()) emptyList() else listOf(single)
    }

    fun setCameraIds(context: Context, ids: List<String>) {
        val clean = ids.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        p(context).edit()
            .putString(KEY_CAMERA_IDS, clean.joinToString(","))
            .putString(KEY_CAMERA_ID, "")
            .apply()
    }

    fun clipEnabled(context: Context): Boolean = p(context).getBoolean(KEY_CLIP_ENABLED, true)
    fun setClipEnabled(context: Context, value: Boolean) {
        p(context).edit().putBoolean(KEY_CLIP_ENABLED, value).apply()
    }

    /**
     * Otomatik nöbet: ekran kapanınca (araç kapanınca) nöbet kendiliğinden başlar,
     * ekran yanınca (araç açılınca) otomatik başlamış nöbet biter.
     */
    fun autoGuard(context: Context): Boolean = p(context).getBoolean(KEY_AUTO_GUARD, false)
    fun setAutoGuard(context: Context, value: Boolean) {
        p(context).edit().putBoolean(KEY_AUTO_GUARD, value).apply()
    }

    /** Ekran kapandıktan sonra otomatik nöbetin başlaması için beklenecek saniye. */
    fun autoDelaySec(context: Context): Int = p(context).getInt(KEY_AUTO_DELAY, 45).coerceIn(5, 600)
    fun setAutoDelaySec(context: Context, value: Int) {
        p(context).edit().putInt(KEY_AUTO_DELAY, value.coerceIn(5, 600)).apply()
    }

    fun alarmEnabled(context: Context): Boolean = p(context).getBoolean(KEY_ALARM_ENABLED, false)
    fun setAlarmEnabled(context: Context, value: Boolean) {
        p(context).edit().putBoolean(KEY_ALARM_ENABLED, value).apply()
    }

    /** Nöbeti kim başlattı: "manual" (kullanıcı) ya da "auto" (otomatik nöbet). */
    fun guardSource(context: Context): String = p(context).getString(KEY_GUARD_SOURCE, "") ?: ""
    fun setGuardSource(context: Context, value: String) {
        p(context).edit().putString(KEY_GUARD_SOURCE, value).apply()
    }

    /** Uyarı ve canlılık mesajlarına araç konumu eklenir (izin verilmişse). */
    fun locationEnabled(context: Context): Boolean = p(context).getBoolean(KEY_LOCATION_ENABLED, true)
    fun setLocationEnabled(context: Context, value: Boolean) {
        p(context).edit().putBoolean(KEY_LOCATION_ENABLED, value).apply()
    }

    /** Nöbet sürerken "Nöbet aktif" canlılık mesajının aralığı (dakika). */
    fun heartbeatMin(context: Context): Int = p(context).getInt(KEY_HEARTBEAT_MIN, 15).coerceIn(5, 30)
    fun setHeartbeatMin(context: Context, value: Int) {
        p(context).edit().putInt(KEY_HEARTBEAT_MIN, value.coerceIn(5, 30)).apply()
    }

    fun storageTreeUri(context: Context): String? = p(context).getString(KEY_STORAGE_TREE, null)
    fun setStorageTreeUri(context: Context, value: String?) {
        p(context).edit().putString(KEY_STORAGE_TREE, value).apply()
    }

    fun events(context: Context): String = p(context).getString(KEY_EVENTS, "") ?: ""

    fun addEvent(context: Context, message: String) {
        val stamp = SimpleDateFormat("dd.MM HH:mm:ss", Locale("tr", "TR")).format(Date())
        // Tanılama için son 40 satır tutulur (araç kapanınca ne olduğu sonradan okunabilsin).
        val lines = (events(context).lines().filter { it.isNotBlank() } + "$stamp  $message").takeLast(40)
        p(context).edit().putString(KEY_EVENTS, lines.joinToString("\n")).apply()
    }

    /** Nöbet servisinin son hayatta olduğu an (duvar saati ms); süreç ölümünü fark etmek için. */
    fun lastAliveWall(context: Context): Long = p(context).getLong(KEY_LAST_ALIVE, 0L)
    fun setLastAliveWall(context: Context, value: Long) {
        p(context).edit().putLong(KEY_LAST_ALIVE, value).apply()
    }

    /** Son başarılı/denenen canlılık ("Nöbet aktif") mesajı anı; gecikmişse bekçi turunda hemen gönderilir. */
    fun lastHeartbeatWall(context: Context): Long = p(context).getLong(KEY_LAST_HEARTBEAT, 0L)
    fun setLastHeartbeatWall(context: Context, value: Long) {
        p(context).edit().putLong(KEY_LAST_HEARTBEAT, value).apply()
    }
}
