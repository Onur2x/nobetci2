package com.nobetci.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat

/**
 * Cihazdaki kameraların neden görünmediğini anlamak için tanılama.
 * Camera2 listesi, eski (legacy) API, izinler ve her kamerayı gerçekten açma denemesini raporlar.
 * Sonuç "Son Olaylar"a da yazılır; araçtan alınan rapor uygulamanın hangi kamera yolunu
 * kullanabileceğini belirler.
 */
object CameraProbe {

    fun probe(context: Context, cameraXCount: Int, onDone: (String) -> Unit) {
        val sb = StringBuilder()
        val pm = context.packageManager
        sb.append("Sistemde kamera: ").append(if (pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) "var" else "YOK")
        sb.append(" (ön: ").append(if (pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT)) "var" else "yok").append(")\n")
        val perm = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        sb.append("Kamera izni: ").append(if (perm) "açık" else "KAPALI").append('\n')
        sb.append("CameraX kamera sayısı: ").append(cameraXCount).append('\n')

        val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        if (cm == null) {
            sb.append("CameraManager servisi YOK\n")
            onDone(sb.toString())
            return
        }
        val ids: List<String> = try {
            cm.cameraIdList.toList()
        } catch (t: Throwable) {
            sb.append("CameraManager listesi hata: ").append(t.javaClass.simpleName).append(": ").append(t.message).append('\n')
            emptyList()
        }
        sb.append("Camera2 kamera sayısı: ").append(ids.size).append('\n')
        for (id in ids) {
            try {
                val ch = cm.getCameraCharacteristics(id)
                val facing = when (ch.get(CameraCharacteristics.LENS_FACING)) {
                    CameraCharacteristics.LENS_FACING_FRONT -> "ön"
                    CameraCharacteristics.LENS_FACING_BACK -> "arka"
                    CameraCharacteristics.LENS_FACING_EXTERNAL -> "harici"
                    else -> "?"
                }
                val level = when (ch.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)) {
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
                    else -> "?"
                }
                sb.append("  #").append(id).append(": ").append(facing).append(", ").append(level).append('\n')
            } catch (t: Throwable) {
                sb.append("  #").append(id).append(": okunamadı (").append(t.javaClass.simpleName).append(")\n")
            }
        }
        try {
            @Suppress("DEPRECATION")
            val legacy = android.hardware.Camera.getNumberOfCameras()
            sb.append("Eski (legacy) API kamera sayısı: ").append(legacy).append('\n')
        } catch (t: Throwable) {
            sb.append("Eski (legacy) API hata: ").append(t.javaClass.simpleName).append('\n')
        }

        if (ids.isEmpty()) {
            onDone(sb.toString().trimEnd())
            return
        }

        // Her kamerayı açmayı dene (en fazla 5 sn); sonuçları rapora ekle.
        val lock = Any()
        val results = LinkedHashMap<String, String>()
        var pending = ids.size
        var finished = false
        val main = Handler(Looper.getMainLooper())
        val startAt = SystemClock.elapsedRealtime()

        fun complete(id: String, text: String) {
            val done = synchronized(lock) {
                if (results.containsKey(id)) return
                results[id] = text
                pending -= 1
                pending <= 0 && !finished
            }
            if (done) {
                synchronized(lock) {
                    if (finished) return
                    finished = true
                }
                main.postDelayed({
                    val out = StringBuilder(sb)
                    out.append("Açma denemesi:\n")
                    for (id2 in ids) out.append("  #").append(id2).append(": ").append(results[id2] ?: "yanıt yok").append('\n')
                    onDone(out.toString().trimEnd())
                }, 150)
            }
        }

        main.postDelayed({
            synchronized(lock) {
                if (finished) return@postDelayed
                finished = true
            }
            val out = StringBuilder(sb)
            out.append("Açma denemesi:\n")
            for (id2 in ids) out.append("  #").append(id2).append(": ").append(results[id2] ?: "zaman aşımı").append('\n')
            onDone(out.toString().trimEnd())
        }, 5000)

        for (id in ids) {
            try {
                cm.openCamera(id, ContextCompat.getMainExecutor(context), object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        try {
                            camera.close()
                        } catch (_: Throwable) {
                        }
                        complete(id, "açıldı (${SystemClock.elapsedRealtime() - startAt} ms)")
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        try {
                            camera.close()
                        } catch (_: Throwable) {
                        }
                        complete(id, "bağlantı kesildi")
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        try {
                            camera.close()
                        } catch (_: Throwable) {
                        }
                        complete(id, "hata kodu $error")
                    }
                })
            } catch (t: Throwable) {
                complete(id, "istisna ${t.javaClass.simpleName}: ${t.message ?: ""}".take(120))
            }
        }
    }
}
