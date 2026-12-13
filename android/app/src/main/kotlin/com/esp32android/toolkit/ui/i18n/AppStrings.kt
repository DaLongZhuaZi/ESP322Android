package com.esp32android.toolkit.ui.i18n

import androidx.compose.runtime.staticCompositionLocalOf
import java.util.Locale

data class AppStrings(
    val navConnect: String,
    val navFlasher: String,
    val navTerminal: String,
    val navTunnel: String,
    val navSettings: String,

    val bannerUsbConnected: String,
    val bannerUsbDisconnected: String,
    val bannerBridgeOnline: String,
    val bannerBridgeOffline: String,

    val connectTitle: String,
    val connectSubtitle: String,
    val connectRefresh: String,
    val connectQuickGuideTitle: String,
    val connectQuickGuideBody: String,

    val flasherTitle: String,
    val flasherNeedConnect: String,
    val flasherGoConnect: String,

    val terminalOnline: String,
    val terminalOffline: String,

    val tunnelTitle: String,
    val tunnelSubtitle: String,
    val tunnelPairTitle: String,
    val tunnelPairHint: String,
    val tunnelGenerateUri: String,
    val tunnelCopyCommand: String,
    val tunnelQrCaption: String,
    val tunnelNoClientsHint: String,

    val settingsTitle: String,
    val settingsResetStrategyTitle: String,
    val settingsResetSaved: String,
    val settingsAdvancedTimingTitle: String,
    val settingsAdvancedExpand: String,
    val settingsAdvancedCollapse: String,
    val settingsSaveTimings: String,
    val settingsTimingsSaved: String,
    val settingsCompatTitle: String,
    val settingsForceNoStub: String,
    val settingsForceNoStubDesc: String,
    val settingsBatteryWhitelist: String,

    val settingsLangThemeTitle: String,
    val settingsLanguageLabel: String,
    val settingsThemeLabel: String,
    val optionFollowSystem: String,
    val optionLangZh: String,
    val optionLangEn: String,
    val optionThemeLight: String,
    val optionThemeDark: String,

    val settingsAboutTitle: String,
    val settingsCurrentVersion: String,
    val settingsCheckUpdate: String,
    val settingsCheckingUpdate: String,
    val settingsUpdateUpToDate: String,
    val settingsUpdateAvailable: String,
    val settingsUpdateOpenRelease: String,
    val settingsCopyDiag: String,
    val settingsDiagCopied: String,
    val settingsOpenLicenses: String,
    val settingsLicenseDialogTitle: String,
    val settingsLicenseDialogBody: String,
    val actionClose: String,
)

val ZhStrings = AppStrings(
    navConnect = "连接",
    navFlasher = "刷写",
    navTerminal = "终端",
    navTunnel = "隧道",
    navSettings = "设置",

    bannerUsbConnected = "USB 已就绪",
    bannerUsbDisconnected = "USB 未连接",
    bannerBridgeOnline = "转接网关运行中",
    bannerBridgeOffline = "网关未开启",

    connectTitle = "连接与诊断",
    connectSubtitle = "C2C USB 设备枚举、授权与链路体检",
    connectRefresh = "刷新设备",
    connectQuickGuideTitle = "快速上手（3 步联动桌面与 AI Agent）",
    connectQuickGuideBody = "1. 插入 C2C 数据线并在下方授予 USB 权限；\n2. 前往「隧道」页启动转接网关并生成配对二维码/URI；\n3. 电脑运行 `espbridge pair` 或 `espbridge agent install` 即可远程调试与刷写。",

    flasherTitle = "固件刷写与维护",
    flasherNeedConnect = "尚未连接 ESP32 USB 设备",
    flasherGoConnect = "前往连接页",

    terminalOnline = "在线",
    terminalOffline = "离线",

    tunnelTitle = "远程转接与隧道",
    tunnelSubtitle = "暴露硬件能力给桌面 CLI / TUI (espbridge) 与 AI Agent",
    tunnelPairTitle = "一次性安全配对",
    tunnelPairHint = "配对 URI 自动携带所有活跃隧道端点（LAN / Tailnet / Cloudflared / ADB），5 分钟有效。",
    tunnelGenerateUri = "生成配对 URI",
    tunnelCopyCommand = "复制命令",
    tunnelQrCaption = "扫码配对（含证书指纹与一次性凭证）",
    tunnelNoClientsHint = "暂无已配对的桌面端，请先启动网关并生成配对 URI。",

    settingsTitle = "全局设置",
    settingsResetStrategyTitle = "自动下载复位策略",
    settingsResetSaved = "已切换复位策略",
    settingsAdvancedTimingTitle = "高级复位脉冲延时微调 (ms)",
    settingsAdvancedExpand = "展开高级微调",
    settingsAdvancedCollapse = "收起",
    settingsSaveTimings = "保存复位参数",
    settingsTimingsSaved = "复位延时参数已保存",
    settingsCompatTitle = "烧录兼容与后台保活",
    settingsForceNoStub = "强制 --no-stub 兼容模式",
    settingsForceNoStubDesc = "跳过 RAM Stub 上传，直接调用 ROM Bootloader 慢速烧录",
    settingsBatteryWhitelist = "打开系统电池优化白名单设置",

    settingsLangThemeTitle = "语言与外观",
    settingsLanguageLabel = "界面语言",
    settingsThemeLabel = "主题模式",
    optionFollowSystem = "跟随系统",
    optionLangZh = "简体中文",
    optionLangEn = "English",
    optionThemeLight = "浅色",
    optionThemeDark = "深色",

    settingsAboutTitle = "版本更新、诊断与开源合规",
    settingsCurrentVersion = "当前版本: v%s",
    settingsCheckUpdate = "检查更新",
    settingsCheckingUpdate = "正在检查最新版本...",
    settingsUpdateUpToDate = "已是最新版本 (v%s)",
    settingsUpdateAvailable = "发现新版本 v%s（当前 v%s）",
    settingsUpdateOpenRelease = "前往 Release 下载校验",
    settingsCopyDiag = "复制系统诊断报告",
    settingsDiagCopied = "已复制脱敏诊断报告到剪贴板",
    settingsOpenLicenses = "开源许可与第三方声明",
    settingsLicenseDialogTitle = "开源许可与第三方声明",
    settingsLicenseDialogBody = "ESP322Android 主体代码采用 Apache License 2.0 开源协议发布。\n\n集成关键开源组件：\n• usb-serial-for-android (MIT)\n• Ktor / Kotlinx Coroutines & Serialization (Apache-2.0)\n• ZXing Core (Apache-2.0)\n• Tailscale tsnet (BSD-3-Clause) / cloudflared (Apache-2.0)\n• Espressif esptool Flasher Stub JSON 资产 (GPL-2.0-or-later，支持以 --no-stub 替代)\n\n完整 NOTICE 文本请查阅仓库根目录 THIRD_PARTY_NOTICES.md。",
    actionClose = "关闭",
)

val EnStrings = AppStrings(
    navConnect = "Connect",
    navFlasher = "Flasher",
    navTerminal = "Terminal",
    navTunnel = "Tunnel",
    navSettings = "Settings",

    bannerUsbConnected = "USB Ready",
    bannerUsbDisconnected = "USB Disconnected",
    bannerBridgeOnline = "Bridge Active",
    bannerBridgeOffline = "Bridge Stopped",

    connectTitle = "Connect & Diagnostics",
    connectSubtitle = "USB-C OTG enumeration, permissions, and link health",
    connectRefresh = "Refresh",
    connectQuickGuideTitle = "Quick Start (3 Steps to Desktop & AI Agents)",
    connectQuickGuideBody = "1. Plug in your ESP32 via USB-C and grant USB permission below;\n2. Open the Tunnel tab to start the bridge gateway and generate a pairing QR/URI;\n3. Run `espbridge pair` or `espbridge agent install` on desktop to flash & debug remotely.",

    flasherTitle = "Flasher & Maintenance",
    flasherNeedConnect = "No ESP32 USB device connected",
    flasherGoConnect = "Go to Connect",

    terminalOnline = "Online",
    terminalOffline = "Offline",

    tunnelTitle = "Remote Bridge & Tunnels",
    tunnelSubtitle = "Expose USB hardware to desktop CLI/TUI (espbridge) & AI Agents",
    tunnelPairTitle = "One-Time Secure Pairing",
    tunnelPairHint = "URI carries all active endpoints (LAN / Tailnet / Cloudflared / ADB), valid for 5 minutes.",
    tunnelGenerateUri = "Generate Pairing URI",
    tunnelCopyCommand = "Copy Command",
    tunnelQrCaption = "Pairing QR Code (includes TLS cert pin & one-time code)",
    tunnelNoClientsHint = "No paired desktop clients yet. Start the bridge and generate a pairing URI.",

    settingsTitle = "Settings",
    settingsResetStrategyTitle = "Auto-Download Reset Strategy",
    settingsResetSaved = "Reset strategy updated",
    settingsAdvancedTimingTitle = "Advanced Reset Pulse Timings (ms)",
    settingsAdvancedExpand = "Expand Timings",
    settingsAdvancedCollapse = "Collapse",
    settingsSaveTimings = "Save Reset Timings",
    settingsTimingsSaved = "Reset pulse timings saved",
    settingsCompatTitle = "Compatibility & Background Keep-Alive",
    settingsForceNoStub = "Force --no-stub Compatibility Mode",
    settingsForceNoStubDesc = "Skip RAM stub upload and flash slowly via ROM bootloader",
    settingsBatteryWhitelist = "Open Battery Optimization Whitelist",

    settingsLangThemeTitle = "Language & Appearance",
    settingsLanguageLabel = "App Language",
    settingsThemeLabel = "Theme Mode",
    optionFollowSystem = "System",
    optionLangZh = "简体中文",
    optionLangEn = "English",
    optionThemeLight = "Light",
    optionThemeDark = "Dark",

    settingsAboutTitle = "Updates, Diagnostics & Open Source",
    settingsCurrentVersion = "Current Version: v%s",
    settingsCheckUpdate = "Check Updates",
    settingsCheckingUpdate = "Checking latest release...",
    settingsUpdateUpToDate = "Up to date (v%s)",
    settingsUpdateAvailable = "Update available: v%s (current v%s)",
    settingsUpdateOpenRelease = "Open Release Page",
    settingsCopyDiag = "Copy Diagnostics Report",
    settingsDiagCopied = "Sanitized diagnostics report copied to clipboard",
    settingsOpenLicenses = "Open Source Licenses",
    settingsLicenseDialogTitle = "Open Source Licenses & Notices",
    settingsLicenseDialogBody = "ESP322Android is licensed under the Apache License, Version 2.0.\n\nEmbedded Third-Party Components:\n• usb-serial-for-android (MIT)\n• Ktor / Kotlinx Coroutines & Serialization (Apache-2.0)\n• ZXing Core (Apache-2.0)\n• Tailscale tsnet (BSD-3-Clause) / cloudflared (Apache-2.0)\n• Espressif esptool Flasher Stub JSON assets (GPL-2.0-or-later; optional via --no-stub)\n\nSee THIRD_PARTY_NOTICES.md in the repository root for full notices.",
    actionClose = "Close",
)

val LocalAppStrings = staticCompositionLocalOf { ZhStrings }

fun resolveAppStrings(languagePref: String, locale: Locale = Locale.getDefault()): AppStrings {
    return when (languagePref.lowercase(Locale.ROOT)) {
        "zh", "zh-cn" -> ZhStrings
        "en", "en-us" -> EnStrings
        else -> if (locale.language.equals("zh", ignoreCase = true)) ZhStrings else EnStrings
    }
}
