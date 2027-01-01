package com.nobetci.app

import android.graphics.SurfaceTexture
import android.view.Surface
import dalvik.system.PathClassLoader
import java.io.File
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy

/**
 * BYD DiLink AVM (360° çevre kamerası) köprüsü — reflection ile.
 *
 * DiLink'te dört çevre kamerası Camera2/CameraX'e görünmez; BYD'nin sistem kütüphanesi
 * /system/framework/bmmcamera.jar içindeki android.hardware.AVMCamera kullanılır.
 *
 * 0.8.0 (Yoldaş Araç 0.15.50'de çalışan yönteme uyarlandı):
 *  - BmmCameraInfo.getCameraId("pano_h") tek bir pano kamerası döndürür; beş görüntü
 *    (kanal 1..5) bu kameranın önizleme yuvalarıdır.
 *  - Kanal 1..4: AVMCamera.addTexture(SurfaceTexture, kanal) + startPreview().
 *  - Kanal 5: setPreviewSize(5120, 960) + addPreviewSurface(Surface, 0) +
 *    startPreview() ("electro" yolu); 5120x960 şerit 4 dilime bölünüp 2x2 mozaik yapılır.
 *  - pano_h yoksa yedek: "rvs"/"rear"/"front" tek kameraları addPreviewSurface ile.
 *  - open(int) statik çağrılır; setEventCallback(proxy) ile ölüm olayları (8, 1002, 1008)
 *    dinlenebilir; setPreviewSize / addPreviewSurface / rmPreviewSurface / setCameraFps
 *    yöntemleri de köprüde vardır.
 */
object BydAvm {

    private const val AVM_NAME = "android.hardware.AVMCamera"
    private const val INFO_NAME = "android.hardware.BmmCameraInfo"
    private const val EVENT_IFACE = "android.hardware.AVMCamera\$IEventCallback"

    val JARS = arrayOf(
        "/system/framework/bmmcamera.jar",
        "/system_ext/framework/bmmcamera.jar",
        "/vendor/framework/bmmcamera.jar"
    )

    /** Kanıtlanmış jar için önce bu, sonra geniş yol. */
    private const val PROVEN_LIB = "/system/lib64"
    private const val WIDE_LIBS = "/system/lib64:/vendor/lib64:/system/lib:/vendor/lib"

    val TAGS = arrayOf("pano_h", "pano_l", "rear", "front", "rvs", "avm:1", "avm:2", "avm:3", "avm:4", "avm:5")

    /** pano_h kamerasının görüntü yuvaları. */
    val CHANNELS: List<Int> = listOf(1, 2, 3, 4, 5)

    /** Kanal → yön adı (Dolphin ölçümü). */
    val CHANNEL_NAMES: Map<Int, String> = mapOf(
        1 to "arka",
        2 to "sol",
        3 to "sağ",
        4 to "ön",
        5 to "pano (4'lü şerit)"
    )

    /** AVMCamera IEventCallback.onEvent ölüm/kapanma kodları. */
    val DEATH_EVENTS: Set<Int> = setOf(8, 1002, 1008)

    const val PREFIX = "avm:"

    @Volatile
    private var avmClass: Class<*>? = null

    @Volatile
    private var infoClass: Class<*>? = null

    @Volatile
    private var loader: ClassLoader? = null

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
            // Yoldaş'taki sıra: önce kanıtlanmış jar + /system/lib64, sonra uygulama sınıf yolu.
            bind(JARS[0], PROVEN_LIB, parent)
        } catch (_: Throwable) {
        }
        if (avmClass == null) {
            try {
                avmClass = Class.forName(AVM_NAME, true, parent)
                loader = parent
                status = "uygulama yükleyicisi"
            } catch (_: Throwable) {
            }
        }
        if (avmClass == null) {
            outer@ for (jar in JARS) {
                if (!File(jar).exists()) continue
                val libs = if (jar == JARS[0]) listOf(WIDE_LIBS) else listOf(WIDE_LIBS, PROVEN_LIB)
                for (lib in libs) {
                    try {
                        bind(jar, lib, parent)
                        break@outer
                    } catch (_: Throwable) {
                    }
                }
            }
        }
        val l = loader
        if (avmClass != null && l != null) {
            try {
                infoClass = Class.forName(INFO_NAME, true, l)
            } catch (_: Throwable) {
            }
        }
        if (avmClass == null) status = "AVMCamera bulunamadı (${jarStatus()})"
        return status
    }

    private fun bind(jar: String, libs: String, parent: ClassLoader) {
        if (!File(jar).exists()) throw IllegalStateException("jar yok")
        val pcl = PathClassLoader(jar, libs, parent)
        val c = Class.forName(AVM_NAME, true, pcl)
        avmClass = c
        loader = pcl
        status = jar
    }

    fun ready(): Boolean {
        if (!initTried) init()
        return avmClass != null
    }

    fun status(): String = status

    fun classLoader(): ClassLoader? = loader ?: avmClass?.classLoader

    private fun newInfo(): Any? {
        val ic = infoClass ?: return null
        return try {
            ic.getDeclaredConstructor().newInstance()
        } catch (_: Throwable) {
            null
        }
    }

    /** BmmCameraInfo.getCameraId(etiket) — Yoldaş statik çağırır; değilse örnek üzerinden dener. */
    fun cameraIdFor(tag: String): Int {
        if (!ready()) return -1
        val ic = infoClass ?: return -1
        return try {
            val m: Method = ic.getMethod("getCameraId", String::class.java)
            val inst = if (Modifier.isStatic(m.modifiers)) null else newInfo()
            val r = m.invoke(inst, tag)
            (r as? Number)?.toInt() ?: -1
        } catch (_: Throwable) {
            -1
        }
    }

    /** Etiket → kamera kimliği eşlemesi (BmmCameraInfo). */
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
        for (tag in tags) {
            val v = cameraIdFor(tag)
            if (v >= 0) out.add(tag to v)
        }
        return out
    }

    /** pano_h kamerası varsa kanallar 1..5; yoksa rvs/rear/front tek kameraları (1=arka, 4=ön). */
    fun channels(): List<Int> {
        if (!ready()) return emptyList()
        if (cameraIdFor("pano_h") >= 0) return CHANNELS
        val out = ArrayList<Int>()
        if (cameraIdFor("rvs") >= 0 || cameraIdFor("rear") >= 0) out.add(1)
        if (cameraIdFor("front") >= 0) out.add(4)
        return out
    }

    /** Kanalın bağlanacağı BmmCameraInfo etiketi. */
    fun tagForChannel(channel: Int): String? {
        if (!ready()) return null
        if (cameraIdFor("pano_h") >= 0) return "pano_h"
        return when (channel) {
            1 -> if (cameraIdFor("rvs") >= 0) "rvs" else if (cameraIdFor("rear") >= 0) "rear" else null
            4 -> if (cameraIdFor("front") >= 0) "front" else null
            else -> null
        }
    }

    /** Eski sürümlerden kalan "avm:N" girişlerini N listesine çevirir (N = kanal). */
    fun selectedIds(prefIds: List<String>): List<Int> =
        prefIds.filter { it.startsWith(PREFIX) }.mapNotNull { it.removePrefix(PREFIX).toIntOrNull() }.distinct()

    /** Otomatik modda denenecek kanallar: pano_h varsa 1..5, yoksa rvs/rear/front eşlemesi. */
    fun resolveIds(): List<Int> = channels()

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

        fun setPreviewSize(w: Int, h: Int): Boolean = try {
            val r = cls.getMethod("setPreviewSize", Integer.TYPE, Integer.TYPE).invoke(cam, w, h)
            (r as? Boolean) != false
        } catch (_: Throwable) {
            false
        }

        /** Yoldaş'ın AVMCamera/NormalCamera yolunda kullandığı yüzey bağlama (slot genelde 0). */
        fun addPreviewSurface(surface: Surface, slot: Int = 0): Boolean = try {
            val r = cls.getMethod("addPreviewSurface", Surface::class.java, Integer.TYPE)
                .invoke(cam, surface, slot)
            (r as? Boolean) != false
        } catch (_: Throwable) {
            false
        }

        fun rmPreviewSurface(surface: Surface, slot: Int = 0) {
            try {
                cls.getMethod("rmPreviewSurface", Surface::class.java, Integer.TYPE).invoke(cam, surface, slot)
            } catch (_: Throwable) {
            }
        }

        fun setCameraFps(fps: Int): Boolean = try {
            val r = cls.getMethod("setCameraFps", Integer.TYPE).invoke(cam, fps)
            r == null || r == true
        } catch (_: Throwable) {
            false
        }

        /** IEventCallback proxy'si; onEvent(?, code) ikinci parametresidir. null = dinlemeyi bırak. */
        fun setEventCallback(cb: ((Int) -> Unit)?): Boolean = try {
            val l = cls.classLoader ?: BydAvm.classLoader()
            val iface = Class.forName(EVENT_IFACE, true, l)
            val proxy = if (cb == null) null else Proxy.newProxyInstance(l, arrayOf(iface)) { p, method, args ->
                when (method.name) {
                    "onEvent" -> {
                        val code = args?.getOrNull(1) as? Int
                        if (code != null) {
                            try {
                                cb(code)
                            } catch (_: Throwable) {
                            }
                        }
                        null
                    }
                    "toString" -> "nobetci-avm-event"
                    "hashCode" -> System.identityHashCode(p)
                    "equals" -> false
                    else -> null
                }
            }
            cls.getMethod("setEventCallback", iface).invoke(cam, proxy)
            true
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
            try {
                setEventCallback(null)
            } catch (_: Throwable) {
            }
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
