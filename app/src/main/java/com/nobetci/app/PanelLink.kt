package com.nobetci.app

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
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
 *   PWA  --(wss, MQTT publish)-->  broker.emqx.io  --(tcp, abone)-->  bu sınıf
 *   bu sınıf  --(ntfy metin mesajı)-->  "Nobetci: Panel testi"  --(ntfy WS)-->  PWA
 * Böylece telefon → araç → panel turu gerçekten ölçülür.
 *
 * Nöbet servisi (GuardService) yaşadığı sürece açıktır; internet yoksa sessizce yeniden dener.
 */
object PanelLink {
    private const val BROKER = "tcp://broker.emqx.io:1883"
    private const val CMD_PREFIX = "nobetci/cmd/"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var client: MqttAsyncClient? = null
    private var linkedTopic: String = ""

    fun cmdTopic(topic: String): String = CMD_PREFIX + topic

    @Synchronized
    fun start(context: Context, topic: String) {
        if (topic.isBlank()) return
        if (client != null && linkedTopic == topic) return
        stopLocked()
        try {
            val app = context.applicationContext
            val clientId = "nobetci-" + topic.takeLast(8) + "-" + UUID.randomUUID().toString().take(6)
            val c = MqttAsyncClient(BROKER, clientId, MemoryPersistence())
            c.setCallback(object : MqttCallbackExtended {
                override fun connectComplete(reconnect: Boolean, serverURI: String?) {
                    try {
                        c.subscribe(cmdTopic(topic), 0)
                    } catch (_: Throwable) {
                    }
                }

                override fun connectionLost(cause: Throwable?) {
                    // automaticReconnect açık; yeniden bağlanınca connectComplete tekrar abone olur.
                }

                override fun messageArrived(t: String?, message: MqttMessage?) {
                    try {
                        handle(app, topic, String(message?.payload ?: ByteArray(0), Charsets.UTF_8))
                    } catch (_: Throwable) {
                    }
                }

                override fun deliveryComplete(token: IMqttDeliveryToken?) {}
            })
            val options = MqttConnectOptions().apply {
                isCleanSession = true
                isAutomaticReconnect = true
                keepAliveInterval = 60
                connectionTimeout = 15
                maxReconnectDelay = 120
            }
            c.connect(options)
            client = c
            linkedTopic = topic
        } catch (t: Throwable) {
            try {
                Prefs.addEvent(context, "Panel köprüsü kurulamadı: ${t.javaClass.simpleName}")
            } catch (_: Throwable) {
            }
            client = null
            linkedTopic = ""
        }
    }

    @Synchronized
    fun stop() {
        stopLocked()
    }

    private fun stopLocked() {
        val c = client
        client = null
        linkedTopic = ""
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
            if (r.isSuccess) Prefs.addEvent(context, "Panel canlılık testi yanıtlandı")
        }
    }
}
