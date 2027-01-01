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

/** Bir olay klibinin karelerini hedef klasöre (SD kart / uygulama klasörü) yazan uç. */
interface ClipSink {
    /** Kullanıcıya gösterilecek konum. */
    val label: String
    fun writeFrame(index: Int, cameraId: String, jpeg: ByteArray): Boolean
    /** Kareler bitti; özet bilgiyi (clip.json) yazıp kapatır. */
    fun finish(metaJson: String): Boolean
}

class FileClipSink(private val dir: File) : ClipSink {
    override val label: String get() = dir.absolutePath
    override fun writeFrame(index: Int, cameraId: String, jpeg: ByteArray): Boolean = try {
        File(dir, frameName(index, cameraId)).writeBytes(jpeg)
        true
    } catch (t: Throwable) {
        Log.w("NobetciStorage", "Kare yazılamadı", t)
        false
    }

    override fun finish(metaJson: String): Boolean = try {
        File(dir, "clip.json").writeText(metaJson)
        true
    } catch (t: Throwable) {
        false
    }

    companion object {
        fun frameName(index: Int, cameraId: String): String =
            String.format(Locale.US, "f_%04d_cam%s.jpg", index, cameraId.filter { it.isLetterOrDigit() })
    }
}

class SafClipSink(
    private val context: Context,
    private val dir: DocumentFile
) : ClipSink {
    override val label: String get() = "Seçili klasör/Nobetci/clips/${dir.name ?: "clip"}"

    override fun writeFrame(index: Int, cameraId: String, jpeg: ByteArray): Boolean = try {
        val file = dir.createFile("image/jpeg", FileClipSink.frameName(index, cameraId))
        if (file == null) {
            false
        } else {
            context.contentResolver.openOutputStream(file.uri)?.use { out ->
                out.write(jpeg)
                out.flush()
            }
            true
        }
    } catch (t: Throwable) {
        Log.w("NobetciStorage", "SAF kare yazılamadı", t)
        false
    }

    override fun finish(metaJson: String): Boolean = try {
        val file = dir.createFile("application/json", "clip.json")
        if (file == null) {
            false
        } else {
            context.contentResolver.openOutputStream(file.uri)?.use { out ->
                out.write(metaJson.toByteArray())
                out.flush()
            }
            true
        }
    } catch (t: Throwable) {
        Log.w("NobetciStorage", "SAF clip.json yazılamadı", t)
        false
    }
}

object Storage {
    private const val TAG = "NobetciStorage"
    private const val CLIPS_DIR = "clips"
    private const val CLIP_PREFIX = "clip_"
    private const val MAX_CLIPS = 100
    private const val MAX_JPEGS = 300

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
                        pruneJpegs(context)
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
            pruneJpegs(context)
            file.absolutePath
        } catch (t: Throwable) {
            Log.e(TAG, "JPEG kaydedilemedi", t)
            null
        }
    }

    /** Yeni bir olay klibi klasörü açar: <hedef>/Nobetci/clips/clip_<stamp>/ */
    fun beginClip(context: Context, stamp: String): ClipSink? {
        val name = "$CLIP_PREFIX$stamp"
        val tree = Prefs.storageTreeUri(context)
        if (tree != null) {
            try {
                val root = DocumentFile.fromTreeUri(context, Uri.parse(tree))
                if (root != null && root.canWrite()) {
                    val nobetci = root.findFile("Nobetci") ?: root.createDirectory("Nobetci")
                    val clips = nobetci?.findFile(CLIPS_DIR) ?: nobetci?.createDirectory(CLIPS_DIR)
                    val clip = clips?.findFile(name) ?: clips?.createDirectory(name)
                    if (clip != null) return SafClipSink(context, clip)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "SAF klip klasörü açılamadı, varsayılan konuma düşülüyor", t)
            }
        }
        return try {
            val base = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir
            val dir = File(File(base, "Nobetci"), "$CLIPS_DIR/$name").apply { mkdirs() }
            FileClipSink(dir)
        } catch (t: Throwable) {
            Log.e(TAG, "Klip klasörü açılamadı", t)
            null
        }
    }

    /** En yeni MAX_CLIPS klip klasörünü tutar, eskilerini siler (yalnızca Nöbetçi'nin clips/clip_* klasörleri). */
    fun pruneClips(context: Context) {
        try {
            val tree = Prefs.storageTreeUri(context)
            if (tree != null) {
                val root = DocumentFile.fromTreeUri(context, Uri.parse(tree))
                val clips = root?.findFile("Nobetci")?.findFile(CLIPS_DIR)
                if (clips != null && clips.isDirectory) {
                    val dirs = clips.listFiles()
                        .filter { it.isDirectory && (it.name ?: "").startsWith(CLIP_PREFIX) }
                        .sortedBy { it.name ?: "" }
                    deleteOld(dirs.map { (it.name ?: "") to { it.delete() } })
                    return
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "SAF klip temizliği başarısız", t)
        }
        try {
            val base = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir
            val clips = File(File(base, "Nobetci"), CLIPS_DIR)
            val dirs = clips.listFiles()
                ?.filter { it.isDirectory && it.name.startsWith(CLIP_PREFIX) }
                ?.sortedBy { it.name }
                ?: return
            deleteOld(dirs.map { it.name to { it.deleteRecursively() } })
        } catch (t: Throwable) {
            Log.w(TAG, "Klip temizliği başarısız", t)
        }
    }

    private fun deleteOld(entries: List<Pair<String, () -> Boolean>>) {
        val extra = entries.size - MAX_CLIPS
        if (extra <= 0) return
        entries.take(extra).forEach { (name, del) ->
            try {
                if (del()) Log.i(TAG, "Eski klip silindi: $name")
            } catch (t: Throwable) {
                Log.w(TAG, "Eski klip silinemedi: $name", t)
            }
        }
    }

    /** Kök klasördeki eski tek karelik JPEG'leri (nobetci_*.jpg) MAX_JPEGS ile sınırlar. */
    fun pruneJpegs(context: Context) {
        try {
            val tree = Prefs.storageTreeUri(context)
            if (tree != null) {
                val root = DocumentFile.fromTreeUri(context, Uri.parse(tree))
                val dir = root?.findFile("Nobetci")
                if (dir != null && dir.isDirectory) {
                    val files = dir.listFiles()
                        .filter { it.isFile && (it.name ?: "").startsWith("nobetci_") && (it.name ?: "").endsWith(".jpg") }
                        .sortedBy { it.name ?: "" }
                    val extra = files.size - MAX_JPEGS
                    if (extra > 0) files.take(extra).forEach { it.delete() }
                    return
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "SAF JPEG temizliği başarısız", t)
        }
        try {
            val base = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir
            val dir = File(base, "Nobetci")
            val files = dir.listFiles()
                ?.filter { it.isFile && it.name.startsWith("nobetci_") && it.name.endsWith(".jpg") }
                ?.sortedBy { it.name }
                ?: return
            val extra = files.size - MAX_JPEGS
            if (extra > 0) files.take(extra).forEach { it.delete() }
        } catch (t: Throwable) {
            Log.w(TAG, "JPEG temizliği başarısız", t)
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
            return "Seçili klasör: $label (içinde Nobetci klasörü; klipler Nobetci/clips altında)"
        }
        val base = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir
        return "Varsayılan: ${File(base, "Nobetci").absolutePath}\nSD kart için klasör seç."
    }
}
