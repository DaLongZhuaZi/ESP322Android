package com.esp32android.toolkit.core.protocol.command

import com.esp32android.toolkit.core.protocol.chip.SecurityInfo
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class EspCommandTest {

    @Test
    fun `espChecksum computes xor from 0xEF seed`() {
        val data = byteArrayOf(0x10, 0x20, 0x01)
        val expected = (0xEF xor 0x10 xor 0x20 xor 0x01).toLong()
        assertEquals(expected, EspBinaryUtils.espChecksum(data))
    }

    @Test
    fun `parseResponsePacket handles 4-byte ROM tail and 2-byte Stub tail`() {
        val romRaw = ByteArrayOutputStream().apply {
            write(0x01)
            write(EspOpcode.READ_REG)
            EspBinaryUtils.putU16LE(this, 4)
            EspBinaryUtils.putU32LE(this, 0x12345678L)
            write(byteArrayOf(0, 0, 0, 0))
        }.toByteArray()
        val romResp = EspBinaryUtils.parseResponsePacket(romRaw, inStubMode = false)
        assertEquals(0x12345678L, romResp.value)
        assertEquals(0, romResp.status)
        assertArrayEquals(ByteArray(0), romResp.data)

        val stubRaw = ByteArrayOutputStream().apply {
            write(0x01)
            write(EspOpcode.SPI_FLASH_MD5)
            EspBinaryUtils.putU16LE(this, 18)
            EspBinaryUtils.putU32LE(this, 0L)
            write(ByteArray(16) { it.toByte() })
            write(byteArrayOf(0, 0))
        }.toByteArray()
        val stubResp = EspBinaryUtils.parseResponsePacket(stubRaw, inStubMode = true)
        assertEquals(16, stubResp.data.size)
        assertEquals(0, stubResp.status)
    }

    @Test
    fun `SecurityInfo parses 20-byte and 12-byte payloads`() {
        val payload20 = ByteArrayOutputStream().apply {
            EspBinaryUtils.putU32LE(this, 0x05L) // SECURE_BOOT_EN | SECURE_DOWNLOAD_ENABLE
            write(1) // flashCryptCnt = 1 -> encrypted
            write(ByteArray(7) { 2 })
            EspBinaryUtils.putU32LE(this, 9L) // ESP32-S3
            EspBinaryUtils.putU32LE(this, 2L) // ECO2
        }.toByteArray()

        val info20 = SecurityInfo.parse(payload20)!!
        assertTrue(info20.secureBootEnabled)
        assertTrue(info20.secureDownloadEnabled)
        assertTrue(info20.flashEncryptionEnabled)
        assertFalse(info20.jtagDisabled)
        assertEquals(9, info20.chipId)
        assertEquals(2L, info20.ecoVersion)

        val info12 = SecurityInfo.parse(payload20.copyOf(12))!!
        assertNull(info12.chipId)
        assertTrue(info12.secureBootEnabled)
    }
}
