package com.esp32android.toolkit.core.terminal

import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset

@Serializable
enum class ChecksumScope {
    /** 仅对 Payload 计算校验码。 */
    PAYLOAD_ONLY,

    /** 对 帧头 + Payload 联合计算校验码。 */
    HEADER_AND_PAYLOAD,
}

/**
 * 自定义二进制帧结构规范：帧头 + Payload + 校验码 + 帧尾。
 */
@Serializable
data class BinaryFrameSpec(
    val headerHex: String = "",
    val payloadText: String = "",
    val payloadIsHex: Boolean = true,
    val checksumAlgorithm: ChecksumAlgorithm = ChecksumAlgorithm.NONE,
    val checksumScope: ChecksumScope = ChecksumScope.HEADER_AND_PAYLOAD,
    val tailHex: String = "",
)

@Serializable
data class QuickCommand(
    val id: String,
    val name: String,
    val isBinaryFrame: Boolean = false,
    val textPayload: String = "",
    val frameSpec: BinaryFrameSpec? = null,
)

/**
 * 自定义二进制帧拼装与 HEX 字符串工具。
 */
object BinaryFrameBuilder {

    /**
     * 容错解析 HEX 字符串（忽略空格、冒号、逗号、换行及 0x 前缀）。
     */
    fun parseHexString(input: String): Result<ByteArray> {
        val cleaned = input
            .replace("0x", "", ignoreCase = true)
            .replace(Regex("""[\s,:\-_]"""), "")
        if (cleaned.isEmpty()) return Result.success(ByteArray(0))
        if (cleaned.length % 2 != 0) {
            return Result.failure(IllegalArgumentException("HEX 字符串长度必须为偶数，当前长度 ${cleaned.length}"))
        }
        val out = ByteArray(cleaned.length / 2)
        for (i in out.indices) {
            val high = cleaned[i * 2].digitToIntOrNull(16)
                ?: return Result.failure(IllegalArgumentException("包含非法十六进制字符 '${cleaned[i * 2]}'"))
            val low = cleaned[i * 2 + 1].digitToIntOrNull(16)
                ?: return Result.failure(IllegalArgumentException("包含非法十六进制字符 '${cleaned[i * 2 + 1]}'"))
            out[i] = ((high shl 4) or low).toByte()
        }
        return Result.success(out)
    }

    /**
     * 将 [spec] 拼装为完整待发送字节数组。
     */
    fun build(spec: BinaryFrameSpec, textCharset: Charset = Charsets.UTF_8): Result<ByteArray> {
        val header = parseHexString(spec.headerHex).getOrElse { return Result.failure(it) }
        val payload = if (spec.payloadIsHex) {
            parseHexString(spec.payloadText).getOrElse { return Result.failure(it) }
        } else {
            spec.payloadText.toByteArray(textCharset)
        }
        val tail = parseHexString(spec.tailHex).getOrElse { return Result.failure(it) }

        val checksumTarget = when (spec.checksumScope) {
            ChecksumScope.PAYLOAD_ONLY -> payload
            ChecksumScope.HEADER_AND_PAYLOAD -> header + payload
        }
        val checksum = spec.checksumAlgorithm.compute(checksumTarget)

        val out = ByteArrayOutputStream(header.size + payload.size + checksum.size + tail.size)
        out.write(header)
        out.write(payload)
        out.write(checksum)
        out.write(tail)
        return Result.success(out.toByteArray())
    }

    fun formatHex(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        return bytes.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
    }
}
