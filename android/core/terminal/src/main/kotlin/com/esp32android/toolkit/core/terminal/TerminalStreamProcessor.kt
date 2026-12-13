package com.esp32android.toolkit.core.terminal

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 终端界面渲染快照。
 */
data class TerminalSnapshot(
    val entries: List<LogEntry> = emptyList(),
    val totalReceivedBytes: Long = 0L,
    val totalTransmittedBytes: Long = 0L,
    val version: Long = 0L,
)

/**
 * 串口字节流处理器：
 * 1. 按编码/HEX 模式完成半包粘包重组与 80ms 静默残片刷新；
 * 2. 以 50ms 节流周期合批推送 UI 状态，防止高波特率重组掉帧。
 */
class TerminalStreamProcessor(
    private val scope: CoroutineScope,
    private val buffer: RingLogBuffer = RingLogBuffer(),
    private val throttleIntervalMs: Long = 50L,
    private val partialFlushTimeoutMs: Long = 80L,
) {
    private val lineLock = Any()
    private val pendingBytes = ByteArrayOutputStream()
    private var lastByteReceivedAtMs: Long = 0L

    @Volatile
    private var currentConfig: SerialConfig = SerialConfig()

    @Volatile
    private var filterQuery: String = ""

    private val rxBytesCount = AtomicLong(0L)
    private val txBytesCount = AtomicLong(0L)
    private val dirty = AtomicBoolean(false)
    private val snapshotVersion = AtomicLong(0L)

    private val _snapshot = MutableStateFlow(TerminalSnapshot())
    val snapshot: StateFlow<TerminalSnapshot> = _snapshot.asStateFlow()

    private var flushJob: Job? = null

    fun start() {
        if (flushJob != null) return
        flushJob = scope.launch {
            while (isActive) {
                delay(throttleIntervalMs)
                flushTimedOutPartialIfNeeded()
                if (dirty.compareAndSet(true, false)) {
                    emitSnapshotNow()
                }
            }
        }
    }

    fun stop() {
        flushJob?.cancel()
        flushJob = null
    }

    fun updateConfig(config: SerialConfig) {
        val encodingChanged = currentConfig.encoding != config.encoding
        currentConfig = config
        if (encodingChanged) {
            flushPendingLineNow()
        }
    }

    fun setFilterQuery(query: String) {
        filterQuery = query
        emitSnapshotNow()
    }

    fun onBytesReceived(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        rxBytesCount.addAndGet(bytes.size.toLong())
        val cfg = currentConfig

        if (cfg.encoding == DisplayEncoding.HEX) {
            synchronized(lineLock) {
                flushPendingLocked(cfg)
                var offset = 0
                while (offset < bytes.size) {
                    val end = minOf(offset + 16, bytes.size)
                    val slice = bytes.copyOfRange(offset, end)
                    buffer.append(
                        direction = LogDirection.RX,
                        rawBytes = slice,
                        displayText = BinaryFrameBuilder.formatHex(slice),
                    )
                    offset = end
                }
            }
            dirty.set(true)
            return
        }

        synchronized(lineLock) {
            lastByteReceivedAtMs = System.currentTimeMillis()
            for (b in bytes) {
                if (b == '\n'.code.toByte()) {
                    flushPendingLocked(cfg)
                } else {
                    pendingBytes.write(b.toInt() and 0xFF)
                    if (pendingBytes.size() >= MAX_PARTIAL_BYTES) {
                        flushPendingLocked(cfg)
                    }
                }
            }
        }
        dirty.set(true)
    }

    fun appendTxBytes(bytes: ByteArray, displayLabel: String? = null) {
        if (bytes.isEmpty()) return
        txBytesCount.addAndGet(bytes.size.toLong())
        val cfg = currentConfig
        val text = displayLabel ?: if (cfg.encoding == DisplayEncoding.HEX) {
            BinaryFrameBuilder.formatHex(bytes)
        } else {
            String(bytes, resolveCharset(cfg.encoding)).trimEnd('\r', '\n')
        }
        buffer.append(
            direction = LogDirection.TX,
            rawBytes = bytes,
            displayText = text,
        )
        dirty.set(true)
        emitSnapshotNow()
    }

    fun appendSystemMessage(message: String) {
        buffer.append(
            direction = LogDirection.SYS,
            rawBytes = ByteArray(0),
            displayText = message,
        )
        dirty.set(true)
        emitSnapshotNow()
    }

    fun clear() {
        synchronized(lineLock) {
            pendingBytes.reset()
        }
        buffer.clear()
        rxBytesCount.set(0L)
        txBytesCount.set(0L)
        dirty.set(false)
        emitSnapshotNow()
    }

    fun exportLogs(includeTimestamp: Boolean = true, asHex: Boolean = false): String {
        flushPendingLineNow()
        return buffer.exportText(includeTimestamp = includeTimestamp, asHex = asHex)
    }

    /** 立即把未换行残片刷出为一行日志，常用于无换行符的交互式提示符。 */
    fun flushPendingLineNow() {
        synchronized(lineLock) {
            if (pendingBytes.size() > 0) {
                flushPendingLocked(currentConfig)
                dirty.set(true)
            }
        }
        if (dirty.compareAndSet(true, false)) {
            emitSnapshotNow()
        }
    }

    private fun flushTimedOutPartialIfNeeded() {
        val now = System.currentTimeMillis()
        synchronized(lineLock) {
            if (pendingBytes.size() > 0 && now - lastByteReceivedAtMs >= partialFlushTimeoutMs) {
                flushPendingLocked(currentConfig)
                dirty.set(true)
            }
        }
    }

    private fun flushPendingLocked(cfg: SerialConfig) {
        if (pendingBytes.size() == 0) return
        val raw = pendingBytes.toByteArray()
        pendingBytes.reset()
        // 剥离行尾 \r 避免显示多余控制字符
        val trimmedLen = if (raw.isNotEmpty() && raw.last() == '\r'.code.toByte()) raw.size - 1 else raw.size
        val textBytes = if (trimmedLen == raw.size) raw else raw.copyOf(trimmedLen)
        val decoded = String(textBytes, resolveCharset(cfg.encoding))
        buffer.append(
            direction = LogDirection.RX,
            rawBytes = raw,
            displayText = decoded,
        )
    }

    private fun emitSnapshotNow() {
        _snapshot.value = TerminalSnapshot(
            entries = buffer.snapshot(filterQuery),
            totalReceivedBytes = rxBytesCount.get(),
            totalTransmittedBytes = txBytesCount.get(),
            version = snapshotVersion.incrementAndGet(),
        )
    }

    companion object {
        private const val MAX_PARTIAL_BYTES = 1024

        fun resolveCharset(encoding: DisplayEncoding): Charset = when (encoding) {
            DisplayEncoding.UTF_8 -> Charsets.UTF_8
            DisplayEncoding.GBK -> runCatching { Charset.forName("GBK") }.getOrDefault(Charsets.UTF_8)
            DisplayEncoding.ISO_8859_1 -> Charsets.ISO_8859_1
            DisplayEncoding.HEX -> Charsets.US_ASCII
        }
    }
}
