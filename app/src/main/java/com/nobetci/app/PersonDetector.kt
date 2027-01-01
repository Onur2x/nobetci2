package com.nobetci.app

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import org.tensorflow.lite.support.image.TensorImage
import org.tensorflow.lite.task.vision.detector.ObjectDetector

/**
 * TensorFlow Lite (EfficientDet-Lite0, COCO) ile kişi tespiti.
 * Kutu alanının kareye oranı, kişinin kameraya ne kadar yakın olduğunun kaba tahminidir:
 * ~2-3 metre için eşik varsayılan %8 (Prefs.proximityPercent ile ayarlanır).
 */
class PersonDetector(context: Context) {

    data class Result(val persons: Int, val maxBoxFraction: Float)

    private val detector: ObjectDetector? = try {
        val options = ObjectDetector.ObjectDetectorOptions.builder()
            .setScoreThreshold(0.45f)
            .setMaxResults(5)
            .build()
        ObjectDetector.createFromFileAndOptions(context.applicationContext, MODEL, options)
    } catch (t: Throwable) {
        Log.e(TAG, "Model yüklenemedi", t)
        null
    }

    val available: Boolean get() = detector != null

    fun detect(bitmap: Bitmap): Result {
        val d = detector ?: return Result(0, 0f)
        return try {
            val image = TensorImage.fromBitmap(bitmap)
            val results = d.detect(image)
            var persons = 0
            var maxFraction = 0f
            val frameArea = bitmap.width.toFloat() * bitmap.height.toFloat()
            for (detection in results) {
                val category = detection.categories.firstOrNull() ?: continue
                val isPerson = category.label?.equals("person", ignoreCase = true) == true || category.index == 0
                if (!isPerson) continue
                persons++
                val box = detection.boundingBox
                val fraction = (box.width() * box.height()) / frameArea
                if (fraction > maxFraction) maxFraction = fraction
            }
            Result(persons, maxFraction)
        } catch (t: Throwable) {
            Log.w(TAG, "Kişi algılama hatası", t)
            Result(0, 0f)
        }
    }

    fun close() {
        try {
            detector?.close()
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val TAG = "PersonDetector"
        const val MODEL = "person_detector.tflite"
    }
}
