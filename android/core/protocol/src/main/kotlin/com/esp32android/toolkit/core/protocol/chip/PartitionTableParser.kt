package com.esp32android.toolkit.core.protocol.chip

import com.esp32android.toolkit.core.protocol.command.EspBinaryUtils
import kotlinx.serialization.Serializable

@Serializable
data class PartitionEntry(
    val type: Int,
    val subtype: Int,
    val typeName: String,
    val subtypeName: String,
    val offset: Long,
    val size: Long,
    val label: String,
    val encrypted: Boolean,
)

/**
 * ESP-IDF 二进制分区表解析器（默认读取地址 0x8000，每条目 32 字节，魔数 0xAA 0x50）。
 */
object PartitionTableParser {
    const val DEFAULT_TABLE_OFFSET = 0x8000L
    const val DEFAULT_TABLE_SIZE = 0xC00L

    fun parse(raw: ByteArray): List<PartitionEntry> {
        val list = mutableListOf<PartitionEntry>()
        var pos = 0
        while (pos + 32 <= raw.size) {
            val magic0 = raw[pos].toInt() and 0xFF
            val magic1 = raw[pos + 1].toInt() and 0xFF
            if (magic0 == 0xEB && magic1 == 0xEB) {
                // 分区表 MD5 校验尾，解析结束
                break
            }
            if (magic0 == 0xFF && magic1 == 0xFF) {
                break
            }
            if (magic0 != 0xAA || magic1 != 0x50) {
                pos += 32
                continue
            }

            val type = raw[pos + 2].toInt() and 0xFF
            val subtype = raw[pos + 3].toInt() and 0xFF
            val offset = EspBinaryUtils.readU32LE(raw, pos + 4)
            val size = EspBinaryUtils.readU32LE(raw, pos + 8)
            val labelBytes = raw.copyOfRange(pos + 12, pos + 28)
            val zeroIdx = labelBytes.indexOf(0.toByte()).let { if (it < 0) labelBytes.size else it }
            val label = String(labelBytes, 0, zeroIdx, Charsets.UTF_8)
            val flags = EspBinaryUtils.readU32LE(raw, pos + 28)

            list += PartitionEntry(
                type = type,
                subtype = subtype,
                typeName = mapTypeName(type),
                subtypeName = mapSubtypeName(type, subtype),
                offset = offset,
                size = size,
                label = label,
                encrypted = (flags and 0x01L) != 0L,
            )
            pos += 32
        }
        return list
    }

    private fun mapTypeName(type: Int): String = when (type) {
        0x00 -> "app"
        0x01 -> "data"
        else -> "0x%02X".format(type)
    }

    private fun mapSubtypeName(type: Int, subtype: Int): String = when (type) {
        0x00 -> when (subtype) {
            0x00 -> "factory"
            in 0x10..0x1F -> "ota_${subtype - 0x10}"
            0x20 -> "test"
            else -> "0x%02X".format(subtype)
        }
        0x01 -> when (subtype) {
            0x00 -> "ota"
            0x01 -> "phy"
            0x02 -> "nvs"
            0x03 -> "coredump"
            0x04 -> "nvs_keys"
            0x05 -> "efuse"
            0x06 -> "undefined"
            0x80 -> "esphttpd"
            0x81 -> "fat"
            0x82 -> "spiffs"
            0x83 -> "littlefs"
            else -> "0x%02X".format(subtype)
        }
        else -> "0x%02X".format(subtype)
    }
}
