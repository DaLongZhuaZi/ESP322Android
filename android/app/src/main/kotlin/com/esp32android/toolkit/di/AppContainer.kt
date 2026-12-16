package com.esp32android.toolkit.di

import android.content.Context
import com.esp32android.toolkit.core.terminal.TerminalProfile
import com.esp32android.toolkit.core.usb.UsbDeviceManager
import com.esp32android.toolkit.core.usb.UsbSessionManager
import com.esp32android.toolkit.data.SettingsRepository
import com.esp32android.toolkit.ui.bridge.BridgeController
import com.esp32android.toolkit.ui.connect.UsbAutoConnectCoordinator
import com.esp32android.toolkit.ui.flasher.FlasherController
import com.esp32android.toolkit.ui.terminal.TerminalController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * 进程级手动依赖容器（AppContainer）。
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val settingsRepository: SettingsRepository = SettingsRepository(appContext)
    val usbDeviceManager: UsbDeviceManager = UsbDeviceManager(appContext).apply { start() }
    val usbSessionManager: UsbSessionManager = UsbSessionManager(usbDeviceManager, appScope)
    val usbAutoConnectCoordinator: UsbAutoConnectCoordinator = UsbAutoConnectCoordinator()

    val terminalController: TerminalController = TerminalController(
        usbSessionManager = usbSessionManager,
        settingsRepository = settingsRepository,
        scope = appScope,
    )
    val flasherController: FlasherController = FlasherController(
        context = appContext,
        usbSessionManager = usbSessionManager,
        settingsRepository = settingsRepository,
        scope = appScope,
    )
    val bridgeController: BridgeController = BridgeController(
        context = appContext,
        usbDeviceManager = usbDeviceManager,
        usbSessionManager = usbSessionManager,
        settingsRepository = settingsRepository,
        scope = appScope,
    )

    val builtInTerminalProfiles: List<TerminalProfile> = TerminalProfile.BuiltInPresets

    fun dispose() {
        flasherController.cancelActiveJob()
        terminalController.dispose()
        bridgeController.dispose()
        usbDeviceManager.stop()
        appScope.cancel()
    }
}
