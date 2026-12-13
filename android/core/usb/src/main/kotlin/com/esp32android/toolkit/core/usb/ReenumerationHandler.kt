package com.esp32android.toolkit.core.usb

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 原生 USB 重枚举等待与自动续接处理器（主要服务于 ESP32-S2/S3 切换下载模式时的总线断开重连）。
 */
class ReenumerationHandler(
    private val deviceManager: UsbDeviceManager,
) {
    /**
     * 在 [timeoutMs] 窗口内等待指定 [expectedVendorId] 的 USB 串口设备重新上线并完成授权。
     */
    suspend fun waitForDeviceReattached(
        expectedVendorId: Int,
        timeoutMs: Long = 5000L,
    ): UsbDeviceInfo? {
        return withTimeoutOrNull(timeoutMs.coerceAtLeast(1000L)) {
            var permissionRequestedDeviceId: Int? = null
            while (true) {
                val list = deviceManager.refreshDevices()
                val target = list.firstOrNull { it.vendorId == expectedVendorId }
                if (target != null) {
                    if (target.hasPermission) {
                        return@withTimeoutOrNull target
                    }
                    if (permissionRequestedDeviceId != target.deviceId) {
                        permissionRequestedDeviceId = target.deviceId
                        deviceManager.requestPermission(target.deviceId)
                    }
                }
                delay(180L)
            }
            @Suppress("UNREACHABLE_CODE")
            null
        }
    }
}
