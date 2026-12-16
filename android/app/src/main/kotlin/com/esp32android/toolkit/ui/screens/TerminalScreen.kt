package com.esp32android.toolkit.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.esp32android.toolkit.core.terminal.AnsiColor
import com.esp32android.toolkit.core.terminal.AnsiParser
import com.esp32android.toolkit.core.terminal.BinaryFrameBuilder
import com.esp32android.toolkit.core.terminal.BinaryFrameSpec
import com.esp32android.toolkit.core.terminal.ChecksumAlgorithm
import com.esp32android.toolkit.core.terminal.ChecksumScope
import com.esp32android.toolkit.core.terminal.DisplayEncoding
import com.esp32android.toolkit.core.terminal.LogDirection
import com.esp32android.toolkit.core.terminal.LogEntry
import com.esp32android.toolkit.core.terminal.TerminalStreamProcessor
import com.esp32android.toolkit.core.usb.UsbSessionMode
import com.esp32android.toolkit.di.AppContainer
import com.esp32android.toolkit.ui.components.CompactBadge
import com.esp32android.toolkit.ui.components.CompactNoticeBar
import com.esp32android.toolkit.ui.components.rememberAppSemanticColors
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val COMMON_BAUD_RATES = listOf(74880, 115200, 230400, 460800, 921600, 1500000)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TerminalScreen(appContainer: AppContainer) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = appContainer.terminalController
    val semanticColors = rememberAppSemanticColors()

    val connState by appContainer.usbSessionManager.state.collectAsStateWithLifecycle()
    val snapshot by controller.snapshot.collectAsStateWithLifecycle()
    val serialConfig by controller.serialConfig.collectAsStateWithLifecycle()
    val quickCommands by controller.quickCommands.collectAsStateWithLifecycle(initialValue = emptyList())
    val periodicSending by controller.periodicSending.collectAsStateWithLifecycle()
    val statusBanner by controller.statusBanner.collectAsStateWithLifecycle()

    var showBaudMenu by remember { mutableStateOf(false) }
    var showConfigSheet by remember { mutableStateOf(false) }
    var showAdvancedSendSheet by remember { mutableStateOf(false) }
    var showSaveQuickCmdDialog by remember { mutableStateOf(false) }

    var showFilterInput by remember { mutableStateOf(false) }
    var filterQuery by remember { mutableStateOf("") }
    var showTimestamp by remember { mutableStateOf(true) }
    var autoScroll by remember { mutableStateOf(true) }

    var plainInput by remember { mutableStateOf("") }
    var plainAsHex by remember { mutableStateOf(false) }
    var intervalMsText by remember { mutableStateOf("1000") }

    var frameHeaderHex by remember { mutableStateOf("AA 55") }
    var framePayload by remember { mutableStateOf("01 02") }
    var framePayloadIsHex by remember { mutableStateOf(true) }
    var frameChecksum by remember { mutableStateOf(ChecksumAlgorithm.CRC16_MODBUS) }
    var frameChecksumScope by remember { mutableStateOf(ChecksumScope.HEADER_AND_PAYLOAD) }
    var frameTailHex by remember { mutableStateOf("") }

    val currentFrameSpec = remember(
        frameHeaderHex,
        framePayload,
        framePayloadIsHex,
        frameChecksum,
        frameChecksumScope,
        frameTailHex,
    ) {
        BinaryFrameSpec(
            headerHex = frameHeaderHex,
            payloadText = framePayload,
            payloadIsHex = framePayloadIsHex,
            checksumAlgorithm = frameChecksum,
            checksumScope = frameChecksumScope,
            tailHex = frameTailHex,
        )
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri != null) {
            val content = controller.exportLogs(
                includeTimestamp = showTimestamp,
                asHex = serialConfig.encoding == DisplayEncoding.HEX,
            )
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use { stream ->
                    stream.write(content.toByteArray(Charsets.UTF_8))
                }
            }
        }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(snapshot.version, autoScroll) {
        if (autoScroll && snapshot.entries.isNotEmpty()) {
            listState.scrollToItem(snapshot.entries.lastIndex)
        }
    }

    val isConnected = connState.mode == UsbSessionMode.TERMINAL_ACTIVE

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // 1. 顶部连接与硬件控制行
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                CompactBadge(
                    text = "${serialConfig.baudRate}bps",
                    containerColor = if (isConnected) semanticColors.okBg else MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = if (isConnected) semanticColors.okFg else MaterialTheme.colorScheme.onSurfaceVariant,
                    dotColor = if (isConnected) semanticColors.ok else semanticColors.neutral,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { showBaudMenu = true },
                )
                DropdownMenu(expanded = showBaudMenu, onDismissRequest = { showBaudMenu = false }) {
                    COMMON_BAUD_RATES.forEach { baud ->
                        DropdownMenuItem(
                            text = { Text("$baud bps") },
                            onClick = {
                                showBaudMenu = false
                                controller.updateSerialConfig(serialConfig.copy(baudRate = baud))
                            },
                        )
                    }
                }
            }

            FilterChip(
                selected = connState.dtr,
                enabled = isConnected,
                onClick = { scope.launch { appContainer.usbSessionManager.setDtr(!connState.dtr) } },
                label = { Text("DTR") },
            )
            FilterChip(
                selected = connState.rts,
                enabled = isConnected,
                onClick = { scope.launch { appContainer.usbSessionManager.setRts(!connState.rts) } },
                label = { Text("RTS") },
            )
            FilterChip(
                selected = serialConfig.encoding == DisplayEncoding.HEX,
                onClick = {
                    val next = if (serialConfig.encoding == DisplayEncoding.HEX) {
                        DisplayEncoding.UTF_8
                    } else {
                        DisplayEncoding.HEX
                    }
                    controller.updateSerialConfig(serialConfig.copy(encoding = next))
                },
                label = { Text(if (serialConfig.encoding == DisplayEncoding.HEX) "HEX" else "TXT") },
            )
            OutlinedButton(
                onClick = { showConfigSheet = true },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
            ) {
                Text("配置")
            }
        }

        // 2. 紧凑工具条（按需展开过滤框，最大化日志区高度）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = showFilterInput || filterQuery.isNotEmpty(),
                onClick = { showFilterInput = !showFilterInput },
                label = { Text("过滤") },
            )
            FilterChip(
                selected = showTimestamp,
                onClick = { showTimestamp = !showTimestamp },
                label = { Text("时间") },
            )
            FilterChip(
                selected = autoScroll,
                onClick = { autoScroll = !autoScroll },
                label = { Text("滚屏") },
            )
            TextButton(
                onClick = { controller.clearLogs() },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            ) {
                Text("清屏")
            }
            TextButton(
                onClick = {
                    exportLauncher.launch("esp32_serial_${System.currentTimeMillis()}.log")
                },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            ) {
                Text("导出")
            }
        }

        AnimatedVisibility(visible = showFilterInput || filterQuery.isNotEmpty()) {
            OutlinedTextField(
                value = filterQuery,
                onValueChange = {
                    filterQuery = it
                    controller.setFilterQuery(it)
                },
                placeholder = { Text("输入过滤关键字") },
                trailingIcon = {
                    if (filterQuery.isNotEmpty()) {
                        TextButton(onClick = {
                            filterQuery = ""
                            controller.setFilterQuery("")
                        }) {
                            Text("清空")
                        }
                    }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        statusBanner?.let { banner ->
            CompactNoticeBar(
                text = banner,
                isError = true,
                onDismiss = { controller.clearStatusBanner() },
            )
        }

        // 3. 日志黑框视口（核心视觉重心）
        Surface(
            color = Color(0xFF101318),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            if (snapshot.entries.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (isConnected) "等待串口数据..." else "未连接设备",
                        color = Color(0xFF8E97A4),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    items(snapshot.entries, key = { it.id }) { entry ->
                        Text(
                            text = formatLogLine(
                                entry = entry,
                                showTimestamp = showTimestamp,
                                ansiEnabled = serialConfig.ansiColorEnabled,
                            ),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                        )
                    }
                }
            }
        }

        // 4. 单行收发计数与定时发送停靠胶囊
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "RX ${snapshot.totalReceivedBytes} B · TX ${snapshot.totalTransmittedBytes} B · ${snapshot.entries.size} 行",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (periodicSending) {
                CompactBadge(
                    text = "循环 ${intervalMsText}ms · 停止",
                    containerColor = semanticColors.warnBg,
                    contentColor = semanticColors.warnFg,
                    dotColor = semanticColors.warn,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { controller.stopPeriodicSend() },
                )
            }
        }

        // 5. 快捷指令条
        if (quickCommands.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                quickCommands.forEach { qc ->
                    AssistChip(
                        onClick = { controller.runQuickCommand(qc) },
                        label = { Text(qc.name) },
                    )
                }
            }
        }

        // 6. 极简底部发送行（高级发送/定时入抽屉）
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = plainInput,
                onValueChange = { plainInput = it },
                placeholder = { Text(if (plainAsHex) "HEX，如 AA 55" else "发送指令") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            FilterChip(
                selected = plainAsHex,
                onClick = { plainAsHex = !plainAsHex },
                label = { Text("HEX") },
            )
            OutlinedButton(
                onClick = { showAdvancedSendSheet = true },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
            ) {
                Text("帧")
            }
            Button(
                enabled = isConnected && plainInput.isNotEmpty(),
                onClick = {
                    if (plainAsHex) controller.sendHex(plainInput) else controller.sendText(plainInput)
                },
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
            ) {
                Text("发送")
            }
        }
    }

    // 抽屉 1：串口配置与预设
    if (showConfigSheet) {
        ModalBottomSheet(
            onDismissRequest = { showConfigSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            SerialConfigSheetContent(
                initialConfig = serialConfig,
                profiles = appContainer.builtInTerminalProfiles,
                onApplyProfile = { controller.applyProfile(it) },
                onConfirm = { updated ->
                    controller.updateSerialConfig(updated)
                    showConfigSheet = false
                },
                onDismiss = { showConfigSheet = false },
            )
        }
    }

    // 抽屉 2：高级发送（定时循环 + 自定义二进制帧）
    if (showAdvancedSendSheet) {
        ModalBottomSheet(
            onDismissRequest = { showAdvancedSendSheet = false },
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
                    text = "定时与自定义帧发送",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )

                // 定时循环发送
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("循环间隔 (ms)", style = MaterialTheme.typography.bodyMedium)
                        OutlinedTextField(
                            value = intervalMsText,
                            onValueChange = { intervalMsText = it.filter { ch -> ch.isDigit() } },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.width(96.dp),
                        )
                        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                            Switch(
                                checked = periodicSending,
                                enabled = isConnected && plainInput.isNotEmpty(),
                                onCheckedChange = { checked ->
                                    if (checked) {
                                        val ms = intervalMsText.toLongOrNull() ?: 1000L
                                        controller.startPeriodicSend(ms) {
                                            if (plainAsHex) controller.sendHex(plainInput) else controller.sendText(plainInput)
                                        }
                                    } else {
                                        controller.stopPeriodicSend()
                                    }
                                },
                            )
                        }
                    }
                }

                HorizontalDivider()

                Text("自定义二进制帧", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = frameHeaderHex,
                        onValueChange = { frameHeaderHex = it },
                        label = { Text("帧头 HEX") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = frameTailHex,
                        onValueChange = { frameTailHex = it },
                        label = { Text("帧尾 HEX") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = framePayload,
                        onValueChange = { framePayload = it },
                        label = { Text(if (framePayloadIsHex) "Payload (HEX)" else "Payload (文本)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    FilterChip(
                        selected = framePayloadIsHex,
                        onClick = { framePayloadIsHex = !framePayloadIsHex },
                        label = { Text(if (framePayloadIsHex) "HEX" else "文本") },
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    ChecksumAlgorithm.entries.forEach { alg ->
                        FilterChip(
                            selected = frameChecksum == alg,
                            onClick = { frameChecksum = alg },
                            label = { Text(alg.cliName) },
                        )
                    }
                    FilterChip(
                        selected = frameChecksumScope == ChecksumScope.HEADER_AND_PAYLOAD,
                        onClick = {
                            frameChecksumScope = if (frameChecksumScope == ChecksumScope.HEADER_AND_PAYLOAD) {
                                ChecksumScope.PAYLOAD_ONLY
                            } else {
                                ChecksumScope.HEADER_AND_PAYLOAD
                            }
                        },
                        label = {
                            Text(if (frameChecksumScope == ChecksumScope.HEADER_AND_PAYLOAD) "校验:头+荷" else "校验:仅荷")
                        },
                    )
                }
                val preview = remember(currentFrameSpec, serialConfig.encoding) {
                    BinaryFrameBuilder.build(
                        currentFrameSpec,
                        TerminalStreamProcessor.resolveCharset(serialConfig.encoding),
                    ).fold(
                        onSuccess = { "帧预览: ${BinaryFrameBuilder.formatHex(it)}" },
                        onFailure = { "格式错误: ${it.message}" },
                    )
                }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = preview,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(10.dp),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { showSaveQuickCmdDialog = true },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("存为快捷指令")
                    }
                    Button(
                        enabled = isConnected,
                        onClick = {
                            controller.sendBinaryFrame(currentFrameSpec)
                            showAdvancedSendSheet = false
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("发送帧")
                    }
                }
            }
        }
    }

    if (showSaveQuickCmdDialog) {
        SaveQuickCommandDialog(
            onConfirm = { name ->
                controller.addQuickCommand(name, currentFrameSpec)
                showSaveQuickCmdDialog = false
            },
            onDismiss = { showSaveQuickCmdDialog = false },
        )
    }
}

private val timeFormatter = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

private fun formatLogLine(
    entry: LogEntry,
    showTimestamp: Boolean,
    ansiEnabled: Boolean,
): AnnotatedString = buildAnnotatedString {
    if (showTimestamp) {
        withStyle(SpanStyle(color = Color(0xFF7D8590))) {
            append("[${timeFormatter.format(Date(entry.timestampMs))}] ")
        }
    }
    val dirColor = when (entry.direction) {
        LogDirection.RX -> Color(0xFF6CB6FF)
        LogDirection.TX -> Color(0xFF7EE787)
        LogDirection.SYS -> Color(0xFFF2CC60)
    }
    withStyle(SpanStyle(color = dirColor, fontWeight = FontWeight.Bold)) {
        append("[${entry.direction.tag}] ")
    }

    if (ansiEnabled && entry.direction == LogDirection.RX) {
        for (seg in AnsiParser.parse(entry.displayText)) {
            withStyle(
                SpanStyle(
                    color = mapAnsiColor(seg.color),
                    fontWeight = if (seg.bold) FontWeight.Bold else FontWeight.Normal,
                ),
            ) {
                append(seg.text)
            }
        }
    } else {
        val defaultTextColor = when (entry.direction) {
            LogDirection.TX -> Color(0xFFAFF5B4)
            LogDirection.SYS -> Color(0xFFF2CC60)
            LogDirection.RX -> Color(0xFFE6EDF3)
        }
        withStyle(SpanStyle(color = defaultTextColor)) {
            append(entry.plainText)
        }
    }
}

private fun mapAnsiColor(color: AnsiColor): Color = when (color) {
    AnsiColor.DEFAULT -> Color(0xFFE6EDF3)
    AnsiColor.BLACK -> Color(0xFF484F58)
    AnsiColor.RED -> Color(0xFFFF7B72)
    AnsiColor.GREEN -> Color(0xFF3FB950)
    AnsiColor.YELLOW -> Color(0xFFD29922)
    AnsiColor.BLUE -> Color(0xFF58A6FF)
    AnsiColor.MAGENTA -> Color(0xFFBC8CFF)
    AnsiColor.CYAN -> Color(0xFF39C5CF)
    AnsiColor.WHITE -> Color(0xFFB1BAC4)
    AnsiColor.BRIGHT_BLACK -> Color(0xFF6E7681)
    AnsiColor.BRIGHT_RED -> Color(0xFFFFA198)
    AnsiColor.BRIGHT_GREEN -> Color(0xFF56D364)
    AnsiColor.BRIGHT_YELLOW -> Color(0xFFE3B341)
    AnsiColor.BRIGHT_BLUE -> Color(0xFF79C0FF)
    AnsiColor.BRIGHT_MAGENTA -> Color(0xFFD2A8FF)
    AnsiColor.BRIGHT_CYAN -> Color(0xFF56D4DD)
    AnsiColor.BRIGHT_WHITE -> Color(0xFFFFFFFF)
}
