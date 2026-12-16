package com.esp32android.toolkit.ui.flasher

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.esp32android.toolkit.core.protocol.chip.EspChipSpec
import com.esp32android.toolkit.core.protocol.chip.PartitionEntry
import com.esp32android.toolkit.core.protocol.engine.BeforeResetMode
import com.esp32android.toolkit.core.protocol.engine.DeviceProbeResult
import com.esp32android.toolkit.core.protocol.engine.EspFlasherEngine
import com.esp32android.toolkit.core.protocol.engine.FlashOptions
import com.esp32android.toolkit.core.protocol.engine.FlashProgress
import com.esp32android.toolkit.core.protocol.engine.FlashRegion
import com.esp32android.toolkit.core.protocol.image.FlasherArgsParser
import com.esp32android.toolkit.core.protocol.stub.StubAssetProvider
import com.esp32android.toolkit.core.usb.ExclusiveFlashSession
import com.esp32android.toolkit.core.usb.ResetExecutor
import com.esp32android.toolkit.core.usb.ResetStrategy
import com.esp32android.toolkit.core.usb.ResetTimings
import com.esp32android.toolkit.core.usb.UsbSessionManager
import com.esp32android.toolkit.core.usb.UsbSessionMode
import com.esp32android.toolkit.data.SettingsRepository
import com.esp32android.toolkit.service.BridgeDaemonService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class FlashUiMode {
    SINGLE_MERGED,
    MULTI_PARTITION,
}

data class FlashFileItem(
    val id: String,
    val label: String,
    val offsetHex: String,
    val fileName: String? = null,
    val expectedHintPath: String? = null,
    val sizeBytes: Long = 0L,
    val md5Hex: String? = null,
    val data: ByteArray? = null,
)

data class FlasherUiState(
    val mode: FlashUiMode = FlashUiMode.SINGLE_MERGED,
    val singleItem: FlashFileItem = FlashFileItem(
        id = "single_merged",
        label = "Merged 固件",
        offsetHex = "0x0",
    ),
    val partitionItems: List<FlashFileItem> = listOf(
        FlashFileItem(id = "part_boot", label = "Bootloader", offsetHex = "0x0"),
        FlashFileItem(id = "part_table", label = "Partition Table", offsetHex = "0x8000"),
        FlashFileItem(id = "part_app", label = "App", offsetHex = "0x10000"),
    ),
    val options: FlashOptions = FlashOptions(),
    val autoJumpToTerminal: Boolean = true,
    val isBusy: Boolean = false,
    val progress: FlashProgress = FlashProgress(),
    val lastProbeResult: DeviceProbeResult? = null,
    val partitions: List<PartitionEntry> = emptyList(),
    val importedManifestHint: String? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)

/**
 * 固件刷写与设备维护核心控制器：
 * 协调 UsbSessionManager、EspFlasherEngine、SAF 文件读写及 BridgeDaemonService 保活。
 */
class FlasherController(
    context: Context,
    private val usbSessionManager: UsbSessionManager,
    private val settingsRepository: SettingsRepository,
    private val scope: CoroutineScope,
) {
    private val appContext = context.applicationContext

    private val stubProvider = StubAssetProvider { chip ->
        runCatching {
            appContext.assets.open(chip.stubAssetFile).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull()
    }

    private val _uiState = MutableStateFlow(FlasherUiState())
    val uiState: StateFlow<FlasherUiState> = _uiState.asStateFlow()

    private var activeJob: Job? = null
    private var lastAutoProbedDeviceId: Int? = null

    init {
        scope.launch {
            usbSessionManager.state.collect { conn ->
                if (conn.connectedDevice == null || conn.mode == UsbSessionMode.DISCONNECTED) {
                    lastAutoProbedDeviceId = null
                    _uiState.value = _uiState.value.copy(
                        lastProbeResult = null,
                        partitions = emptyList(),
                    )
                }
            }
        }
    }

    fun autoProbeIfNeeded() {
        val conn = usbSessionManager.state.value
        val dev = conn.connectedDevice ?: return
        if (conn.mode != UsbSessionMode.TERMINAL_ACTIVE) return
        if (_uiState.value.isBusy || _uiState.value.lastProbeResult != null) return
        if (lastAutoProbedDeviceId == dev.deviceId) return
        lastAutoProbedDeviceId = dev.deviceId
        probeChip()
    }

    fun switchMode(mode: FlashUiMode) {
        _uiState.value = _uiState.value.copy(mode = mode, errorMessage = null)
    }

    fun updateOptions(options: FlashOptions) {
        _uiState.value = _uiState.value.copy(options = options)
    }

    fun setAutoJumpToTerminal(enabled: Boolean) {
        _uiState.value = _uiState.value.copy(autoJumpToTerminal = enabled)
    }

    fun updatePartitionOffset(itemId: String, offsetHex: String) {
        val state = _uiState.value
        if (state.mode == FlashUiMode.SINGLE_MERGED && state.singleItem.id == itemId) {
            _uiState.value = state.copy(singleItem = state.singleItem.copy(offsetHex = offsetHex))
        } else {
            _uiState.value = state.copy(
                partitionItems = state.partitionItems.map {
                    if (it.id == itemId) it.copy(offsetHex = offsetHex) else it
                },
            )
        }
    }

    fun updatePartitionLabel(itemId: String, label: String) {
        val state = _uiState.value
        _uiState.value = state.copy(
            partitionItems = state.partitionItems.map {
                if (it.id == itemId) it.copy(label = label) else it
            },
        )
    }

    fun addPartitionRow() {
        val next = FlashFileItem(
            id = "part_${System.currentTimeMillis()}",
            label = "自定义分区",
            offsetHex = "0x10000",
        )
        _uiState.value = _uiState.value.copy(partitionItems = _uiState.value.partitionItems + next)
    }

    fun removePartitionRow(itemId: String) {
        val list = _uiState.value.partitionItems
        if (list.size <= 1) return
        _uiState.value = _uiState.value.copy(partitionItems = list.filterNot { it.id == itemId })
    }

    fun loadFileFromUri(itemId: String, uri: Uri) {
        scope.launch {
            runCatching {
                val (name, bytes) = readBytesFromUri(uri)
                val md5 = EspFlasherEngine.md5Hex(bytes)
                updateItem(itemId) {
                    it.copy(
                        fileName = name,
                        sizeBytes = bytes.size.toLong(),
                        md5Hex = md5,
                        data = bytes,
                    )
                }
                _uiState.value = _uiState.value.copy(errorMessage = null, statusMessage = "已加载 $name (${bytes.size} B)")
            }.onFailure { err ->
                _uiState.value = _uiState.value.copy(errorMessage = "读取文件失败: ${err.message}")
            }
        }
    }

    fun importFlasherArgsFromUri(uri: Uri) {
        scope.launch {
            runCatching {
                val (_, bytes) = readBytesFromUri(uri)
                val manifest = FlasherArgsParser.parse(String(bytes, Charsets.UTF_8))
                val items = manifest.files.mapIndexed { idx, entry ->
                    val guessLabel = when (entry.offset) {
                        0x0L, 0x1000L -> "Bootloader"
                        0x8000L -> "Partition Table"
                        0x10000L -> "App"
                        else -> "分区 ${idx + 1}"
                    }
                    FlashFileItem(
                        id = "idf_${entry.offset}_$idx",
                        label = guessLabel,
                        offsetHex = "0x%X".format(entry.offset),
                        expectedHintPath = entry.relativePath,
                    )
                }
                _uiState.value = _uiState.value.copy(
                    mode = FlashUiMode.MULTI_PARTITION,
                    partitionItems = if (items.isNotEmpty()) items else _uiState.value.partitionItems,
                    options = manifest.options.copy(baudRate = _uiState.value.options.baudRate),
                    importedManifestHint = "已导入 flasher_args.json（目标芯片: ${manifest.chipName ?: "自动"}），请按行对应选取 .bin 文件",
                    errorMessage = null,
                )
            }.onFailure { err ->
                _uiState.value = _uiState.value.copy(errorMessage = "解析 flasher_args.json 失败: ${err.message}")
            }
        }
    }

    fun probeChip() {
        launchExclusiveTask(withForegroundService = false) {
            usbSessionManager.withExclusiveFlashSession { session ->
                val (strategy, timings, forceNoStub) = loadGlobalPrefs()
                val engine = createEngine(session, strategy, timings)
                val progressJob = scope.launch {
                    engine.progress.collect { p ->
                        _uiState.value = _uiState.value.copy(progress = p)
                    }
                }
                try {
                    val result = engine.probeDevice(effectiveOptions(forceNoStub))
                    applyChipDefaultBootOffsetIfEmpty(result.chip)
                    _uiState.value = _uiState.value.copy(
                        lastProbeResult = result,
                        statusMessage = "已识别芯片: ${result.chip.chipName.uppercase()} (${result.chip.architecture})",
                        errorMessage = null,
                    )
                } finally {
                    progressJob.cancel()
                }
            }
        }
    }

    fun startFlashing(onSuccessJumpTerminal: () -> Unit) {
        val state = _uiState.value
        val sourceItems = if (state.mode == FlashUiMode.SINGLE_MERGED) {
            listOf(state.singleItem)
        } else {
            state.partitionItems
        }

        val regions = try {
            sourceItems.mapNotNull { item ->
                val bytes = item.data ?: return@mapNotNull null
                val offset = FlasherArgsParser.parseOffset(item.offsetHex)
                FlashRegion(offset = offset, data = bytes, label = item.label)
            }
        } catch (t: Throwable) {
            _uiState.value = _uiState.value.copy(errorMessage = "偏移地址格式错误: ${t.message}")
            return
        }

        if (regions.isEmpty()) {
            _uiState.value = _uiState.value.copy(errorMessage = "请至少选择一个待刷写的 .bin 固件文件")
            return
        }

        launchExclusiveTask(withForegroundService = true) {
            usbSessionManager.withExclusiveFlashSession { session ->
                val (strategy, timings, forceNoStub) = loadGlobalPrefs()
                val engine = createEngine(session, strategy, timings)
                val progressJob = scope.launch {
                    engine.progress.collect { p ->
                        _uiState.value = _uiState.value.copy(progress = p)
                        BridgeDaemonService.updateProgress(
                            context = appContext,
                            message = p.message,
                            percent = p.progressPercent.toInt(),
                        )
                    }
                }
                try {
                    val result = engine.flashRegions(regions, effectiveOptions(forceNoStub))
                    _uiState.value = _uiState.value.copy(
                        lastProbeResult = result,
                        statusMessage = "刷写成功 (${result.chip.chipName.uppercase()})",
                        errorMessage = null,
                    )
                    if (_uiState.value.autoJumpToTerminal) {
                        withContext(Dispatchers.Main) {
                            onSuccessJumpTerminal()
                        }
                    }
                } finally {
                    progressJob.cancel()
                }
            }
        }
    }

    fun readPartitionTable() {
        launchExclusiveTask(withForegroundService = false) {
            usbSessionManager.withExclusiveFlashSession { session ->
                val (strategy, timings, forceNoStub) = loadGlobalPrefs()
                val engine = createEngine(session, strategy, timings)
                val progressJob = scope.launch {
                    engine.progress.collect { p ->
                        _uiState.value = _uiState.value.copy(progress = p)
                    }
                }
                try {
                    val entries = engine.readPartitionTable(effectiveOptions(forceNoStub))
                    _uiState.value = _uiState.value.copy(
                        partitions = entries,
                        statusMessage = "已读取 ${entries.size} 个分区条目",
                        errorMessage = null,
                    )
                } finally {
                    progressJob.cancel()
                }
            }
        }
    }

    fun erasePartition(entry: PartitionEntry) {
        launchExclusiveTask(withForegroundService = true) {
            usbSessionManager.withExclusiveFlashSession { session ->
                val (strategy, timings, forceNoStub) = loadGlobalPrefs()
                val engine = createEngine(session, strategy, timings)
                val progressJob = scope.launch {
                    engine.progress.collect { p ->
                        _uiState.value = _uiState.value.copy(progress = p)
                    }
                }
                try {
                    engine.eraseRegion(entry.offset, entry.size, effectiveOptions(forceNoStub))
                    _uiState.value = _uiState.value.copy(
                        statusMessage = "已擦除分区 ${entry.label} (0x%X)".format(entry.offset),
                        errorMessage = null,
                    )
                } finally {
                    progressJob.cancel()
                }
            }
        }
    }

    fun dumpFlashToUri(offsetHex: String, sizeHex: String, outputUri: Uri) {
        val offset = runCatching { FlasherArgsParser.parseOffset(offsetHex) }.getOrElse {
            _uiState.value = _uiState.value.copy(errorMessage = "起始偏移格式无效: $offsetHex")
            return
        }
        val size = runCatching { FlasherArgsParser.parseOffset(sizeHex) }.getOrElse {
            _uiState.value = _uiState.value.copy(errorMessage = "长度格式无效: $sizeHex")
            return
        }
        if (size <= 0L || size > 16L * 1024L * 1024L) {
            _uiState.value = _uiState.value.copy(errorMessage = "单次转储长度需在 1B ~ 16MB 之间")
            return
        }

        launchExclusiveTask(withForegroundService = true) {
            usbSessionManager.withExclusiveFlashSession { session ->
                val (strategy, timings, forceNoStub) = loadGlobalPrefs()
                val engine = createEngine(session, strategy, timings)
                val progressJob = scope.launch {
                    engine.progress.collect { p ->
                        _uiState.value = _uiState.value.copy(progress = p)
                    }
                }
                try {
                    val bytes = engine.dumpFlash(offset, size, effectiveOptions(forceNoStub))
                    withContext(Dispatchers.IO) {
                        appContext.contentResolver.openOutputStream(outputUri)?.use { out ->
                            out.write(bytes)
                        } ?: error("无法打开目标写入文件")
                    }
                    _uiState.value = _uiState.value.copy(
                        statusMessage = "Flash 转储完成，已写入 ${bytes.size} 字节",
                        errorMessage = null,
                    )
                } finally {
                    progressJob.cancel()
                }
            }
        }
    }

    fun cancelActiveJob() {
        activeJob?.cancel()
        activeJob = null
    }

    private fun launchExclusiveTask(
        withForegroundService: Boolean,
        block: suspend () -> Unit,
    ) {
        if (_uiState.value.isBusy) return
        if (withForegroundService) {
            BridgeDaemonService.startForFlashing(appContext)
        }
        activeJob = scope.launch {
            _uiState.value = _uiState.value.copy(isBusy = true, errorMessage = null, statusMessage = null)
            try {
                block()
            } catch (_: CancellationException) {
                _uiState.value = _uiState.value.copy(statusMessage = "任务已取消")
            } catch (t: Throwable) {
                _uiState.value = _uiState.value.copy(errorMessage = t.message ?: "执行失败")
            } finally {
                _uiState.value = _uiState.value.copy(isBusy = false)
                if (withForegroundService) {
                    BridgeDaemonService.stopFlashing(appContext)
                }
                activeJob = null
            }
        }
    }

    private fun createEngine(
        session: ExclusiveFlashSession,
        strategy: ResetStrategy,
        timings: ResetTimings,
    ): EspFlasherEngine {
        return EspFlasherEngine(
            initialTransport = session.transport,
            stubProvider = stubProvider,
            isNativeUsb = session.device.isEspNativeUsb,
            onResetToBootloader = { before ->
                val effectiveStrategy = when (before) {
                    BeforeResetMode.NO_RESET -> ResetStrategy.MANUAL_BOOT
                    BeforeResetMode.USB_RESET -> ResetStrategy.NATIVE_USB_SERIAL_JTAG
                    BeforeResetMode.DEFAULT_RESET -> strategy
                }
                ResetExecutor.enterBootloader(
                    transport = session.transport,
                    strategy = effectiveStrategy,
                    isEspNativeUsb = session.device.isEspNativeUsb,
                    timings = timings,
                )
            },
            onWaitReenumeration = {
                session.reenumerateIfNeeded(timings.reenumerationTimeoutMs)
            },
            onHardReset = {
                ResetExecutor.hardReset(session.transport, session.device.isEspNativeUsb)
            },
        )
    }

    private suspend fun loadGlobalPrefs(): Triple<ResetStrategy, ResetTimings, Boolean> {
        val strategy = settingsRepository.resetStrategyFlow.first()
        val timings = settingsRepository.resetTimingsFlow.first()
        val forceNoStub = settingsRepository.forceNoStubFlow.first()
        return Triple(strategy, timings, forceNoStub)
    }

    private fun effectiveOptions(forceNoStub: Boolean): FlashOptions {
        val raw = _uiState.value.options
        return if (forceNoStub) raw.copy(useStub = false) else raw
    }

    private fun applyChipDefaultBootOffsetIfEmpty(chip: EspChipSpec) {
        val state = _uiState.value
        val updatedParts = state.partitionItems.map { item ->
            if (item.id == "part_boot" && item.data == null) {
                item.copy(offsetHex = "0x%X".format(chip.bootloaderOffset))
            } else {
                item
            }
        }
        _uiState.value = state.copy(partitionItems = updatedParts)
    }

    private fun updateItem(itemId: String, transform: (FlashFileItem) -> FlashFileItem) {
        val state = _uiState.value
        if (state.singleItem.id == itemId) {
            _uiState.value = state.copy(singleItem = transform(state.singleItem))
        } else {
            _uiState.value = state.copy(
                partitionItems = state.partitionItems.map {
                    if (it.id == itemId) transform(it) else it
                },
            )
        }
    }

    private suspend fun readBytesFromUri(uri: Uri): Pair<String, ByteArray> = withContext(Dispatchers.IO) {
        val resolver = appContext.contentResolver
        var displayName = "firmware.bin"
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    displayName = cursor.getString(idx) ?: displayName
                }
            }
        }
        val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
            ?: error("无法读取文件内容")
        displayName to bytes
    }
}
