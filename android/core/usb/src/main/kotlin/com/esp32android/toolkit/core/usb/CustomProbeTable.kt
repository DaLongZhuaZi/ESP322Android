package com.esp32android.toolkit.core.usb

import com.hoho.android.usbserial.driver.CdcAcmSerialDriver
import com.hoho.android.usbserial.driver.Ch34xSerialDriver
import com.hoho.android.usbserial.driver.ProbeTable
import com.hoho.android.usbserial.driver.UsbSerialProber

/**
 * 自定义 USB 串口驱动探测表。
 * 显式补全乐鑫原生 USB-Serial/JTAG / ROM 枚举及 WCH CH9102/CH343 映射。
 */
object CustomProbeTable {
    fun createProber(): UsbSerialProber {
        val table: ProbeTable = UsbSerialProber.getDefaultProbeTable()
        // Espressif 乐鑫原生 USB (S2 / S3 / C3 / C6 / H2)
        table.addProduct(0x303A, 0x1001, CdcAcmSerialDriver::class.java)
        table.addProduct(0x303A, 0x0002, CdcAcmSerialDriver::class.java)
        table.addProduct(0x303A, 0x0009, CdcAcmSerialDriver::class.java)

        // WCH 沁恒 CH9102 / CH343 显式映射
        table.addProduct(0x1A86, 0x55D4, CdcAcmSerialDriver::class.java)
        table.addProduct(0x1A86, 0x55D3, Ch34xSerialDriver::class.java)
        return UsbSerialProber(table)
    }
}
