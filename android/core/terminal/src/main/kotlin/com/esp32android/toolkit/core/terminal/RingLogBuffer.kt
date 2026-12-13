package com.esp32android.toolkit.core.terminal

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class LogDirection(val tag: String) {
    RX("RX"),
    TX("TX"),
    SYS("SYS"),
}

/**
 * 终端日志条目。
 */
data class LogEntry(
    val id: Long,
    val timestampMs: Long,
    val direction: LogDirection,
    val rawBytes: ByteArray,
    val displayText: String,
    val plainText: String,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LogEntry) return false
        return id == other.id
    }

    override fun hashCode(): Int = id.hashCode()
}

/**
 * 固定容量线程安全环形日志缓冲区（默认上限 5000 行 / 2MB 字符）。
 * 防止 921600bps+ 高波特率串口输出撑爆内存。
 */
class RingLogBuffer(
    private val maxLines: Int = 5000,
    private val maxChars: Int = 2_000_000,
) {
    private val lock = Any()
    private val entries = ArrayDeque<LogEntry>()
    private var totalChars: Int = 0
    private var nextId: Long = 1L

    fun append(
        direction: LogDirection,
        rawBytes: ByteArray,
        displayText: String,
        timestampMs: Long = System.currentTimeMillis(),
    ): LogEntry {
        val plain = AnsiParser.stripAnsi(displayText)
        synchronized(lock) {
            val entry = LogEntry(
                id = nextId++,
                timestampMs = timestampMs,
                direction = direction,
                rawBytes = rawBytes.copyOf(),
                displayText = displayText,
                plainText = plain,
            )
            entries.addLast(entry)
            totalChars += entry.displayText.length

            while (entries.size > maxLines || (totalChars > maxChars && entries.size > 1)) {
                val removed = entries.removeFirst()
                totalChars -= removed.displayText.length
            }
            return entry
        }
    }

    fun snapshot(query: String = ""): List<LogEntry> {
        val trimmed = query.trim()
        synchronized(lock) {
            if (trimmed.isEmpty()) {
                return entries.toList()
            }
            return entries.filter { it.plainText.contains(trimmed, ignoreCase = true) }
        }
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            totalChars = 0
        }
    }

    fun size(): Int = synchronized(lock) { entries.size }

    fun exportText(includeTimestamp: Boolean = true, asHex: Boolean = false): String {
        val formatter = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
        val list = snapshot()
        return buildString(list.size * 64) {
            for (entry in list) {
                if (includeTimestamp) {
                    append('[')
                    append(formatter.format(Date(entry.timestampMs)))
                    append("] ")
                }
                append('[')
                append(entry.direction.tag)
                append("] ")
                if (asHex && entry.rawBytes.isNotEmpty()) {
                    append(BinaryFrameBuilder.formatHex(entry.rawBytes))
                } else {
                    append(entry.plainText)
                }
                append('\n')
            }
        }
    }
}
