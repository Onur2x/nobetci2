package com.nobetci.app

import android.content.Context
import android.content.pm.PackageManager

/**
 * BYD araç sinyali keşfi (yalnızca okuma/rapor). Kapı kilidi, kontak, vites gibi veriler
 * DiLink'te android.hardware.bydauto.* sınıfları ve imza/yetkili BYDAUTO_* izinleriyle
 * sunulur; normal kurulumlu bir uygulamaya genelde kapalıdır. Bu sınıf ne olduğunu yoklar
 * ve sonucu gösterir; erişim varsa sonraki sürümde gerçek sinyaller bağlanır.
 */
object VehicleProbe {
    data class Result(
        val classes: List<String>,
        val permissions: List<Pair<String, Boolean>>
    ) {
        val anyAccess: Boolean get() = permissions.any { it.second } || classes.isNotEmpty()
    }

    private val CLASSES = listOf(
        "android.hardware.bydauto.BYDAutoDeviceManager",
        "android.hardware.bydauto.ac.BYDAutoAcDevice",
        "android.hardware.bydauto.bodywork.BYDAutoBodyworkDevice",
        "android.hardware.bydauto.door.BYDAutoDoorLockDevice",
        "android.hardware.bydauto.engine.BYDAutoEngineDevice",
        "android.hardware.bydauto.gearbox.BYDAutoGearboxDevice",
        "android.hardware.bydauto.instrument.BYDAutoInstrumentDevice",
        "android.hardware.bydauto.location.BYDAutoLocationDevice",
        "android.hardware.bydauto.speed.BYDAutoSpeedDevice",
        "android.hardware.bydauto.power.BYDAutoPowerDevice",
        "android.hardware.bydauto.battery.BYDAutoBatteryDevice",
        "android.hardware.bydauto.setting.BYDAutoSettingDevice",
        "android.hardware.bydauto.sensor.BYDAutoSensorDevice"
    )

    private val PERMISSIONS = listOf(
        "android.permission.BYDAUTO_DOOR_LOCK_GET",
        "android.permission.BYDAUTO_ENGINE_GET",
        "android.permission.BYDAUTO_GEARBOX_GET",
        "android.permission.BYDAUTO_POWER_GET",
        "android.permission.BYDAUTO_INSTRUMENT_GET",
        "android.permission.BYDAUTO_BODYWORK_GET",
        "android.permission.BYDAUTO_SPEED_GET",
        "android.permission.BYDAUTO_BATTERY_GET",
        "android.permission.BYDAUTO_CHARGING_GET",
        "android.permission.BYDAUTO_SETTING_GET"
    )

    fun probe(context: Context): Result {
        val found = CLASSES.filter { name ->
            try {
                Class.forName(name)
                true
            } catch (_: Throwable) {
                false
            }
        }
        val perms = PERMISSIONS.map { perm ->
            val granted = try {
                context.packageManager.checkPermission(perm, context.packageName) == PackageManager.PERMISSION_GRANTED
            } catch (_: Throwable) {
                false
            }
            perm to granted
        }
        return Result(found, perms)
    }

    fun describe(result: Result): String = buildString {
        append("BYD araç sınıfları: ")
        if (result.classes.isEmpty()) append("bulunamadı") else append(result.classes.size).append(" bulundu")
        append("\n")
        result.classes.forEach { append("  • ").append(it.substringAfterLast('.')).append("\n") }
        val granted = result.permissions.filter { it.second }
        append("BYD araç izinleri: ")
        if (granted.isEmpty()) append("hiçbiri verilmemiş") else append(granted.size).append(" açık")
        if (granted.isNotEmpty()) {
            append("\n")
            granted.forEach { append("  • ").append(it.first.substringAfter("BYDAUTO_")).append("\n") }
        }
        append("\n")
        if (result.classes.isEmpty() && granted.isEmpty()) {
            append("Bu cihazda üçüncü taraf uygulamaya araç verisi açık değil. Otomatik nöbet ekran aç/kapa sinyaliyle çalışır.")
        } else if (granted.isEmpty()) {
            append("Sınıflar var ama izinler verilmemiş; veri okunamaz. Otomatik nöbet ekran aç/kapa sinyaliyle çalışır.")
        } else {
            append("Araç verisine erişim var; sonraki sürümde kapı kilidi/kontak sinyalleri bağlanabilir.")
        }
    }
}
