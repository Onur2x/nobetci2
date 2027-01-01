package com.nobetci.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import androidx.camera.core.ImageProxy
import java.io.ByteArrayOutputStream

/** YUV_420_888 kareyi NV21 bayt dizisine çevirir. */
fun ImageProxy.toNv21(): ByteArray? {
    return try {
        val width = width
        val height = height
        val yPlane = planes[0]
        val uPlane = planes[1]
        val vPlane = planes[2]

        val yBuffer = yPlane.buffer.duplicate()
        val uBuffer = uPlane.buffer.duplicate()
        val vBuffer = vPlane.buffer.duplicate()

        val nv21 = ByteArray(width * height * 3 / 2)
        var pos = 0

        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride
        for (row in 0 until height) {
            val rowStart = row * yRowStride
            for (col in 0 until width) {
                val i = rowStart + col * yPixelStride
                nv21[pos++] = if (i < yBuffer.limit()) yBuffer.get(i) else 0
            }
        }

        val uRowStride = uPlane.rowStride
        val uPixelStride = uPlane.pixelStride
        val vRowStride = vPlane.rowStride
        val vPixelStride = vPlane.pixelStride
        val chromaHeight = height / 2
        val chromaWidth = width / 2
        for (row in 0 until chromaHeight) {
            for (col in 0 until chromaWidth) {
                val ui = row * uRowStride + col * uPixelStride
                val vi = row * vRowStride + col * vPixelStride
                val u = if (ui < uBuffer.limit()) uBuffer.get(ui) else 0
                val v = if (vi < vBuffer.limit()) vBuffer.get(vi) else 0
                nv21[pos++] = v
                nv21[pos++] = u
            }
        }
        nv21
    } catch (t: Throwable) {
        null
    }
}

/** YUV_420_888 kareyi anlık görüntü (JPEG) olarak kodlar. */
fun ImageProxy.toJpeg(quality: Int = 78): ByteArray? {
    return try {
        val nv21 = toNv21() ?: return null
        val out = ByteArrayOutputStream()
        YuvImage(nv21, ImageFormat.NV21, width, height, null)
            .compressToJpeg(Rect(0, 0, width, height), quality, out)
        out.toByteArray()
    } catch (t: Throwable) {
        null
    }
}

/** YUV_420_888 kareyi kişi algılama modeli için Bitmap'e çevirir. */
fun ImageProxy.toBitmap(quality: Int = 70): Bitmap? {
    val jpeg = toJpeg(quality) ?: return null
    return try {
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
    } catch (t: Throwable) {
        null
    }
}
