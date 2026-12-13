package com.esp32android.toolkit.core.protocol.chip

import com.esp32android.toolkit.core.protocol.command.EspBinaryUtils
import kotlinx.serialization.Serializable

/**
 * 乐鑫 GET_SECURITY_INFO (0x14) 安全熔丝信息结构（兼容 12B / 20B 载荷）。
 */
@Serializable
data class SecurityInfo(
    val flags: Long,
    val flashCryptCnt: Int,
    val keyPurposes: List<Int>,
    val chipId: Int?,
    val ecoVersion: Long?,
) {
    val secureBootEnabled: Boolean get() = (flags and (1L shl 0)) != 0L
    val secureDownloadEnabled: Boolean get() = (flags and (1L shl 2)) != 0L
    val jtagDisabled: Boolean get() = (flags and ((1L shl 6) or (1L shl 7))) != 0L
    val flashEncryptionEnabled: Boolean get() = flashCryptCnt.countOneBits() % 2 == 1

    companion object {
        fun parse(raw: ByteArray): SecurityInfo? {
            if (raw.size < 12) return null
            val flags = EspBinaryUtils.readU32LE(raw, 0)
            val flashCryptCnt = raw[4].toInt() and 0xFF
            val keyPurposes = (5 until 12).map { raw[it].toInt() and 0xFF }
            val chipId = if (raw.size >= 16) EspBinaryUtils.readU32LE(raw, 12).toInt() else null
            val ecoVersion = if (raw.size >= 20) EspBinaryUtils.readU32LE(raw, 16) else null
            return SecurityInfo(
                flags = flags,
                flashCryptCnt = flashCryptCnt,
                keyPurposes = keyPurposes,
                chipId = chipId,
                ecoVersion = ecoVersion,
            )
        }
    }
}
