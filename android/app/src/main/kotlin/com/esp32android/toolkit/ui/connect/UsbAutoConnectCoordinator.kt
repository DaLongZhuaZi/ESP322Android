package com.esp32android.toolkit.ui.connect

import com.esp32android.toolkit.core.usb.UsbDeviceInfo

enum class AutoConnectActionType {
    NONE,
    CONNECT_SINGLE,
    REQUEST_PERMISSION_SINGLE,
    PROMPT_MULTI_DEVICE,
}

data class AutoConnectDecision(
    val type: AutoConnectActionType,
    val targetDevice: UsbDeviceInfo? = null,
    val candidates: List<UsbDeviceInfo> = emptyList(),
)

/**
 * 进程级 USB 自动连接防重入决策器：
 * 1. 仅存在 1 台设备时自动发起连接（未授权时自动请求权限）；
 * 2. 同时存在多台设备时触发一次性选择器弹窗询问用户；
 * 3. 手动断开或关闭多设备弹窗后抑制同批设备的重复自动触发，直到设备被拔插刷新。
 */
class UsbAutoConnectCoordinator {
    private val lock = Any()
    private val suppressedDeviceIds = LinkedHashSet<Int>()
    private var lastPromptedMultiDeviceIds: Set<Int> = emptySet()

    fun evaluate(devices: List<UsbDeviceInfo>, isConnected: Boolean): AutoConnectDecision = synchronized(lock) {
        val currentIds = devices.mapTo(LinkedHashSet()) { it.deviceId }
        // 移除已拔出的设备抑制记录，确保重新插回后可恢复自动连接
        suppressedDeviceIds.retainAll(currentIds)
        if (devices.size <= 1) {
            lastPromptedMultiDeviceIds = emptySet()
        }

        if (isConnected || devices.isEmpty()) {
            return AutoConnectDecision(AutoConnectActionType.NONE)
        }

        if (devices.size == 1) {
            val single = devices.first()
            if (single.deviceId in suppressedDeviceIds) {
                return AutoConnectDecision(AutoConnectActionType.NONE)
            }
            suppressedDeviceIds.add(single.deviceId)
            return if (single.hasPermission) {
                AutoConnectDecision(
                    type = AutoConnectActionType.CONNECT_SINGLE,
                    targetDevice = single,
                )
            } else {
                AutoConnectDecision(
                    type = AutoConnectActionType.REQUEST_PERMISSION_SINGLE,
                    targetDevice = single,
                )
            }
        }

        val hasUnpromptedCandidate = currentIds.any { it !in suppressedDeviceIds }
        if (currentIds != lastPromptedMultiDeviceIds && hasUnpromptedCandidate) {
            lastPromptedMultiDeviceIds = currentIds
            return AutoConnectDecision(
                type = AutoConnectActionType.PROMPT_MULTI_DEVICE,
                candidates = devices,
            )
        }

        return AutoConnectDecision(AutoConnectActionType.NONE)
    }

    fun markManuallyDisconnected(deviceId: Int, currentDeviceIds: Set<Int>) = synchronized(lock) {
        suppressedDeviceIds.add(deviceId)
        if (currentDeviceIds.size > 1) {
            lastPromptedMultiDeviceIds = currentDeviceIds.toSet()
        }
    }

    fun markMultiPromptDismissed(currentDeviceIds: Set<Int>) = synchronized(lock) {
        suppressedDeviceIds.addAll(currentDeviceIds)
        lastPromptedMultiDeviceIds = currentDeviceIds.toSet()
    }
}
