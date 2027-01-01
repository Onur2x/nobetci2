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
    private const val KEY_STORAGE_TREE = "storage_tree_uri"
    private const val KEY_EVENTS = "events"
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

    fun storageTreeUri(context: Context): String? = p(context).getString(KEY_STORAGE_TREE, null)
    fun setStorageTreeUri(context: Context, value: String?) {
        p(context).edit().putString(KEY_STORAGE_TREE, value).apply()
    }

    fun events(context: Context): String = p(context).getString(KEY_EVENTS, "") ?: ""

    fun addEvent(context: Context, message: String) {
        val stamp = SimpleDateFormat("dd.MM HH:mm:ss", Locale("tr", "TR")).format(Date())
        val lines = (events(context).lines().filter { it.isNotBlank() } + "$stamp  $message").takeLast(8)
        p(context).edit().putString(KEY_EVENTS, lines.joinToString("\n")).apply()
    }
}
