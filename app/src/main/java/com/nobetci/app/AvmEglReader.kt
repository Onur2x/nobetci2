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
 * AVMCamera.startPreview() yalnız bir çıkış (SurfaceTexture) eklendiyse çalışır.
 * Tüm EGL çağrıları tek bir GL iş parçacığında yapılır. Her yakalama kamerayı açar,
 * kareyi alır, kapatır; böylece kanallar sırayla güvenle okunur.
 */
object AvmEglReader {

    const val FRAME_W = 640
    const val FRAME_H = 480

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

    class Result(val jpeg: ByteArray?, val slot: Int, val ms: Long, val error: String?) {
        val ok: Boolean get() = jpeg != null
    }

    /** Tek kare yakalar. Hata durumunda jpeg null, error kısa açıklamadır. Hızlı döner. */
    fun capture(id: Int, timeoutMs: Long = 5000L, quality: Int = 72, rotationDegrees: Int = 0): Result {
        val t0 = System.currentTimeMillis()
        BydAvm.init()
        if (!BydAvm.ready()) {
            return Result(null, -1, 0, "AVMCamera yok: ${BydAvm.status()}")
        }
        return try {
            glThreadte {
                captureOnGl(id, timeoutMs, quality, rotationDegrees, t0)
            }
        } catch (t: Throwable) {
            Result(null, -1, System.currentTimeMillis() - t0, BydAvm.brief(t))
        }
    }

    private fun captureOnGl(id: Int, timeoutMs: Long, quality: Int, rotationDegrees: Int, t0: Long): Result {
        val reader = GlReader()
        var cam: BydAvm.Camera? = null
        var slot = -1
        try {
            reader.setup()
            cam = BydAvm.open(id)
            if (cam == null) return Result(null, -1, System.currentTimeMillis() - t0, "open($id) başarısız")
            // Önce kanal kimliği, sonra bilinen slotlar denenir.
            val slots = LinkedHashSet<Int>().apply {
                add(id)
                for (s in intArrayOf(1, 0, 2, 3, 4, 5, 6)) add(s)
            }
            var added = false
            for (s in slots) {
                if (cam.addTexture(reader.surfaceTexture(), s)) {
                    added = true
                    slot = s
                    break
                }
            }
            if (!added) return Result(null, -1, System.currentTimeMillis() - t0, "addTexture reddedildi (id=$id)")
            try {
                val ev = Class.forName("android.hardware.AVMCamera\$IEventCallback", true, cam.javaClass.classLoader)
                cam.javaClass.getMethod("setEventCallback", ev).invoke(cam, null as Any?)
            } catch (_: Throwable) {
            }
            if (!cam.startPreview()) return Result(null, slot, System.currentTimeMillis() - t0, "startPreview failed (id=$id, slot=$slot)")
            if (!reader.waitFrame(maxOf(500L, timeoutMs))) {
                return Result(null, slot, System.currentTimeMillis() - t0, "kare gelmedi (${timeoutMs}ms, id=$id)")
            }
            val raw = reader.read(FRAME_W, FRAME_H)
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
            if (!ok) return Result(null, slot, System.currentTimeMillis() - t0, "jpeg sıkıştırma başarısız")
            return Result(out.toByteArray(), slot, System.currentTimeMillis() - t0, null)
        } catch (t: Throwable) {
            return Result(null, slot, System.currentTimeMillis() - t0, BydAvm.brief(t))
        } finally {
            try {
                cam?.close()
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
                setOnFrameAvailableListener { frameLatch.countDown() }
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

        fun waitFrame(timeoutMs: Long): Boolean = try {
            frameLatch.await(maxOf(200L, timeoutMs), TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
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
            val q = quad!!
            q.position(0)
            GLES20.glEnableVertexAttribArray(aPos)
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, q)
            q.position(2)
            GLES20.glEnableVertexAttribArray(aTex)
            GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, q)
            GLES20.glUniformMatrix4fv(uM, 1, false, mat, 0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GL_TEXTURE_EXTERNAL_OES, tex)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "s"), 0)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glFinish()
            val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
            val out = ByteArray(w * h * 4)
            buf.position(0)
            buf.get(out)
            return out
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
