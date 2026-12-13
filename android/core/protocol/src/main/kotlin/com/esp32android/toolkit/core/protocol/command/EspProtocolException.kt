package com.esp32android.toolkit.core.protocol.command

/**
 * ESP 烧录协议栈异常基类。
 */
open class EspProtocolException(
    message: String,
    val errorCode: Int? = null,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

class ProtocolTimeoutException(
    message: String,
    cause: Throwable? = null,
) : EspProtocolException(message, null, cause)

class FlashVerificationException(
    message: String,
) : EspProtocolException(message)

object EspErrorCodes {
    fun describe(code: Int): String = when (code) {
        0x05 -> "接收到的消息格式无效 (0x05)"
        0x06 -> "指令执行失败或参数无效 (0x06)"
        0x07 -> "CRC / Checksum 校验失败 (0x07)"
        0x08 -> "Flash 写入出错 (0x08)"
        0x09 -> "Flash 读取出错 (0x09)"
        0x0A -> "Flash 读取长度溢出 (0x0A)"
        0x0B -> "Deflate 压缩数据流损坏 (0x0B)"
        0xFF -> "未实现该命令或权限受限 (0xFF)"
        else -> "目标芯片返回错误码 0x%02X".format(code and 0xFF)
    }
}
