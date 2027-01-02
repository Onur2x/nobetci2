package com.nobetci.app

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

/**
 * Nöbet sürerken varsayılan ağın durumunu izler ve yalnızca önemli değişimleri
 * "Son Olaylar"a yazar: internet var / internet yok / ağ koptu / ağ değişti.
 *
 * Amaç: araç kapanınca bağlantının neden gittiğini araçta kanıtlayabilmek.
 * - "Ağ koptu (LTE)" ya da "İnternet yok (LTE)" görünüyorsa uygulama yaşıyor, ağ/modemin
 *   bağlantısı kesilmiş demektir.
 * - Servis yeniden başlayınca "arada X dk kapalıydı" satırı çıkıyorsa sistem uygulamayı
 *   (ya da tüm baş üniteyi) durdurmuş, bekçi alarmı geri getirmiş demektir.
 */
object NetWatch {
    private var appContext: Context? = null
    private var callback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var current: Network? = null
    @Volatile
    private var label: String = "bilinmiyor"
    @Volatile
    private var validated: Boolean = false

    fun label(): String = when {
        current == null -> "ağ yok"
        validated -> label
        else -> "$label (internet yok)"
    }

    @Synchronized
    fun start(context: Context) {
        if (callback != null) return
        val app = context.applicationContext
        appContext = app
        val manager = app.getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val old = current
                val l = labelOf(manager, network)
                current = network
                label = l
                validated = false
                if (old != null && old != network) log("Ağ değişti: $l")
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (current != null && network != current) return
                val first = current == null
                if (first) current = network
                val l = labelOf(manager, network)
                val nowValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                val labelChanged = l != label
                val stateChanged = nowValidated != validated
                label = l
                if (first || labelChanged || stateChanged) {
                    validated = nowValidated
                    if (nowValidated) log("İnternet var ($l)")
                    else log("İnternet yok ($l)")
                }
            }

            override fun onLost(network: Network) {
                if (network != current) return
                val old = label
                current = null
                validated = false
                label = "yok"
                log("Ağ koptu ($old)")
            }
        }
        try {
            manager.registerDefaultNetworkCallback(cb)
            callback = cb
        } catch (_: Throwable) {
            callback = null
        }
    }

    @Synchronized
    fun stop() {
        val cb = callback ?: return
        callback = null
        try {
            appContext?.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb)
        } catch (_: Throwable) {
        }
        current = null
        validated = false
        label = "bilinmiyor"
    }

    private fun labelOf(manager: ConnectivityManager, network: Network): String {
        val caps = try {
            manager.getNetworkCapabilities(network)
        } catch (_: Throwable) {
            null
        } ?: return "ağ"
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "LTE"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "kablo"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            else -> "ağ"
        }
    }

    private fun log(text: String) {
        val app = appContext ?: return
        try {
            Prefs.addEvent(app, text)
            app.sendBroadcast(Intent(GuardService.ACTION_EVENT).setPackage(app.packageName))
        } catch (_: Throwable) {
        }
    }
}
