package com.esp32android.toolkit.core.usb

/**
 * 自动下载复位策略（区分外置串口桥、乐鑫原生 USB 与手动按键模式）。
 */
enum class ResetStrategy {
    /** 根据 USB VID 自动选择外置 UART 桥或原生 USB 策略。 */
    AUTO,

    /** 经典外置串口桥（CP210x/CH340/FT232 + 双三极管电路）。 */
    CLASSIC_UART_BRIDGE,

    /** 乐鑫原生 USB-Serial/JTAG 片内控制线解码策略。 */
    NATIVE_USB_SERIAL_JTAG,

    /** 跳过 DTR/RTS 切换，引导用户手动按 BOOT + RST。 */
    MANUAL_BOOT,
}

/**
 * 复位脉冲可调延时参数（毫秒）。
 */
data class ResetTimings(
    val enLowDelayMs: Long = 100L,
    val gpio0LowDelayMs: Long = 50L,
    val nativeResetHoldMs: Long = 50L,
    val reenumerationTimeoutMs: Long = 5000L,
)
