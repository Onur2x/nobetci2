package com.nobetci.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
 * - Geçici ağ hatalarında kısa aralıklarla 3 kez denenir; yine olmazsa çağıran taraf
 *   (GuardService) mesajı [Outbox] kuyruğuna alır.
 */
object NtfyClient {
    private const val BASE = "https://ntfy.sh"
    private const val ATTEMPTS = 3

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
        retry {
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
        retry {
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

    /** 3 deneme: hemen, 1.5 sn sonra, 4 sn sonra. Her deneme kendi connect/read zaman aşımına sahiptir. */
    private suspend fun retry(block: suspend () -> Unit): Result<Unit> {
        var last: Throwable? = null
        for (i in 0 until ATTEMPTS) {
            try {
                block()
                return Result.success(Unit)
            } catch (t: Throwable) {
                last = t
                if (i < ATTEMPTS - 1) {
                    try {
                        delay(if (i == 0) 1500L else 4000L)
                    } catch (_: Throwable) {
                        break
                    }
                }
            }
        }
        return Result.failure(last ?: IllegalStateException("ntfy gönderilemedi"))
    }
}
