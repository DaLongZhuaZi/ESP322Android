package com.esp32android.toolkit.core.terminal

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class ChecksumAlgorithmTest {

    @Test
    fun `crc16 modbus matches standard vector for 123456789`() {
        val payload = "123456789".toByteArray(Charsets.US_ASCII)
        // 标准 Modbus CRC16 为 0x4B37，小端序字节为 [0x37, 0x4B]
        assertArrayEquals(
            byteArrayOf(0x37.toByte(), 0x4B.toByte()),
            ChecksumAlgorithm.CRC16_MODBUS.compute(payload),
        )
    }

    @Test
    fun `xor and sum8 return single expected byte`() {
        val payload = byteArrayOf(0xAA.toByte(), 0x55, 0x01, 0x02)
        assertArrayEquals(byteArrayOf(0xFC.toByte()), ChecksumAlgorithm.XOR.compute(payload))
        assertArrayEquals(byteArrayOf(0x02), ChecksumAlgorithm.SUM8.compute(payload))
        assertArrayEquals(ByteArray(0), ChecksumAlgorithm.NONE.compute(payload))
    }
}
