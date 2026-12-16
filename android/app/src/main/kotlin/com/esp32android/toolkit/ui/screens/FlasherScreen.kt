package com.esp32android.toolkit.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.esp32android.toolkit.core.protocol.chip.PartitionEntry
import com.esp32android.toolkit.core.protocol.engine.AfterResetMode
import com.esp32android.toolkit.core.protocol.engine.BeforeResetMode
import com.esp32android.toolkit.core.protocol.engine.FlashFreq
import com.esp32android.toolkit.core.protocol.engine.FlashMode
import com.esp32android.toolkit.core.protocol.engine.FlasherPhase
import com.esp32android.toolkit.core.usb.UsbSessionMode
import com.esp32android.toolkit.di.AppContainer
import com.esp32android.toolkit.ui.components.CompactBadge
import com.esp32android.toolkit.ui.components.CompactNoticeBar
import com.esp32android.toolkit.ui.components.CompactSectionHeader
import com.esp32android.toolkit.ui.components.StatusDot
import com.esp32android.toolkit.ui.components.rememberAppSemanticColors
import com.esp32android.toolkit.ui.flasher.FlashFileItem
import com.esp32android.toolkit.ui.flasher.FlashUiMode
import com.esp32android.toolkit.ui.i18n.LocalAppStrings

private val FLASH_BAUDS = listOf(115200, 460800, 921600, 1500000)
private val FLASH_SIZES = listOf("detect", "keep", "2MB", "4MB", "8MB", "16MB")

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FlasherScreen(
    appContainer: AppContainer,
    onOpenConnect: () -> Unit,
    onOpenTerminal: () -> Unit,
) {
    val controller = appContainer.flasherController
    val uiState by controller.uiState.collectAsStateWithLifecycle()
    val connState by appContainer.usbSessionManager.state.collectAsStateWithLifecycle()
    val strings = LocalAppStrings.current
    val semanticColors = rememberAppSemanticColors()

    var activeTab by remember { mutableIntStateOf(0) }
    var pickingItemId by remember { mutableStateOf<String?>(null) }
    var showParamsSheet by remember { mutableStateOf(false) }
    var pendingErasePartition by remember { mutableStateOf<PartitionEntry?>(null) }

    var dumpOffsetHex by remember { mutableStateOf("0x9000") }
    var dumpSizeHex by remember { mutableStateOf("0x6000") }

    val binFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        val targetId = pickingItemId
        pickingItemId = null
        if (uri != null && targetId != null) {
            controller.loadFileFromUri(targetId, uri)
        }
    }

    val flasherArgsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            controller.importFlasherArgsFromUri(uri)
        }
    }

    val dumpSaveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        if (uri != null) {
            controller.dumpFlashToUri(dumpOffsetHex, dumpSizeHex, uri)
        }
    }

    val isUsbConnected = connState.connectedDevice != null && connState.mode != UsbSessionMode.DISCONNECTED

    LaunchedEffect(isUsbConnected, connState.connectedDevice?.deviceId, connState.mode) {
        if (isUsbConnected && connState.mode == UsbSessionMode.TERMINAL_ACTIVE) {
            controller.autoProbeIfNeeded()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. 标题与紧凑 2 选 1 视图切换
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = strings.flasherTitle,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            CompactSegmentedSwitch(
                leftLabel = "刷写",
                rightLabel = "维护",
                selectedIndex = activeTab,
                onSelect = { activeTab = it },
            )
        }

        // 2. 顶部芯片 Hero 状态卡
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = if (isUsbConnected) {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                } else {
                    MaterialTheme.colorScheme.surfaceContainer
                },
            ),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!isUsbConnected) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        StatusDot(color = semanticColors.neutral, size = 11.dp)
                        Text(
                            text = strings.flasherNeedConnect,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    FilledTonalButton(
                        onClick = onOpenConnect,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Text(strings.flasherGoConnect, maxLines = 1)
                    }
                } else {
                    val dev = connState.connectedDevice!!
                    val headline = uiState.lastProbeResult?.let {
                        "${it.chip.chipName.uppercase()} · ${it.chip.architecture}"
                    } ?: (dev.productName ?: dev.driverName)
                    val subline = uiState.lastProbeResult?.let {
                        "${dev.vendorIdHex}:${dev.productIdHex} · 已识别芯片"
                    } ?: "${dev.vendorIdHex}:${dev.productIdHex} · 点击右侧探测"

                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        StatusDot(color = semanticColors.ok, size = 11.dp)
                        Column {
                            Text(
                                text = headline,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = subline,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    OutlinedButton(
                        enabled = !uiState.isBusy,
                        onClick = { controller.probeChip() },
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Text("探测", maxLines = 1)
                    }
                }
            }
        }

        // 3. 按需通知与进度条
        uiState.errorMessage?.let { err ->
            CompactNoticeBar(text = err, isError = true)
        }
        uiState.statusMessage?.let { msg ->
            CompactNoticeBar(text = msg)
        }

        val p = uiState.progress
        if (uiState.isBusy || p.phase != FlasherPhase.IDLE) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CompactBadge(
                            text = p.phase.name,
                            containerColor = if (p.phase == FlasherPhase.ERROR) MaterialTheme.colorScheme.errorContainer else semanticColors.okBg,
                            contentColor = if (p.phase == FlasherPhase.ERROR) MaterialTheme.colorScheme.onErrorContainer else semanticColors.okFg,
                            dotColor = if (p.phase == FlasherPhase.ERROR) semanticColors.error else semanticColors.ok,
                        )
                        Text(
                            text = "${p.progressPercent.toInt()}%",
                            style = MaterialTheme.typography.labelLarge,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    LinearProgressIndicator(
                        progress = { (p.progressPercent / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val speedStr = if (p.speedKBps > 0.1f) {
                        val etaStr = p.etaSeconds?.let { " · ETA ${it}s" } ?: ""
                        "%.1f KB/s%s".format(p.speedKBps, etaStr)
                    } else {
                        ""
                    }
                    Text(
                        text = listOf(p.message, speedStr).filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (activeTab == 0) {
            // 4A. 刷写子视图
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = uiState.mode == FlashUiMode.SINGLE_MERGED,
                        onClick = { controller.switchMode(FlashUiMode.SINGLE_MERGED) },
                        label = { Text("单文件") },
                    )
                    FilterChip(
                        selected = uiState.mode == FlashUiMode.MULTI_PARTITION,
                        onClick = { controller.switchMode(FlashUiMode.MULTI_PARTITION) },
                        label = { Text("多分区") },
                    )
                }
                OutlinedButton(
                    enabled = !uiState.isBusy,
                    onClick = { flasherArgsLauncher.launch(arrayOf("application/json", "*/*")) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text("导入 IDF", maxLines = 1)
                }
            }

            uiState.importedManifestHint?.let { hint ->
                Text(
                    text = hint,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (uiState.mode == FlashUiMode.SINGLE_MERGED) {
                SingleMergedFlashCard(
                    item = uiState.singleItem,
                    isBusy = uiState.isBusy,
                    onOffsetChange = { controller.updatePartitionOffset(uiState.singleItem.id, it) },
                    onPickFile = {
                        pickingItemId = uiState.singleItem.id
                        binFileLauncher.launch(arrayOf("application/octet-stream", "*/*"))
                    },
                )
            } else {
                uiState.partitionItems.forEach { item ->
                    MultiPartitionItemCard(
                        item = item,
                        isBusy = uiState.isBusy,
                        onOffsetChange = { controller.updatePartitionOffset(item.id, it) },
                        onLabelChange = { controller.updatePartitionLabel(item.id, it) },
                        onPickFile = {
                            pickingItemId = item.id
                            binFileLauncher.launch(arrayOf("application/octet-stream", "*/*"))
                        },
                        onRemove = { controller.removePartitionRow(item.id) },
                    )
                }
                OutlinedButton(
                    enabled = !uiState.isBusy,
                    onClick = { controller.addPartitionRow() },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("+ 添加分区")
                }
            }

            // 单行参数摘要卡 -> 点击打开抽屉
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { showParamsSheet = true },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FlowRow(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        val opts = uiState.options
                        ParamSummaryPill("${opts.baudRate / 1000}k")
                        ParamSummaryPill(opts.flashMode.cliValue.uppercase())
                        ParamSummaryPill(opts.flashSize)
                        ParamSummaryPill(if (opts.useStub && opts.compress) "Stub" else "ROM")
                        if (opts.eraseAll) {
                            CompactBadge("Erase", semanticColors.warnBg, semanticColors.warnFg)
                        }
                        if (opts.verifyMd5) {
                            ParamSummaryPill("MD5")
                        }
                    }
                    TextButton(
                        onClick = { showParamsSheet = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Text("参数")
                    }
                }
            }

            if (uiState.isBusy) {
                Button(
                    onClick = { controller.cancelActiveJob() },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("安全取消")
                }
            } else {
                Button(
                    enabled = isUsbConnected,
                    onClick = { controller.startFlashing(onSuccessJumpTerminal = onOpenTerminal) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("开始刷写")
                }
            }
        } else {
            // 4B. 维护子视图
            CompactSectionHeader("芯片安全与熔丝")
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val probe = uiState.lastProbeResult
                    val sec = probe?.securityInfo
                    if (probe == null) {
                        Text(
                            text = "点击上方「探测」获取芯片安全熔丝状态",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else if (sec == null) {
                        Text(
                            text = "${probe.chip.chipName.uppercase()} 不支持安全熔丝查询",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SecurityPillCell(
                                title = "Secure Boot",
                                activeLabel = if (sec.secureBootEnabled) "已开启" else "未开启",
                                highlighted = sec.secureBootEnabled,
                                modifier = Modifier.weight(1f),
                            )
                            SecurityPillCell(
                                title = "Secure DL",
                                activeLabel = if (sec.secureDownloadEnabled) "已开启" else "未开启",
                                highlighted = sec.secureDownloadEnabled,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SecurityPillCell(
                                title = "Flash 加密",
                                activeLabel = if (sec.flashEncryptionEnabled) "已开启" else "未开启",
                                highlighted = sec.flashEncryptionEnabled,
                                modifier = Modifier.weight(1f),
                            )
                            SecurityPillCell(
                                title = "JTAG",
                                activeLabel = if (sec.jtagDisabled) "已禁用" else "可用",
                                highlighted = sec.jtagDisabled,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }

            CompactSectionHeader(
                title = "分区表 (0x8000)",
                trailing = {
                    OutlinedButton(
                        enabled = isUsbConnected && !uiState.isBusy,
                        onClick = { controller.readPartitionTable() },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                    ) {
                        Text("读取")
                    }
                },
            )
            Card(modifier = Modifier.fillMaxWidth()) {
                if (uiState.partitions.isEmpty()) {
                    Text(
                        text = "暂无分区表数据",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(14.dp),
                    )
                } else {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        uiState.partitions.forEachIndexed { idx, part ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${part.label} (${part.typeName}/${part.subtypeName})",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "0x%X · %d KB%s".format(
                                            part.offset,
                                            part.size / 1024L,
                                            if (part.encrypted) " · 加密" else "",
                                        ),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                TextButton(
                                    enabled = !uiState.isBusy,
                                    onClick = { pendingErasePartition = part },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                ) {
                                    Text("擦除", color = MaterialTheme.colorScheme.error)
                                }
                            }
                            if (idx < uiState.partitions.lastIndex) {
                                HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp))
                            }
                        }
                    }
                }
            }

            CompactSectionHeader("Flash 转储")
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = dumpOffsetHex,
                            onValueChange = { dumpOffsetHex = it },
                            label = { Text("起始偏移") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = dumpSizeHex,
                            onValueChange = { dumpSizeHex = it },
                            label = { Text("读取长度") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Button(
                        enabled = isUsbConnected && !uiState.isBusy,
                        onClick = {
                            dumpSaveLauncher.launch("esp32_dump_${System.currentTimeMillis()}.bin")
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("导出 .bin")
                    }
                }
            }
        }
    }

    // 烧录高级参数抽屉
    if (showParamsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showParamsSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
                    .padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "烧录参数设置",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )

                Text("波特率", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FLASH_BAUDS.forEach { baud ->
                        FilterChip(
                            selected = uiState.options.baudRate == baud,
                            onClick = { controller.updateOptions(uiState.options.copy(baudRate = baud)) },
                            label = { Text("${baud / 1000}k") },
                        )
                    }
                }

                Text("Flash Mode", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FlashMode.entries.forEach { mode ->
                        FilterChip(
                            selected = uiState.options.flashMode == mode,
                            onClick = { controller.updateOptions(uiState.options.copy(flashMode = mode)) },
                            label = { Text(mode.cliValue) },
                        )
                    }
                }

                Text("Flash Freq", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FlashFreq.entries.forEach { freq ->
                        FilterChip(
                            selected = uiState.options.flashFreq == freq,
                            onClick = { controller.updateOptions(uiState.options.copy(flashFreq = freq)) },
                            label = { Text(freq.cliValue) },
                        )
                    }
                }

                Text("Flash Size", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FLASH_SIZES.forEach { sz ->
                        FilterChip(
                            selected = uiState.options.flashSize.equals(sz, ignoreCase = true),
                            onClick = { controller.updateOptions(uiState.options.copy(flashSize = sz)) },
                            label = { Text(sz) },
                        )
                    }
                }

                Text("烧录前复位 (before)", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    BeforeResetMode.entries.forEach { before ->
                        FilterChip(
                            selected = uiState.options.beforeReset == before,
                            onClick = { controller.updateOptions(uiState.options.copy(beforeReset = before)) },
                            label = { Text(before.cliValue) },
                        )
                    }
                }

                Text("烧录后动作 (after)", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AfterResetMode.entries.forEach { after ->
                        FilterChip(
                            selected = uiState.options.afterReset == after,
                            onClick = { controller.updateOptions(uiState.options.copy(afterReset = after)) },
                            label = { Text(after.cliValue) },
                        )
                    }
                }

                HorizontalDivider()

                OptionSwitchRow("Stub 压缩加速", uiState.options.useStub && uiState.options.compress) { enabled ->
                    controller.updateOptions(uiState.options.copy(useStub = enabled, compress = enabled))
                }
                OptionSwitchRow("烧录前全片擦除 (erase-all)", uiState.options.eraseAll) { enabled ->
                    controller.updateOptions(uiState.options.copy(eraseAll = enabled))
                }
                OptionSwitchRow("校验 MD5 完整性", uiState.options.verifyMd5) { enabled ->
                    controller.updateOptions(uiState.options.copy(verifyMd5 = enabled))
                }
                OptionSwitchRow("完成后跳转终端", uiState.autoJumpToTerminal) { enabled ->
                    controller.setAutoJumpToTerminal(enabled)
                }

                OutlinedButton(
                    onClick = { showParamsSheet = false },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(strings.actionClose)
                }
            }
        }
    }

    pendingErasePartition?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingErasePartition = null },
            title = { Text("确认擦除分区") },
            text = {
                Text("确定擦除「${target.label}」（0x%X，%d KB）？不可恢复。".format(target.offset, target.size / 1024L))
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingErasePartition = null
                    controller.erasePartition(target)
                }) {
                    Text("确认擦除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingErasePartition = null }) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun CompactSegmentedSwitch(
    leftLabel: String,
    rightLabel: String,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Row(
            modifier = Modifier.padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            listOf(leftLabel, rightLabel).forEachIndexed { idx, label ->
                val selected = selectedIndex == idx
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { onSelect(idx) },
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SingleMergedFlashCard(
    item: FlashFileItem,
    isBusy: Boolean,
    onOffsetChange: (String) -> Unit,
    onPickFile: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = item.offsetHex,
                    onValueChange = onOffsetChange,
                    label = { Text("偏移") },
                    singleLine = true,
                    enabled = !isBusy,
                    modifier = Modifier.width(108.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.fileName ?: "未选择固件 (.bin)",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    item.md5Hex?.let { md5 ->
                        Text(
                            text = "${item.sizeBytes} B · ${md5.take(10)}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                FilledTonalButton(
                    enabled = !isBusy,
                    onClick = onPickFile,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(if (item.data == null) "选文件" else "更换", maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun MultiPartitionItemCard(
    item: FlashFileItem,
    isBusy: Boolean,
    onOffsetChange: (String) -> Unit,
    onLabelChange: (String) -> Unit,
    onPickFile: () -> Unit,
    onRemove: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = item.offsetHex,
                    onValueChange = onOffsetChange,
                    label = { Text("偏移") },
                    singleLine = true,
                    enabled = !isBusy,
                    modifier = Modifier.weight(0.42f),
                )
                OutlinedTextField(
                    value = item.label,
                    onValueChange = onLabelChange,
                    label = { Text("分区") },
                    singleLine = true,
                    enabled = !isBusy,
                    modifier = Modifier.weight(0.58f),
                )
            }
            item.expectedHintPath?.let { expected ->
                Text(
                    text = "产物: $expected",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.fileName ?: "未选择 .bin",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    item.md5Hex?.let { md5 ->
                        Text(
                            text = "${item.sizeBytes} B · ${md5.take(10)}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        enabled = !isBusy,
                        onClick = onRemove,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Text("移除")
                    }
                    OutlinedButton(
                        enabled = !isBusy,
                        onClick = onPickFile,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                    ) {
                        Text(if (item.data == null) "选文件" else "更换")
                    }
                }
            }
        }
    }
}

@Composable
private fun ParamSummaryPill(text: String) {
    CompactBadge(
        text = text,
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun SecurityPillCell(
    title: String,
    activeLabel: String,
    highlighted: Boolean,
    modifier: Modifier = Modifier,
) {
    val semanticColors = rememberAppSemanticColors()
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
        shape = RoundedCornerShape(8.dp),
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            CompactBadge(
                text = activeLabel,
                containerColor = if (highlighted) semanticColors.warnBg else MaterialTheme.colorScheme.surface,
                contentColor = if (highlighted) semanticColors.warnFg else MaterialTheme.colorScheme.onSurfaceVariant,
                dotColor = if (highlighted) semanticColors.warn else semanticColors.ok,
            )
        }
    }
}

@Composable
private fun OptionSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = title, style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
