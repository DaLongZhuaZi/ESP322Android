package com.esp32android.toolkit.core.usb

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.provider.Settings

data class DiagnosticsSnapshot(
    val usbHostSupported: Boolean,
    val batteryPercent: Int,
    val isLowBatteryWarning: Boolean,
    val manufacturer: String,
    val romOtgHint: String,
)

/**
 * 连接链路体检与国产 ROM OTG 设置页安全跳转工具。
 */
object DeviceDiagnostics {

    fun collect(context: Context): DiagnosticsSnapshot {
        val hostSupported = context.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST)
        val batteryManager = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val batteryPct = batteryManager
            ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            ?.takeIf { it in 0..100 }
            ?: -1

        val manufacturer = Build.MANUFACTURER.orEmpty()
        val hint = buildRomHint(manufacturer)
        return DiagnosticsSnapshot(
            usbHostSupported = hostSupported,
            batteryPercent = batteryPct,
            isLowBatteryWarning = batteryPct in 0..14,
            manufacturer = manufacturer.ifBlank { "Android" },
            romOtgHint = hint,
        )
    }

    /**
     * 尝试直接跳转厂商 OTG 设置页；全部候选失败则降级至通用系统设置页。
     */
    fun openOtgSettings(context: Context): Boolean {
        val m = Build.MANUFACTURER.lowercase()
        val candidates = mutableListOf<Intent>()

        when {
            m.contains("oppo") || m.contains("oneplus") || m.contains("realme") -> {
                candidates += Intent().setComponent(
                    ComponentName("com.coloros.settings", "com.coloros.settings.OtgSettingsActivity"),
                )
                candidates += Intent().setComponent(
                    ComponentName("com.android.settings", "com.oplus.settings.feature.othersettings.OtgConnectionActivity"),
                )
            }
            m.contains("vivo") || m.contains("iqoo") -> {
                candidates += Intent().setComponent(
                    ComponentName("com.android.settings", "com.vivo.settings.OtgSettingsActivity"),
                )
            }
            m.contains("xiaomi") || m.contains("redmi") -> {
                candidates += Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)
            }
        }
        candidates += Intent(Settings.ACTION_SETTINGS)

        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val launched = runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (launched) return true
        }
        return false
    }

    private fun buildRomHint(manufacturer: String): String {
        val m = manufacturer.lowercase()
        return when {
            m.contains("oppo") || m.contains("oneplus") || m.contains("realme") ->
                "ColorOS / OxygenOS / Realme UI 默认关闭 OTG 且 10 分钟无连接会自动关闭，请前往「设置 -> 系统设置/其他设置 -> OTG 连接」手动开启。"
            m.contains("vivo") || m.contains("iqoo") ->
                "OriginOS / FuntouchOS 需在「设置 -> 蓝牙与设备/更多设置 -> OTG」打开开关（闲置 5~10 分钟自动关闭）。"
            m.contains("xiaomi") || m.contains("redmi") ->
                "HyperOS / MIUI 通常默认支持 OTG，若无法识别可尝试开启「开发者选项 -> 默认 USB 配置」。"
            m.contains("huawei") || m.contains("honor") ->
                "HarmonyOS / MagicOS 若提示仅充电，请在下拉通知栏将 USB 用途切换为传输文件或 MIDI。"
            else ->
                "若插线后无枚举反应，请检查手机 OTG 开关、更换全功能 C2C 数据线，或确认开发板 CC 引脚已焊 5.1kΩ 下拉电阻。"
        }
    }
}
