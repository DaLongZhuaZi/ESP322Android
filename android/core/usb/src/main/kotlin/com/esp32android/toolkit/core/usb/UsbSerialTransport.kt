package com.esp32android.toolkit.core.usb

import android.hardware.usb.UsbDeviceConnection
import android.os.Process
import com.esp32android.toolkit.core.protocol.transport.SerialTransport
import com.esp32android.toolkit.core.terminal.FlowControlOption
import com.esp32android.toolkit.core.terminal.ParityOption
import com.esp32android.toolkit.core.terminal.SerialConfig
import com.esp32android.toolkit.core.terminal.StopBitsOption
import com.hoho.android.usbserial.driver.UsbSerialPort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream

/**
 * 基于 mik3y/usb-serial-for-android 的统一异步 readQueue SerialTransport 实现：
 * - 打开串口后立即启用 32 个 maxPacketSize 预挂内核 URB 请求，消除同步 bulkTransfer 间隙丢包；
 * - 由唯一高优先级 UsbRxPump 线程以 timeout=0 持续泵出数据，按模式分流至终端回调或独占 Channel；
 * - read(maxBytes, timeoutMs) 通过 withTimeoutOrNull 从内存 Channel 消费，兼容全套带超时 SLIP 协议。
 */
class UsbSerialTransport(
    val rawPort: UsbSerialPort,
    private val connection: UsbDeviceConnection,
) : SerialTransport {

    private val _dtrState = MutableStateFlow(false)
    val dtrState: StateFlow<Boolean> = _dtrState.asStateFlow()

    private val _rtsState = MutableStateFlow(false)
    val rtsState: StateFlow<Boolean> = _rtsState.asStateFlow()

    @Volatile
    private var pumpRunning = false

    @Volatile
    private var exclusiveMode = false

    private var pumpThread: Thread? = null
    private var onTerminalDataCb: ((ByteArray) -> Unit)? = null
    private var onReadErrorCb: ((Exception) -> Unit)? = null

    private val exclusiveRxChannel = Channel<ByteArray>(capacity = Channel.UNLIMITED)
    private val rxLock = Any()
    private var leftover: ByteArray? = null
    private var leftoverOffset = 0

    override val isOpen: Boolean
        get() = rawPort.isOpen

    /**
     * 打开串口、应用物理参数、启用内核预挂 readQueue 并启动常驻异步读泵。
     */
    fun open(
        initialConfig: SerialConfig,
        onTerminalData: ((ByteArray) -> Unit)? = null,
        onReadError: ((Exception) -> Unit)? = null,
    ): List<String> {
        onTerminalDataCb = onTerminalData
        onReadErrorCb = onReadError

        rawPort.open(connection)
        val warnings = applySerialConfig(initialConfig).toMutableList()
        runCatching {
            rawPort.dtr = initialConfig.initialDtr
            _dtrState.value = initialConfig.initialDtr
        }.onFailure {
            warnings += "当前芯片不支持或设置初始 DTR 失败: ${it.message}"
        }
        runCatching {
            rawPort.rts = initialConfig.initialRts
            _rtsState.value = initialConfig.initialRts
        }.onFailure {
            warnings += "当前芯片不支持或设置初始 RTS 失败: ${it.message}"
        }

        val packetSize = runCatching { rawPort.readEndpoint.maxPacketSize }
            .getOrDefault(64)
            .coerceAtLeast(64)
        runCatching { rawPort.setReadQueue(32, packetSize) }
            .onFailure { warnings += "启用 USB 异步读队列失败，已回退单请求模式: ${it.message}" }

        val readBufSize = runCatching {
            if (rawPort.readQueueBufferCount > 0) rawPort.readQueueBufferSize else packetSize
        }.getOrDefault(packetSize).coerceAtLeast(64)

        startRxPump(readBufSize)
        return warnings
    }

    private fun startRxPump(readBufSize: Int) {
        pumpRunning = true
        val t = Thread(
            {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
                val packetBuf = ByteArray(readBufSize)
                while (pumpRunning && rawPort.isOpen) {
                    try {
                        // 传 timeout=0，严格匹配 readQueue 约束并由内核 requestWait 阻塞唤醒
                        val len = rawPort.read(packetBuf, 0)
                        if (len > 0) {
                            val copy = packetBuf.copyOf(len)
                            if (exclusiveMode) {
                                exclusiveRxChannel.trySend(copy)
                            } else {
                                onTerminalDataCb?.invoke(copy)
                            }
                        }
                    } catch (e: Exception) {
                        if (pumpRunning && rawPort.isOpen) {
                            pumpRunning = false
                            onReadErrorCb?.invoke(e)
                        }
                        break
                    }
                }
            },
            "UsbRxPump",
        )
        pumpThread = t
        t.start()
    }

    fun enterExclusiveMode() {
        exclusiveMode = true
        drainExclusiveRx()
    }

    fun exitExclusiveMode() {
        exclusiveMode = false
        drainExclusiveRx()
    }

    private fun drainExclusiveRx() {
        synchronized(rxLock) {
            leftover = null
            leftoverOffset = 0
            while (exclusiveRxChannel.tryReceive().isSuccess) {
                // 清空积压分片
            }
        }
    }

    /**
     * 应用完整串口软件配置（波特率、数据位、停止位、校验位、流控）。
     */
    fun applySerialConfig(config: SerialConfig): List<String> {
        val warnings = mutableListOf<String>()
        val stopBits = when (config.stopBits) {
            StopBitsOption.ONE -> UsbSerialPort.STOPBITS_1
            StopBitsOption.ONE_POINT_FIVE -> UsbSerialPort.STOPBITS_1_5
            StopBitsOption.TWO -> UsbSerialPort.STOPBITS_2
        }
        val parity = when (config.parity) {
            ParityOption.NONE -> UsbSerialPort.PARITY_NONE
            ParityOption.ODD -> UsbSerialPort.PARITY_ODD
            ParityOption.EVEN -> UsbSerialPort.PARITY_EVEN
            ParityOption.MARK -> UsbSerialPort.PARITY_MARK
            ParityOption.SPACE -> UsbSerialPort.PARITY_SPACE
        }
        rawPort.setParameters(config.baudRate, config.dataBits, stopBits, parity)

        val targetFlow = when (config.flowControl) {
            FlowControlOption.NONE -> UsbSerialPort.FlowControl.NONE
            FlowControlOption.RTS_CTS -> UsbSerialPort.FlowControl.RTS_CTS
            FlowControlOption.DTR_DSR -> UsbSerialPort.FlowControl.DTR_DSR
            FlowControlOption.XON_XOFF -> UsbSerialPort.FlowControl.XON_XOFF
        }
        val supported = runCatching { rawPort.supportedFlowControl }.getOrNull()
        if (supported != null && targetFlow !in supported) {
            warnings += "驱动 ${rawPort.driver.javaClass.simpleName} 不支持 ${config.flowControl.name} 流控，已自动跳过"
        } else {
            runCatching { rawPort.setFlowControl(targetFlow) }
                .onFailure { warnings += "设置流控 ${config.flowControl.name} 失败: ${it.message}" }
        }
        return warnings
    }

    override suspend fun read(maxBytes: Int, timeoutMs: Int): ByteArray {
        val limit = maxBytes.coerceAtLeast(1)

        // 先消费上次溢出的残余字节
        synchronized(rxLock) {
            val cur = leftover
            if (cur != null && leftoverOffset < cur.size) {
                val take = minOf(limit, cur.size - leftoverOffset)
                val out = cur.copyOfRange(leftoverOffset, leftoverOffset + take)
                leftoverOffset += take
                if (leftoverOffset >= cur.size) {
                    leftover = null
                    leftoverOffset = 0
                }
                return out
            }
        }

        val first = withTimeoutOrNull(timeoutMs.coerceAtLeast(1).toLong()) {
            exclusiveRxChannel.receiveCatching().getOrNull()
        } ?: return ByteArray(0)

        val collected = ByteArrayOutputStream(minOf(limit, maxOf(first.size, 256)))
        appendWithLeftover(collected, first, limit)

        // 合并通道内已就绪的后续小包，避免小包频繁切换协程
        while (collected.size() < limit) {
            val next = exclusiveRxChannel.tryReceive().getOrNull() ?: break
            appendWithLeftover(collected, next, limit)
        }
        return collected.toByteArray()
    }

    private fun appendWithLeftover(dst: ByteArrayOutputStream, chunk: ByteArray, limit: Int) {
        val room = limit - dst.size()
        if (room <= 0) {
            synchronized(rxLock) {
                leftover = chunk
                leftoverOffset = 0
            }
            return
        }
        if (chunk.size <= room) {
            dst.write(chunk)
        } else {
            dst.write(chunk, 0, room)
            synchronized(rxLock) {
                leftover = chunk
                leftoverOffset = room
            }
        }
    }

    override suspend fun write(data: ByteArray, timeoutMs: Int) = withContext(Dispatchers.IO) {
        if (data.isNotEmpty()) {
            rawPort.write(data, timeoutMs)
        }
    }

    override suspend fun setBaudRate(baudRate: Int) = withContext(Dispatchers.IO) {
        rawPort.setParameters(baudRate, UsbSerialPort.DATABITS_8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
    }

    override suspend fun setDtr(enabled: Boolean) = withContext(Dispatchers.IO) {
        rawPort.dtr = enabled
        _dtrState.value = enabled
    }

    override suspend fun setRts(enabled: Boolean) = withContext(Dispatchers.IO) {
        rawPort.rts = enabled
        _rtsState.value = enabled
    }

    override suspend fun purgeBuffers(purgeRx: Boolean, purgeTx: Boolean) = withContext(Dispatchers.IO) {
        // 注意：usb-serial-for-android 参数顺序为 (purgeWriteBuffers/TX, purgeReadBuffers/RX)
        runCatching { rawPort.purgeHwBuffers(purgeTx, purgeRx) }
        if (purgeRx) {
            drainExclusiveRx()
        }
    }

    fun close() {
        pumpRunning = false
        onTerminalDataCb = null
        onReadErrorCb = null
        runCatching { rawPort.close() }
        runCatching { connection.close() }
        exclusiveRxChannel.close()
        pumpThread = null
    }
}
