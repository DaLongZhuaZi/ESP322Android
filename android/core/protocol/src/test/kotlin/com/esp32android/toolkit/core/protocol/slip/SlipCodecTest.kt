package com.esp32android.toolkit.core.protocol.slip

import com.esp32android.toolkit.core.protocol.command.ProtocolTimeoutException
import com.esp32android.toolkit.core.protocol.transport.SerialTransport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class SlipCodecTest {

    @Test
    fun `encode and decode escapes special bytes accurately`() {
        val raw = byteArrayOf(0x01, 0xC0.toByte(), 0x55, 0xDB.toByte(), 0xC0.toByte(), 0xDB.toByte(), 0x77)
        val encoded = SlipCodec.encode(raw)
        assertArrayEquals(
            byteArrayOf(
                0xC0.toByte(),
                0x01,
                0xDB.toByte(), 0xDC.toByte(),
                0x55,
                0xDB.toByte(), 0xDD.toByte(),
                0xDB.toByte(), 0xDC.toByte(),
                0xDB.toByte(), 0xDD.toByte(),
                0x77,
                0xC0.toByte(),
            ),
            encoded,
        )
        assertArrayEquals(raw, SlipCodec.decode(encoded))
    }

    @Test
    fun `reader skips boot noise and reassembles fragmented slip frames`() = runBlocking {
        val frame = SlipCodec.encode(byteArrayOf(0x01, 0x08, 0x04, 0x00))
        val chunks = ArrayDeque<ByteArray>().apply {
            addLast("ESP-ROM:esp32s3-20210327\r\n".toByteArray())
            addLast(byteArrayOf(0xC0.toByte())) // 空帧分隔测试（置于完整帧之前）
            addLast(frame.copyOfRange(0, 3))
            addLast(frame.copyOfRange(3, frame.size))
        }
        val transport = object : SerialTransport {
            override val isOpen = true
            override suspend fun read(maxBytes: Int, timeoutMs: Int): ByteArray =
                if (chunks.isEmpty()) ByteArray(0) else chunks.removeFirst()
            override suspend fun write(data: ByteArray, timeoutMs: Int) {}
            override suspend fun setBaudRate(baudRate: Int) {}
            override suspend fun setDtr(enabled: Boolean) {}
            override suspend fun setRts(enabled: Boolean) {}
            override suspend fun purgeBuffers(purgeRx: Boolean, purgeTx: Boolean) {}
        }

        val reader = SlipPacketReader(transport)
        val first = reader.readPacket(500)
        assertArrayEquals(byteArrayOf(0x01, 0x08, 0x04, 0x00), first)
    }

    @Test(expected = ProtocolTimeoutException::class)
    fun `reader throws ProtocolTimeoutException when no complete frame arrives`() = runBlocking {
        val transport = object : SerialTransport {
            override val isOpen = true
            override suspend fun read(maxBytes: Int, timeoutMs: Int): ByteArray = ByteArray(0)
            override suspend fun write(data: ByteArray, timeoutMs: Int) {}
            override suspend fun setBaudRate(baudRate: Int) {}
            override suspend fun setDtr(enabled: Boolean) {}
            override suspend fun setRts(enabled: Boolean) {}
            override suspend fun purgeBuffers(purgeRx: Boolean, purgeTx: Boolean) {}
        }
        val reader = SlipPacketReader(transport)
        reader.readPacket(timeoutMs = 50)
        Unit
    }
}
