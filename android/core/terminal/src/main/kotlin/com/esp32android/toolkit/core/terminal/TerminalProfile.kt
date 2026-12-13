package com.esp32android.toolkit.core.terminal

import kotlinx.serialization.Serializable

/**
 * 常用串口调试场景配置 Profile（预设方案）。
 */
@Serializable
data class TerminalProfile(
    val id: String,
    val name: String,
    val description: String,
    val config: SerialConfig,
) {
    companion object {
        val BuiltInPresets: List<TerminalProfile> = listOf(
            TerminalProfile(
                id = "esp_idf_default",
                name = "ESP-IDF 默认",
                description = "115200 8N1 + ANSI 彩色日志渲染",
                config = SerialConfig(
                    baudRate = 115200,
                    ansiColorEnabled = true,
                    lineEnding = LineEndingOption.LF,
                ),
            ),
            TerminalProfile(
                id = "arduino_s3_native_usb",
                name = "Arduino S3 原生 USB",
                description = "115200 8N1 + 默认拉高 DTR 激活 CDC 日志输出",
                config = SerialConfig(
                    baudRate = 115200,
                    initialDtr = true,
                    initialRts = false,
                    ansiColorEnabled = true,
                ),
            ),
            TerminalProfile(
                id = "at_command",
                name = "AT 指令调试",
                description = "115200 8N1 + CRLF 换行 + 本地回显",
                config = SerialConfig(
                    baudRate = 115200,
                    lineEnding = LineEndingOption.CRLF,
                    localEcho = true,
                    ansiColorEnabled = false,
                ),
            ),
            TerminalProfile(
                id = "binary_modbus",
                name = "二进制 / Modbus 协议",
                description = "9600 8N1 + HEX 视图 + 无换行符",
                config = SerialConfig(
                    baudRate = 9600,
                    encoding = DisplayEncoding.HEX,
                    lineEnding = LineEndingOption.NONE,
                    ansiColorEnabled = false,
                ),
            ),
        )
    }
}
