package com.esp32android.toolkit.ui.terminal

import com.esp32android.toolkit.core.terminal.BinaryFrameBuilder
import com.esp32android.toolkit.core.terminal.BinaryFrameSpec
import com.esp32android.toolkit.core.terminal.QuickCommand
import com.esp32android.toolkit.core.terminal.RingLogBuffer
import com.esp32android.toolkit.core.terminal.SerialConfig
import com.esp32android.toolkit.core.terminal.TerminalProfile
import com.esp32android.toolkit.core.terminal.TerminalSnapshot
import com.esp32android.toolkit.core.terminal.TerminalStreamProcessor
import com.esp32android.toolkit.core.usb.UsbSessionManager
import com.esp32android.toolkit.core.usb.UsbSessionMode
import com.esp32android.toolkit.data.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 串口终端核心控制器：桥接 UsbSessionManager、TerminalStreamProcessor 与快捷指令持久化。
 */
class TerminalController(
    private val usbSessionManager: UsbSessionManager,
    private val settingsRepository: SettingsRepository,
    private val scope: CoroutineScope,
) {
    private val ringBuffer = RingLogBuffer()
    private val processor = TerminalStreamProcessor(scope = scope, buffer = ringBuffer)

    val snapshot: StateFlow<TerminalSnapshot> = processor.snapshot
    val quickCommands = settingsRepository.quickCommandsFlow

    private val _serialConfig = MutableStateFlow(SerialConfig())
    val serialConfig: StateFlow<SerialConfig> = _serialConfig.asStateFlow()

    private val _periodicSending = MutableStateFlow(false)
    val periodicSending: StateFlow<Boolean> = _periodicSending.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private var periodicJob: Job? = null
    private var lastSessionMode: UsbSessionMode = UsbSessionMode.DISCONNECTED

    init {
        processor.start()

        scope.launch {
            val saved = settingsRepository.serialConfigFlow.first()
            _serialConfig.value = saved
            processor.updateConfig(saved)
            usbSessionManager.updateConfig(saved)
        }

        scope.launch {
            usbSessionManager.incomingBytes.collect { bytes ->
                processor.onBytesReceived(bytes)
            }
        }

        scope.launch {
            usbSessionManager.state.collect { st ->
                if (st.mode != lastSessionMode) {
                    when (st.mode) {
                        UsbSessionMode.TERMINAL_ACTIVE -> {
                            val name = st.connectedDevice?.productName ?: st.connectedDevice?.driverName.orEmpty()
                            processor.appendSystemMessage("已连接串口：$name (${st.config.baudRate}bps)")
                        }
                        UsbSessionMode.DISCONNECTED -> {
                            stopPeriodicSend()
                            if (lastSessionMode != UsbSessionMode.DISCONNECTED) {
                                processor.appendSystemMessage(st.errorMessage ?: "串口已断开")
                            }
                        }
                        UsbSessionMode.EXCLUSIVE_LOCKED -> {
                            stopPeriodicSend()
                            processor.appendSystemMessage("串口已切换至独占模式（复位/刷写）")
                        }
                    }
                    lastSessionMode = st.mode
                }
            }
        }
    }

    fun updateSerialConfig(config: SerialConfig) {
        _serialConfig.value = config
        processor.updateConfig(config)
        scope.launch {
            settingsRepository.saveSerialConfig(config)
            usbSessionManager.updateConfig(config)
        }
    }

    fun applyProfile(profile: TerminalProfile) {
        updateSerialConfig(profile.config)
        scope.launch {
            if (usbSessionManager.state.value.connectedDevice != null) {
                usbSessionManager.setDtr(profile.config.initialDtr)
                usbSessionManager.setRts(profile.config.initialRts)
            }
            processor.appendSystemMessage("已应用配置预设：${profile.name}")
        }
    }

    fun setFilterQuery(query: String) {
        processor.setFilterQuery(query)
    }

    fun sendText(text: String) {
        val cfg = _serialConfig.value
        val payloadStr = text + cfg.lineEnding.suffix
        val bytes = payloadStr.toByteArray(TerminalStreamProcessor.resolveCharset(cfg.encoding))
        writeAndLog(bytes, if (cfg.localEcho) text else null)
    }

    fun sendHex(hexInput: String) {
        val bytes = BinaryFrameBuilder.parseHexString(hexInput).getOrElse {
            _statusBanner.value = it.message ?: "HEX 解析失败"
            return
        }
        if (bytes.isEmpty()) return
        writeAndLog(bytes, BinaryFrameBuilder.formatHex(bytes))
    }

    fun sendBinaryFrame(spec: BinaryFrameSpec) {
        val cfg = _serialConfig.value
        val bytes = BinaryFrameBuilder.build(spec, TerminalStreamProcessor.resolveCharset(cfg.encoding))
            .getOrElse {
                _statusBanner.value = it.message ?: "二进制帧构建失败"
                return
            }
        if (bytes.isEmpty()) return
        writeAndLog(bytes, BinaryFrameBuilder.formatHex(bytes))
    }

    fun runQuickCommand(cmd: QuickCommand) {
        val spec = cmd.frameSpec
        if (cmd.isBinaryFrame && spec != null) {
            sendBinaryFrame(spec)
        } else {
            sendText(cmd.textPayload)
        }
    }

    fun addQuickCommand(name: String, spec: BinaryFrameSpec) {
        val trimmed = name.trim().ifEmpty { "自定义帧" }
        scope.launch {
            val current = settingsRepository.quickCommandsFlow.first()
            val updated = current + QuickCommand(
                id = "qc_${System.currentTimeMillis()}",
                name = trimmed,
                isBinaryFrame = true,
                frameSpec = spec,
            )
            settingsRepository.saveQuickCommands(updated)
        }
    }

    fun removeQuickCommand(id: String) {
        scope.launch {
            val current = settingsRepository.quickCommandsFlow.first()
            settingsRepository.saveQuickCommands(current.filterNot { it.id == id })
        }
    }

    fun startPeriodicSend(intervalMs: Long, action: () -> Unit) {
        stopPeriodicSend()
        val safeInterval = intervalMs.coerceAtLeast(100L)
        _periodicSending.value = true
        periodicJob = scope.launch {
            while (isActive) {
                if (usbSessionManager.state.value.mode != UsbSessionMode.TERMINAL_ACTIVE) {
                    stopPeriodicSend()
                    break
                }
                action()
                delay(safeInterval)
            }
        }
    }

    fun stopPeriodicSend() {
        periodicJob?.cancel()
        periodicJob = null
        _periodicSending.value = false
    }

    fun clearLogs() {
        processor.clear()
    }

    fun clearStatusBanner() {
        _statusBanner.value = null
    }

    fun exportLogs(includeTimestamp: Boolean, asHex: Boolean): String =
        processor.exportLogs(includeTimestamp = includeTimestamp, asHex = asHex)

    fun dispose() {
        stopPeriodicSend()
        processor.stop()
    }

    private fun writeAndLog(bytes: ByteArray, echoLabel: String?) {
        scope.launch {
            val result = usbSessionManager.writeBytes(bytes)
            if (result.isSuccess) {
                _statusBanner.value = null
                if (_serialConfig.value.localEcho || echoLabel != null) {
                    processor.appendTxBytes(bytes, echoLabel)
                }
            } else {
                _statusBanner.value = result.exceptionOrNull()?.message ?: "发送失败"
            }
        }
    }
}
