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
