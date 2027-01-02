package com.nobetci.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nobetci.app.databinding.ActivityMainBinding
import kotlinx.coroutines.launch

@OptIn(ExperimentalCamera2Interop::class)
class MainActivity : AppCompatActivity() {

    companion object {
        /** BYD DiLink otomatik başlatma yönetimi (Electro'nun da kullandığı sistem uygulaması). */
        private const val BYD_AUTOSTART_PKG = "com.byd.appstartmanagement"
    }

    private lateinit var binding: ActivityMainBinding

    private var updateChecked = false
    private var updateDownloading = false
    private var latestRelease: UpdateManager.ReleaseInfo? = null
    private var awaitingInstallPermission = false
    private var locationAsked = false

    private val eventReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshUi()
        }
    }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { refreshUi() }

    private val cameraPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { refreshUi() }

    private val locationPermission =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val granted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
            if (!granted) {
                Prefs.setLocationEnabled(this, false)
                Toast.makeText(this, "Konum izni verilmedi; mesajlara konum eklenmeyecek", Toast.LENGTH_LONG).show()
            }
            refreshUi()
        }

    private val storagePicker =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
            if (uri != null) {
                try {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                } catch (_: Throwable) {
                }
                Prefs.setStorageTreeUri(this, uri.toString())
                Toast.makeText(this, "Kayıt klasörü seçildi", Toast.LENGTH_SHORT).show()
                refreshUi()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        App.createChannels(this)

        binding.tvTopic.text = Prefs.topic(this)
        binding.switchMotion.isChecked = Prefs.motionEnabled(this)

        binding.btnStart.setOnClickListener {
            Prefs.setGuardEnabled(this, true)
            Prefs.setGuardSource(this, Prefs.SOURCE_MANUAL)
            try {
                val service = Intent(this, GuardService::class.java).setAction(GuardService.ACTION_START)
                ContextCompat.startForegroundService(this, service)
            } catch (t: Throwable) {
                Prefs.setGuardEnabled(this, false)
                Toast.makeText(this, "Servis başlatılamadı: ${t.message}", Toast.LENGTH_LONG).show()
            }
            binding.root.postDelayed({ refreshUi() }, 700)
        }

        binding.btnStop.setOnClickListener {
            Prefs.setGuardEnabled(this, false)
            Prefs.setGuardSource(this, "")
            try {
                if (GuardService.isRunning) {
                    startService(Intent(this, GuardService::class.java).setAction(GuardService.ACTION_STOP))
                } else {
                    stopService(Intent(this, GuardService::class.java))
                }
            } catch (_: Throwable) {
                stopService(Intent(this, GuardService::class.java))
            }
            binding.root.postDelayed({ refreshUi() }, 400)
        }

        binding.btnCopyPwa.setOnClickListener {
            // Konu bağlantıya gömülü gider; panel açılınca kendiliğinden bağlanır.
            val link = NtfyClient.panelUrl(Prefs.topic(this))
            try {
                val cm = getSystemService(ClipboardManager::class.java)
                cm?.setPrimaryClip(ClipData.newPlainText("Nöbetçi PWA", link))
            } catch (_: Throwable) {
            }
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)))
            } catch (_: Throwable) {
                Toast.makeText(this, "Tarayıcı açılamadı; bağlantı panoya kopyalandı", Toast.LENGTH_LONG).show()
            }
        }

        binding.btnCopyTopic.setOnClickListener {
            val cm = getSystemService(ClipboardManager::class.java)
            cm?.setPrimaryClip(ClipData.newPlainText("ntfy konu", Prefs.topic(this)))
            Toast.makeText(this, "Konu adı kopyalandı", Toast.LENGTH_SHORT).show()
        }

        binding.btnNewTopic.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle("Yeni konu üretilsin mi?")
                .setMessage("Eski konuya gelen uyarılar artık telefonuna düşmez. Telefondaki ntfy uygulamasında yeni konuya abone olman gerekir.")
                .setNegativeButton("Vazgeç", null)
                .setPositiveButton("Yeni konu") { _, _ ->
                    val fresh = Prefs.newTopic()
                    Prefs.setTopic(this, fresh)
                    binding.tvTopic.text = fresh
                    // Nöbet sürüyorsa panel köprüsünü yeni konuya bağla.
                    if (GuardService.isRunning) {
                        try {
                            PanelLink.start(this, fresh)
                        } catch (_: Throwable) {
                        }
                    }
                    Toast.makeText(this, "Yeni konu üretildi; telefonda güncelle", Toast.LENGTH_LONG).show()
                }
                .show()
        }

        binding.btnTestNotification.setOnClickListener {
            sendTestNotification()
        }

        binding.btnNotificationPerm.setOnClickListener {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                openAppNotificationSettings()
            }
        }

        binding.btnCameraPerm.setOnClickListener {
            cameraPermission.launch(Manifest.permission.CAMERA)
        }

        binding.btnBattery.setOnClickListener {
            showBatteryHelp()
        }

        binding.btnBydAuto.setOnClickListener {
            openBydAutoStart()
        }

        binding.btnStorage.setOnClickListener {
            storagePicker.launch(null)
        }

        binding.btnCheckUpdate.setOnClickListener {
            checkForUpdates(manual = true)
        }

        binding.btnInstallUpdate.setOnClickListener {
            performUpdate()
        }

        binding.switchMotion.setOnCheckedChangeListener { _, checked ->
            Prefs.setMotionEnabled(this, checked)
            reloadCameraIfRunning()
        }

        binding.switchPerson.setOnCheckedChangeListener { _, checked ->
            Prefs.setPersonEnabled(this, checked)
            reloadCameraIfRunning()
        }

        binding.switchClip.setOnCheckedChangeListener { _, checked ->
            Prefs.setClipEnabled(this, checked)
            refreshUi()
        }

        binding.switchAlarm.setOnCheckedChangeListener { _, checked ->
            Prefs.setAlarmEnabled(this, checked)
            if (!checked) AlarmPlayer.stop()
            refreshUi()
        }

        binding.switchLocation.setOnCheckedChangeListener { _, checked ->
            Prefs.setLocationEnabled(this, checked)
            if (checked && !LocationHelper.hasPermission(this)) {
                locationPermission.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            }
            refreshUi()
        }

        binding.btnHeartbeat.setOnClickListener {
            showHeartbeatPicker()
        }

        binding.switchAuto.setOnCheckedChangeListener { _, checked ->
            Prefs.setAutoGuard(this, checked)
            if (checked) {
                try {
                    ContextCompat.startForegroundService(
                        this,
                        Intent(this, AutoGuardService::class.java).setAction(AutoGuardService.ACTION_START)
                    )
                } catch (t: Throwable) {
                    Prefs.setAutoGuard(this, false)
                    Toast.makeText(this, "Otomatik nöbet başlatılamadı: ${t.message}", Toast.LENGTH_LONG).show()
                    binding.switchAuto.isChecked = false
                }
                KeepAlive.scheduleRestarter(this)
            } else {
                stopService(Intent(this, AutoGuardService::class.java))
                if (!Prefs.guardEnabled(this)) KeepAlive.cancelRestarter(this)
                // Elle başlatılmış nöbet sürüyorsa dokunma; otomatik/beklemedeki nöbet servisini durdur.
                if (Prefs.guardSource(this) != Prefs.SOURCE_MANUAL && GuardService.isRunning) {
                    Prefs.setGuardEnabled(this, false)
                    Prefs.setGuardSource(this, "")
                    stopService(Intent(this, GuardService::class.java))
                }
            }
            binding.root.postDelayed({ refreshUi() }, 500)
        }

        binding.btnAutoDelay.setOnClickListener {
            showAutoDelayPicker()
        }

        binding.btnProbe.setOnClickListener {
            showVehicleProbe()
        }

        binding.btnProximity.setOnClickListener {
            showProximityPicker()
        }

        binding.btnCamera.setOnClickListener {
            showCameraPicker()
        }

        // Konum varsayılan açık: izin yoksa açılışta bir kez iste (ret edilirse ayar kapanır).
        if (Prefs.locationEnabled(this) && !LocationHelper.hasPermission(this) && !locationAsked) {
            locationAsked = true
            locationPermission.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
    }

    private fun reloadCameraIfRunning() {
        if (GuardService.isRunning) {
            val reload = Intent(this, GuardService::class.java).setAction(GuardService.ACTION_RELOAD_CAMERA)
            try {
                startService(reload)
            } catch (_: Throwable) {
            }
        }
    }

    private fun showProximityPicker() {
        val values = intArrayOf(4, 8, 15)
        val labels = arrayOf(
            "Uzak — kutu alanı %4 (biraz daha uzaktan tetikler)",
            "Orta — kutu alanı %8 (önerilen, ~2-3 metre)",
            "Yakın — kutu alanı %15 (çok yaklaşınca tetikler)"
        )
        val current = Prefs.proximityPercent(this)
        val checked = values.indexOfFirst { it >= current }.let { if (it < 0) 1 else it }
        MaterialAlertDialogBuilder(this)
            .setTitle("Yakınlık eşiği")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                Prefs.setProximityPercent(this, values[which])
                dialog.dismiss()
                refreshUi()
            }
            .setNegativeButton("Vazgeç", null)
            .show()
    }

    private fun showHeartbeatPicker() {
        val values = intArrayOf(5, 10, 15, 30)
        val labels = arrayOf(
            "5 dakika — sık canlılık (daha çok veri)",
            "10 dakika",
            "15 dakika — önerilen (panel 75 dk sessizlikte 'belirsiz' der)",
            "30 dakika — az veri"
        )
        val current = Prefs.heartbeatMin(this)
        val checked = values.indexOfFirst { it >= current }.let { if (it < 0) 2 else it }
        MaterialAlertDialogBuilder(this)
            .setTitle("Canlılık aralığı")
            .setMessage("Nöbet sürerken araç bu aralıkta “Nöbet aktif” mesajı ve konum gönderir. Panelde son sinyal zamanı buna göre güncellenir.")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                Prefs.setHeartbeatMin(this, values[which])
                dialog.dismiss()
                // Nöbet sürüyorsa bekçi alarmını yeni aralıkla yeniden planla.
                if (GuardService.isRunning && Prefs.guardEnabled(this)) {
                    try {
                        startService(
                            Intent(this, GuardService::class.java).setAction(GuardService.ACTION_WATCHDOG)
                        )
                    } catch (_: Throwable) {
                    }
                }
                refreshUi()
            }
            .setNegativeButton("Vazgeç", null)
            .show()
    }

    private fun showAutoDelayPicker() {
        val values = intArrayOf(15, 45, 90, 180)
        val labels = arrayOf(
            "15 saniye — ekran kapanınca hemen say",
            "45 saniye — önerilen (yanlışlıkla ekran kapanmalarını eler)",
            "90 saniye — daha temkinli",
            "3 dakika — başüniye tam uykuya geçince"
        )
        val current = Prefs.autoDelaySec(this)
        val checked = values.indexOfFirst { it >= current }.let { if (it < 0) 1 else it }
        MaterialAlertDialogBuilder(this)
            .setTitle("Otomatik nöbet gecikmesi")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                Prefs.setAutoDelaySec(this, values[which])
                dialog.dismiss()
                refreshUi()
            }
            .setNegativeButton("Vazgeç", null)
            .show()
    }

    private fun showVehicleProbe() {
        val result = VehicleProbe.probe(this)
        val text = VehicleProbe.describe(result)
        Prefs.addEvent(this, "Araç sinyali yoklaması: ${result.classes.size} sınıf, ${result.permissions.count { it.second }} izin açık")
        MaterialAlertDialogBuilder(this)
            .setTitle("Araç sinyali yoklaması")
            .setMessage(text)
            .setPositiveButton("Tamam", null)
            .show()
        refreshUi()
    }

    private fun showCameraPicker() {
        binding.btnCamera.isEnabled = false
        binding.btnCamera.text = "Kamera: taranıyor…"
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            binding.btnCamera.isEnabled = true
            var cameraXCount = 0
            val entries: List<Pair<String, String>> = try {
                val provider = future.get()
                val infos = provider.availableCameraInfos
                cameraXCount = infos.size
                infos.mapNotNull { info ->
                    try {
                        val id = Camera2CameraInfo.from(info).cameraId
                        val facing = when (info.lensFacing) {
                            CameraSelector.LENS_FACING_FRONT -> "ön"
                            CameraSelector.LENS_FACING_BACK -> "arka"
                            CameraSelector.LENS_FACING_EXTERNAL -> "harici"
                            else -> "?"
                        }
                        id to "$id ($facing)"
                    } catch (_: Throwable) {
                        null
                    }
                }
            } catch (_: Throwable) {
                emptyList()
            }
            // BYD DiLink çevre kameraları CameraX'e görünmez; bmmcamera.jar (AVMCamera) varsa kanalları ekle.
            val allEntries: List<Pair<String, String>> = entries + avmEntries()
            if (allEntries.isEmpty()) {
                // Neden görünmediğini tanıla: Camera2 listesi, legacy API, izin, açma denemesi + BYD AVM.
                binding.btnCamera.text = "Kamera: tanılanıyor…"
                CameraProbe.probe(this, cameraXCount) { report ->
                    binding.btnCamera.text = "Kamera: AVM taranıyor…"
                    AvmProbe.probe(this) { avmReport, working ->
                        binding.btnCamera.isEnabled = true
                        val full = report + "\n\n— BYD AVM (bmmcamera.jar) —\n" + avmReport
                        Prefs.addEvent(this, "Kamera tanılama: " + full.replace('\n', ' ').take(300))
                        refreshUi()
                        if (working.isNotEmpty()) {
                            showCameraSelection(allEntries + avmEntries(), working.map { BydAvm.PREFIX + it })
                        } else {
                            showCameraReportDialog("Kamera bulunamadı — tanılama", full)
                        }
                    }
                }
                refreshUi()
                return@addListener
            }
            showCameraSelection(allEntries, null)
            refreshUi()
        }, ContextCompat.getMainExecutor(this))
    }

    /** BYD AVM kanallarını seçim listesi girişleri olarak döndürür (ör. "avm:1" → "AVM 1 (arka)"). */
    private fun avmEntries(): List<Pair<String, String>> {
        if (!BydAvm.ready()) return emptyList()
        return BydAvm.resolveIds().map { id ->
            BydAvm.PREFIX + id to "AVM $id (${BydAvm.channelName(id)})"
        }
    }

    private fun showCameraReportDialog(title: String, report: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(report)
            .setPositiveButton("Tamam", null)
            .setNeutralButton("Kopyala") { _, _ ->
                val cm = getSystemService(ClipboardManager::class.java)
                cm?.setPrimaryClip(ClipData.newPlainText("Kamera tanılama", report))
                Toast.makeText(this, "Tanılama raporu kopyalandı", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun showCameraSelection(allEntries: List<Pair<String, String>>, precheck: List<String>?) {
        val entries = allEntries
        run {
            val selected = Prefs.cameraIds(this).toMutableSet()
            if (precheck != null) selected.addAll(precheck)
            val labels = entries.map { it.second }.toTypedArray()
            val checked = BooleanArray(entries.size) { selected.contains(entries[it].first) }
            MaterialAlertDialogBuilder(this)
                .setTitle("Kamera seç (${entries.size}) — 360° için hepsini seç")
                .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                    if (isChecked) selected.add(entries[which].first) else selected.remove(entries[which].first)
                }
                .setNeutralButton("Tümü") { _, _ ->
                    Prefs.setCameraIds(this, entries.map { it.first })
                    refreshUi()
                    reloadCameraIfRunning()
                }
                .setNegativeButton("Vazgeç", null)
                .setPositiveButton("Tamam") { _, _ ->
                    Prefs.setCameraIds(this, entries.filter { selected.contains(it.first) }.map { it.first })
                    refreshUi()
                    reloadCameraIfRunning()
                }
                .show()
            refreshUi()
        }
    }

    override fun onStart() {
        super.onStart()
        try {
            ContextCompat.registerReceiver(
                this,
                eventReceiver,
                IntentFilter(GuardService.ACTION_EVENT),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        } catch (_: Throwable) {
        }
        refreshUi()
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
        if (!updateChecked) {
            updateChecked = true
            checkForUpdates(manual = false)
        }
        if (awaitingInstallPermission) {
            awaitingInstallPermission = false
            if (UpdateManager.canInstallPackages(this)) {
                performUpdate()
            }
        }
    }

    // ----- Güncelleme -----

    private fun checkForUpdates(manual: Boolean) {
        if (updateDownloading) return
        binding.btnCheckUpdate.isEnabled = false
        if (manual) setUpdateStatus("Kontrol ediliyor…")
        lifecycleScope.launch {
            val result = UpdateManager.fetchLatest()
            binding.btnCheckUpdate.isEnabled = true
            val info = result.getOrNull()
            if (info == null) {
                if (manual) {
                    setUpdateStatus("Kontrol edilemedi: ${result.exceptionOrNull()?.message ?: "internet yok"}")
                } else {
                    setUpdateStatus("Güncelleme kontrol edilemedi; internet bağlantısını kontrol et.")
                }
                updateInstallButton()
                return@launch
            }
            latestRelease = info
            val current = UpdateManager.currentVersionCode(this@MainActivity)
            if (info.build > current) {
                val ready = UpdateManager.pendingApkForBuild(this@MainActivity, info.build) != null
                if (ready) {
                    setUpdateStatus("Yeni sürüm indirildi: v${info.versionName} (build ${info.build}). Kurmak için dokun.")
                } else {
                    setUpdateStatus("Yeni sürüm mevcut: v${info.versionName} (build ${info.build}). İndirmek için dokun.")
                }
            } else {
                setUpdateStatus("Uygulama güncel (v${info.versionName}, build ${info.build}).")
            }
            updateInstallButton()
        }
    }

    private fun setUpdateStatus(text: String) {
        binding.tvUpdateStatus.text = text
    }

    private fun updateInstallButton() {
        val info = latestRelease ?: run {
            binding.btnInstallUpdate.isEnabled = false
            binding.btnInstallUpdate.visibility = View.GONE
            return
        }
        val current = UpdateManager.currentVersionCode(this)
        val hasUpdate = info.build > current
        val pending = if (hasUpdate) UpdateManager.pendingApkForBuild(this, info.build) else null
        binding.btnInstallUpdate.visibility = if (hasUpdate) View.VISIBLE else View.GONE
        binding.btnInstallUpdate.isEnabled = hasUpdate && !updateDownloading
        binding.btnInstallUpdate.text = when {
            updateDownloading -> "İndiriliyor…"
            pending != null -> "Kur (build ${info.build})"
            else -> "İndir ve kur"
        }
    }

    private fun performUpdate() {
        if (updateDownloading) return
        val info = latestRelease ?: return
        if (info.build <= UpdateManager.currentVersionCode(this)) {
            return
        }
        if (!UpdateManager.canInstallPackages(this)) {
            awaitingInstallPermission = true
            setUpdateStatus("Bilinmeyen kaynaklardan uygulama yüklemeye izin ver, ardından bu ekrana dön.")
            UpdateManager.openInstallPermissionSettings(this)
            return
        }
        // Yalnızca tam olarak bu build'e ait, daha önce indirilmiş APK yeniden kullanılır.
        // Daha eski bir sürümden kalan dosya asla kurulmaz; en son sürüm yeniden indirilir.
        val existing = UpdateManager.pendingApkForBuild(this, info.build)
        if (existing != null) {
            setUpdateStatus("İndirilmiş sürüm kuruluyor (build ${info.build})…")
            if (UpdateManager.install(this, existing)) {
                setUpdateStatus("Kurulum ekranı açıldı. Güncellemeyi onayla.")
            } else {
                setUpdateStatus("Kurulum ekranı açılamadı.")
            }
            return
        }
        updateDownloading = true
        updateInstallButton()
        binding.btnCheckUpdate.isEnabled = false
        setUpdateStatus("İndiriliyor… %0")
        lifecycleScope.launch {
            val result = UpdateManager.download(this@MainActivity, info.apkUrl, info.build) { percent ->
                runOnUiThread { if (updateDownloading) setUpdateStatus("İndiriliyor… %$percent") }
            }
            updateDownloading = false
            binding.btnCheckUpdate.isEnabled = true
            val file = result.getOrNull()
            if (file == null) {
                setUpdateStatus("İndirilemedi: ${result.exceptionOrNull()?.message ?: "bilinmeyen hata"}")
                updateInstallButton()
                return@launch
            }
            setUpdateStatus("İndirildi. Kurulum ekranı açılıyor…")
            if (UpdateManager.install(this@MainActivity, file)) {
                setUpdateStatus("Kurulum ekranı açıldı. Güncellemeyi onayla.")
            } else {
                setUpdateStatus("Kurulum ekranı açılamadı.")
            }
            updateInstallButton()
        }
    }

    override fun onStop() {
        super.onStop()
        try {
            unregisterReceiver(eventReceiver)
        } catch (_: Throwable) {
        }
    }

    private fun sendTestNotification() {
        binding.btnTestNotification.isEnabled = false
        binding.btnTestNotification.text = "Gönderiliyor…"
        lifecycleScope.launch {
            val result = NtfyClient.sendText(
                topic = Prefs.topic(this@MainActivity),
                title = "Nöbetci test bildirimi",
                message = "Bu bir test uyarısıdır. Nöbet sırasında hareket algılanınca uyarılar bu konuya düşecek.",
                priority = 4,
                tags = listOf("white_check_mark")
            )
            binding.btnTestNotification.isEnabled = true
            binding.btnTestNotification.text = "Test bildirimi gönder"
            if (result.isSuccess) {
                Toast.makeText(this@MainActivity, "Test bildirimi gönderildi", Toast.LENGTH_SHORT).show()
                Prefs.addEvent(this@MainActivity, "Test bildirimi ntfy'ye gönderildi")
            } else {
                val error = result.exceptionOrNull()?.message ?: "bilinmeyen hata"
                Toast.makeText(this@MainActivity, "Gönderilemedi: $error", Toast.LENGTH_LONG).show()
                Prefs.addEvent(this@MainActivity, "Test bildirimi gönderilemedi: $error")
            }
            refreshUi()
        }
    }

    /**
     * Pil optimizasyonu muafiyeti: çoğu araç ünitesi (IVI) bu ayarı desteklemez.
     * Nöbetçi bu ayara bağlı değildir (kalıcı ön plan servisi + 15 dk bekçi alarmı);
     * burada kullanıcıyı yanıltmadan durumu anlatıp yine de denemesine izin veriyoruz.
     */
    /**
     * Electro'nun kullandığı BYD "otomatik başlatma yönetimi" (com.byd.appstartmanagement) ekranı.
     * Bazı DiLink sürümleri ACC kapanınca yalnızca bu listede izin verilen uygulamaları ayakta tutar.
     * Paket yoksa uygulama ayarları açılır (pil kısıtlaması / arka planda çalışma).
     */
    private fun openBydAutoStart() {
        val launch = try {
            packageManager.getLaunchIntentForPackage(BYD_AUTOSTART_PKG)
        } catch (_: Throwable) {
            null
        }
        if (launch != null) {
            try {
                startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                Prefs.addEvent(this, "BYD otomatik başlatma ekranı açıldı")
                refreshUi()
                return
            } catch (_: Throwable) {
            }
        }
        openAppDetailsSettings()
    }

    private fun showBatteryHelp() {
        val pm = getSystemService(PowerManager::class.java)
        val ignoring = pm?.isIgnoringBatteryOptimizations(packageName) == true
        if (ignoring) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: Throwable) {
                openAppDetailsSettings()
            }
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Pil optimizasyonu")
            .setMessage(
                "Bu araç ünitesi (IVI) pil optimizasyonu ayarını desteklemiyor olabilir.\n\n" +
                    "Nöbetçi bu ayara bağlı kalmadan çalışır: nöbet kalıcı bir ön plan servisiyle yürür " +
                    "ve 15 dakikalık bekçi alarmı kamerayı yeniden bağlar. Yani bu ayar yapılamasa da " +
                    "nöbet çalışır; muafiyet yalnızca ekstra güvencedir.\n\n" +
                    "Yine de denemek istersen:"
            )
            .setPositiveButton("Yine de dene") { _, _ -> tryRequestBatteryExemption() }
            .setNeutralButton("Uygulama ayarları") { _, _ -> openAppDetailsSettings() }
            .setNegativeButton("Kapat", null)
            .show()
    }

    private fun tryRequestBatteryExemption() {
        val request = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:$packageName")
        )
        try {
            if (request.resolveActivity(packageManager) != null) {
                startActivity(request)
                return
            }
            val list = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            if (list.resolveActivity(packageManager) != null) {
                startActivity(list)
                return
            }
            Toast.makeText(
                this,
                "IVI pil optimizasyonu ayarını desteklemiyor. Nöbet yine de ön plan servisiyle çalışır.",
                Toast.LENGTH_LONG
            ).show()
            openAppDetailsSettings()
        } catch (_: Throwable) {
            Toast.makeText(
                this,
                "IVI pil optimizasyonu ayarını desteklemiyor. Nöbet yine de ön plan servisiyle çalışır.",
                Toast.LENGTH_LONG
            ).show()
            openAppDetailsSettings()
        }
    }

    private fun openAppDetailsSettings() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        } catch (_: Throwable) {
        }
    }

    private fun openAppNotificationSettings() {
        try {
            startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            )
        } catch (_: Throwable) {
            try {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            } catch (_: Throwable) {
            }
        }
    }

    private fun refreshUi() {
        if (!::binding.isInitialized) return
        val running = GuardService.isRunning
        val autoGuard = Prefs.autoGuard(this)
        if (running) {
            // Panel köprüsü döngüsü çalışmıyorsa (ör. konu değiştiyse) başlat; çalışıyorsa etkisiz.
            try {
                PanelLink.start(this, Prefs.topic(this))
            } catch (_: Throwable) {
            }
            val autoSource = Prefs.guardSource(this) == Prefs.SOURCE_AUTO
            binding.tvStatus.text = if (autoSource) "OTOMATİK NÖBET AKTİF" else "NÖBET AKTİF"
            binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.success))
            binding.tvStatusDetail.text =
                (if (autoSource) "Araç kapandığı için otomatik başladı; ekran yanınca (araç açılınca) kendiliğinden biter. " else "Elle başlatıldı. ") +
                "Hareket algılama: " +
                (if (Prefs.motionEnabled(this)) "açık" else "kapalı") +
                ". Panel köprüsü: ${PanelLink.statusText()}. " +
                "Uygulamayı kapatsan veya ekranı kilitlesen bile nöbet sürer."
        } else {
            binding.tvStatus.text = "NÖBET BEKLEMEDE"
            binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.text_muted))
            binding.tvStatusDetail.text = if (autoGuard) {
                "Otomatik nöbet açık: ekran kapanınca ${Prefs.autoDelaySec(this)} saniye sonra nöbet kendiliğinden başlar, ekran yanınca biter. Elle de başlatabilirsin. Panel köprüsü nöbet başlayınca açılır."
            } else {
                "Nöbet henüz başlamadı. Başlattığında servis arka planda çalışır; panel köprüsü de o zaman açılır."
            }
        }
        binding.btnStart.isEnabled = !running
        binding.btnStop.isEnabled = running
        binding.btnStart.visibility = if (running) View.GONE else View.VISIBLE
        binding.btnStop.visibility = if (running) View.VISIBLE else View.GONE

        binding.tvNotificationPerm.text = if (notificationsAllowed()) "Açık" else "Kapalı — uyarılar görünmez"
        binding.tvCameraPerm.text =
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                "Açık"
            } else {
                "Kapalı — hareket algılama çalışmaz"
            }

        val pm = getSystemService(PowerManager::class.java)
        val ignoring = pm?.isIgnoringBatteryOptimizations(packageName) == true
        binding.tvBattery.text = if (ignoring) {
            "Muaf — arka planda kalabilir"
        } else {
            "IVI desteklemiyorsa sorun değil: nöbet servisi kendi kendine ayakta kalır"
        }
        binding.btnBattery.text = if (ignoring) "Ayarlar" else "Bilgi / Dene"

        val bydAutoIntent = try {
            packageManager.getLaunchIntentForPackage(BYD_AUTOSTART_PKG)
        } catch (_: Throwable) {
            null
        }
        if (bydAutoIntent != null) {
            binding.tvBydAuto.text = "Ekran bulundu: Nöbetçi'yi listede aç (araç kapanınca arka planda kalması için)"
            binding.btnBydAuto.text = "Aç"
        } else {
            binding.tvBydAuto.text = "Bu araçta BYD listesi yok; uygulama ayarlarından pil kısıtlamasını kaldır"
            binding.btnBydAuto.text = "Ayarlar"
        }

        binding.tvStorage.text = Storage.describeTarget(this)
        binding.btnStorage.text = if (Prefs.storageTreeUri(this) == null) "Klasör seç" else "Değiştir"

        binding.switchMotion.isChecked = Prefs.motionEnabled(this)
        binding.switchPerson.isChecked = Prefs.personEnabled(this)
        binding.btnProximity.text = "Yakınlık: %${Prefs.proximityPercent(this)}"
        binding.switchClip.isChecked = Prefs.clipEnabled(this)
        binding.switchAlarm.isChecked = Prefs.alarmEnabled(this)
        binding.switchLocation.isChecked = Prefs.locationEnabled(this)
        binding.btnHeartbeat.text = "Canlılık: ${Prefs.heartbeatMin(this)} dk"
        binding.switchAuto.isChecked = autoGuard
        binding.btnAutoDelay.text = "Gecikme: ${Prefs.autoDelaySec(this)} sn"
        val camIds = Prefs.cameraIds(this)
        binding.btnCamera.text = when {
            camIds.isEmpty() -> "Kamera: Otomatik"
            camIds.size == 1 -> {
                val one = camIds[0]
                if (one.startsWith(BydAvm.PREFIX)) {
                    val id = one.removePrefix(BydAvm.PREFIX).toIntOrNull() ?: 0
                    "Kamera: AVM $id (${BydAvm.channelName(id)})"
                } else {
                    "Kamera: #$one"
                }
            }
            else -> {
                val avmCount = camIds.count { it.startsWith(BydAvm.PREFIX) }
                if (avmCount == camIds.size) "Kamera: ${camIds.size} AVM kanalı (360°)"
                else "Kamera: ${camIds.size} seçili (360°)"
            }
        }
        binding.tvEvents.text = Prefs.events(this).ifBlank { "Henüz olay yok." }
        binding.tvTopic.text = Prefs.topic(this)
        binding.tvVersion.text = "v${UpdateManager.currentVersionName(this)} (${UpdateManager.currentVersionCode(this)})"
        updateInstallButton()
    }

    private fun notificationsAllowed(): Boolean {
        return NotificationManagerCompat.from(this).areNotificationsEnabled()
    }
}
