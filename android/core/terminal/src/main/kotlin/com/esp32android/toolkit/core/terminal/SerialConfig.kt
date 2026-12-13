package com.esp32android.toolkit.core.terminal

import kotlinx.serialization.Serializable

@Serializable
enum class StopBitsOption(val value: Int) {
    ONE(1),
    ONE_POINT_FIVE(3),
    TWO(2),
}

@Serializable
enum class ParityOption(val value: Int) {
    NONE(0),
    ODD(1),
    EVEN(2),
    MARK(3),
    SPACE(4),
}

@Serializable
enum class FlowControlOption {
    NONE,
    RTS_CTS,
    DTR_DSR,
    XON_XOFF,
}

@Serializable
enum class LineEndingOption(val suffix: String) {
    LF("\n"),
    CR("\r"),
    CRLF("\r\n"),
    NONE(""),
}

@Serializable
enum class DisplayEncoding {
    UTF_8,
    GBK,
    ISO_8859_1,
    HEX,
}

/**
 * 全量串口软件配置模型（覆盖物理层、编码层、ANSI 与硬件控制线）。
 */
@Serializable
data class SerialConfig(
    val baudRate: Int = 115200,
    val dataBits: Int = 8,
    val stopBits: StopBitsOption = StopBitsOption.ONE,
    val parity: ParityOption = ParityOption.NONE,
    val flowControl: FlowControlOption = FlowControlOption.NONE,
    val lineEnding: LineEndingOption = LineEndingOption.LF,
    val encoding: DisplayEncoding = DisplayEncoding.UTF_8,
    val ansiColorEnabled: Boolean = true,
    val localEcho: Boolean = false,
    val initialDtr: Boolean = false,
    val initialRts: Boolean = false,
)
