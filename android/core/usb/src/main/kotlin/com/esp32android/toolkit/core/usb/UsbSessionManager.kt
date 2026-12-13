package com.esp32android.toolkit.core.usb

import com.esp32android.toolkit.core.protocol.transport.SerialTransport
import com.esp32android.toolkit.core.terminal.SerialConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class UsbSessionMode {
    DISCONNECTED,
    TERMINAL_ACTIVE,
    EXCLUSIVE_LOCKED,
}

data class UsbConnectionState(
    val connectedDevice: UsbDeviceInfo? = null,
    val mode: UsbSessionMode = UsbSessionMode.DISCONNECTED,
    val config: SerialConfig = SerialConfig(),
    val dtr: Boolean = false,
    val rts: Boolean = false,
    val warningMessage: String? = null,
    val errorMessage: String? = null,
)

/**
 * 独占刷写会话句柄，封装了底层传输与原生 USB 重枚举续接回调。
 */
class ExclusiveFlashSession(
    var transport: SerialTransport,
    val device: UsbDeviceInfo,
    val reenumerateIfNeeded: suspend (timeoutMs: Long) -> SerialTransport,
)

/**
 * USB 会话管理器：
 * 1. 维护与 ESP32 串口的连接生命周期及自动断线清理；
 * 2. 通过 SerialInputOutputManager 持续转发字节流到终端；
 * 3. 提供 withExclusiveTransport / withExclusiveFlashSession 互斥锁，供固件刷写阶段安全独占通道并处理原生 USB 重枚举。
 */
class UsbSessionManager(
    private val deviceManager: UsbDeviceManager,
    private val scope: CoroutineScope,
) {
    private val ioMutex = Mutex()
    private val reenumerationHandler = ReenumerationHandler(deviceManager)
    private var transport: UsbSerialTransport? = null

    private val _state = MutableStateFlow(UsbConnectionState())
    val state: StateFlow<UsbConnectionState> = _state.asStateFlow()

    private val _incomingBytes = MutableSharedFlow<ByteArray>(extraBufferCapacity = 256)
    val incomingBytes: SharedFlow<ByteArray> = _incomingBytes.asSharedFlow()

    init {
        scope.launch {
            deviceManager.devices.collect { list ->
                val current = _state.value.connectedDevice ?: return@collect
                // 独占刷写阶段（如原生 USB 重枚举期间）不自动清理连接，交由 ReenumerationHandler 处理
                if (_state.value.mode == UsbSessionMode.EXCLUSIVE_LOCKED) return@collect
                if (list.none { it.deviceId == current.deviceId }) {
                    disconnectInternal(error = "USB 设备已断开连接")
                }
            }
        }
    }

    suspend fun connect(deviceId: Int, config: SerialConfig): Result<Unit> = ioMutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                disconnectLocked(error = null)
                val (created, devInfo, warnings) = openPhysicalTransport(deviceId, config)
                transport = created
                created.exitExclusiveMode()
                _state.value = UsbConnectionState(
                    connectedDevice = devInfo,
                    mode = UsbSessionMode.TERMINAL_ACTIVE,
                    config = config,
                    dtr = created.dtrState.value,
                    rts = created.rtsState.value,
                    warningMessage = warnings.takeIf { it.isNotEmpty() }?.joinToString("；"),
                    errorMessage = null,
                )
            }.onFailure { err ->
                _state.value = _state.value.copy(errorMessage = err.message ?: "连接串口失败")
            }
        }
    }

    suspend fun disconnect() {
        ioMutex.withLock {
            withContext(Dispatchers.IO) {
                disconnectLocked(error = null)
            }
        }
    }

    suspend fun updateConfig(config: SerialConfig): Result<Unit> = ioMutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                val active = transport ?: run {
                    _state.value = _state.value.copy(config = config)
                    return@runCatching
                }
                val warnings = active.applySerialConfig(config)
                _state.value = _state.value.copy(
                    config = config,
                    warningMessage = warnings.takeIf { it.isNotEmpty() }?.joinToString("；"),
                    errorMessage = null,
                )
            }
        }
    }

    suspend fun setDtr(enabled: Boolean): Result<Unit> = ioMutex.withLock {
        runCatching {
            val active = transport ?: error("串口未连接")
            active.setDtr(enabled)
            _state.value = _state.value.copy(dtr = enabled, errorMessage = null)
        }.onFailure { err ->
            _state.value = _state.value.copy(errorMessage = "设置 DTR 失败: ${err.message}")
        }
    }

    suspend fun setRts(enabled: Boolean): Result<Unit> = ioMutex.withLock {
        runCatching {
            val active = transport ?: error("串口未连接")
            active.setRts(enabled)
            _state.value = _state.value.copy(rts = enabled, errorMessage = null)
        }.onFailure { err ->
            _state.value = _state.value.copy(errorMessage = "设置 RTS 失败: ${err.message}")
        }
    }

    suspend fun writeBytes(data: ByteArray): Result<Unit> = ioMutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                val active = transport ?: error("串口未连接")
                active.write(data, timeoutMs = 1500)
            }.onFailure { err ->
                _state.value = _state.value.copy(errorMessage = "发送数据失败: ${err.message}")
            }
        }
    }

    suspend fun resetTarget(
        strategy: ResetStrategy,
        timings: ResetTimings = ResetTimings(),
    ): Result<Unit> = runCatching {
        withExclusiveTransport { active ->
            val nativeUsb = _state.value.connectedDevice?.isEspNativeUsb == true
            ResetExecutor.enterBootloader(active, strategy, nativeUsb, timings)
        }
    }

    suspend fun hardResetTarget(): Result<Unit> = runCatching {
        withExclusiveTransport { active ->
            val nativeUsb = _state.value.connectedDevice?.isEspNativeUsb == true
            ResetExecutor.hardReset(active, nativeUsb)
        }
    }

    suspend fun <T> withExclusiveTransport(block: suspend (SerialTransport) -> T): T =
        withExclusiveFlashSession { session -> block(session.transport) }

    /**
     * 暂停终端连续读循环并独占串口执行烧录/维护操作；支持原生 USB 总线重枚举自动重开句柄。
     */
    suspend fun <T> withExclusiveFlashSession(block: suspend (ExclusiveFlashSession) -> T): T = ioMutex.withLock {
        val active = transport ?: error("串口未连接")
        val dev = _state.value.connectedDevice ?: error("缺少当前连接设备信息")
        val previousMode = _state.value.mode
        active.enterExclusiveMode()
        _state.value = _state.value.copy(mode = UsbSessionMode.EXCLUSIVE_LOCKED)

        val session = ExclusiveFlashSession(
            transport = active,
            device = dev,
            reenumerateIfNeeded = { timeoutMs ->
                // 若非乐鑫原生 USB 且设备仍在列表，直接短等并清缓冲复用原通道
                delay(200L)
                val latestList = deviceManager.refreshDevices()
                val stillPresent = latestList.any { it.deviceId == dev.deviceId }
                val current = transport
                if (stillPresent && current != null && current.isOpen) {
                    current.purgeBuffers(purgeRx = true, purgeTx = true)
                    current
                } else {
                    transport?.close()
                    transport = null
                    val reattached = reenumerationHandler.waitForDeviceReattached(dev.vendorId, timeoutMs)
                        ?: error("等待原生 USB 重枚举超时 (${timeoutMs}ms)，请检查连接或手动按 BOOT 键")
                    val bootConfig = _state.value.config.copy(baudRate = 115200)
                    val (reopened, newInfo, _) = openPhysicalTransport(reattached.deviceId, bootConfig)
                    reopened.enterExclusiveMode()
                    transport = reopened
                    _state.value = _state.value.copy(connectedDevice = newInfo)
                    reopened
                }
            },
        )

        try {
            block(session)
        } finally {
            val latestTransport = transport
            if (latestTransport != null && latestTransport.isOpen && previousMode == UsbSessionMode.TERMINAL_ACTIVE) {
                runCatching { latestTransport.applySerialConfig(_state.value.config) }
                latestTransport.exitExclusiveMode()
                _state.value = _state.value.copy(
                    mode = UsbSessionMode.TERMINAL_ACTIVE,
                    dtr = latestTransport.dtrState.value,
                    rts = latestTransport.rtsState.value,
                )
            } else if (latestTransport == null || !latestTransport.isOpen) {
                disconnectLocked(error = "串口已关闭")
            }
        }
    }

    private fun openPhysicalTransport(
        deviceId: Int,
        config: SerialConfig,
    ): Triple<UsbSerialTransport, UsbDeviceInfo, List<String>> {
        val driver = deviceManager.findDriver(deviceId)
            ?: error("未找到目标 USB 设备（deviceId=$deviceId）")
        if (!deviceManager.hasPermission(driver.device)) {
            error("尚未获得 USB 访问权限，请先授权")
        }
        val port = driver.ports.firstOrNull()
            ?: error("设备未暴露可用串口端口")
        val conn = deviceManager.openDeviceConnection(driver.device)
            ?: error("无法打开 UsbDeviceConnection，请重新插拔设备")

        val created = UsbSerialTransport(rawPort = port, connection = conn)
        val warnings = try {
            created.open(
                initialConfig = config,
                onTerminalData = { data ->
                    if (data.isNotEmpty()) {
                        _incomingBytes.tryEmit(data)
                    }
                },
                onReadError = { err ->
                    scope.launch {
                        if (_state.value.mode != UsbSessionMode.EXCLUSIVE_LOCKED) {
                            disconnectInternal("串口读取中断: ${err.message}")
                        }
                    }
                },
            )
        } catch (t: Throwable) {
            created.close()
            throw t
        }
        val devInfo = UsbDeviceInfo(
            deviceId = driver.device.deviceId,
            vendorId = driver.device.vendorId,
            productId = driver.device.productId,
            deviceName = driver.device.deviceName,
            productName = driver.device.productName ?: driver.device.manufacturerName,
            driverName = driver.javaClass.simpleName,
            portCount = driver.ports.size,
            hasPermission = true,
        )
        return Triple(created, devInfo, warnings)
    }

    private suspend fun disconnectInternal(error: String?) {
        ioMutex.withLock {
            withContext(Dispatchers.IO) {
                disconnectLocked(error)
            }
        }
    }

    private fun disconnectLocked(error: String?) {
        transport?.close()
        transport = null
        _state.value = _state.value.copy(
            connectedDevice = null,
            mode = UsbSessionMode.DISCONNECTED,
            dtr = false,
            rts = false,
            warningMessage = null,
            errorMessage = error,
        )
    }
}
