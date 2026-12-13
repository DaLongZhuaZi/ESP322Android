package com.esp32android.toolkit.core.protocol.command

import com.esp32android.toolkit.core.protocol.chip.EspChipSpec
import com.esp32android.toolkit.core.protocol.chip.SecurityInfo
import com.esp32android.toolkit.core.protocol.slip.SlipCodec
import com.esp32android.toolkit.core.protocol.slip.SlipPacketReader
import com.esp32android.toolkit.core.protocol.transport.SerialTransport
import kotlinx.coroutines.delay
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

object EspOpcode {
    const val FLASH_BEGIN = 0x02
    const val FLASH_DATA = 0x03
    const val FLASH_END = 0x04
    const val MEM_BEGIN = 0x05
    const val MEM_END = 0x06
    const val MEM_DATA = 0x07
    const val SYNC = 0x08
    const val WRITE_REG = 0x09
    const val READ_REG = 0x0A
    const val SPI_SET_PARAMS = 0x0B
    const val SPI_ATTACH = 0x0D
    const val CHANGE_BAUDRATE = 0x0F
    const val FLASH_DEFL_BEGIN = 0x10
    const val FLASH_DEFL_DATA = 0x11
    const val FLASH_DEFL_END = 0x12
    const val SPI_FLASH_MD5 = 0x13
    const val GET_SECURITY_INFO = 0x14

    // Stub 专属高级指令
    const val ERASE_FLASH = 0xD0
    const val ERASE_REGION = 0xD1
    const val READ_FLASH = 0xD2
}

data class EspResponse(
    val opcode: Int,
    val value: Long,
    val data: ByteArray,
    val status: Int,
    val error: Int,
)

object EspBinaryUtils {
    const val ESP_CHECKSUM_MAGIC = 0xEF

    fun espChecksum(data: ByteArray): Long {
        var acc = ESP_CHECKSUM_MAGIC
        for (b in data) {
            acc = acc xor (b.toInt() and 0xFF)
        }
        return (acc and 0xFF).toLong()
    }

    fun putU16LE(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
    }

    fun putU32LE(out: ByteArrayOutputStream, value: Long) {
        out.write((value and 0xFF).toInt())
        out.write(((value ushr 8) and 0xFF).toInt())
        out.write(((value ushr 16) and 0xFF).toInt())
        out.write(((value ushr 24) and 0xFF).toInt())
    }

    fun u32LEBytes(value: Long): ByteArray = ByteArrayOutputStream(4).apply {
        putU32LE(this, value)
    }.toByteArray()

    fun readU16LE(bytes: ByteArray, offset: Int): Int {
        return (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8)
    }

    fun readU32LE(bytes: ByteArray, offset: Int): Long {
        return (bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24)
    }

    fun bytesToHexLower(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    fun buildRequestPacket(opcode: Int, data: ByteArray = ByteArray(0), checksum: Long = 0L): ByteArray {
        val out = ByteArrayOutputStream(8 + data.size)
        out.write(0x00) // direction = request
        out.write(opcode and 0xFF)
        putU16LE(out, data.size)
        putU32LE(out, checksum)
        out.write(data)
        return out.toByteArray()
    }

    fun parseResponsePacket(raw: ByteArray, inStubMode: Boolean): EspResponse {
        val statusLen = if (inStubMode) 2 else 4
        if (raw.size < 8 + statusLen) {
            throw EspProtocolException("响应包长度过短 (${raw.size} 字节)")
        }
        val direction = raw[0].toInt() and 0xFF
        if (direction != 0x01) {
            throw EspProtocolException("非法的响应方向字节: 0x%02X".format(direction))
        }
        val opcode = raw[1].toInt() and 0xFF
        val size = readU16LE(raw, 2)
        val value = readU32LE(raw, 4)
        if (raw.size < 8 + size) {
            throw EspProtocolException("响应包声明载荷 $size 字节，但实际仅有 ${raw.size - 8} 字节")
        }
        if (size < statusLen) {
            throw EspProtocolException("响应包载荷不足以容纳状态尾 ($size < $statusLen)")
        }
        val dataLen = size - statusLen
        val data = raw.copyOfRange(8, 8 + dataLen)
        val status = raw[8 + dataLen].toInt() and 0xFF
        val error = raw[8 + dataLen + 1].toInt() and 0xFF
        return EspResponse(
            opcode = opcode,
            value = value,
            data = data,
            status = status,
            error = error,
        )
    }
}

/**
 * 乐鑫 Bootloader / Stub 底层 SLIP 指令客户端。
 */
class EspCommandClient(
    var transport: SerialTransport,
) {
    var inStubMode: Boolean = false
    var currentBaudRate: Int = 115200

    private var reader = SlipPacketReader(transport)

    fun switchTransport(newTransport: SerialTransport) {
        transport = newTransport
        reader = SlipPacketReader(newTransport)
    }

    fun resetReader() {
        reader.reset()
    }

    suspend fun readRawSlipPacket(timeoutMs: Int): ByteArray = reader.readPacket(timeoutMs)

    suspend fun command(
        opcode: Int,
        data: ByteArray = ByteArray(0),
        checksum: Long = 0L,
        timeoutMs: Int = DEFAULT_TIMEOUT_MS,
    ): EspResponse {
        val packet = EspBinaryUtils.buildRequestPacket(opcode, data, checksum)
        transport.write(SlipCodec.encode(packet), timeoutMs)

        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val remaining = (deadline - System.currentTimeMillis()).toInt()
            if (remaining <= 0) {
                throw ProtocolTimeoutException("等待指令 0x%02X 响应超时".format(opcode))
            }
            val raw = try {
                reader.readPacket(remaining)
            } catch (t: ProtocolTimeoutException) {
                throw ProtocolTimeoutException("等待指令 0x%02X 响应超时 (${timeoutMs}ms)".format(opcode), t)
            }
            if (raw.size < 8 || (raw[0].toInt() and 0xFF) != 0x01) {
                continue
            }
            val respOpcode = raw[1].toInt() and 0xFF
            if (respOpcode != opcode) {
                continue
            }
            val response = EspBinaryUtils.parseResponsePacket(raw, inStubMode)
            if (response.status != 0) {
                throw EspProtocolException(
                    "指令 0x%02X 执行失败: ${EspErrorCodes.describe(response.error)}".format(opcode),
                    errorCode = response.error,
                )
            }
            return response
        }
    }

    /**
     * 发送 36 字节 SYNC 序列握手，并排空 ROM 返回的多余 SYNC 回包。
     */
    suspend fun sync(attempts: Int = 10) {
        val syncData = ByteArray(36) { idx ->
            when (idx) {
                0 -> 0x07.toByte()
                1 -> 0x07.toByte()
                2 -> 0x12.toByte()
                3 -> 0x20.toByte()
                else -> 0x55.toByte()
            }
        }
        var lastError: Throwable? = null
        repeat(attempts) {
            try {
                transport.purgeBuffers(purgeRx = true, purgeTx = false)
                reader.reset()
                command(EspOpcode.SYNC, syncData, timeoutMs = 350)
                // ROM 每次 SYNC 会连续回 8 个包，短暂排空剩余回包避免污染后续指令
                repeat(7) {
                    runCatching { reader.readPacket(timeoutMs = 30) }
                }
                transport.purgeBuffers(purgeRx = true, purgeTx = false)
                reader.reset()
                return
            } catch (t: Throwable) {
                lastError = t
                delay(50L)
            }
        }
        throw EspProtocolException("SYNC 握手失败，请确认目标已进入下载模式", cause = lastError)
    }

    suspend fun readReg(address: Long): Long {
        val resp = command(EspOpcode.READ_REG, EspBinaryUtils.u32LEBytes(address))
        return resp.value
    }

    suspend fun getSecurityInfo(): SecurityInfo? {
        return try {
            val resp = command(EspOpcode.GET_SECURITY_INFO, timeoutMs = 1000)
            SecurityInfo.parse(resp.data)
        } catch (_: EspProtocolException) {
            null
        }
    }

    suspend fun changeBaudrate(newBaud: Int) {
        val oldBaud = if (inStubMode) currentBaudRate else 0
        val out = ByteArrayOutputStream(8).apply {
            EspBinaryUtils.putU32LE(this, newBaud.toLong())
            EspBinaryUtils.putU32LE(this, oldBaud.toLong())
        }
        command(EspOpcode.CHANGE_BAUDRATE, out.toByteArray(), timeoutMs = 1500)
        transport.setBaudRate(newBaud)
        currentBaudRate = newBaud
        delay(50L)
        transport.purgeBuffers(purgeRx = true, purgeTx = false)
        reader.reset()
    }

    suspend fun spiAttach() {
        val payload = ByteArray(if (inStubMode) 4 else 8)
        command(EspOpcode.SPI_ATTACH, payload, timeoutMs = 2000)
    }

    suspend fun spiSetParams(totalSizeBytes: Long) {
        val out = ByteArrayOutputStream(24).apply {
            EspBinaryUtils.putU32LE(this, 0L) // id
            EspBinaryUtils.putU32LE(this, totalSizeBytes)
            EspBinaryUtils.putU32LE(this, 64L * 1024L) // block_size = 64KB
            EspBinaryUtils.putU32LE(this, 4L * 1024L) // sector_size = 4KB
            EspBinaryUtils.putU32LE(this, 256L) // page_size = 256B
            EspBinaryUtils.putU32LE(this, 0xFFFFL) // status_mask
        }
        command(EspOpcode.SPI_SET_PARAMS, out.toByteArray(), timeoutMs = 2000)
    }

    suspend fun memBegin(size: Long, blocks: Long, blockSize: Long, offset: Long) {
        val out = ByteArrayOutputStream(16).apply {
            EspBinaryUtils.putU32LE(this, size)
            EspBinaryUtils.putU32LE(this, blocks)
            EspBinaryUtils.putU32LE(this, blockSize)
            EspBinaryUtils.putU32LE(this, offset)
        }
        command(EspOpcode.MEM_BEGIN, out.toByteArray(), timeoutMs = 3000)
    }

    suspend fun memData(block: ByteArray, seq: Long) {
        val out = ByteArrayOutputStream(16 + block.size).apply {
            EspBinaryUtils.putU32LE(this, block.size.toLong())
            EspBinaryUtils.putU32LE(this, seq)
            EspBinaryUtils.putU32LE(this, 0L)
            EspBinaryUtils.putU32LE(this, 0L)
            write(block)
        }
        command(EspOpcode.MEM_DATA, out.toByteArray(), checksum = EspBinaryUtils.espChecksum(block), timeoutMs = 3000)
    }

    suspend fun memEnd(executeFlag: Long, entryPoint: Long) {
        val out = ByteArrayOutputStream(8).apply {
            EspBinaryUtils.putU32LE(this, executeFlag)
            EspBinaryUtils.putU32LE(this, entryPoint)
        }
        command(EspOpcode.MEM_END, out.toByteArray(), timeoutMs = 2000)
    }

    suspend fun flashDeflBegin(uncompressedSize: Long, numBlocks: Long, blockSize: Long, offset: Long) {
        val out = ByteArrayOutputStream(16).apply {
            EspBinaryUtils.putU32LE(this, uncompressedSize)
            EspBinaryUtils.putU32LE(this, numBlocks)
            EspBinaryUtils.putU32LE(this, blockSize)
            EspBinaryUtils.putU32LE(this, offset)
        }
        command(EspOpcode.FLASH_DEFL_BEGIN, out.toByteArray(), timeoutMs = 30_000)
    }

    suspend fun flashDeflData(compressedBlock: ByteArray, seq: Long) {
        val out = ByteArrayOutputStream(16 + compressedBlock.size).apply {
            EspBinaryUtils.putU32LE(this, compressedBlock.size.toLong())
            EspBinaryUtils.putU32LE(this, seq)
            EspBinaryUtils.putU32LE(this, 0L)
            EspBinaryUtils.putU32LE(this, 0L)
            write(compressedBlock)
        }
        command(
            EspOpcode.FLASH_DEFL_DATA,
            out.toByteArray(),
            checksum = EspBinaryUtils.espChecksum(compressedBlock),
            timeoutMs = 10_000,
        )
    }

    suspend fun flashDeflEnd(reboot: Boolean = false) {
        val out = EspBinaryUtils.u32LEBytes(if (reboot) 0L else 1L)
        command(EspOpcode.FLASH_DEFL_END, out, timeoutMs = 5000)
    }

    suspend fun flashBegin(eraseSize: Long, numBlocks: Long, blockSize: Long, offset: Long, chip: EspChipSpec) {
        val out = ByteArrayOutputStream(20).apply {
            EspBinaryUtils.putU32LE(this, eraseSize)
            EspBinaryUtils.putU32LE(this, numBlocks)
            EspBinaryUtils.putU32LE(this, blockSize)
            EspBinaryUtils.putU32LE(this, offset)
            if (!inStubMode && chip != EspChipSpec.ESP32) {
                EspBinaryUtils.putU32LE(this, 0L) // ROM 模式下 S2/S3/C3/C6/H2 需附加 encrypted=0
            }
        }
        command(EspOpcode.FLASH_BEGIN, out.toByteArray(), timeoutMs = 30_000)
    }

    suspend fun flashData(paddedBlock: ByteArray, seq: Long) {
        val out = ByteArrayOutputStream(16 + paddedBlock.size).apply {
            EspBinaryUtils.putU32LE(this, paddedBlock.size.toLong())
            EspBinaryUtils.putU32LE(this, seq)
            EspBinaryUtils.putU32LE(this, 0L)
            EspBinaryUtils.putU32LE(this, 0L)
            write(paddedBlock)
        }
        command(
            EspOpcode.FLASH_DATA,
            out.toByteArray(),
            checksum = EspBinaryUtils.espChecksum(paddedBlock),
            timeoutMs = 10_000,
        )
    }

    suspend fun flashEnd(reboot: Boolean = false) {
        val out = EspBinaryUtils.u32LEBytes(if (reboot) 0L else 1L)
        command(EspOpcode.FLASH_END, out, timeoutMs = 5000)
    }

    /**
     * 查询设备端 Flash 区域 MD5（兼容 Stub 16 字节原始值和 ROM 32 字节 ASCII HEX）。
     */
    suspend fun spiFlashMd5(address: Long, size: Long): String {
        val out = ByteArrayOutputStream(16).apply {
            EspBinaryUtils.putU32LE(this, address)
            EspBinaryUtils.putU32LE(this, size)
            EspBinaryUtils.putU32LE(this, 0L)
            EspBinaryUtils.putU32LE(this, 0L)
        }
        val resp = command(EspOpcode.SPI_FLASH_MD5, out.toByteArray(), timeoutMs = 30_000)
        return when {
            resp.data.size == 16 -> EspBinaryUtils.bytesToHexLower(resp.data)
            resp.data.size >= 32 -> String(resp.data, 0, 32, Charsets.US_ASCII).lowercase()
            else -> throw EspProtocolException("非法的 MD5 响应长度: ${resp.data.size}")
        }
    }

    suspend fun eraseFlash() {
        if (!inStubMode) {
            throw EspProtocolException("全片擦除需要运行 Stub Flasher")
        }
        command(EspOpcode.ERASE_FLASH, timeoutMs = 60_000)
    }

    suspend fun eraseRegion(address: Long, size: Long) {
        if (!inStubMode) {
            throw EspProtocolException("按区擦除需要运行 Stub Flasher")
        }
        val out = ByteArrayOutputStream(8).apply {
            EspBinaryUtils.putU32LE(this, address)
            EspBinaryUtils.putU32LE(this, size)
        }
        command(EspOpcode.ERASE_REGION, out.toByteArray(), timeoutMs = 30_000)
    }

    /**
     * 从 Stub 流式读取指定范围 Flash 数据并核对末尾 16 字节 MD5。
     */
    suspend fun readFlash(
        address: Long,
        size: Long,
        blockSize: Int = 1024,
        maxInFlight: Int = 64,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): ByteArray {
        if (!inStubMode) {
            throw EspProtocolException("读取 Flash 内容需要运行 Stub Flasher")
        }
        val out = ByteArrayOutputStream(16).apply {
            EspBinaryUtils.putU32LE(this, address)
            EspBinaryUtils.putU32LE(this, size)
            EspBinaryUtils.putU32LE(this, blockSize.toLong())
            EspBinaryUtils.putU32LE(this, maxInFlight.toLong())
        }
        command(EspOpcode.READ_FLASH, out.toByteArray(), timeoutMs = 5000)

        val targetSize = size.toInt()
        val result = ByteArrayOutputStream(targetSize)
        val chunkSizes = mutableListOf<Int>()
        var chunkIdx = 0
        while (result.size() < targetSize) {
            val chunk = try {
                reader.readPacket(timeoutMs = 5000)
            } catch (t: ProtocolTimeoutException) {
                throw ProtocolTimeoutException(
                    "READ_FLASH 第 ${chunkIdx} 块超时（已收 ${result.size()}/${targetSize} B，已收块=$chunkSizes）",
                    t,
                )
            }
            chunkSizes += chunk.size
            if (chunk.isEmpty()) {
                throw FlashVerificationException(
                    "READ_FLASH 第 ${chunkIdx} 块为空包（已收 ${result.size()}/${targetSize} B，已收块=$chunkSizes）",
                )
            }
            chunkIdx++
            result.write(chunk)
            val receivedTotal = result.size().toLong()
            // 回发累计已收字节数的小端 u32 ACK
            transport.write(SlipCodec.encode(EspBinaryUtils.u32LEBytes(receivedTotal)), timeoutMs = 2000)
            onProgress(result.size().coerceAtMost(targetSize), targetSize)
        }
        val actualData = result.toByteArray().let {
            if (it.size == targetSize) it else it.copyOf(targetSize)
        }
        val remoteDigest = try {
            reader.readPacket(timeoutMs = 5000)
        } catch (t: ProtocolTimeoutException) {
            throw ProtocolTimeoutException(
                "READ_FLASH 末尾 MD5 帧超时（已收完 ${targetSize} B，已收块=$chunkSizes）",
                t,
            )
        }
        if (remoteDigest.size != 16) {
            throw FlashVerificationException("READ_FLASH 校验帧长度异常: ${remoteDigest.size}")
        }
        val localDigest = MessageDigest.getInstance("MD5").digest(actualData)
        if (!localDigest.contentEquals(remoteDigest)) {
            throw FlashVerificationException("READ_FLASH MD5 校验失败")
        }
        return actualData
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 3000
    }
}
