package com.esp32android.toolkit.core.protocol.chip

/**
 * 全系列 ESP32 芯片规格与特征数据表。
 * 严格对应架构规格书第 5.1 节参数。
 */
enum class EspChipSpec(
    val chipName: String,
    val architecture: String,
    val securityChipId: Int?,
    val magicValues: List<Long>,
    val bootloaderOffset: Long,
    val stubAssetFile: String,
    val supportsNativeUsb: Boolean,
) {
    ESP32(
        chipName = "esp32",
        architecture = "Xtensa LX6",
        securityChipId = null,
        magicValues = listOf(0x00F01D83L),
        bootloaderOffset = 0x1000L,
        stubAssetFile = "stubs/esp32.json",
        supportsNativeUsb = false,
    ),
    ESP32_S2(
        chipName = "esp32s2",
        architecture = "Xtensa LX7",
        securityChipId = 2,
        magicValues = listOf(0x000007C6L),
        bootloaderOffset = 0x1000L,
        stubAssetFile = "stubs/esp32s2.json",
        supportsNativeUsb = true,
    ),
    ESP32_S3(
        chipName = "esp32s3",
        architecture = "Xtensa LX7",
        securityChipId = 9,
        magicValues = listOf(0x00000009L),
        bootloaderOffset = 0x0L,
        stubAssetFile = "stubs/esp32s3.json",
        supportsNativeUsb = true,
    ),
    ESP32_C3(
        chipName = "esp32c3",
        architecture = "RISC-V",
        securityChipId = 5,
        magicValues = listOf(0x6921506FL, 0x1B31506FL),
        bootloaderOffset = 0x0L,
        stubAssetFile = "stubs/esp32c3.json",
        supportsNativeUsb = true,
    ),
    ESP32_C6(
        chipName = "esp32c6",
        architecture = "RISC-V",
        securityChipId = 13,
        magicValues = emptyList(),
        bootloaderOffset = 0x0L,
        stubAssetFile = "stubs/esp32c6.json",
        supportsNativeUsb = true,
    ),
    ESP32_H2(
        chipName = "esp32h2",
        architecture = "RISC-V",
        securityChipId = 16,
        magicValues = emptyList(),
        bootloaderOffset = 0x0L,
        stubAssetFile = "stubs/esp32h2.json",
        supportsNativeUsb = true,
    );

    companion object {
        /** ROM 中 CHIP_DETECT_MAGIC_VALUE 固定读取地址。 */
        const val CHIP_DETECT_MAGIC_REG_ADDR: Long = 0x40001000L

        /** 优先通过 GET_SECURITY_INFO 上报的 Chip ID 匹配芯片型号。 */
        fun fromSecurityChipId(chipId: Int): EspChipSpec? =
            entries.firstOrNull { it.securityChipId == chipId }

        /** 回退通过读取 0x40001000 处的 Magic 值匹配芯片型号。 */
        fun fromMagicValue(magicValue: Long): EspChipSpec? =
            entries.firstOrNull { magicValue in it.magicValues }
    }
}
