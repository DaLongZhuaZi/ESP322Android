package com.esp32android.toolkit.core.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.hoho.android.usbserial.driver.UsbSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialProber
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

data class UsbPermissionEvent(
    val deviceId: Int,
    val granted: Boolean,
)

/**
 * USB 设备热插拔监听、自定义探测表枚举与 Android 14+ 合规显式权限申请。
 */
class UsbDeviceManager(
    context: Context,
    private val prober: UsbSerialProber = CustomProbeTable.createProber(),
) {
    private val appContext = context.applicationContext
    private val usbManager = appContext.getSystemService(Context.USB_SERVICE) as UsbManager
    private val permissionAction = "${appContext.packageName}.USB_PERMISSION"

    private val _devices = MutableStateFlow<List<UsbDeviceInfo>>(emptyList())
    val devices: StateFlow<List<UsbDeviceInfo>> = _devices.asStateFlow()

    private val _permissionEvents = MutableSharedFlow<UsbPermissionEvent>(extraBufferCapacity = 8)
    val permissionEvents: SharedFlow<UsbPermissionEvent> = _permissionEvents.asSharedFlow()

    private var registered = false

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED,
                UsbManager.ACTION_USB_DEVICE_DETACHED,
                -> refreshDevices()
            }
        }
    }

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != permissionAction) return
            val device: UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            }
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            refreshDevices()
            if (device != null) {
                _permissionEvents.tryEmit(UsbPermissionEvent(device.deviceId, granted))
            }
        }
    }

    fun start() {
        if (!registered) {
            val sysFilter = IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }
            ContextCompat.registerReceiver(
                appContext,
                systemReceiver,
                sysFilter,
                ContextCompat.RECEIVER_EXPORTED,
            )

            val permFilter = IntentFilter(permissionAction)
            ContextCompat.registerReceiver(
                appContext,
                permissionReceiver,
                permFilter,
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            registered = true
        }
        refreshDevices()
    }

    fun stop() {
        if (!registered) return
        runCatching { appContext.unregisterReceiver(systemReceiver) }
        runCatching { appContext.unregisterReceiver(permissionReceiver) }
        registered = false
    }

    fun refreshDevices(): List<UsbDeviceInfo> {
        val drivers = prober.findAllDrivers(usbManager)
        val list = drivers.map { driver ->
            val dev = driver.device
            UsbDeviceInfo(
                deviceId = dev.deviceId,
                vendorId = dev.vendorId,
                productId = dev.productId,
                deviceName = dev.deviceName,
                productName = dev.productName ?: dev.manufacturerName,
                driverName = driver.javaClass.simpleName,
                portCount = driver.ports.size,
                hasPermission = usbManager.hasPermission(dev),
            )
        }
        _devices.value = list
        return list
    }

    fun findDriver(deviceId: Int): UsbSerialDriver? =
        prober.findAllDrivers(usbManager).firstOrNull { it.device.deviceId == deviceId }

    fun hasPermission(device: UsbDevice): Boolean = usbManager.hasPermission(device)

    fun openDeviceConnection(device: UsbDevice) = usbManager.openDevice(device)

    /**
     * 发起系统 USB 权限申请：显式指定 packageName 满足 Android 14+ FLAG_MUTABLE 安全限制。
     */
    fun requestPermission(deviceId: Int): Boolean {
        val driver = findDriver(deviceId) ?: return false
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val explicitIntent = Intent(permissionAction).setPackage(appContext.packageName)
        val pendingIntent = PendingIntent.getBroadcast(appContext, deviceId, explicitIntent, flags)
        usbManager.requestPermission(driver.device, pendingIntent)
        return true
    }
}
