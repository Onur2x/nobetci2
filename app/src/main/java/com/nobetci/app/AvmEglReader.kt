package com.nobetci.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Surface
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * BYD AVMCamera önizlemesinden kare okur: SurfaceTexture (GL_TEXTURE_EXTERNAL_OES) →
 * EGL shader → glReadPixels RGBA → dikey çevirme → 640x480 Bitmap JPEG.
 *
 * 0.8.0 (Yoldaş Araç 0.15.50 çalışan yolu):
 *  - Kamera kimliği BmmCameraInfo.getCameraId("pano_h") ile alınır (kanal numarası değil).
 *  - Kanal 1..4: addTexture(SurfaceTexture, kanal) + startPreview().
 *  - Kanal 5: "electro" yolu — setPreviewSize(5120, 960) + addPreviewSurface(Surface, 0) +
 *    startPreview(); gelen 5120x960 şerit 4 dilime bölünüp 2x2 mozaik olarak okunur.
 *  - pano_h yoksa "rvs"/"rear"/"front" tek kamerası addPreviewSurface(Surface, 0) ile.
 * Tüm EGL çağrıları tek bir GL iş parçacığında yapılır. Her yakalama kamerayı açar,
 * kareyi alır, kapatır; böylece kanallar sırayla güvenle okunur.
 */
object AvmEglReader {

    const val FRAME_W = 640
    const val FRAME_H = 480
    const val STRIP_W = 5120
    const val STRIP_H = 960
    const val STRIP_SLICES = 4

    private const val GL_TEXTURE_EXTERNAL_OES = 0x8D65
    private const val EGL_OPENGL_ES2_BIT = 4
    private const val EGL_CONTEXT_CLIENT_VERSION = 0x3098

    private const val VS =
        "attribute vec2 aPos;\n" +
            "attribute vec2 aTex;\n" +
            "uniform mat4 uM;\n" +
            "varying vec2 vTex;\n" +
            "void main() {\n" +
            "  gl_Position = vec4(aPos, 0.0, 1.0);\n" +
            "  vTex = (uM * vec4(aTex, 0.0, 1.0)).xy;\n" +
            "}\n"
    private const val FS =
        "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float;\n" +
            "uniform samplerExternalOES s;\n" +
            "varying vec2 vTex;\n" +
            "void main() {\n" +
            "  gl_FragColor = texture2D(s, vTex);\n" +
            "}\n"

    class Result(
        val jpeg: ByteArray?,
        val slot: Int,
        val ms: Long,
        val error: String?,
        val path: String? = null
    ) {
        val ok: Boolean get() = jpeg != null
    }

    /** Kanal (1..5) için tek kare yakalar. Hata durumunda jpeg null, error kısa açıklamadır. */
    fun capture(channel: Int, timeoutMs: Long = 5000L, quality: Int = 72, rotationDegrees: Int = 0): Result {
        val t0 = System.currentTimeMillis()
        BydAvm.init()
        if (!BydAvm.ready()) {
            return Result(null, -1, 0, "AVMCamera yok: ${BydAvm.status()}", null)
        }
        return try {
            glThreadte {
                captureOnGl(channel, timeoutMs, quality, rotationDegrees, t0)
            }
        } catch (t: Throwable) {
            Result(null, -1, System.currentTimeMillis() - t0, BydAvm.brief(t), null)
        }
    }

    private fun captureOnGl(channel: Int, timeoutMs: Long, quality: Int, rotationDegrees: Int, t0: Long): Result {
        val reader = GlReader()
        var cam: BydAvm.Camera? = null
        var surface: Surface? = null
        var slot = -1
        var path: String? = null
        try {
            reader.setup()
            val tag = BydAvm.tagForChannel(channel)
                ?: return Result(null, -1, System.currentTimeMillis() - t0, "kanal $channel için kamera etiketi yok", null)
            val camId = BydAvm.cameraIdFor(tag)
            if (camId < 0) {
                return Result(null, -1, System.currentTimeMillis() - t0, "getCameraId(\"$tag\") < 0", null)
            }
            cam = BydAvm.open(camId)
                ?: return Result(null, -1, System.currentTimeMillis() - t0, "open($camId) başarısız ($tag)", null)
            var lastEvent = 0
            cam.setEventCallback { code -> if (code in BydAvm.DEATH_EVENTS) lastEvent = code }
            val pano = tag == "pano_h"
            val strip = pano && channel == 5
            val started: Boolean
            if (strip) {
                // "electro" yolu: 5120x960 şerit tek Surface'e akar; 4 dilim 2x2 mozaik okunur.
                reader.setBufferSize(STRIP_W, STRIP_H)
                cam.setPreviewSize(STRIP_W, STRIP_H)
                val s = Surface(reader.surfaceTexture())
                surface = s
                if (!cam.addPreviewSurface(s, 0)) {
                    return Result(null, -1, System.currentTimeMillis() - t0, "addPreviewSurface(şerit) reddedildi", null)
                }
                slot = 0
                path = "serit addPreviewSurface(0) ${STRIP_W}x$STRIP_H"
                started = cam.startPreview()
            } else if (pano) {
                reader.setBufferSize(1280, 960)
                val slots = LinkedHashSet<Int>().apply {
                    add(channel)
                    for (s in 1..5) add(s)
                }
                for (s in slots) {
                    if (cam.addTexture(reader.surfaceTexture(), s)) {
                        slot = s
                        path = "addTexture($s)"
                        break
                    }
                }
                if (slot < 0) {
                    // addTexture reddedilirse YolKamerasi'ndaki addPreviewSurface yolu.
                    cam.setPreviewSize(1280, 960)
                    val s = Surface(reader.surfaceTexture())
                    surface = s
                    if (!cam.addPreviewSurface(s, 0)) {
                        return Result(null, -1, System.currentTimeMillis() - t0, "addTexture/addPreviewSurface reddedildi (kanal $channel)", null)
                    }
                    slot = 0
                    path = "addPreviewSurface(0) 1280x960"
                }
                started = cam.startPreview()
            } else {
                // pano_h yok: rvs/rear/front tek kamerası (YolKamerasi yolu).
                val w = if (tag == "rvs") 768 else 1280
                val h = if (tag == "rvs") 480 else 960
                reader.setBufferSize(w, h)
                cam.setPreviewSize(w, h)
                val s = Surface(reader.surfaceTexture())
                surface = s
                if (!cam.addPreviewSurface(s, 0)) {
                    return Result(null, -1, System.currentTimeMillis() - t0, "addPreviewSurface reddedildi ($tag)", null)
                }
                slot = 0
                path = "addPreviewSurface(0) ${w}x$h"
                started = cam.startPreview()
            }
            if (!started) {
                val ev = if (lastEvent != 0) ", olay=$lastEvent" else ""
                return Result(null, slot, System.currentTimeMillis() - t0, "startPreview başarısız (kanal=$channel, $path$ev)", path)
            }
            if (!reader.waitFrame(maxOf(500L, timeoutMs))) {
                val ev = if (lastEvent != 0) ", olay=$lastEvent" else ""
                return Result(null, slot, System.currentTimeMillis() - t0, "kare gelmedi (${timeoutMs}ms, kanal=$channel, $path$ev)", path)
            }
            val raw = if (strip) reader.readMosaic(FRAME_W, FRAME_H) else reader.read(FRAME_W, FRAME_H)
            // glReadPixels alt satırdan başlar: dikey çevir.
            val rgba = ByteArray(raw.size)
            val rowBytes = FRAME_W * 4
            for (y in 0 until FRAME_H) {
                System.arraycopy(raw, (FRAME_H - 1 - y) * rowBytes, rgba, y * rowBytes, rowBytes)
            }
            val bmp = Bitmap.createBitmap(FRAME_W, FRAME_H, Bitmap.Config.ARGB_8888)
            bmp.copyPixelsFromBuffer(ByteBuffer.wrap(rgba))
            val finalBmp = if (rotationDegrees != 0) {
                val m = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
                Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true).also { if (it !== bmp) bmp.recycle() }
            } else {
                bmp
            }
            val out = ByteArrayOutputStream(65536)
            val q = quality.coerceIn(10, 100)
            val ok = finalBmp.compress(Bitmap.CompressFormat.JPEG, q, out)
            finalBmp.recycle()
            if (!ok) return Result(null, slot, System.currentTimeMillis() - t0, "jpeg sıkıştırma başarısız", path)
            return Result(out.toByteArray(), slot, System.currentTimeMillis() - t0, null, path)
        } catch (t: Throwable) {
            return Result(null, slot, System.currentTimeMillis() - t0, BydAvm.brief(t), path)
        } finally {
            try {
                cam?.close()
            } catch (_: Throwable) {
            }
            try {
                surface?.release()
            } catch (_: Throwable) {
            }
            try {
                reader.release()
            } catch (_: Throwable) {
            }
        }
    }

    /** GL iş parçacığı başlatır, işi orada çalıştırır, sonucu bekler. */
    private fun <T> glThreadte(block: () -> T): T {
        val lock = Object()
        val res = arrayOfNulls<Any>(2)
        val ht = HandlerThread("nobetci-egl")
        ht.start()
        try {
            val looper: Looper = ht.looper ?: throw IllegalStateException("looper yok")
            Handler(looper).post {
                try {
                    res[0] = block()
                } catch (t: Throwable) {
                    res[1] = t
                } finally {
                    synchronized(lock) { lock.notifyAll() }
                }
            }
            synchronized(lock) {
                val end = System.currentTimeMillis() + 30_000L
                while (res[0] == null && res[1] == null) {
                    val left = end - System.currentTimeMillis()
                    if (left <= 0) throw IllegalStateException("GL görev zaman aşımı")
                    lock.wait(left)
                }
            }
            val err = res[1]
            if (err != null) throw RuntimeException(err as Throwable)
            @Suppress("UNCHECKED_CAST")
            return res[0] as T
        } finally {
            ht.quitSafely()
        }
    }

    /** GL iş parçacığında kullanılan EGL + shader + SurfaceTexture kaynakları. */
    private class GlReader {
        private var dpy: EGLDisplay? = null
        private var ctx: EGLContext? = null
        private var surf: EGLSurface? = null
        private var tex = 0
        private var program = 0
        private var aPos = 0
        private var aTex = 0
        private var uM = 0
        private var st: SurfaceTexture? = null
        private var quad: FloatBuffer? = null
        private val mat = FloatArray(16)
        @Volatile
        private var frameLatch = CountDownLatch(1)

        fun setup() {
            val d = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (d == EGL14.EGL_NO_DISPLAY) throw IllegalStateException("egl display yok")
            dpy = d
            val ver = IntArray(2)
            if (!EGL14.eglInitialize(d, ver, 0, ver, 1)) throw IllegalStateException("eglInitialize hata")
            val cfgAttr = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE
            )
            val cfgs = arrayOfNulls<EGLConfig>(1)
            val n = IntArray(1)
            if (!EGL14.eglChooseConfig(d, cfgAttr, 0, cfgs, 0, 1, n, 0) || n[0] <= 0) {
                throw IllegalStateException("egl config yok")
            }
            val cfg = cfgs[0]!!
            val c = EGL14.eglCreateContext(d, cfg, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            if (c == EGL14.EGL_NO_CONTEXT) throw IllegalStateException("egl context yok")
            ctx = c
            val s = EGL14.eglCreatePbufferSurface(d, cfg, intArrayOf(EGL14.EGL_WIDTH, FRAME_W, EGL14.EGL_HEIGHT, FRAME_H, EGL14.EGL_NONE), 0)
            if (s == EGL14.EGL_NO_SURFACE) throw IllegalStateException("egl pbuffer yok")
            surf = s
            if (!EGL14.eglMakeCurrent(d, s, s, c)) throw IllegalStateException("eglMakeCurrent hata")

            val t = IntArray(1)
            GLES20.glGenTextures(1, t, 0)
            tex = t[0]
            GLES20.glBindTexture(GL_TEXTURE_EXTERNAL_OES, tex)
            GLES20.glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            val vs = compile(GLES20.GL_VERTEX_SHADER, VS)
            val fs = compile(GLES20.GL_FRAGMENT_SHADER, FS)
            program = GLES20.glCreateProgram()
            GLES20.glAttachShader(program, vs)
            GLES20.glAttachShader(program, fs)
            GLES20.glLinkProgram(program)
            val link = IntArray(1)
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, link, 0)
            if (link[0] == 0) throw IllegalStateException("shader link hata: " + GLES20.glGetProgramInfoLog(program))
            aPos = GLES20.glGetAttribLocation(program, "aPos")
            aTex = GLES20.glGetAttribLocation(program, "aTex")
            uM = GLES20.glGetUniformLocation(program, "uM")

            val q = floatArrayOf(
                -1f, -1f, 0f, 0f,
                1f, -1f, 1f, 0f,
                -1f, 1f, 0f, 1f,
                1f, 1f, 1f, 1f
            )
            quad = ByteBuffer.allocateDirect(q.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(q)
                position(0)
            }
            st = SurfaceTexture(tex).apply {
                setDefaultBufferSize(1280, 960)
                // GL iş parçacığı waitFrame içinde bloke olduğundan dinleyici ana looper'a verilir.
                setOnFrameAvailableListener({ frameLatch.countDown() }, Handler(Looper.getMainLooper()))
            }
        }

        private fun compile(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) throw IllegalStateException("shader derleme hata: " + GLES20.glGetShaderInfoLog(s))
            return s
        }

        fun surfaceTexture(): SurfaceTexture = st ?: throw IllegalStateException("yüzey yok")

        /** Üretici (AVMCamera) bağlanmadan önce SurfaceTexture tampon boyutu. */
        fun setBufferSize(w: Int, h: Int) {
            st?.setDefaultBufferSize(w, h)
        }

        fun waitFrame(timeoutMs: Long): Boolean = try {
            frameLatch.await(maxOf(200L, timeoutMs), TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }

        private fun bindQuad() {
            val q = quad!!
            q.position(0)
            GLES20.glEnableVertexAttribArray(aPos)
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, q)
            q.position(2)
            GLES20.glEnableVertexAttribArray(aTex)
            GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, q)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GL_TEXTURE_EXTERNAL_OES, tex)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "s"), 0)
        }

        private fun readPixels(w: Int, h: Int): ByteArray {
            GLES20.glFinish()
            val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
            val out = ByteArray(w * h * 4)
            buf.position(0)
            buf.get(out)
            return out
        }

        fun read(w: Int, h: Int): ByteArray {
            frameLatch = CountDownLatch(1)
            val s = st!!
            s.updateTexImage()
            s.getTransformMatrix(mat)
            GLES20.glViewport(0, 0, w, h)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glUseProgram(program)
            bindQuad()
            GLES20.glUniformMatrix4fv(uM, 1, false, mat, 0)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            return readPixels(w, h)
        }

        /**
         * 5120x960 şeridi 4 dilime böler (her dilim 1/4 genişlik) ve Yoldaş'taki gibi
         * 2x2 mozaik olarak çizer: dilim 0 sol üst, 1 sağ üst, 2 sol alt, 3 sağ alt.
         */
        fun readMosaic(w: Int, h: Int): ByteArray {
            frameLatch = CountDownLatch(1)
            val s = st!!
            s.updateTexImage()
            s.getTransformMatrix(mat)
            GLES20.glViewport(0, 0, w, h)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glUseProgram(program)
            bindQuad()
            val halfW = w / 2
            val halfH = h / 2
            val slice = FloatArray(16)
            val comb = FloatArray(16)
            for (k in 0 until STRIP_SLICES) {
                android.opengl.Matrix.setIdentityM(slice, 0)
                android.opengl.Matrix.translateM(slice, 0, k / STRIP_SLICES.toFloat(), 0f, 0f)
                android.opengl.Matrix.scaleM(slice, 0, 1f / STRIP_SLICES, 1f, 1f)
                android.opengl.Matrix.multiplyMM(comb, 0, mat, 0, slice, 0)
                GLES20.glUniformMatrix4fv(uM, 1, false, comb, 0)
                val sx = (k % 2) * halfW
                val sy = if (k < 2) halfH else 0
                GLES20.glViewport(sx, sy, halfW, halfH)
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            }
            return readPixels(w, h)
        }

        fun release() {
            try {
                st?.setOnFrameAvailableListener(null)
                st?.release()
            } catch (_: Throwable) {
            }
            try {
                if (program != 0) GLES20.glDeleteProgram(program)
                if (tex != 0) GLES20.glDeleteTextures(1, intArrayOf(tex), 0)
            } catch (_: Throwable) {
            }
            try {
                val d = dpy
                if (d != null && d != EGL14.EGL_NO_DISPLAY) {
                    EGL14.eglMakeCurrent(d, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    surf?.let { EGL14.eglDestroySurface(d, it) }
                    ctx?.let { EGL14.eglDestroyContext(d, it) }
                    EGL14.eglTerminate(d)
                }
            } catch (_: Throwable) {
            }
        }
    }

    /** JPEG baytlarını Bitmap'e çevirir (kişi algılama / hareket için). */
    fun decode(jpeg: ByteArray): Bitmap? = try {
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
    } catch (_: Throwable) {
        null
    }
}
