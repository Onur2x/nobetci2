package com.nobetci.app

import android.graphics.SurfaceTexture
import dalvik.system.PathClassLoader
import java.io.File
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * BYD DiLink AVM (360° çevre kamerası) köprüsü — reflection ile.
 *
 * DiLink'te dört çevre kamerası Camera2/CameraX'e görünmez; BYD'nin sistem kütüphanesi
 * /system/framework/bmmcamera.jar içindeki android.hardware.AVMCamera kullanılır.
 * Kanallar (Dolphin'de ölçülen): 1 = arka, 2 = sol, 3 = sağ, 4 = ön, 5 = pano (tüm 360° tek kare).
 *
 * Not: Bu yolun normal uygulama kimliğiyle (untrusted_app) çalışıp çalışmadığı cihaza bağlıdır;
 * SELinux bmmcameraserver binder erişimini reddedebilir. Bu yüzden önce tanılama yapılır.
 */
object BydAvm {

    private const val AVM_NAME = "android.hardware.AVMCamera"
    private const val INFO_NAME = "android.hardware.BmmCameraInfo"

    val JARS = arrayOf(
        "/system/framework/bmmcamera.jar",
        "/system_ext/framework/bmmcamera.jar",
        "/vendor/framework/bmmcamera.jar"
    )
    private val LIBS = arrayOf(
        "/system/lib64:/vendor/lib64",
        "/vendor/lib64:/system/lib64",
        "/system/lib:/vendor/lib"
    )
    val TAGS = arrayOf("avm:1", "avm:2", "avm:3", "avm:4", "avm:5", "pano_h", "pano_l")

    /** Kanal → yön adı (Dolphin ölçümü). */
    val CHANNEL_NAMES: Map<Int, String> = mapOf(
        1 to "arka",
        2 to "sol",
        3 to "sağ",
        4 to "ön",
        5 to "pano (360°)"
    )

    @Volatile
    private var avmClass: Class<*>? = null

    @Volatile
    private var infoClass: Class<*>? = null

    @Volatile
    private var status: String = "denenmedi"

    @Volatile
    private var initTried = false

    fun channelName(id: Int): String = CHANNEL_NAMES[id] ?: "kanal $id"

    fun jarStatus(): String {
        val found = JARS.filter { File(it).exists() }
        return if (found.isEmpty()) "bmmcamera.jar bulunamadı" else found.joinToString(", ")
    }

    /** Kütüphaneyi yükler; sonuç metni döner ("uygulama yükleyicisi" / jar yolu / hata). */
    @Synchronized
    fun init(): String {
        if (avmClass != null) return status
        initTried = true
        val parent = BydAvm::class.java.classLoader
        try {
            avmClass = Class.forName(AVM_NAME, false, parent)
            status = "uygulama yükleyicisi"
        } catch (_: Throwable) {
            outer@ for (jar in JARS) {
                if (!File(jar).exists()) continue
                for (lib in LIBS) {
                    try {
                        val pcl = PathClassLoader(jar, lib, parent)
                        avmClass = Class.forName(AVM_NAME, false, pcl)
                        status = jar
                        break@outer
                    } catch (_: Throwable) {
                    }
                }
            }
        }
        if (avmClass != null) {
            try {
                infoClass = Class.forName(INFO_NAME, false, avmClass!!.classLoader)
            } catch (_: Throwable) {
            }
        }
        if (avmClass == null) status = "AVMCamera bulunamadı (${jarStatus()})"
        return status
    }

    fun ready(): Boolean {
        if (!initTried) init()
        return avmClass != null
    }

    fun status(): String = status

    private fun newInfo(): Any? {
        val ic = infoClass ?: return null
        return try {
            ic.getDeclaredConstructor().newInstance()
        } catch (_: Throwable) {
            null
        }
    }

    /** Etiket → kamera kimliği eşlemesi (BmmCameraInfo). Değer okunamazsa -1. */
    fun tagMap(): List<Pair<String, Int>> {
        if (!ready()) return emptyList()
        val out = ArrayList<Pair<String, Int>>()
        val ic = infoClass ?: return out
        val tags = ArrayList<String>()
        try {
            val m = ic.getMethod("getValidCameraTag")
            val inst = if (Modifier.isStatic(m.modifiers)) null else newInfo()
            val r = m.invoke(inst)
            if (r is Iterable<*>) {
                for (o in r) if (o != null) tags.add(o.toString())
            }
        } catch (_: Throwable) {
        }
        for (t in TAGS) if (!tags.contains(t)) tags.add(t)
        try {
            val m = ic.getMethod("getCameraId", String::class.java)
            val inst = if (Modifier.isStatic(m.modifiers)) null else newInfo()
            for (tag in tags) {
                try {
                    val r = m.invoke(inst, tag)
                    if (r is Number) out.add(tag to r.toInt())
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
        return out
    }

    /** Geçerli kamera kimlikleri: önce etiket eşlemesi, boşsa 0..5 taranır. */
    fun resolveIds(): List<Int> {
        if (!ready()) return emptyList()
        val ids = LinkedHashSet<Int>()
        for ((_, v) in tagMap()) if (v >= 0) ids.add(v)
        if (ids.isEmpty()) for (i in 0..5) ids.add(i)
        return ids.toList()
    }

    /** Prefs.cameraIds içindeki "avm:N" girişlerini N listesine çevirir. */
    fun selectedIds(prefIds: List<String>): List<Int> =
        prefIds.filter { it.startsWith(PREFIX) }.mapNotNull { it.removePrefix(PREFIX).toIntOrNull() }.distinct()

    const val PREFIX = "avm:"

    fun open(id: Int): Camera? {
        if (!ready()) return null
        val cls = avmClass ?: return null
        try {
            val m = cls.getMethod("open", Integer.TYPE)
            val r = m.invoke(null, id)
            if (r != null) return Camera(r, id)
        } catch (_: NoSuchMethodException) {
        } catch (_: Throwable) {
        }
        // Statik open(int) yok ya da null döndü: private kurucu + open() yolu.
        try {
            val ctor: Constructor<*> = cls.getDeclaredConstructor(Integer.TYPE)
            ctor.isAccessible = true
            val obj = ctor.newInstance(id)
            val om: Method = cls.getDeclaredMethod("open")
            om.isAccessible = true
            val b = om.invoke(obj)
            if (b == true) return Camera(obj, id)
        } catch (_: Throwable) {
        }
        return null
    }

    /** Açık bir AVMCamera örneği. */
    class Camera internal constructor(private val cam: Any, val id: Int) {
        private val cls: Class<*> get() = cam.javaClass

        fun addTexture(st: SurfaceTexture, channel: Int): Boolean = try {
            val r = cls.getMethod("addTexture", SurfaceTexture::class.java, Integer.TYPE)
                .invoke(cam, st, channel)
            (r as? Boolean) != false
        } catch (_: Throwable) {
            false
        }

        fun startPreview(): Boolean = try {
            val r = cls.getMethod("startPreview").invoke(cam)
            r == null || r == true
        } catch (_: Throwable) {
            false
        }

        fun stopPreview() {
            try {
                cls.getMethod("stopPreview").invoke(cam)
            } catch (_: Throwable) {
            }
        }

        fun close() {
            stopPreview()
            try {
                cls.getMethod("close").invoke(cam)
            } catch (_: Throwable) {
            }
        }
    }

    /** Hata nedeni için kısa metin (InvocationTargetException'ın nedenini açar). */
    fun brief(t: Throwable?): String {
        if (t == null) return "?"
        val c = if (t is java.lang.reflect.InvocationTargetException) (t.cause ?: t) else t
        val msg = c.message ?: ""
        return (c.javaClass.simpleName + (if (msg.isBlank()) "" else ": " + msg)).take(160)
    }
}
