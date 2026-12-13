package com.esp32android.toolkit.core.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbResetAndSpecTest {
    @Test
    fun `native esp32 usb vid detection and hex formatting`() {
        val c3 = UsbDeviceInfo(
            deviceId = 1002,
            vendorId = 0x303A,
            productId = 0x1001,
            deviceName = "/dev/bus/usb/001/002",
            productName = "USB JTAG/serial debug unit",
            driverName = "CdcAcmSerialDriver",
            portCount = 1,
            hasPermission = true,
        )
        assertTrue(c3.isEspNativeUsb)
        assertEquals("0x303A", c3.vendorIdHex)
        assertEquals("0x1001", c3.productIdHex)

        val ch340 = c3.copy(vendorId = 0x1A86, productId = 0x7523, driverName = "Ch34xSerialDriver")
        assertFalse(ch340.isEspNativeUsb)
        assertEquals("0x1A86", ch340.vendorIdHex)
    }

    @Test
    fun `reset timings defaults remain in safe bounds`() {
        val timings = ResetTimings()
        assertEquals(100L, timings.enLowDelayMs)
        assertEquals(50L, timings.gpio0LowDelayMs)
        assertEquals(50L, timings.nativeResetHoldMs)
        assertEquals(5000L, timings.reenumerationTimeoutMs)
        assertEquals(4, ResetStrategy.entries.size)
    }
}
