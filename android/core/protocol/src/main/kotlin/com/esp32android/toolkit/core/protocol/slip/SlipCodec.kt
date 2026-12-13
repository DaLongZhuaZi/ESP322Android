package com.esp32android.toolkit.core.protocol.slip

import com.esp32android.toolkit.core.protocol.command.ProtocolTimeoutException
import com.esp32android.toolkit.core.protocol.transport.SerialTransport
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream

/**
 * SLIP（串行线路网际协议）帧编解码器：
 * - 定界符：0xC0
 * - 转义符：0xDB 0xDC -> 0xC0；0xDB 0xDD -> 0xDB
 */
object SlipCodec {
    const val FRAME_END: Byte = 0xC0.toByte()
    const val ESCAPE: Byte = 0xDB.toByte()
    const val ESCAPED_END: Byte = 0xDC.toByte()
    const val ESCAPED_ESCAPE: Byte = 0xDD.toByte()

    fun encode(payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(payload.size + 16)
        out.write(FRAME_END.toInt() and 0xFF)
        for (b in payload) {
            when (b) {
                FRAME_END -> {
                    out.write(ESCAPE.toInt() and 0xFF)
                    out.write(ESCAPED_END.toInt() and 0xFF)
                }
                ESCAPE -> {
                    out.write(ESCAPE.toInt() and 0xFF)
                    out.write(ESCAPED_ESCAPE.toInt() and 0xFF)
                }
                else -> out.write(b.toInt() and 0xFF)
            }
        }
        out.write(FRAME_END.toInt() and 0xFF)
        return out.toByteArray()
    }

    fun decode(frame: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(frame.size)
        var i = 0
        while (i < frame.size) {
            val b = frame[i]
            if (b == FRAME_END) {
                i++
                continue
            }
            if (b == ESCAPE) {
                if (i + 1 >= frame.size) {
                    throw IllegalArgumentException("SLIP 帧在转义字节处意外截断")
                }
                when (frame[i + 1]) {
                    ESCAPED_END -> out.write(FRAME_END.toInt() and 0xFF)
                    ESCAPED_ESCAPE -> out.write(ESCAPE.toInt() and 0xFF)
                    else -> throw IllegalArgumentException(
                        "非法 SLIP 转义序列: 0xDB 0x%02X".format(frame[i + 1].toInt() and 0xFF),
                    )
                }
                i += 2
            } else {
                out.write(b.toInt() and 0xFF)
                i++
            }
        }
        return out.toByteArray()
    }
}

/**
 * 面向流式串口的 SLIP 读帧器，自动过滤帧前 ROM 启动文本噪音及连续空闲 0xC0。
 */
class SlipPacketReader(
    private val transport: SerialTransport,
) {
    private val pending = ArrayDeque<Byte>()
    private var inFrame = false
    private val frameBuffer = ByteArrayOutputStream(512)

    fun reset() {
        pending.clear()
        inFrame = false
        frameBuffer.reset()
    }

    suspend fun readPacket(timeoutMs: Int): ByteArray {
        val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(1)
        while (true) {
            currentCoroutineContext().ensureActive()

            while (pending.isNotEmpty()) {
                val b = pending.removeFirst()
                if (!inFrame) {
                    if (b == SlipCodec.FRAME_END) {
                        inFrame = true
                        frameBuffer.reset()
                    }
                    // 帧前字节为 ROM 打印噪音，直接丢弃
                } else {
                    if (b == SlipCodec.FRAME_END) {
                        if (frameBuffer.size() == 0) {
                            // 连续空 0xC0，继续作为新帧起点
                            continue
                        }
                        val raw = frameBuffer.toByteArray()
                        frameBuffer.reset()
                        inFrame = false
                        return SlipCodec.decode(raw)
                    } else {
                        frameBuffer.write(b.toInt() and 0xFF)
                    }
                }
            }

            val remaining = (deadline - System.currentTimeMillis()).toInt()
            if (remaining <= 0) {
                throw ProtocolTimeoutException("等待 SLIP 响应包超时 (${timeoutMs}ms)")
            }
            val chunk = transport.read(maxBytes = 4096, timeoutMs = remaining.coerceAtMost(250))
            if (chunk.isNotEmpty()) {
                for (b in chunk) {
                    pending.addLast(b)
                }
            }
        }
    }
}
