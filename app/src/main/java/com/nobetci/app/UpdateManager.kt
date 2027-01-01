package com.nobetci.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/**
 * Uygulama içi güncelleme: GitHub'daki en son sürümü bulur, imzalı APK'yı indirir ve
 * Android'in paket kurulum ekranını açar. APK'lar aynı anahtarla imzalandığı için
 * kurulum mevcut uygulamanın üzerine güncelleme olarak yapılır.
 */
object UpdateManager {
    private const val API_URL = "https://api.github.com/repos/Onur2x/nobetci2/releases/latest"
    private const val ASSET_NAME = "nobetci.apk"
    private val TAG_BUILD_REGEX = Regex("""-b(\d+)$""")

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .build()

    data class ReleaseInfo(
        val build: Int,
        val versionName: String,
        val apkUrl: String
    )

    fun currentVersionCode(context: Context): Long {
        return try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        } catch (t: Throwable) {
            0L
        }
    }

    fun currentVersionName(context: Context): String {
        return try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
        } catch (t: Throwable) {
            "?"
        }
    }

    suspend fun fetchLatest(): Result<ReleaseInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder()
                .url(API_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "Nobetci-Android")
                .build()
            val body = client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("GitHub HTTP ${response.code}")
                response.body?.string() ?: error("Boş yanıt")
            }
            val json = JSONObject(body)
            val tag = json.optString("tag_name")
            val match = TAG_BUILD_REGEX.find(tag) ?: error("Sürüm etiketi anlaşılamadı: $tag")
            val build = match.groupValues[1].toIntOrNull() ?: error("Sürüm numarası okunamadı")
            val versionName = tag.substringBefore("-b")
            val assets = json.optJSONArray("assets")
            var apkUrl: String? = null
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    if (asset.optString("name") == ASSET_NAME) {
                        apkUrl = asset.optString("browser_download_url")
                        break
                    }
                }
            }
            ReleaseInfo(
                build = build,
                versionName = versionName,
                apkUrl = apkUrl ?: error("APK varlığı bulunamadı")
            )
        }
    }

    fun updateDir(context: Context): File = File(context.cacheDir, "update").apply { mkdirs() }

    fun pendingApk(context: Context): File = File(updateDir(context), "nobetci.apk")

    /** Bir APK dosyasının içindeki sürüm kodunu (build numarası) okur; okunamazsa -1. */
    fun apkVersionCode(context: Context, file: File): Long {
        if (!file.exists() || file.length() < 100_000) return -1L
        return try {
            val info = context.packageManager.getPackageArchiveInfo(file.absolutePath, 0) ?: return -1L
            if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        } catch (t: Throwable) {
            -1L
        }
    }

    /**
     * Önbellekte bekleyen APK yalnızca tam olarak istenen build'e aitse döner.
     * Daha eski bir build'den kalan dosya asla kurulmaz; yerine yenisi indirilir.
     */
    fun pendingApkForBuild(context: Context, build: Int): File? {
        val file = pendingApk(context)
        return if (apkVersionCode(context, file) == build.toLong()) file else null
    }

    suspend fun download(
        context: Context,
        apkUrl: String,
        expectedBuild: Int,
        onProgress: (Int) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = updateDir(context)
            val target = File(dir, "nobetci.apk")
            val temp = File(dir, "nobetci.apk.part")
            val request = Request.Builder()
                .url(apkUrl)
                .header("User-Agent", "Nobetci-Android")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("İndirme HTTP ${response.code}")
                val body = response.body ?: error("Boş gövde")
                val total = body.contentLength()
                var written = 0L
                var lastPercent = -1
                body.byteStream().use { input ->
                    FileOutputStream(temp).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            written += read
                            if (total > 0) {
                                val percent = ((written * 100) / total).toInt().coerceIn(0, 100)
                                if (percent != lastPercent) {
                                    lastPercent = percent
                                    onProgress(percent)
                                }
                            }
                        }
                        output.flush()
                    }
                }
            }
            if (temp.length() < 100_000) {
                temp.delete()
                error("İndirilen dosya geçersiz")
            }
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) {
                temp.delete()
                error("APK dosyası kaydedilemedi")
            }
            val downloadedBuild = apkVersionCode(context, target)
            if (downloadedBuild != expectedBuild.toLong()) {
                target.delete()
                error("İndirilen APK sürümü beklenenden farklı (build $downloadedBuild, beklenen $expectedBuild)")
            }
            target
        }
    }

    fun canInstallPackages(context: Context): Boolean {
        return context.packageManager.canRequestPackageInstalls()
    }

    fun openInstallPermissionSettings(context: Context) {
        try {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (t: Throwable) {
            try {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Throwable) {
            }
        }
    }

    /** Android paket kurulum ekranını açar. */
    fun install(context: Context, apk: File): Boolean {
        return try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (t: Throwable) {
            false
        }
    }
}
