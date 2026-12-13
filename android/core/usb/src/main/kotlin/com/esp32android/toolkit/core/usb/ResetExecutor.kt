package com.esp32android.toolkit.core.usb

import com.esp32android.toolkit.core.protocol.transport.SerialTransport
import kotlinx.coroutines.delay

/**
 * ESP32 复位时序执行器：支持外置串口桥与乐鑫原生 USB-Serial/JTAG 两套独立控制线时序。
 */
object ResetExecutor {

    suspend fun enterBootloader(
        transport: SerialTransport,
        strategy: ResetStrategy,
        isEspNativeUsb: Boolean,
        timings: ResetTimings = ResetTimings(),
    ) {
        val effective = when (strategy) {
            ResetStrategy.AUTO -> if (isEspNativeUsb) {
                ResetStrategy.NATIVE_USB_SERIAL_JTAG
            } else {
                ResetStrategy.CLASSIC_UART_BRIDGE
            }
            else -> strategy
        }

        when (effective) {
            ResetStrategy.CLASSIC_UART_BRIDGE -> {
                // 经典双三极管自动下载电路：1) 拉低 EN；2) 拉低 GPIO0 释放 EN；3) 释放 GPIO0
                transport.setDtr(false)
                transport.setRts(true)
                delay(timings.enLowDelayMs)

                transport.setDtr(true)
                transport.setRts(false)
                delay(timings.gpio0LowDelayMs)

                transport.setDtr(false)
                transport.setRts(false)
            }
            ResetStrategy.NATIVE_USB_SERIAL_JTAG -> {
                // 乐鑫原生 USB-Serial/JTAG 控制线真值表：1) DTR=true 置位下载标志；2) RTS=true 触发复位；3) 清零
                transport.setRts(false)
                transport.setDtr(true)
                delay(20L)

                transport.setRts(true)
                transport.setDtr(false)
                delay(timings.nativeResetHoldMs)

                transport.setRts(false)
                transport.setDtr(false)
            }
            ResetStrategy.MANUAL_BOOT,
            ResetStrategy.AUTO,
            -> Unit
        }
    }

    /**
     * 触发芯片硬复位正常运行（通过 EN/RTS 脉冲重启）。
     */
    suspend fun hardReset(transport: SerialTransport, isEspNativeUsb: Boolean) {
        if (isEspNativeUsb) {
            transport.setDtr(false)
            transport.setRts(true)
            delay(50L)
            transport.setRts(false)
        } else {
            transport.setDtr(false)
            transport.setRts(true)
            delay(100L)
            transport.setRts(false)
        }
    }
}
