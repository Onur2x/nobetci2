package com.nobetci.app

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.eclipse.paho.client.mqttv3.IMqttActionListener
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.IMqttToken
import org.eclipse.paho.client.mqttv3.MqttAsyncClient
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import java.util.UUID

/**
 * Panel canlılık testi köprüsü.
 *
 * PWA, ntfy.sh'ye tarayıcıdan yayın yapamaz (ntfy.sh Origin/Referer/Sec-Fetch başlıklı
 * istekleri engeller). Bu yüzden test isteği ücretsiz genel MQTT aktarıcısı üzerinden gelir:
 *   PWA  --(wss, MQTT publish)-->  broker.emqx.io  --(wss/tcp, abone)-->  bu sınıf
 *   bu sınıf  --(ntfy metin mesajı)-->  "Nobetci: Panel testi"  --(ntfy WS)-->  PWA
 * Böylece telefon → araç → panel turu gerçekten ölçülür.
 *
 * Bağlantı yönetimi kendi kendine çalışan bir döngüyle yapılır: ilk bağlantı başarısız olursa
 * (araç yeni açıldı, LTE henüz gelmedi, DNS/geçici ağ hatası) veya bağlantı koparsa 4 sn'den
 * 60 sn'ye kadar artan bekleme ile yeniden denenir. Önce PWA'nın da kullandığı WSS yolu
 * (broker.emqx.io:8084/mqtt), olmazsa TCP (1883) denenir. Bağlanınca "nobetci/cmd/<konu>"
 * konusuna abone olur. Durum değişiklikleri "Son Olaylar"a yazılır; böylece araçta tanı
 * yapılabilir. Nöbet servisi (GuardService) yaşadığı sürece açıktır.
 */
object PanelLink {
    private const val WSS = "wss://broker.emqx.io:8084/mqtt"
    private const val TCP = "tcp://broker.emqx.io:1883"
    private const val CMD_PREFIX = "nobetci/cmd/"
    private const val CONNECT_WAIT_MS = 15_000L
    private const val IDLE_POLL_MS = 2_000L
    private const val MIN_BACKOFF_MS = 4_000L
    private const val MAX_BACKOFF_MS = 60_000L
    private const val EVENT_MIN_INTERVAL_MS = 5 * 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()

    private var appContext: Context? = null
    @Volatile
    private var desiredTopic: String = ""
    private var loopJob: Job? = null

    @Volatile
    private var client: MqttAsyncClient? = null
    /** Bağlanma + aboneliği tamamlanmış etkin istemci (eski istemcinin gecikmiş geri çağrılarına karşı). */
    @Volatile
    private var readyClient: MqttAsyncClient? = null
    @Volatile
    private var connected: Boolean = false
    @Volatile
    private var subscribed: Boolean = false
    @Volatile
    private var lastState: String = ""

    @Volatile
    private var attempt = 0
    /** Ağ geri geldiğinde / bekçi turunda bekleme süresini kesmek için (birleştirilmiş uyandırma). */
    private val wake = Channel<Unit>(Channel.CONFLATED)
    @Volatile
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val eventLock = Any()
    private var lastEventText: String = ""
    private var lastEventAtMs: Long = 0L

    fun cmdTopic(topic: String): String = CMD_PREFIX + topic

    @Synchronized
    fun start(context: Context, topic: String) {
        if (topic.isBlank()) return
        val app = context.applicationContext
        appContext = app
        if (desiredTopic == topic && loopJob?.isActive == true) return
        desiredTopic = topic
        loopJob?.cancel()
        attempt = 0
        drainWake()
        ensureNetworkCallback(app)
        loopJob = scope.launch { runLoop(topic) }  // CoroutineScope alıcısı: isActive için
    }

    /** Ağ değiştiğinde ya da bekçi turunda çağrılır: artan bekleme süresini kes, hemen yeniden dene. */
    fun nudge() {
        if (desiredTopic.isBlank()) return
        val c = client
        if (c != null && readyClient === c && connected && subscribed) return
        attempt = 0
        wake.trySend(Unit)
    }

    @Synchronized
    fun stop() {
        desiredTopic = ""
        loopJob?.cancel()
        loopJob = null
        unregisterNetworkCallback()
        drainWake()
        closeCurrent()
        connected = false
        subscribed = false
        lastState = ""
        attempt = 0
    }

    /** Ayarlar ekranındaki kısa durum: "bağlı (WSS)" / "bağlanıyor" / "kapalı". */
    fun statusText(): String {
        val c = client
        return when {
            desiredTopic.isBlank() -> "kapalı"
            c != null && readyClient === c && connected && subscribed -> lastState.ifBlank { "bağlı" }
            else -> "bağlanıyor"
        }
    }

    private suspend fun CoroutineScope.runLoop(topic: String) {
        var backoff = MIN_BACKOFF_MS
        while (isActive) {
            if (desiredTopic != topic) break
            val c = client
            if (c != null && readyClient === c && connected && subscribed) {
                delay(IDLE_POLL_MS)
                backoff = MIN_BACKOFF_MS
                attempt = 0
                continue
            }
            // Yarım kalan / kopmuş istemciyi kapat, sıfırdan dene.
            closeCurrent()
            val uri = if (attempt % 2 == 0) WSS else TCP
            attempt++
            val err = connectAndWait(topic, uri)
            if (err == null) {
                backoff = MIN_BACKOFF_MS
                continue
            }
            if (desiredTopic != topic) break
            // logEvent aynı metni 5 dakikada bir yazar; hata tekrarında olay listesi dolmaz.
            logEvent("Panel köprüsü kurulamadı (${scheme(uri)}): $err")
            // Bekleme sırasında ağ gelirse (LTE geri geldi / Wi-Fi bağlandı) veya nudge gelirse
            // süre dolmasını beklemeden hemen dene.
            withTimeoutOrNull(backoff) { wake.receive() }
            backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
        }
    }

    private fun drainWake() {
        while (wake.tryReceive().isSuccess) {
            // eski uyandırma sinyallerini temizle
        }
    }

    /**
     * Varsayılan ağın geri gelmesini izler (araç LTE'si kapsama dışına çıkıp döndüğünde
     * ya da Wi-Fi'ye geçildiğinde 60 sn'lik beklemeyi beklemeden bağlanmayı dener).
     */
    private fun ensureNetworkCallback(app: Context) {
        if (networkCallback != null) return
        try {
            val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    nudge()
                }
            }
            cm.registerDefaultNetworkCallback(cb)
            networkCallback = cb
        } catch (_: Throwable) {
        }
    }

    private fun unregisterNetworkCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        try {
            appContext?.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb)
        } catch (_: Throwable) {
        }
    }

    /**
     * Tek bir bağlanma denemesi: bağlantı + abonelik tamamlanınca null, hata/zaman aşımında
     * kısa açıklama döner. [client] çağrı sırasında kurulur; başarısızlıkta çağıran kapatır.
     */
    private suspend fun connectAndWait(topic: String, uri: String): String? {
        val app = appContext ?: return "uygulama bağlamı yok"
        // Başarılı sonuç boş metin ("") ile bildirilir; null yalnızca "zaman aşımı" demektir.
        val result = CompletableDeferred<String>()
        val c: MqttAsyncClient = try {
            val clientId = "nobetci-" + topic.takeLast(8) + "-" + UUID.randomUUID().toString().take(6)
            MqttAsyncClient(uri, clientId, MemoryPersistence())
        } catch (t: Throwable) {
            return "istemci oluşturulamadı: ${describe(t)}"
        }
        fun isCurrent(): Boolean = client === c
        c.setCallback(object : MqttCallbackExtended {
            override fun connectComplete(reconnect: Boolean, serverURI: String?) {
                if (!isCurrent()) {
                    result.complete("durdu")
                    return
                }
                // Bağlandı: abone ol. Abonelik tamamlanmadan "hazır" sayma.
                try {
                    c.subscribe(cmdTopic(topic), 0, null, object : IMqttActionListener {
                        override fun onSuccess(asyncActionToken: IMqttToken?) {
                            if (!isCurrent()) {
                                result.complete("durdu")
                                return
                            }
                            connected = true
                            subscribed = true
                            readyClient = c
                            lastState = "bağlı (${scheme(uri)})"
                            logEvent("Panel köprüsü bağlandı (${scheme(uri)})")
                            result.complete("")
                        }

                        override fun onFailure(asyncActionToken: IMqttToken?, exception: Throwable?) {
                            result.complete("abonelik başarısız: ${describe(exception)}")
                        }
                    })
                } catch (t: Throwable) {
                    result.complete("abonelik hatası: ${describe(t)}")
                }
            }

            override fun connectionLost(cause: Throwable?) {
                if (!isCurrent()) return
                connected = false
                subscribed = false
                if (readyClient === c) readyClient = null
                lastState = "bağlantı koptu, yeniden deneniyor"
                if (!result.isCompleted) {
                    result.complete("bağlantı kesildi: ${describe(cause)}")
                } else {
                    logEvent("Panel köprüsü koptu: ${describe(cause)}")
                }
            }

            override fun messageArrived(t: String?, message: MqttMessage?) {
                if (!isCurrent()) return
                try {
                    handle(app, topic, String(message?.payload ?: ByteArray(0), Charsets.UTF_8))
                } catch (_: Throwable) {
                }
            }

            override fun deliveryComplete(token: IMqttDeliveryToken?) {}
        })
        synchronized(lock) {
            if (desiredTopic != topic) {
                try {
                    c.close()
                } catch (_: Throwable) {
                }
                return "durdu"
            }
            client = c
            readyClient = null
            connected = false
            subscribed = false
            lastState = "bağlanıyor (${scheme(uri)})"
        }
        val options = MqttConnectOptions().apply {
            isCleanSession = true
            // Kendi döngümüz yeniden bağlanır; Paho'nun otomatik yeniden bağlanması yalnızca
            // daha önce kurulmuş bağlantı kopunca çalışır, ilk bağlantı hatasını denemez.
            isAutomaticReconnect = false
            keepAliveInterval = 30
            connectionTimeout = 10
        }
        try {
            c.connect(options, null, object : IMqttActionListener {
                override fun onSuccess(asyncActionToken: IMqttToken?) {
                    // Asıl hazır durumu connectComplete + subscribe sonucunda belirlenir.
                }

                override fun onFailure(asyncActionToken: IMqttToken?, exception: Throwable?) {
                    result.complete("bağlanamadı: ${describe(exception)}")
                }
            })
        } catch (t: Throwable) {
            result.complete("bağlanamadı: ${describe(t)}")
        }
        return try {
            val res = withTimeoutOrNull(CONNECT_WAIT_MS) { result.await() }
            when {
                res == null -> "zaman aşımı"
                res.isEmpty() -> null
                else -> res
            }
        } catch (t: Throwable) {
            "bekleme hatası: ${describe(t)}"
        }
    }

    private fun closeCurrent() {
        val c = synchronized(lock) {
            val old = client
            client = null
            readyClient = null
            old
        }
        connected = false
        subscribed = false
        if (c != null) {
            try {
                if (c.isConnected) c.disconnectForcibly(0, 500)
            } catch (_: Throwable) {
            }
            try {
                c.close()
            } catch (_: Throwable) {
            }
        }
    }

    private fun handle(context: Context, topic: String, payload: String) {
        val p = payload.trim()
        if (!p.startsWith("ping")) return
        val nonce = p.removePrefix("ping").trimStart(':', ' ', '-').trim().take(64)
        if (nonce.isEmpty()) return
        scope.launch {
            // Yanıt ntfy'den gider; PWA aynı nonce'lu "Panel testi" mesajını canlı akıştan bekler.
            val r = NtfyClient.sendText(
                topic,
                "Nobetci: Panel testi",
                "Arac yanit verdi (canli). Test: $nonce",
                priority = 2,
                tags = listOf("shield")
            )
            if (r.isSuccess) {
                Prefs.addEvent(context, "Panel canlılık testi yanıtlandı")
            } else {
                logEvent("Panel testi yanıtı ntfy'ye gönderilemedi: ${describe(r.exceptionOrNull())}")
            }
            notifyUi(context)
        }
    }

    private fun describe(t: Throwable?): String {
        if (t == null) return "bilinmeyen hata"
        val msg = t.message?.trim().orEmpty()
        val name = t.javaClass.simpleName
        return (if (msg.isEmpty()) name else "$name: $msg").take(120)
    }

    private fun scheme(uri: String): String = if (uri.startsWith("wss")) "WSS" else "TCP"

    private fun logEvent(text: String) {
        val app = appContext ?: return
        val now = System.currentTimeMillis()
        synchronized(eventLock) {
            if (text == lastEventText && now - lastEventAtMs < EVENT_MIN_INTERVAL_MS) return
            lastEventText = text
            lastEventAtMs = now
        }
        try {
            Prefs.addEvent(app, text.take(220))
            notifyUi(app)
        } catch (_: Throwable) {
        }
    }

    private fun notifyUi(context: Context) {
        try {
            context.sendBroadcast(Intent(GuardService.ACTION_EVENT).setPackage(context.packageName))
        } catch (_: Throwable) {
        }
    }
}
