package com.nobetci.app

import androidx.camera.core.ImageProxy
import kotlin.math.abs

/**
 * Kamera karelerinin parlaklık ızgarasını karşılaştıran basit, hafif hareket sezgisi.
 * İlerideki kişi/yakınlık modeli için yer tutucu; CPU'yu yormamak için 16x12 örneklem kullanır.
 */
class MotionDetector(
    private val cols: Int = 16,
    private val rows: Int = 12,
    private val pixelThreshold: Int = 16,
    private val minChangedCells: Int = 8
) {
    private val previous = FloatArray(cols * rows)
    private var hasPrevious = false

    fun analyze(image: ImageProxy): Boolean {
        val plane = image.planes[0]
        val buffer = plane.buffer.duplicate()
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return false
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride

        val current = FloatArray(cols * rows)
        var idx = 0
        for (r in 0 until rows) {
            val y = ((r + 0.5f) * height / rows).toInt().coerceIn(0, height - 1)
            for (c in 0 until cols) {
                val x = ((c + 0.5f) * width / cols).toInt().coerceIn(0, width - 1)
                val i = y * rowStride + x * pixelStride
                current[idx++] = if (i < buffer.limit()) (buffer.get(i).toInt() and 0xFF).toFloat() else 0f
            }
        }

        return compare(current)
    }

    /** Aynı parlaklık ızgarasını bir Bitmap üzerinden hesaplar (AVM kameraları için). */
    fun analyzeBitmap(bitmap: android.graphics.Bitmap): Boolean {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return false
        val current = FloatArray(cols * rows)
        var idx = 0
        for (r in 0 until rows) {
            val y = ((r + 0.5f) * height / rows).toInt().coerceIn(0, height - 1)
            for (c in 0 until cols) {
                val x = ((c + 0.5f) * width / cols).toInt().coerceIn(0, width - 1)
                val px = bitmap.getPixel(x, y)
                val luma = 0.299f * ((px shr 16) and 0xFF) + 0.587f * ((px shr 8) and 0xFF) + 0.114f * (px and 0xFF)
                current[idx++] = luma
            }
        }
        return compare(current)
    }

    private fun compare(current: FloatArray): Boolean {
        if (!hasPrevious) {
            current.copyInto(previous)
            hasPrevious = true
            return false
        }
        var changed = 0
        for (i in current.indices) {
            if (abs(current[i] - previous[i]) > pixelThreshold) changed++
        }
        current.copyInto(previous)
        return changed >= minChangedCells
    }

    fun reset() {
        hasPrevious = false
    }
}
