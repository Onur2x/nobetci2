package com.nobetci.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import androidx.core.content.ContextCompat
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Araç konumu (uyarı ve canlılık mesajlarına eklenir). Baş ünitede GPS/GNSS çipi varsa
 * LocationManager üzerinden son bilinen konum alınır; yoksa ağ (network) sağlayıcısı denenir.
 * Tüm çağrılar bloke edebilir; yalnızca arka plan (IO) iş parçacığından çağrılmalıdır.
 * Mesajlar ntfy başlıklarında (ASCII zorunlu) da kullanıldığından çıktı ASCII tutulur.
 */
object LocationHelper {

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun lm(context: Context): LocationManager? =
        context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager

    fun isEnabled(context: Context): Boolean {
        val m = lm(context) ?: return false
        return try {
            m.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                m.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        } catch (_: Throwable) {
            false
        }
    }

    /** son bilinen konum (tüm sağlayıcıların en yenisi). */
    fun lastKnown(context: Context): Location? {
        if (!hasPermission(context)) return null
        val m = lm(context) ?: return null
        var best: Location? = null
        val providers = try {
            m.getProviders(true)
        } catch (_: Throwable) {
            emptyList()
        }
        for (p in providers) {
            val loc = try {
                m.getLastKnownLocation(p)
            } catch (_: Throwable) {
                null
            }
            if (loc != null && (best == null || loc.time > best.time)) best = loc
        }
        return best
    }

    /** Kısa süre taze konum bekler (GPS/network tek seferlik). Gelmezse son bilineni döner. */
    fun current(context: Context, timeoutMs: Long = 2500L): Location? {
        if (!hasPermission(context)) return null
        val m = lm(context) ?: return null
        var best = lastKnown(context)
        val want = ArrayList<String>()
        try {
            if (m.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) want.add(LocationManager.NETWORK_PROVIDER)
            if (m.isProviderEnabled(LocationManager.GPS_PROVIDER)) want.add(LocationManager.GPS_PROVIDER)
        } catch (_: Throwable) {
        }
        // Ağ sağlayıcısı hızlı, GPS soğukken yavaş: her biri için ayrı süre tanıma yerine toplam süre.
        val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(500L)
        for (p in want) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) break
            val fresh = requestSingle(m, p, left)
            if (fresh != null && (best == null || fresh.time > best.time)) best = fresh
            // Taze ve yeterli doğruluktaki (<=100 m) konumda ek sağlayıcıyı bekleme.
            if (fresh != null && fresh.accuracy <= 100f) break
        }
        return best
    }

    private fun requestSingle(m: LocationManager, provider: String, timeoutMs: Long): Location? {
        val latch = CountDownLatch(1)
        val holder = arrayOfNulls<Location>(1)
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                holder[0] = location
                latch.countDown()
            }
        }
        return try {
            m.requestSingleUpdate(provider, listener, Looper.getMainLooper())
            try {
                if (latch.await(timeoutMs.coerceAtLeast(100L), TimeUnit.MILLISECONDS)) holder[0] else null
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                null
            } finally {
                try {
                    m.removeUpdates(listener)
                } catch (_: Throwable) {
                }
            }
        } catch (_: SecurityException) {
            null
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Mesaja eklenecek konum satırı: "Konum: 41.00820, 28.97840 - https://maps.google.com/?q=..."
     * Konum ayarı kapalıysa null; izin yoksa ya da konum bulunamazsa kısa neden döner.
     */
    fun forMessage(context: Context, timeoutMs: Long = 2500L): String? {
        if (!Prefs.locationEnabled(context)) return null
        if (!hasPermission(context)) return "Konum: izin yok"
        if (!isEnabled(context)) {
            val last = lastKnown(context)
            return if (last != null) format(last) else "Konum: kapali (konum servisi kapali)"
        }
        val loc = current(context, timeoutMs)
        return if (loc != null) format(loc) else "Konum: bulunamadi"
    }

    fun format(loc: Location): String {
        val lat = String.format(Locale.US, "%.5f", loc.latitude)
        val lon = String.format(Locale.US, "%.5f", loc.longitude)
        return "Konum: $lat, $lon - https://maps.google.com/?q=$lat,$lon"
    }

    /** Tanılama satırı (ayarlar/tanılama için kısa açıklama). */
    fun describe(context: Context): String {
        val perm = hasPermission(context)
        val en = isEnabled(context)
        val lk = lastKnown(context)
        return "izin=${if (perm) "açık" else "kapalı"}, servis=${if (en) "açık" else "kapalı"}, son=${lk?.let { format(it) } ?: "yok"}"
    }
}
