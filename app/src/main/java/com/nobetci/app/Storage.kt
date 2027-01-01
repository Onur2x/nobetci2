package com.nobetci.app

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Storage {
    private const val TAG = "NobetciStorage"

    /**
     * JPEG verisini seçili SD kart klasörüne (SAF) ya da uygulamanın dış resim klasörüne yazar.
     * Başarılıysa okunabilir bir konum döndürür.
     */
    fun saveJpeg(context: Context, jpeg: ByteArray, prefix: String): String? {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val name = "nobetci_${prefix}_$stamp.jpg"

        val tree = Prefs.storageTreeUri(context)
        if (tree != null) {
            try {
                val root = DocumentFile.fromTreeUri(context, Uri.parse(tree))
                if (root != null && root.canWrite()) {
                    val dir = root.findFile("Nobetci") ?: root.createDirectory("Nobetci")
                    val file = dir?.createFile("image/jpeg", name)
                    if (file != null) {
                        context.contentResolver.openOutputStream(file.uri)?.use { out ->
                            out.write(jpeg)
                            out.flush()
                        }
                        return "Seçili klasör/Nobetci/$name"
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "SAF yazma başarısız, varsayılan konuma düşülüyor", t)
            }
        }

        return try {
            val base = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir
            val dir = File(base, "Nobetci").apply { mkdirs() }
            val file = File(dir, name)
            file.writeBytes(jpeg)
            file.absolutePath
        } catch (t: Throwable) {
            Log.e(TAG, "JPEG kaydedilemedi", t)
            null
        }
    }

    fun describeTarget(context: Context): String {
        val tree = Prefs.storageTreeUri(context)
        if (tree != null) {
            val doc = try {
                DocumentFile.fromTreeUri(context, Uri.parse(tree))
            } catch (t: Throwable) {
                null
            }
            val label = doc?.name ?: tree
            return "Seçili klasör: $label (içinde Nobetci klasörü)"
        }
        val base = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir
        return "Varsayılan: ${File(base, "Nobetci").absolutePath}\nSD kart için klasör seç."
    }
}
