package com.nobetci.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Ücretsiz ntfy.sh kanalı üzerinden uyarı gönderir.
 * - Metin uyarıları JSON olarak yayınlanır (Türkçe karakterler güvenle gider).
 * - Fotoğraflı uyarılar PUT ile ek olarak yüklenir; başlıklar ASCII tutulur.
 */
object NtfyClient {
    private const val BASE = "https://ntfy.sh"

    /** Canlı PWA paneli (GitHub Pages). Konu bağlantıda #t=<konu> olarak gider; panel açılınca kendiliğinden bağlanır. */
    const val PANEL_BASE = "https://onur2x.github.io/nobetci2/"

    fun panelUrl(topic: String): String = PANEL_BASE + "#t=" + topic
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    suspend fun sendText(
        topic: String,
        title: String,
        message: String,
        priority: Int = 4,
        tags: List<String> = listOf("shield")
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JSONObject().apply {
                put("topic", topic)
                put("title", title)
                put("message", message)
                put("priority", priority)
                put("tags", JSONArray(tags))
                put("cache", "yes")
                // Bildirime dokununca telefon tarayıcısında canlı panel açılır (konu gömülü).
                put("click", panelUrl(topic))
            }
            val request = Request.Builder()
                .url(BASE)
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("ntfy HTTP ${response.code}")
            }
        }
    }

    suspend fun sendImage(
        topic: String,
        title: String,
        message: String,
        jpeg: ByteArray,
        filename: String,
        priority: Int = 4,
        tags: List<String> = listOf("rotating_light")
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder()
                .url("$BASE/$topic")
                .put(jpeg.toRequestBody("image/jpeg".toMediaType()))
                .header("Filename", filename)
                .header("Title", title)
                .header("Message", message)
                .header("Priority", priority.toString())
                .header("Tags", tags.joinToString(","))
                .header("Cache", "no")
                .header("Click", panelUrl(topic))
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("ntfy HTTP ${response.code}")
            }
        }
    }
}
