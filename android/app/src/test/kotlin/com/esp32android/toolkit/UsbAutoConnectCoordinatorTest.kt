package com.esp32android.toolkit

import com.esp32android.toolkit.core.usb.UsbDeviceInfo
import com.esp32android.toolkit.ui.connect.AutoConnectActionType
import com.esp32android.toolkit.ui.connect.UsbAutoConnectCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UsbAutoConnectCoordinatorTest {

    private fun fakeDevice(id: Int, hasPerm: Boolean): UsbDeviceInfo = UsbDeviceInfo(
        deviceId = id,
        vendorId = 0x303A,
        productId = 0x1001,
        deviceName = "/dev/bus/usb/001/00$id",
        productName = "ESP32-C3 #$id",
        driverName = "CdcAcm",
        portCount = 1,
        hasPermission = hasPerm,
    )

    @Test
    fun `empty device list or already connected triggers no action`() {
        val coord = UsbAutoConnectCoordinator()
        assertEquals(AutoConnectActionType.NONE, coord.evaluate(emptyList(), isConnected = false).type)
        assertEquals(
            AutoConnectActionType.NONE,
            coord.evaluate(listOf(fakeDevice(1, true)), isConnected = true).type,
        )
    }

    @Test
    fun `single authorized device auto-connects once and respects manual disconnect until replug`() {
        val coord = UsbAutoConnectCoordinator()
        val dev = fakeDevice(10, hasPerm = true)

        val first = coord.evaluate(listOf(dev), isConnected = false)
        assertEquals(AutoConnectActionType.CONNECT_SINGLE, first.type)
        assertEquals(10, first.targetDevice?.deviceId)

        // 同设备未拔出前再次评估不重复触发
        assertEquals(AutoConnectActionType.NONE, coord.evaluate(listOf(dev), isConnected = false).type)

        // 手动断开后依然抑制
        coord.markManuallyDisconnected(10, setOf(10))
        assertEquals(AutoConnectActionType.NONE, coord.evaluate(listOf(dev), isConnected = false).type)

        // 拔掉并重插后恢复自动连接
        assertEquals(AutoConnectActionType.NONE, coord.evaluate(emptyList(), isConnected = false).type)
        val replug = coord.evaluate(listOf(dev), isConnected = false)
        assertEquals(AutoConnectActionType.CONNECT_SINGLE, replug.type)
    }

    @Test
    fun `single unauthorized device requests permission automatically once`() {
        val coord = UsbAutoConnectCoordinator()
        val dev = fakeDevice(20, hasPerm = false)

        val first = coord.evaluate(listOf(dev), isConnected = false)
        assertEquals(AutoConnectActionType.REQUEST_PERMISSION_SINGLE, first.type)
        assertEquals(20, first.targetDevice?.deviceId)
        assertEquals(AutoConnectActionType.NONE, coord.evaluate(listOf(dev), isConnected = false).type)
    }

    @Test
    fun `multiple devices prompt picker once and avoid re-prompt after dismissal`() {
        val coord = UsbAutoConnectCoordinator()
        val d1 = fakeDevice(1, true)
        val d2 = fakeDevice(2, true)
        val list = listOf(d1, d2)

        val prompt = coord.evaluate(list, isConnected = false)
        assertEquals(AutoConnectActionType.PROMPT_MULTI_DEVICE, prompt.type)
        assertEquals(2, prompt.candidates.size)
        assertNull(prompt.targetDevice)

        // 同一设备集合不重复弹窗
        assertEquals(AutoConnectActionType.NONE, coord.evaluate(list, isConnected = false).type)

        // 用户取消后仍抑制；插来第 3 台新设备则重新询问
        coord.markMultiPromptDismissed(setOf(1, 2))
        assertEquals(AutoConnectActionType.NONE, coord.evaluate(list, isConnected = false).type)

        val d3 = fakeDevice(3, false)
        val prompt3 = coord.evaluate(listOf(d1, d2, d3), isConnected = false)
        assertEquals(AutoConnectActionType.PROMPT_MULTI_DEVICE, prompt3.type)
        assertEquals(3, prompt3.candidates.size)
    }
}
