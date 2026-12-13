package com.esp32android.toolkit.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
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
import com.esp32android.toolkit.ui.i18n.LocalAppStrings
import com.esp32android.toolkit.ui.flasher.FlashFileItem
import com.esp32android.toolkit.ui.flasher.FlashUiMode

private val FLASH_BAUDS = listOf(115200, 460800, 921600, 1500000)
private val FLASH_SIZES = listOf("detect", "keep", "2MB", "4MB", "8MB", "16MB")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FlasherScreen(
    appContainer: AppContainer,
    onOpenConnect: () -> Unit,
    onOpenTerminal: () -> Unit,
) {
    val controller = appContainer.flasherController
    val uiState by controller.uiState.collectAsStateWithLifecycle()
    val connState by appContainer.usbSessionManager.state.collectAsStateWithLifecycle()

    var activeTab by remember { mutableIntStateOf(0) }
    var pickingItemId by remember { mutableStateOf<String?>(null) }
    var showAdvancedOptions by remember { mutableStateOf(false) }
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
    val strings = LocalAppStrings.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text = strings.flasherTitle, style = MaterialTheme.typography.headlineSmall)

        // 连接摘要卡
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (!isUsbConnected) {
                    Text(strings.flasherNeedConnect, style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "请先前往「连接」页授权并打开串口后，再进行芯片探测或刷写。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(onClick = onOpenConnect) {
                        Text(strings.flasherGoConnect)
                    }
                } else {
                    val dev = connState.connectedDevice!!
                    val chipText = uiState.lastProbeResult?.let {
                        "${it.chip.chipName.uppercase()} (${it.chip.architecture})"
                    } ?: "未探测（点击右侧识别）"
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = dev.productName ?: dev.driverName,
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                text = "目标芯片: $chipText",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        OutlinedButton(
                            enabled = !uiState.isBusy,
                            onClick = { controller.probeChip() },
                        ) {
                            Text("探测芯片")
                        }
                    }
                }
            }
        }

        uiState.errorMessage?.let { err ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "错误：$err",
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }

        uiState.statusMessage?.let { msg ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = msg,
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        TabRow(selectedTabIndex = activeTab) {
            Tab(selected = activeTab == 0, onClick = { activeTab = 0 }, text = { Text("固件刷写") })
            Tab(selected = activeTab == 1, onClick = { activeTab = 1 }, text = { Text("设备维护") })
        }

        if (activeTab == 0) {
            // 模式选择与 ESP-IDF 导入
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = uiState.mode == FlashUiMode.SINGLE_MERGED,
                    onClick = { controller.switchMode(FlashUiMode.SINGLE_MERGED) },
                    label = { Text("单文件 Merged") },
                )
                FilterChip(
                    selected = uiState.mode == FlashUiMode.MULTI_PARTITION,
                    onClick = { controller.switchMode(FlashUiMode.MULTI_PARTITION) },
                    label = { Text("多分区配置") },
                )
                OutlinedButton(
                    enabled = !uiState.isBusy,
                    onClick = { flasherArgsLauncher.launch(arrayOf("application/json", "*/*")) },
                ) {
                    Text("导入 flasher_args.json")
                }
            }

            uiState.importedManifestHint?.let { hint ->
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            // 文件列表
            val itemsToShow = if (uiState.mode == FlashUiMode.SINGLE_MERGED) {
                listOf(uiState.singleItem)
            } else {
                uiState.partitionItems
            }

            itemsToShow.forEach { item ->
                FlashItemCard(
                    item = item,
                    canEditLabelAndDelete = uiState.mode == FlashUiMode.MULTI_PARTITION,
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

            if (uiState.mode == FlashUiMode.MULTI_PARTITION) {
                OutlinedButton(
                    enabled = !uiState.isBusy,
                    onClick = { controller.addPartitionRow() },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("+ 添加分区文件行")
                }
            }

            // 烧录参数设置区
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
                        Text(
                            text = "烧录参数 (${uiState.options.baudRate}bps · ${uiState.options.flashMode.cliValue})",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        TextButton(onClick = { showAdvancedOptions = !showAdvancedOptions }) {
                            Text(if (showAdvancedOptions) "收起" else "展开设置")
                        }
                    }

                    Text("传输波特率", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FLASH_BAUDS.forEach { baud ->
                            FilterChip(
                                selected = uiState.options.baudRate == baud,
                                onClick = { controller.updateOptions(uiState.options.copy(baudRate = baud)) },
                                label = { Text("${baud / 1000}k") },
                            )
                        }
                    }

                    AnimatedVisibility(visible = showAdvancedOptions) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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

                            OptionSwitchRow("启用 Stub 压缩加速", uiState.options.useStub && uiState.options.compress) { enabled ->
                                controller.updateOptions(uiState.options.copy(useStub = enabled, compress = enabled))
                            }
                            OptionSwitchRow("烧录前全片擦除 (erase-all)", uiState.options.eraseAll) { enabled ->
                                controller.updateOptions(uiState.options.copy(eraseAll = enabled))
                            }
                            OptionSwitchRow("烧录后校验 MD5 完整性", uiState.options.verifyMd5) { enabled ->
                                controller.updateOptions(uiState.options.copy(verifyMd5 = enabled))
                            }
                            OptionSwitchRow("烧录完成后自动跳转串口终端", uiState.autoJumpToTerminal) { enabled ->
                                controller.setAutoJumpToTerminal(enabled)
                            }
                        }
                    }
                }
            }

            // 进度状态展示
            val p = uiState.progress
            if (uiState.isBusy || p.phase != FlasherPhase.IDLE) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("阶段: ${p.phase.name}", style = MaterialTheme.typography.labelLarge)
                            Text("${p.progressPercent.toInt()}%", style = MaterialTheme.typography.labelLarge)
                        }
                        LinearProgressIndicator(
                            progress = { (p.progressPercent / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        val speedStr = if (p.speedKBps > 0.1f) {
                            val etaStr = p.etaSeconds?.let { " | 预计剩余 ${it}s" } ?: ""
                            "速率: %.1f KB/s%s".format(p.speedKBps, etaStr)
                        } else {
                            ""
                        }
                        Text(
                            text = listOf(p.message, speedStr).filter { it.isNotBlank() }.joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // 刷写控制主按钮
            if (uiState.isBusy) {
                Button(
                    onClick = { controller.cancelActiveJob() },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("安全取消当前操作")
                }
            } else {
                Button(
                    enabled = isUsbConnected,
                    onClick = { controller.startFlashing(onSuccessJumpTerminal = onOpenTerminal) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("开始刷写固件")
                }
            }
        } else {
            // 设备维护 Tab
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("芯片安全状态与熔丝信息", style = MaterialTheme.typography.titleSmall)
                    val probe = uiState.lastProbeResult
                    val sec = probe?.securityInfo
                    if (probe == null) {
                        Text(
                            text = "尚未探测芯片，请先点击上方「探测芯片」。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else if (sec == null) {
                        Text(
                            text = "${probe.chip.chipName.uppercase()} 不支持 GET_SECURITY_INFO 安全查询。",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    } else {
                        Text(
                            text = "Secure Boot: ${if (sec.secureBootEnabled) "已开启" else "未开启"} | " +
                                "Secure Download: ${if (sec.secureDownloadEnabled) "已开启" else "未开启"} | " +
                                "Flash 加密: ${if (sec.flashEncryptionEnabled) "已开启" else "未开启"} | " +
                                "JTAG: ${if (sec.jtagDisabled) "已禁用" else "可用"}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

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
                        Text("片内分区表 (0x8000)", style = MaterialTheme.typography.titleSmall)
                        OutlinedButton(
                            enabled = isUsbConnected && !uiState.isBusy,
                            onClick = { controller.readPartitionTable() },
                        ) {
                            Text("读取分区表")
                        }
                    }

                    if (uiState.partitions.isEmpty()) {
                        Text(
                            text = "点击「读取分区表」可解析片内 app / nvs / otadata / spiffs 等分区布局，并支持单独擦除指定分区。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        uiState.partitions.forEach { part ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${part.label} (${part.typeName}/${part.subtypeName})",
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    Text(
                                        text = "偏移: 0x%X | 大小: %d KB%s".format(
                                            part.offset,
                                            part.size / 1024L,
                                            if (part.encrypted) " | 加密" else "",
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                                TextButton(
                                    enabled = !uiState.isBusy,
                                    onClick = { pendingErasePartition = part },
                                ) {
                                    Text("擦除", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Flash 数据转储 (Dump)", style = MaterialTheme.typography.titleSmall)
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
                        Text("读取 Flash 并保存为 .bin")
                    }
                }
            }
        }
    }

    pendingErasePartition?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingErasePartition = null },
            title = { Text("确认擦除分区") },
            text = {
                Text("确定要擦除分区「${target.label}」（偏移 0x%X，大小 %d KB）吗？此操作不可恢复。".format(target.offset, target.size / 1024L))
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
private fun FlashItemCard(
    item: FlashFileItem,
    canEditLabelAndDelete: Boolean,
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
                    label = { Text("偏移地址") },
                    singleLine = true,
                    enabled = !isBusy,
                    modifier = Modifier.weight(0.45f),
                )
                OutlinedTextField(
                    value = item.label,
                    onValueChange = onLabelChange,
                    label = { Text("分区名称") },
                    singleLine = true,
                    enabled = canEditLabelAndDelete && !isBusy,
                    modifier = Modifier.weight(0.55f),
                )
            }
            item.expectedHintPath?.let { expected ->
                Text(
                    text = "建议对应构建产物: $expected",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.fileName ?: "未选择 .bin 文件",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    item.md5Hex?.let { md5 ->
                        Text(
                            text = "${item.sizeBytes} B | MD5: ${md5.take(12)}...",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (canEditLabelAndDelete) {
                        TextButton(enabled = !isBusy, onClick = onRemove) { Text("移除") }
                    }
                    OutlinedButton(enabled = !isBusy, onClick = onPickFile) {
                        Text(if (item.data == null) "选择文件" else "更换")
                    }
                }
            }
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
