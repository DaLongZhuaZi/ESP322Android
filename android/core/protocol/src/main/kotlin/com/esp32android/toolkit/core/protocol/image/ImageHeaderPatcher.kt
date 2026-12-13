package com.esp32android.toolkit.core.protocol.image

import com.esp32android.toolkit.core.protocol.chip.EspChipSpec
import com.esp32android.toolkit.core.protocol.engine.FlashFreq
import com.esp32android.toolkit.core.protocol.engine.FlashMode
import com.esp32android.toolkit.core.protocol.engine.FlashOptions
import java.security.MessageDigest

/**
 * 乐鑫 Bootloader 镜像头 SPI 参数修补器。
 * 当用户显式覆盖 flash_mode / flash_freq / flash_size 时自动修补字节 [2..3] 并重算 SHA-256（如启用）。
 */
object ImageHeaderPatcher {
    private const val ESP_IMAGE_MAGIC: Byte = 0xE9.toByte()

    private val sizeCodeMap = mapOf(
        "1mb" to 0x0,
        "2mb" to 0x1,
        "4mb" to 0x2,
        "8mb" to 0x3,
        "16mb" to 0x4,
        "32mb" to 0x5,
        "64mb" to 0x6,
        "128mb" to 0x7,
    )

    fun flashSizeToBytes(flashSize: String): Long? = when (flashSize.trim().lowercase()) {
        "256kb" -> 256L * 1024L
        "512kb" -> 512L * 1024L
        "1mb" -> 1L * 1024L * 1024L
        "2mb" -> 2L * 1024L * 1024L
        "4mb" -> 4L * 1024L * 1024L
        "8mb" -> 8L * 1024L * 1024L
        "16mb" -> 16L * 1024L * 1024L
        "32mb" -> 32L * 1024L * 1024L
        "64mb" -> 64L * 1024L * 1024L
        "128mb" -> 128L * 1024L * 1024L
        else -> null
    }

    fun patchIfNeeded(
        chip: EspChipSpec,
        offset: Long,
        imageBytes: ByteArray,
        options: FlashOptions,
    ): ByteArray {
        if (offset != chip.bootloaderOffset) return imageBytes
        if (imageBytes.size < 24 || imageBytes[0] != ESP_IMAGE_MAGIC) return imageBytes

        val needMode = options.flashMode != FlashMode.KEEP
        val needFreq = options.flashFreq != FlashFreq.KEEP
        val normalizedSize = options.flashSize.trim().lowercase()
        val sizeNibble = if (normalizedSize != "keep" && normalizedSize != "detect") {
            sizeCodeMap[normalizedSize]
        } else {
            null
        }
        if (!needMode && !needFreq && sizeNibble == null) {
            return imageBytes
        }

        val patched = imageBytes.copyOf()
        if (needMode) {
            patched[2] = when (options.flashMode) {
                FlashMode.QIO -> 0
                FlashMode.QOUT -> 1
                FlashMode.DIO -> 2
                FlashMode.DOUT -> 3
                FlashMode.KEEP -> patched[2].toInt()
            }.toByte()
        }

        val existingByte3 = patched[3].toInt() and 0xFF
        val finalSizeNibble = sizeNibble ?: ((existingByte3 ushr 4) and 0x0F)
        val finalFreqNibble = if (needFreq) {
            mapFreqNibble(chip, options.flashFreq)
        } else {
            existingByte3 and 0x0F
        }
        patched[3] = (((finalSizeNibble and 0x0F) shl 4) or (finalFreqNibble and 0x0F)).toByte()

        // 若头部字节 23 == 1，表示镜像末尾附加了 32 字节 SHA-256 摘要
        if (patched[23] == 1.toByte() && patched.size >= 56) {
            val contentLen = patched.size - 32
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(patched, 0, contentLen)
            val hash = digest.digest()
            System.arraycopy(hash, 0, patched, contentLen, 32)
        }
        return patched
    }

    private fun mapFreqNibble(chip: EspChipSpec, freq: FlashFreq): Int {
        if (chip == EspChipSpec.ESP32_H2) {
            return when (freq) {
                FlashFreq.FREQ_80M -> 0xF // 48M
                FlashFreq.FREQ_40M -> 0x0 // 24M
                FlashFreq.FREQ_26M -> 0x1 // 16M
                FlashFreq.FREQ_20M -> 0x2 // 12M
                FlashFreq.KEEP -> 0x0
            }
        }
        return when (freq) {
            FlashFreq.FREQ_40M -> 0x0
            FlashFreq.FREQ_26M -> 0x1
            FlashFreq.FREQ_20M -> 0x2
            FlashFreq.FREQ_80M -> 0xF
            FlashFreq.KEEP -> 0x0
        }
    }
}
