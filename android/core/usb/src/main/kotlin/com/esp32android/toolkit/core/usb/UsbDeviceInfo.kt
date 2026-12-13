package com.esp32android.toolkit.core.usb

/**
 * 已枚举 USB 串口设备的轻量信息模型。
 */
data class UsbDeviceInfo(
    val deviceId: Int,
    val vendorId: Int,
    val productId: Int,
    val deviceName: String,
    val productName: String?,
    val driverName: String,
    val portCount: Int,
    val hasPermission: Boolean,
) {
    val vendorIdHex: String
        get() = "0x%04X".format(vendorId)

    val productIdHex: String
        get() = "0x%04X".format(productId)

    val isEspNativeUsb: Boolean
        get() = vendorId == ESPRESSIF_VID

    companion object {
        const val ESPRESSIF_VID = 0x303A
    }
}
