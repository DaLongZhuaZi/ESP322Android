package com.esp32android.toolkit.core.protocol.engine

import com.esp32android.toolkit.core.protocol.chip.EspChipSpec
import com.esp32android.toolkit.core.protocol.chip.PartitionTableParser
import com.esp32android.toolkit.core.protocol.command.EspBinaryUtils
import com.esp32android.toolkit.core.protocol.command.EspOpcode
import com.esp32android.toolkit.core.protocol.command.FlashVerificationException
import com.esp32android.toolkit.core.protocol.slip.SlipCodec
import com.esp32android.toolkit.core.protocol.stub.StubAssetProvider
import com.esp32android.toolkit.core.protocol.transport.SerialTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.Inflater

/**
 * 完整仿真乐鑫 ROM Bootloader 与 Stub Flasher 的 Mock 串口目标，用于纯 JVM 端到端闭环验证。
 */
private class FakeEspTargetTransport(
    private val chipId: Int = 9, // ESP32-S3
    private val secureDownloadMode: Boolean = false,
    private val corruptMd5: Boolean = false,
    private val delayPerFlashDataMs: Long = 0L,
) : SerialTransport {

    override val isOpen: Boolean = true
    var currentBaud: Int = 115200
    var inStub: Boolean = false
    val flashMemory = HashMap<Long, ByteArray>()

    private val rxQueue = ArrayDeque<Byte>()
    private val incomingSlipBuffer = ByteArrayOutputStream()
    private var inSlipFrame = false

    private var currentWriteOffset: Long = 0L
    private var currentDeflStream = ByteArrayOutputStream()
    private var currentRawStream = ByteArrayOutputStream()

    override suspend fun read(maxBytes: Int, timeoutMs: Int): ByteArray {
        if (rxQueue.isEmpty()) {
            delay(10L)
            return ByteArray(0)
        }
        val out = ByteArrayOutputStream(minOf(maxBytes, rxQueue.size))
        var count = 0
        while (rxQueue.isNotEmpty() && count < maxBytes) {
            out.write(rxQueue.removeFirst().toInt() and 0xFF)
            count++
        }
        return out.toByteArray()
    }

    override suspend fun write(data: ByteArray, timeoutMs: Int) {
        for (b in data) {
            if (!inSlipFrame) {
                if (b == SlipCodec.FRAME_END) {
                    inSlipFrame = true
                    incomingSlipBuffer.reset()
                }
            } else {
                if (b == SlipCodec.FRAME_END) {
                    if (incomingSlipBuffer.size() > 0) {
                        val decoded = SlipCodec.decode(incomingSlipBuffer.toByteArray())
                        incomingSlipBuffer.reset()
                        inSlipFrame = false
                        handleHostFrame(decoded)
                    }
                } else {
                    incomingSlipBuffer.write(b.toInt() and 0xFF)
                }
            }
        }
    }

    override suspend fun setBaudRate(baudRate: Int) {
        currentBaud = baudRate
    }

    override suspend fun setDtr(enabled: Boolean) {}
    override suspend fun setRts(enabled: Boolean) {}
    override suspend fun purgeBuffers(purgeRx: Boolean, purgeTx: Boolean) {}

    private suspend fun handleHostFrame(frame: ByteArray) {
        if (frame.size < 8 || frame[0].toInt() != 0) return
        val opcode = frame[1].toInt() and 0xFF
        val dataSize = EspBinaryUtils.readU16LE(frame, 2)
        val payload = frame.copyOfRange(8, 8 + dataSize)

        when (opcode) {
            EspOpcode.SYNC -> {
                repeat(8) { enqueueResponse(opcode) }
            }
            EspOpcode.GET_SECURITY_INFO -> {
                val flags = if (secureDownloadMode) (1L shl 2) else 0L
                val secPayload = ByteArrayOutputStream().apply {
                    EspBinaryUtils.putU32LE(this, flags)
                    write(0)
                    write(ByteArray(7))
                    EspBinaryUtils.putU32LE(this, chipId.toLong())
                    EspBinaryUtils.putU32LE(this, 1L)
                }.toByteArray()
                enqueueResponse(opcode, data = secPayload)
            }
            EspOpcode.MEM_BEGIN, EspOpcode.MEM_DATA -> {
                enqueueResponse(opcode)
            }
            EspOpcode.MEM_END -> {
                enqueueResponse(opcode)
                inStub = true
                enqueueRawSlip("OHAI".toByteArray(Charsets.US_ASCII))
            }
            EspOpcode.CHANGE_BAUDRATE, EspOpcode.SPI_ATTACH, EspOpcode.SPI_SET_PARAMS, EspOpcode.ERASE_FLASH, EspOpcode.ERASE_REGION -> {
                enqueueResponse(opcode)
            }
            EspOpcode.FLASH_DEFL_BEGIN -> {
                currentWriteOffset = EspBinaryUtils.readU32LE(payload, 12)
                currentDeflStream.reset()
                enqueueResponse(opcode)
            }
            EspOpcode.FLASH_DEFL_DATA -> {
                if (delayPerFlashDataMs > 0) delay(delayPerFlashDataMs)
                currentDeflStream.write(payload, 16, payload.size - 16)
                enqueueResponse(opcode)
            }
            EspOpcode.FLASH_DEFL_END -> {
                flushDeflateRegion()
                enqueueResponse(opcode)
            }
            EspOpcode.FLASH_BEGIN -> {
                currentWriteOffset = EspBinaryUtils.readU32LE(payload, 12)
                currentRawStream.reset()
                enqueueResponse(opcode)
            }
            EspOpcode.FLASH_DATA -> {
                if (delayPerFlashDataMs > 0) delay(delayPerFlashDataMs)
                currentRawStream.write(payload, 16, payload.size - 16)
                enqueueResponse(opcode)
            }
            EspOpcode.FLASH_END -> {
                flashMemory[currentWriteOffset] = currentRawStream.toByteArray()
                enqueueResponse(opcode)
            }
            EspOpcode.SPI_FLASH_MD5 -> {
                if (currentDeflStream.size() > 0) flushDeflateRegion()
                if (currentRawStream.size() > 0 && !flashMemory.containsKey(currentWriteOffset)) {
                    flashMemory[currentWriteOffset] = currentRawStream.toByteArray()
                }
                val addr = EspBinaryUtils.readU32LE(payload, 0)
                val size = EspBinaryUtils.readU32LE(payload, 4).toInt()
                val stored = flashMemory[addr]?.copyOf(size) ?: ByteArray(size)
                val md5 = MessageDigest.getInstance("MD5").digest(stored)
                if (corruptMd5) md5[0] = (md5[0].toInt() xor 0xFF).toByte()
                val respData = if (inStub) md5 else EspBinaryUtils.bytesToHexLower(md5).toByteArray(Charsets.US_ASCII)
                enqueueResponse(opcode, data = respData)
            }
            EspOpcode.READ_FLASH -> {
                val addr = EspBinaryUtils.readU32LE(payload, 0)
                val size = EspBinaryUtils.readU32LE(payload, 4).toInt()
                enqueueResponse(opcode)
                val dataToReturn = flashMemory[addr]?.copyOf(size) ?: ByteArray(size)
                enqueueRawSlip(dataToReturn)
                val md5 = MessageDigest.getInstance("MD5").digest(dataToReturn)
                enqueueRawSlip(md5)
            }
        }
    }

    private fun flushDeflateRegion() {
        val compressed = currentDeflStream.toByteArray()
        if (compressed.isEmpty()) return
        val inflater = Inflater()
        inflater.setInput(compressed)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!inflater.finished()) {
            val n = inflater.inflate(buf)
            if (n == 0) break
            out.write(buf, 0, n)
        }
        inflater.end()
        flashMemory[currentWriteOffset] = out.toByteArray()
        currentDeflStream.reset()
    }

    private fun enqueueResponse(opcode: Int, value: Long = 0L, data: ByteArray = ByteArray(0)) {
        val tailSize = if (inStub) 2 else 4
        val out = ByteArrayOutputStream(8 + data.size + tailSize)
        out.write(0x01)
        out.write(opcode and 0xFF)
        EspBinaryUtils.putU16LE(out, data.size + tailSize)
        EspBinaryUtils.putU32LE(out, value)
        out.write(data)
        repeat(tailSize) { out.write(0) }
        enqueueRawSlip(out.toByteArray())
    }

    private fun enqueueRawSlip(payload: ByteArray) {
        val encoded = SlipCodec.encode(payload)
        for (b in encoded) {
            rxQueue.addLast(b)
        }
    }
}

class EspFlasherEngineMockTest {

    private fun realStubProvider(): StubAssetProvider = StubAssetProvider { chip ->
        val candidates = listOf(File("app/src/main/assets"), File("../../app/src/main/assets"))
        val root = candidates.first { it.exists() }
        File(root, chip.stubAssetFile).readText(Charsets.UTF_8)
    }

    @Test
    fun `esp32s3 compressed stub flash switches baudrate and verifies md5`() = runBlocking {
        val fake = FakeEspTargetTransport(chipId = 9)
        var hardResetCalled = false
        val engine = EspFlasherEngine(
            initialTransport = fake,
            stubProvider = realStubProvider(),
            onHardReset = { hardResetCalled = true },
        )

        val appFirmware = ByteArray(25_000) { (it * 31).toByte() }
        val result = engine.flashRegions(
            regions = listOf(FlashRegion(offset = 0x10000L, data = appFirmware, label = "app")),
            options = FlashOptions(baudRate = 921600, useStub = true, compress = true, verifyMd5 = true),
        )

        assertEquals(EspChipSpec.ESP32_S3, result.chip)
        assertTrue(result.inStubMode)
        assertEquals(921600, fake.currentBaud)
        assertTrue(hardResetCalled)
        assertEquals(FlasherPhase.SUCCESS, engine.progress.value.phase)
        assertArrayEquals(appFirmware, fake.flashMemory[0x10000L])
    }

    @Test
    fun `secure download mode falls back to non-stub raw ROM flashing`() = runBlocking {
        val fake = FakeEspTargetTransport(chipId = 5, secureDownloadMode = true)
        val engine = EspFlasherEngine(
            initialTransport = fake,
            stubProvider = realStubProvider(),
            onResetToBootloader = {
                fake.inStub = false
                fake.currentBaud = 115200
            },
        )

        val fw = ByteArray(1500) { 0x5A }
        val result = engine.flashRegions(
            regions = listOf(FlashRegion(offset = 0x10000L, data = fw)),
            options = FlashOptions(baudRate = 460800, useStub = true, compress = true, verifyMd5 = true),
        )

        assertEquals(EspChipSpec.ESP32_C3, result.chip)
        assertFalse(result.inStubMode)
        assertEquals(FlasherPhase.SUCCESS, engine.progress.value.phase)
    }

    @Test
    fun `md5 mismatch throws FlashVerificationException and enters ERROR state`() = runBlocking {
        val fake = FakeEspTargetTransport(chipId = 9, corruptMd5 = true)
        val engine = EspFlasherEngine(
            initialTransport = fake,
            stubProvider = realStubProvider(),
            onResetToBootloader = {
                fake.inStub = false
                fake.currentBaud = 115200
            },
        )

        var thrown: Throwable? = null
        try {
            engine.flashRegions(
                regions = listOf(FlashRegion(offset = 0x10000L, data = ByteArray(2048) { 1 })),
                options = FlashOptions(verifyMd5 = true),
            )
        } catch (t: Throwable) {
            thrown = t
        }
        assertTrue(thrown is FlashVerificationException)
        assertEquals(FlasherPhase.ERROR, engine.progress.value.phase)
    }

    @Test
    fun `cancelling flashing job transitions engine to CANCELLED`() = runBlocking {
        val fake = FakeEspTargetTransport(chipId = 9, delayPerFlashDataMs = 40L)
        val engine = EspFlasherEngine(
            initialTransport = fake,
            stubProvider = realStubProvider(),
            onResetToBootloader = {
                fake.inStub = false
                fake.currentBaud = 115200
            },
        )

        // 生成不可高度压缩的伪随机数据，迫使分多块发送以覆盖中途取消
        val data = ByteArray(128 * 1024) { idx -> ((idx * 1103515245 + 12345) ushr 16).toByte() }
        val job = launch {
            try {
                engine.flashRegions(
                    regions = listOf(FlashRegion(offset = 0x10000L, data = data)),
                    options = FlashOptions(useStub = false, compress = false),
                )
            } catch (_: CancellationException) {
            }
        }
        delay(120L)
        job.cancel()
        job.join()

        assertEquals(FlasherPhase.CANCELLED, engine.progress.value.phase)
    }

    @Test
    fun `readPartitionTable and dumpFlash decode mock flash content`() = runBlocking {
        val fake = FakeEspTargetTransport(chipId = 9)
        val partOut = ByteArrayOutputStream().apply {
            write(0xAA); write(0x50); write(0x01); write(0x02)
            EspBinaryUtils.putU32LE(this, 0x9000L)
            EspBinaryUtils.putU32LE(this, 0x5000L)
            val lbl = ByteArray(16)
            "nvs".toByteArray().copyInto(lbl)
            write(lbl)
            EspBinaryUtils.putU32LE(this, 0L)
            write(0xEB); write(0xEB); write(ByteArray(30))
        }.toByteArray()
        fake.flashMemory[PartitionTableParser.DEFAULT_TABLE_OFFSET] =
            partOut.copyOf(PartitionTableParser.DEFAULT_TABLE_SIZE.toInt())

        val engine = EspFlasherEngine(
            initialTransport = fake,
            stubProvider = realStubProvider(),
            onResetToBootloader = {
                fake.inStub = false
                fake.currentBaud = 115200
            },
        )
        val partitions = engine.readPartitionTable()
        assertEquals(1, partitions.size)
        assertEquals("nvs", partitions[0].label)

        val dumped = engine.dumpFlash(PartitionTableParser.DEFAULT_TABLE_OFFSET, 64L)
        assertArrayEquals(partOut.copyOf(64), dumped)
    }
}
