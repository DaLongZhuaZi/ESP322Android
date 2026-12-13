package com.esp32android.toolkit.core.protocol.engine

import com.esp32android.toolkit.core.protocol.chip.EspChipSpec
import com.esp32android.toolkit.core.protocol.chip.PartitionEntry
import com.esp32android.toolkit.core.protocol.chip.PartitionTableParser
import com.esp32android.toolkit.core.protocol.chip.SecurityInfo
import com.esp32android.toolkit.core.protocol.command.EspBinaryUtils
import com.esp32android.toolkit.core.protocol.command.EspCommandClient
import com.esp32android.toolkit.core.protocol.command.EspProtocolException
import com.esp32android.toolkit.core.protocol.command.FlashVerificationException
import com.esp32android.toolkit.core.protocol.command.ProtocolTimeoutException
import com.esp32android.toolkit.core.protocol.image.ImageHeaderPatcher
import com.esp32android.toolkit.core.protocol.stub.StubAssetProvider
import com.esp32android.toolkit.core.protocol.stub.StubLoader
import com.esp32android.toolkit.core.protocol.stub.StubParser
import com.esp32android.toolkit.core.protocol.transport.SerialTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.Deflater

data class FlashRegion(
    val offset: Long,
    val data: ByteArray,
    val label: String = "",
)

data class DeviceProbeResult(
    val chip: EspChipSpec,
    val securityInfo: SecurityInfo?,
    val inStubMode: Boolean,
)

/**
 * 纯 Kotlin ESP32 全系列固件烧录与维护引擎。
 */
class EspFlasherEngine(
    initialTransport: SerialTransport,
    private val stubProvider: StubAssetProvider,
    private val isNativeUsb: Boolean = false,
    private val onResetToBootloader: suspend (BeforeResetMode) -> Unit = {},
    private val onWaitReenumeration: suspend () -> SerialTransport = { initialTransport },
    private val onHardReset: suspend (EspChipSpec) -> Unit = {},
) {
    private val client = EspCommandClient(initialTransport)

    private val _progress = MutableStateFlow(FlashProgress())
    val progress: StateFlow<FlashProgress> = _progress.asStateFlow()

    suspend fun probeDevice(options: FlashOptions = FlashOptions()): DeviceProbeResult {
        return runGuarded {
            val (chip, secInfo) = connectSyncAndDetect(options.beforeReset)
            emitProgress(FlasherPhase.SUCCESS, 100f, message = "芯片探测完成 (${chip.chipName})")
            DeviceProbeResult(chip = chip, securityInfo = secInfo, inStubMode = client.inStubMode)
        }
    }

    suspend fun flashRegions(
        regions: List<FlashRegion>,
        options: FlashOptions = FlashOptions(),
    ): DeviceProbeResult {
        require(regions.isNotEmpty()) { "至少需要指定一个待烧录的固件分区" }

        return runGuarded {
            val (chip, secInfo) = connectSyncAndDetect(options.beforeReset)
            val allowStub = options.useStub && secInfo?.secureDownloadEnabled != true
            if (allowStub) {
                uploadStubForChip(chip)
            }

            if (!isNativeUsb && options.baudRate != 115200 && options.baudRate > 0) {
                emitProgress(FlasherPhase.CHANGING_BAUDRATE, 0f, message = "正在切换高速波特率 ${options.baudRate}bps")
                client.changeBaudrate(options.baudRate)
            }

            emitProgress(FlasherPhase.ATTACHING_FLASH, 0f, message = "正在初始化 SPI Flash")
            if (!client.inStubMode) {
                client.spiAttach()
            }
            val spiFlashSizeBytes = ImageHeaderPatcher.flashSizeToBytes(options.flashSize) ?: run {
                if (options.flashSize.equals("detect", ignoreCase = true)) {
                    val maxEnd = regions.maxOfOrNull { it.offset + it.data.size.toLong() } ?: 0L
                    if (maxEnd > 4L * 1024L * 1024L) {
                        // ROM Bootloader 默认 SPI 上限为 4MB，detect 模式下写入超 4MB 偏移时按容量台阶自动扩容
                        longArrayOf(
                            8L * 1024L * 1024L,
                            16L * 1024L * 1024L,
                            32L * 1024L * 1024L,
                            64L * 1024L * 1024L
                        ).firstOrNull { it >= maxEnd } ?: (64L * 1024L * 1024L)
                    } else {
                        null
                    }
                } else {
                    null
                }
            }
            spiFlashSizeBytes?.let { sizeBytes ->
                client.spiSetParams(sizeBytes)
            }

            if (options.eraseAll) {
                emitProgress(FlasherPhase.ERASING, 0f, message = "正在擦除整片 Flash")
                client.eraseFlash()
            }

            val preparedRegions = regions.map { region ->
                region.copy(
                    data = ImageHeaderPatcher.patchIfNeeded(
                        chip = chip,
                        offset = region.offset,
                        imageBytes = region.data,
                        options = options,
                    ),
                )
            }

            val totalBytesAll = preparedRegions.sumOf { it.data.size.toLong() }.coerceAtLeast(1L)
            var writtenTotal = 0L
            val flashStartMs = System.currentTimeMillis()
            val useDeflate = options.compress && client.inStubMode

            preparedRegions.forEachIndexed { idx, region ->
                currentCoroutineContext().ensureActive()
                val regionLabel = region.label.ifBlank { "0x%X".format(region.offset) }
                if (useDeflate) {
                    writeCompressedRegion(
                        region = region,
                        regionIndex = idx,
                        totalRegions = preparedRegions.size,
                        onChunkWritten = { delta ->
                            writtenTotal += delta
                            val pct = (writtenTotal * 100f / totalBytesAll).coerceIn(0f, 100f)
                            val elapsedSec = ((System.currentTimeMillis() - flashStartMs) / 1000f).coerceAtLeast(0.05f)
                            val kbps = (writtenTotal / 1024f) / elapsedSec
                            val remainingBytes = (totalBytesAll - writtenTotal).coerceAtLeast(0L)
                            val eta = if (kbps > 0.1f) ((remainingBytes / 1024f) / kbps).toInt() else null
                            emitProgress(
                                phase = FlasherPhase.FLASHING,
                                progressPercent = pct,
                                currentRegionIndex = idx + 1,
                                totalRegions = preparedRegions.size,
                                speedKBps = kbps,
                                etaSeconds = eta,
                                message = "正在压缩写入 $regionLabel (${idx + 1}/${preparedRegions.size})",
                            )
                        },
                    )
                } else {
                    writeRawRegion(
                        chip = chip,
                        region = region,
                        regionIndex = idx,
                        totalRegions = preparedRegions.size,
                        onChunkWritten = { delta ->
                            writtenTotal += delta
                            val pct = (writtenTotal * 100f / totalBytesAll).coerceIn(0f, 100f)
                            val elapsedSec = ((System.currentTimeMillis() - flashStartMs) / 1000f).coerceAtLeast(0.05f)
                            val kbps = (writtenTotal / 1024f) / elapsedSec
                            emitProgress(
                                phase = FlasherPhase.FLASHING,
                                progressPercent = pct,
                                currentRegionIndex = idx + 1,
                                totalRegions = preparedRegions.size,
                                speedKBps = kbps,
                                message = "正在写入 $regionLabel (${idx + 1}/${preparedRegions.size})",
                            )
                        },
                    )
                }

                if (options.verifyMd5) {
                    emitProgress(
                        phase = FlasherPhase.VERIFYING_MD5,
                        progressPercent = 100f,
                        currentRegionIndex = idx + 1,
                        totalRegions = preparedRegions.size,
                        message = "正在校验 $regionLabel MD5 完整性",
                    )
                    val expectedMd5 = md5Hex(region.data)
                    val actualMd5 = client.spiFlashMd5(region.offset, region.data.size.toLong())
                    if (!expectedMd5.equals(actualMd5, ignoreCase = true)) {
                        throw FlashVerificationException(
                            "分区 $regionLabel MD5 校验失败（期望 $expectedMd5，实际 $actualMd5）",
                        )
                    }
                }
            }

            // 结束当前刷写会话
            if (useDeflate) {
                client.flashDeflEnd(reboot = false)
            } else {
                client.flashEnd(reboot = false)
            }

            if (options.afterReset == AfterResetMode.HARD_RESET) {
                emitProgress(FlasherPhase.HARD_RESET, 100f, message = "正在硬复位重启目标芯片")
                onHardReset(chip)
            }

            emitProgress(
                phase = FlasherPhase.SUCCESS,
                progressPercent = 100f,
                currentRegionIndex = preparedRegions.size,
                totalRegions = preparedRegions.size,
                message = "固件刷写与校验成功 (${chip.chipName})",
            )
            DeviceProbeResult(chip = chip, securityInfo = secInfo, inStubMode = client.inStubMode)
        }
    }

    suspend fun readPartitionTable(options: FlashOptions = FlashOptions()): List<PartitionEntry> {
        return runGuarded {
            val raw = readFlashWithRetry(options) { chip ->
                client.readFlash(
                    address = PartitionTableParser.DEFAULT_TABLE_OFFSET,
                    size = PartitionTableParser.DEFAULT_TABLE_SIZE,
                )
            }
            emitProgress(FlasherPhase.SUCCESS, 100f, message = "分区表读取完成")
            PartitionTableParser.parse(raw)
        }
    }

    suspend fun eraseRegion(offset: Long, size: Long, options: FlashOptions = FlashOptions()) {
        runGuarded {
            val (chip, secInfo) = connectSyncAndDetect(options.beforeReset)
            if (secInfo?.secureDownloadEnabled == true) {
                throw EspProtocolException("芯片处于 Secure Download Mode，无法运行 Stub 擦除分区")
            }
            uploadStubForChip(chip)
            emitProgress(FlasherPhase.ERASING, 0f, message = "正在擦除区间 0x%X (size=0x%X)".format(offset, size))
            client.eraseRegion(offset, size)
            if (options.afterReset == AfterResetMode.HARD_RESET) {
                emitProgress(FlasherPhase.HARD_RESET, 100f, message = "正在复位芯片")
                onHardReset(chip)
            }
            emitProgress(FlasherPhase.SUCCESS, 100f, message = "指定区间擦除完成")
        }
    }

    suspend fun dumpFlash(
        offset: Long,
        size: Long,
        options: FlashOptions = FlashOptions(),
        onReadProgress: (Int, Int) -> Unit = { _, _ -> },
    ): ByteArray {
        return runGuarded {
            val bytes = readFlashWithRetry(options) {
                client.readFlash(address = offset, size = size) { read, total ->
                    val pct = if (total > 0) (read * 100f / total) else 0f
                    emitProgress(FlasherPhase.FLASHING, pct, message = "正在转储 Flash ($read/$total B)")
                    onReadProgress(read, total)
                }
            }
            emitProgress(FlasherPhase.SUCCESS, 100f, message = "Flash 转储完成 (${bytes.size} 字节)")
            bytes
        }
    }

    private suspend fun <T> readFlashWithRetry(
        options: FlashOptions,
        action: suspend (EspChipSpec) -> T,
    ): T {
        var lastError: Throwable? = null
        repeat(2) { attempt ->
            try {
                val (chip, secInfo) = connectSyncAndDetect(options.beforeReset)
                if (secInfo?.secureDownloadEnabled == true) {
                    throw EspProtocolException("芯片处于 Secure Download Mode，无法运行 Stub 读取 Flash")
                }
                uploadStubForChip(chip)
                if (!isNativeUsb && options.baudRate != 115200 && options.baudRate > 0) {
                    client.changeBaudrate(options.baudRate)
                }
                return action(chip)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (attempt == 0 && (t is FlashVerificationException || t is ProtocolTimeoutException)) {
                    lastError = t
                } else {
                    throw t
                }
            }
        }
        throw lastError ?: EspProtocolException("读取 Flash 重试失败")
    }

    private suspend fun connectSyncAndDetect(beforeReset: BeforeResetMode): Pair<EspChipSpec, SecurityInfo?> {
        client.inStubMode = false
        client.currentBaudRate = 115200
        emitProgress(FlasherPhase.CONNECTING, 0f, message = "正在连接 Bootloader")

        if (beforeReset != BeforeResetMode.NO_RESET) {
            emitProgress(FlasherPhase.RESETTING_TO_BOOTLOADER, 0f, message = "正在触发自动进入下载模式")
            onResetToBootloader(beforeReset)
            emitProgress(FlasherPhase.WAITING_REENUMERATION, 0f, message = "检查 USB 总线枚举状态")
            val nextTransport = onWaitReenumeration()
            if (nextTransport !== client.transport) {
                client.switchTransport(nextTransport)
            }
        }

        emitProgress(FlasherPhase.SYNCING, 0f, message = "正在与 ROM Bootloader 进行 SYNC 同步")
        client.sync()

        emitProgress(FlasherPhase.DETECTING_CHIP, 0f, message = "正在识别目标 ESP32 芯片型号")
        val secInfo = client.getSecurityInfo()
        val bySecId = secInfo?.chipId?.let { EspChipSpec.fromSecurityChipId(it) }
        val chip = bySecId ?: run {
            val magic = client.readReg(EspChipSpec.CHIP_DETECT_MAGIC_REG_ADDR)
            EspChipSpec.fromMagicValue(magic)
                ?: throw EspProtocolException("未识别的芯片签名: magic=0x%08X, chipId=${secInfo?.chipId}".format(magic))
        }
        return chip to secInfo
    }

    private suspend fun uploadStubForChip(chip: EspChipSpec) {
        emitProgress(FlasherPhase.UPLOADING_STUB, 0f, message = "正在加载 ${chip.chipName} Stub 程序")
        val json = stubProvider.loadStubJson(chip)
            ?: throw EspProtocolException("缺少 ${chip.chipName} 的 Stub 资产文件: ${chip.stubAssetFile}")
        val payload = StubParser.parse(json)
        StubLoader.uploadAndStart(client, payload)
    }

    private suspend fun writeCompressedRegion(
        region: FlashRegion,
        regionIndex: Int,
        totalRegions: Int,
        onChunkWritten: (Long) -> Unit,
    ) {
        val compressed = zlibCompress(region.data)
        val blockSize = STUB_FLASH_WRITE_SIZE
        val numBlocks = ((compressed.size + blockSize - 1) / blockSize).coerceAtLeast(1)

        emitProgress(
            phase = FlasherPhase.FLASHING,
            progressPercent = 0f,
            currentRegionIndex = regionIndex + 1,
            totalRegions = totalRegions,
            message = "开始擦除并压缩传输 0x%X".format(region.offset),
        )
        client.flashDeflBegin(
            uncompressedSize = region.data.size.toLong(),
            numBlocks = numBlocks.toLong(),
            blockSize = blockSize.toLong(),
            offset = region.offset,
        )

        var seq = 0L
        var pos = 0
        while (pos < compressed.size) {
            currentCoroutineContext().ensureActive()
            val end = minOf(pos + blockSize, compressed.size)
            val slice = compressed.copyOfRange(pos, end)
            client.flashDeflData(slice, seq)
            seq++
            // 按压缩块比例折算回原始字节数，确保总进度条平滑准确
            val proportionalRaw = (slice.size.toLong() * region.data.size) / compressed.size.coerceAtLeast(1)
            onChunkWritten(proportionalRaw.coerceAtLeast(1L))
            pos = end
        }
    }

    private suspend fun writeRawRegion(
        chip: EspChipSpec,
        region: FlashRegion,
        regionIndex: Int,
        totalRegions: Int,
        onChunkWritten: (Long) -> Unit,
    ) {
        val blockSize = if (client.inStubMode) STUB_FLASH_WRITE_SIZE else ROM_FLASH_WRITE_SIZE
        val numBlocks = ((region.data.size + blockSize - 1) / blockSize).coerceAtLeast(1)
        emitProgress(
            phase = FlasherPhase.FLASHING,
            progressPercent = 0f,
            currentRegionIndex = regionIndex + 1,
            totalRegions = totalRegions,
            message = "开始写入 0x%X (非压缩模式)".format(region.offset),
        )
        client.flashBegin(
            eraseSize = region.data.size.toLong(),
            numBlocks = numBlocks.toLong(),
            blockSize = blockSize.toLong(),
            offset = region.offset,
            chip = chip,
        )

        var seq = 0L
        var pos = 0
        while (pos < region.data.size) {
            currentCoroutineContext().ensureActive()
            val end = minOf(pos + blockSize, region.data.size)
            val rawSlice = region.data.copyOfRange(pos, end)
            val padded = if (rawSlice.size == blockSize) {
                rawSlice
            } else {
                ByteArray(blockSize) { i -> if (i < rawSlice.size) rawSlice[i] else 0xFF.toByte() }
            }
            client.flashData(padded, seq)
            seq++
            onChunkWritten(rawSlice.size.toLong())
            pos = end
        }
    }

    private suspend inline fun <T> runGuarded(crossinline block: suspend () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (cancel: CancellationException) {
            emitProgress(FlasherPhase.CANCELLED, _progress.value.progressPercent, message = "操作已安全取消")
            throw cancel
        } catch (t: Throwable) {
            emitProgress(
                FlasherPhase.ERROR,
                _progress.value.progressPercent,
                message = t.message ?: "烧录协议执行失败",
            )
            throw t
        }
    }

    private fun emitProgress(
        phase: FlasherPhase,
        progressPercent: Float,
        currentRegionIndex: Int = _progress.value.currentRegionIndex,
        totalRegions: Int = _progress.value.totalRegions,
        speedKBps: Float = 0f,
        etaSeconds: Int? = null,
        message: String = "",
    ) {
        _progress.value = FlashProgress(
            phase = phase,
            progressPercent = progressPercent,
            currentRegionIndex = currentRegionIndex,
            totalRegions = totalRegions,
            speedKBps = speedKBps,
            etaSeconds = etaSeconds,
            message = message,
        )
    }

    companion object {
        private const val STUB_FLASH_WRITE_SIZE = 0x4000 // 16KB
        private const val ROM_FLASH_WRITE_SIZE = 0x400 // 1KB

        fun zlibCompress(input: ByteArray): ByteArray {
            val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
            deflater.setInput(input)
            deflater.finish()
            val out = ByteArrayOutputStream(input.size)
            val buf = ByteArray(4096)
            while (!deflater.finished()) {
                val count = deflater.deflate(buf)
                out.write(buf, 0, count)
            }
            deflater.end()
            return out.toByteArray()
        }

        fun md5Hex(bytes: ByteArray): String =
            EspBinaryUtils.bytesToHexLower(MessageDigest.getInstance("MD5").digest(bytes))
    }
}
