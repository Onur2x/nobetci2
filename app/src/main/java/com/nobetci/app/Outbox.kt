package com.nobetci.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * ntfy'ye ulaşılamadığında (araç LTE kapsama dışında, ağ kopuk, ntfy geçici hata) uyarı ve
 * canlılık mesajlarını diskte kuyruğa alır; sonraki gönderim denemesinde veya bekçi turunda
 * sırayla iletir. Fotoğraflar JPEG olarak yanında saklanır; 24 saatten eski ya da 40'tan fazla
 * kayıt temizlenir. Aynı anda tek gönderim için [lock] kullanılır.
 */
object Outbox {
    private const val DIR = "ntfy_outbox"
    private const val MAX_ENTRIES = 40
    private const val MAX_AGE_MS = 24 * 60 * 60 * 1000L
    private val lock = Any()

    private fun dir(context: Context): File = File(context.applicationContext.filesDir, DIR).apply { mkdirs() }

    private fun newId(): String {
        val stamp = System.currentTimeMillis().toString().padStart(14, '0')
        val rnd = UUID.randomUUID().toString().replace("-", "").take(8)
        return "${stamp}_$rnd"
    }

    private fun tagsJson(tags: List<String>): JSONArray = JSONArray().apply { tags.forEach { put(it) } }

    private fun prune(d: File) {
        val now = System.currentTimeMillis()
        val metas = d.listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.name } ?: return
        // Süresi dolmuş kayıtlar
        for (f in metas) {
            if (now - f.lastModified() > MAX_AGE_MS) deleteEntry(f)
        }
        val left = d.listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.name } ?: return
        if (left.size > MAX_ENTRIES) {
            for (f in left.take(left.size - MAX_ENTRIES)) deleteEntry(f)
        }
    }

    private fun deleteEntry(meta: File) {
        try {
            val o = JSONObject(meta.readText())
            if (o.optString("kind") == "image") {
                val jpg = File(meta.parentFile, o.optString("jpg"))
                if (jpg.exists()) jpg.delete()
            }
        } catch (_: Throwable) {
        }
        try {
            meta.delete()
        } catch (_: Throwable) {
        }
    }

    fun enqueueText(
        context: Context,
        topic: String,
        title: String,
        message: String,
        priority: Int = 4,
        tags: List<String> = listOf("shield")
    ): Boolean = synchronized(lock) {
        try {
            val d = dir(context)
            val o = JSONObject().apply {
                put("kind", "text")
                put("topic", topic)
                put("title", title)
                put("message", message)
                put("priority", priority)
                put("tags", tagsJson(tags))
            }
            File(d, newId() + ".json").writeText(o.toString())
            prune(d)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun enqueueImage(
        context: Context,
        topic: String,
        title: String,
        message: String,
        jpeg: ByteArray,
        filename: String,
        priority: Int = 4,
        tags: List<String> = listOf("rotating_light")
    ): Boolean = synchronized(lock) {
        try {
            val d = dir(context)
            val id = newId()
            val jpgName = "$id.jpg"
            File(d, jpgName).writeBytes(jpeg)
            val o = JSONObject().apply {
                put("kind", "image")
                put("topic", topic)
                put("title", title)
                put("message", message)
                put("filename", filename)
                put("jpg", jpgName)
                put("priority", priority)
                put("tags", tagsJson(tags))
            }
            File(d, "$id.json").writeText(o.toString())
            prune(d)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun count(context: Context): Int = synchronized(lock) {
        try {
            dir(context).listFiles { f -> f.name.endsWith(".json") }?.size ?: 0
        } catch (_: Throwable) {
            0
        }
    }

    /** Bekleyen mesajları sırayla gönderir; ilk başarısızlıkta durur (ağ yok sayılır). Gönderilen sayısını döner. */
    suspend fun flush(context: Context): Int = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        var sent = 0
        val metas = synchronized(lock) {
            val d = dir(app)
            prune(d)
            d.listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.name }?.toList() ?: emptyList()
        }
        for (meta in metas) {
            val o = try {
                JSONObject(meta.readText())
            } catch (_: Throwable) {
                deleteEntry(meta)
                continue
            }
            val topic = o.optString("topic", Prefs.topic(app))
            val title = o.optString("title", "Nobetci")
            val message = o.optString("message", "")
            val priority = o.optInt("priority", 4)
            val tags = ArrayList<String>()
            val ta = o.optJSONArray("tags")
            if (ta != null) for (i in 0 until ta.length()) ta.optString(i).takeIf { it.isNotBlank() }?.let { tags.add(it) }
            val useTags = if (tags.isEmpty()) listOf("shield") else tags
            val kind = o.optString("kind", "text")
            val ok: Boolean = if (kind == "image") {
                val jpg = File(meta.parentFile, o.optString("jpg"))
                if (!jpg.exists()) {
                    deleteEntry(meta)
                    continue
                }
                val r = NtfyClient.sendImage(
                    topic = topic,
                    title = title,
                    message = message,
                    jpeg = jpg.readBytes(),
                    filename = o.optString("filename", "foto.jpg"),
                    priority = priority,
                    tags = useTags
                )
                r.isSuccess
            } else {
                NtfyClient.sendText(
                    topic = topic,
                    title = title,
                    message = message,
                    priority = priority,
                    tags = useTags
                ).isSuccess
            }
            if (ok) {
                sent++
                deleteEntry(meta)
            } else {
                // Ağ hâlâ yok: sırayı koru, sonraki turda baştan dene.
                break
            }
        }
        sent
    }
}
