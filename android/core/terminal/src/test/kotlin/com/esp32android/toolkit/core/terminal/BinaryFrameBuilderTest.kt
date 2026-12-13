package com.esp32android.toolkit.core.terminal

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BinaryFrameBuilderTest {

    @Test
    fun `parses tolerant hex string and builds complete frame with crc16`() {
        val parsed = BinaryFrameBuilder.parseHexString("0xAA 55:01,02").getOrThrow()
        assertArrayEquals(byteArrayOf(0xAA.toByte(), 0x55, 0x01, 0x02), parsed)

        val invalid = BinaryFrameBuilder.parseHexString("AA5")
        assertTrue(invalid.isFailure)

        val spec = BinaryFrameSpec(
            headerHex = "AA 55",
            payloadText = "01 02",
            payloadIsHex = true,
            checksumAlgorithm = ChecksumAlgorithm.CRC16_MODBUS,
            checksumScope = ChecksumScope.HEADER_AND_PAYLOAD,
            tailHex = "0D 0A",
        )
        val built = BinaryFrameBuilder.build(spec).getOrThrow()
        val expectedChecksum = ChecksumAlgorithm.CRC16_MODBUS.compute(
            byteArrayOf(0xAA.toByte(), 0x55, 0x01, 0x02),
        )
        assertArrayEquals(
            byteArrayOf(0xAA.toByte(), 0x55, 0x01, 0x02) + expectedChecksum + byteArrayOf(0x0D, 0x0A),
            built,
        )
    }
}
