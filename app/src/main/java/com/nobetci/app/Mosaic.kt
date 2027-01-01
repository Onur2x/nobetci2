package com.nobetci.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import java.io.ByteArrayOutputStream

/** Son karelerden 2x2 "360°" mozaik fotoğraf üretir (her hücrede bir kamera). */
object Mosaic {
    fun build(
        cells: List<Pair<String, ByteArray?>>,
        cellW: Int = 320,
        cellH: Int = 240,
        quality: Int = 70
    ): ByteArray? {
        return try {
            val out = Bitmap.createBitmap(cellW * 2, cellH * 2, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            canvas.drawColor(Color.rgb(18, 22, 26))
            val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 18f
                isFakeBoldText = true
                setShadowLayer(3f, 1f, 1f, Color.BLACK)
            }
            for (i in 0 until 4) {
                val col = i % 2
                val row = i / 2
                val left = col * cellW
                val top = row * cellH
                val cell = cells.getOrNull(i)
                if (cell == null) {
                    canvas.drawText("—", left + 8f, top + 24f, labelPaint)
                    continue
                }
                val bmp = cell.second?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                if (bmp != null) {
                    try {
                        val scale = maxOf(cellW.toFloat() / bmp.width, cellH.toFloat() / bmp.height)
                        val sw = (cellW / scale).toInt().coerceIn(1, bmp.width)
                        val sh = (cellH / scale).toInt().coerceIn(1, bmp.height)
                        val sx = (bmp.width - sw) / 2
                        val sy = (bmp.height - sh) / 2
                        canvas.drawBitmap(
                            bmp,
                            Rect(sx, sy, sx + sw, sy + sh),
                            Rect(left, top, left + cellW, top + cellH),
                            null
                        )
                    } finally {
                        bmp.recycle()
                    }
                }
                canvas.drawText("Kamera #${cell.first}", left + 8f, top + 24f, labelPaint)
            }
            val baos = ByteArrayOutputStream()
            out.compress(Bitmap.CompressFormat.JPEG, quality, baos)
            out.recycle()
            baos.toByteArray()
        } catch (t: Throwable) {
            null
        }
    }
}
