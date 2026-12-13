package com.esp32android.toolkit.core.terminal

/**
 * 自定义二进制协议帧校验和算法。
 */
enum class ChecksumAlgorithm(val cliName: String) {
    NONE("none"),
    CRC16_MODBUS("crc16-modbus"),
    CRC8("crc8"),
    XOR("xor"),
    SUM8("sum8");

    /**
     * 计算 [data] 字节数组对应的校验字节（小端序返回多字节校验值）。
     */
    fun compute(data: ByteArray): ByteArray = when (this) {
        NONE -> ByteArray(0)
        XOR -> {
            var acc = 0
            for (b in data) acc = acc xor (b.toInt() and 0xFF)
            byteArrayOf(acc.toByte())
        }
        SUM8 -> {
            var acc = 0
            for (b in data) acc = (acc + (b.toInt() and 0xFF)) and 0xFF
            byteArrayOf(acc.toByte())
        }
        CRC8 -> {
            // 标准 CRC-8 (多项式 0x07, 初值 0x00)
            var crc = 0x00
            for (b in data) {
                crc = crc xor (b.toInt() and 0xFF)
                repeat(8) {
                    crc = if ((crc and 0x80) != 0) ((crc shl 1) xor 0x07) and 0xFF else (crc shl 1) and 0xFF
                }
            }
            byteArrayOf(crc.toByte())
        }
        CRC16_MODBUS -> {
            var crc = 0xFFFF
            for (b in data) {
                crc = crc xor (b.toInt() and 0xFF)
                repeat(8) {
                    crc = if ((crc and 0x0001) != 0) (crc ushr 1) xor 0xA001 else crc ushr 1
                }
            }
            // Modbus 标准为小端序（低字节在前，高字节在后）
            byteArrayOf((crc and 0xFF).toByte(), ((crc ushr 8) and 0xFF).toByte())
        }
    }
}
