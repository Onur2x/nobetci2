package com.nobetci.app

import android.content.Context
import android.os.Handler
import android.os.Looper

/**
 * BYD AVM (çevre kamerası) tanılaması: bmmcamera.jar var mı, AVMCamera sınıfı yükleniyor mu,
 * BmmCameraInfo etiket→kimlik tablosu ne, her kanaldan gerçekten kare alınabiliyor mu
 * (open + addTexture + startPreview + EGL okuma)? Alınan deneme kareleri kayıt klasörüne
 * "avm_id<N>_*.jpg" olarak yazılır. Sonuç "Kamera" butonunda gösterilir.
 */
object AvmProbe {

    fun probe(context: Context, onDone: (report: String, working: List<Int>) -> Unit) {
        val app = context.applicationContext
        Thread({
            val sb = StringBuilder()
            var working: List<Int> = emptyList()
            try {
                sb.append("bmmcamera.jar: ").append(BydAvm.jarStatus()).append('\n')
                val st = BydAvm.init()
                sb.append("AVMCamera: ").append(if (BydAvm.ready()) "yüklendi ($st)" else "YÜKLENEMEDİ ($st)").append('\n')
                if (BydAvm.ready()) {
                    val tags = BydAvm.tagMap()
                    if (tags.isEmpty()) {
                        sb.append("BmmCameraInfo: etiket tablosu okunamadı\n")
                    } else {
                        sb.append("Etiketler: ").append(tags.joinToString(", ") { "${it.first}→${it.second}" }).append('\n')
                    }
                    val ids = BydAvm.resolveIds().take(6)
                    sb.append("Denenen kanallar: ").append(ids.joinToString(", ")).append('\n')
                    val okList = ArrayList<Int>()
                    for (id in ids) {
                        val r = AvmEglReader.capture(id, 3500L, 70)
                        val name = BydAvm.channelName(id)
                        val jpg = r.jpeg
                        if (jpg != null) {
                            okList.add(id)
                            val saved = Storage.saveJpeg(app, jpg, "avm_id$id")
                            sb.append("  id=$id ($name): KARE OK ${jpg.size} B ${r.ms} ms slot=${r.slot}")
                            if (saved != null) sb.append(" → $saved")
                            sb.append('\n')
                        } else {
                            sb.append("  id=$id ($name): HATA ${r.error ?: "bilinmiyor"} (${r.ms} ms)\n")
                        }
                    }
                    working = okList
                    sb.append(if (okList.isEmpty()) "Sonuç: AVM kameralarından kare alınamadı" else "Çalışan kanallar: ${okList.joinToString(", ")}")
                } else {
                    sb.append("Sonuç: bu cihazda BYD AVM kütüphanesi yok (normal telefon olabilir)")
                }
            } catch (t: Throwable) {
                sb.append("Tanılama hatası: ").append(BydAvm.brief(t))
            }
            val text = sb.toString().trimEnd()
            Handler(Looper.getMainLooper()).post { onDone(text, working) }
        }, "nobetci-avm-probe").start()
    }
}
