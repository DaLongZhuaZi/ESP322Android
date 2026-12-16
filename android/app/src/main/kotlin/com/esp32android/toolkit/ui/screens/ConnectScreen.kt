package com.esp32android.toolkit.ui.screens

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.esp32android.toolkit.core.usb.DeviceDiagnostics
import com.esp32android.toolkit.core.usb.ResetStrategy
import com.esp32android.toolkit.core.usb.UsbDeviceInfo
import com.esp32android.toolkit.core.usb.UsbSessionMode
import com.esp32android.toolkit.di.AppContainer
import com.esp32android.toolkit.ui.components.CompactBadge
import com.esp32android.toolkit.ui.components.CompactNoticeBar
import com.esp32android.toolkit.ui.components.CompactSectionHeader
import com.esp32android.toolkit.ui.components.StatusDot
import com.esp32android.toolkit.ui.components.rememberAppSemanticColors
import com.esp32android.toolkit.ui.connect.AutoConnectActionType
import com.esp32android.toolkit.ui.i18n.LocalAppStrings
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ConnectScreen(
    appContainer: AppContainer,
    onOpenTerminal: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val strings = LocalAppStrings.current
    val semanticColors = rememberAppSemanticColors()

    val devices by appContainer.usbDeviceManager.devices.collectAsStateWithLifecycle()
    val connectionState by appContainer.usbSessionManager.state.collectAsStateWithLifecycle()
    val currentSerialConfig by appContainer.terminalController.serialConfig.collectAsStateWithLifecycle()

    var diagnostics by remember { mutableStateOf(DeviceDiagnostics.collect(context)) }
    var permissionHint by remember { mutableStateOf<String?>(null) }
    var showTroubleshootSheet by remember { mutableStateOf(false) }
    var multiDeviceCandidates by remember { mutableStateOf<List<UsbDeviceInfo>>(emptyList()) }

    val activeDevice = connectionState.connectedDevice
    val isConnected = activeDevice != null && connectionState.mode != UsbSessionMode.DISCONNECTED

    // 授权通过后自动建立连接
    LaunchedEffect(Unit) {
        appContainer.usbDeviceManager.permissionEvents.collect { event ->
            if (event.granted) {
                permissionHint = "USB 授权已通过，正在连接串口..."
                appContainer.usbSessionManager.connect(event.deviceId, currentSerialConfig)
            } else {
                permissionHint = "已拒绝 USB 访问权限，无法打开串口。"
            }
        }
    }

    // 检测到设备后自动连接；存在多台设备时弹出选择抽屉
    LaunchedEffect(devices, isConnected) {
        if (isConnected) {
            multiDeviceCandidates = emptyList()
            return@LaunchedEffect
        }
        val decision = appContainer.usbAutoConnectCoordinator.evaluate(devices, isConnected)
        when (decision.type) {
            AutoConnectActionType.CONNECT_SINGLE -> {
                val dev = decision.targetDevice ?: return@LaunchedEffect
                permissionHint = "检测到设备，正在自动连接..."
                appContainer.usbSessionManager.connect(dev.deviceId, currentSerialConfig)
            }
            AutoConnectActionType.REQUEST_PERMISSION_SINGLE -> {
                val dev = decision.targetDevice ?: return@LaunchedEffect
                permissionHint = "检测到设备，正在申请 USB 权限..."
                appContainer.usbDeviceManager.requestPermission(dev.deviceId)
            }
            AutoConnectActionType.PROMPT_MULTI_DEVICE -> {
                multiDeviceCandidates = decision.candidates
            }
            AutoConnectActionType.NONE -> Unit
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. 单行标题 + 排障/刷新
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = strings.connectTitle,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { showTroubleshootSheet = true }) {
                    Text("排障")
                }
                FilledTonalButton(
                    onClick = {
                        appContainer.usbDeviceManager.refreshDevices()
                        diagnostics = DeviceDiagnostics.collect(context)
                    },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Text(strings.connectRefresh)
                }
            }
        }

        // 2. 顶部 Hero 状态卡
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = if (isConnected) {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                } else {
                    MaterialTheme.colorScheme.surfaceContainer
                },
            ),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (isConnected && activeDevice != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            StatusDot(color = semanticColors.ok, size = 11.dp)
                            Column {
                                Text(
                                    text = activeDevice.productName ?: activeDevice.driverName,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${activeDevice.vendorIdHex}:${activeDevice.productIdHex} · ${connectionState.config.baudRate}bps · DTR=${if (connectionState.dtr) 1 else 0} RTS=${if (connectionState.rts) 1 else 0}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                appContainer.usbAutoConnectCoordinator.markManuallyDisconnected(
                                    activeDevice.deviceId,
                                    devices.mapTo(LinkedHashSet()) { it.deviceId },
                                )
                                scope.launch { appContainer.usbSessionManager.disconnect() }
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                        ) {
                            Text("断开")
                        }
                    }

                    if (activeDevice.isEspNativeUsb) {
                        CompactBadge(
                            text = "乐鑫原生 USB",
                            containerColor = semanticColors.okBg,
                            contentColor = semanticColors.okFg,
                            dotColor = semanticColors.ok,
                        )
                    }

                    HorizontalDivider()

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilledTonalButton(
                            onClick = onOpenTerminal,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("终端", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = { scope.launch { appContainer.usbSessionManager.hardResetTarget() } },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("硬复位", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = { scope.launch { appContainer.usbSessionManager.resetTarget(ResetStrategy.AUTO) } },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("下载模式", maxLines = 1)
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            StatusDot(color = semanticColors.neutral, size = 11.dp)
                            Column {
                                Text(
                                    text = "未连接 ESP32",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val batteryStr = if (diagnostics.batteryPercent >= 0) "${diagnostics.batteryPercent}%" else "--"
                                Text(
                                    text = "${diagnostics.manufacturer} · 电量 $batteryStr · 发现 ${devices.size} 台",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        CompactBadge(
                            text = if (diagnostics.usbHostSupported) "OTG 正常" else "OTG 受限",
                            containerColor = if (diagnostics.usbHostSupported) semanticColors.okBg else semanticColors.warnBg,
                            contentColor = if (diagnostics.usbHostSupported) semanticColors.okFg else semanticColors.warnFg,
                            dotColor = if (diagnostics.usbHostSupported) semanticColors.ok else semanticColors.warn,
                        )
                    }

                    if (diagnostics.isLowBatteryWarning) {
                        Text(
                            text = "电量低于 15%，部分机型会切断 OTG 供电",
                            style = MaterialTheme.typography.labelSmall,
                            color = semanticColors.error,
                        )
                    }
                }
            }
        }

        // 3. 按需反馈条
        permissionHint?.let { msg ->
            CompactNoticeBar(text = msg, onDismiss = { permissionHint = null })
        }
        connectionState.errorMessage?.let { err ->
            CompactNoticeBar(text = err, isError = true)
        }
        connectionState.warningMessage?.let { warn ->
            CompactNoticeBar(text = warn)
        }

        // 4. USB 设备列表（单张合并卡片）
        CompactSectionHeader(title = "USB 设备 (${devices.size})")

        if (devices.isEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "未检测到设备 · 请使用全功能 C2C 数据线连接开发板",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { DeviceDiagnostics.openOtgSettings(context) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("系统 OTG 设置", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        FilledTonalButton(
                            onClick = { showTroubleshootSheet = true },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("排障指南", maxLines = 1)
                        }
                    }
                }
            }
        } else {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    devices.forEachIndexed { idx, dev ->
                        val itemConnected = isConnected && activeDevice?.deviceId == dev.deviceId
                        UsbDeviceCompactRow(
                            device = dev,
                            isConnected = itemConnected,
                            onRequestPermission = {
                                appContainer.usbDeviceManager.requestPermission(dev.deviceId)
                            },
                            onConnect = {
                                scope.launch {
                                    appContainer.usbSessionManager.connect(dev.deviceId, currentSerialConfig)
                                }
                            },
                            onDisconnect = {
                                appContainer.usbAutoConnectCoordinator.markManuallyDisconnected(
                                    dev.deviceId,
                                    devices.mapTo(LinkedHashSet()) { it.deviceId },
                                )
                                scope.launch { appContainer.usbSessionManager.disconnect() }
                            },
                        )
                        if (idx < devices.lastIndex) {
                            HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp))
                        }
                    }
                }
            }
        }
    }

    // 5. 硬件排障抽屉
    if (showTroubleshootSheet) {
        ModalBottomSheet(
            onDismissRequest = { showTroubleshootSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
                    .padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "OTG 与 C2C 连接排障",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = diagnostics.romOtgHint,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp),
                    )
                }
                Button(
                    onClick = { DeviceDiagnostics.openOtgSettings(context) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("打开系统 OTG 设置")
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("• 5.1kΩ CC 下拉电阻：部分板卡直插 C2C 无反应，可改用 A2C + OTG 转接头", style = MaterialTheme.typography.bodySmall)
                    Text("• 全功能数据线：纯充电线缺失 D+/D- 信号线，无法识别串口", style = MaterialTheme.typography.bodySmall)
                    Text("• 外设独立供电：屏幕/电机等大负载易触发手机 OTG 过流保护", style = MaterialTheme.typography.bodySmall)
                }
                OutlinedButton(
                    onClick = { showTroubleshootSheet = false },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(strings.actionClose)
                }
            }
        }
    }

    // 6. 多设备自动询问选择抽屉
    if (multiDeviceCandidates.isNotEmpty()) {
        val currentIds = devices.mapTo(LinkedHashSet()) { it.deviceId }
        ModalBottomSheet(
            onDismissRequest = {
                appContainer.usbAutoConnectCoordinator.markMultiPromptDismissed(currentIds)
                multiDeviceCandidates = emptyList()
            },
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
                    text = "选择要连接的设备 (${multiDeviceCandidates.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        multiDeviceCandidates.forEachIndexed { idx, dev ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        multiDeviceCandidates = emptyList()
                                        if (dev.hasPermission) {
                                            scope.launch {
                                                appContainer.usbSessionManager.connect(dev.deviceId, currentSerialConfig)
                                            }
                                        } else {
                                            appContainer.usbDeviceManager.requestPermission(dev.deviceId)
                                        }
                                    }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                StatusDot(
                                    color = if (dev.hasPermission) semanticColors.ok else semanticColors.warn,
                                    size = 9.dp,
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = dev.productName ?: "USB 串口 #${dev.deviceId}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (dev.isEspNativeUsb) {
                                            CompactBadge(
                                                text = "原生 USB",
                                                containerColor = semanticColors.okBg,
                                                contentColor = semanticColors.okFg,
                                            )
                                        }
                                    }
                                    Text(
                                        text = "${dev.vendorIdHex}:${dev.productIdHex} · ${dev.driverName}",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    text = if (dev.hasPermission) "连接" else "授权",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            if (idx < multiDeviceCandidates.lastIndex) {
                                HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp))
                            }
                        }
                    }
                }
                OutlinedButton(
                    onClick = {
                        appContainer.usbAutoConnectCoordinator.markMultiPromptDismissed(currentIds)
                        multiDeviceCandidates = emptyList()
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("暂不连接")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UsbDeviceCompactRow(
    device: UsbDeviceInfo,
    isConnected: Boolean,
    onRequestPermission: () -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
) {
    val semanticColors = rememberAppSemanticColors()
    val dotColor = when {
        isConnected -> semanticColors.ok
        device.hasPermission -> semanticColors.warn
        else -> semanticColors.neutral
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(color = dotColor, size = 9.dp)

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = device.productName ?: "USB 串口 #${device.deviceId}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (isConnected) {
                    CompactBadge("已连接", semanticColors.okBg, semanticColors.okFg)
                } else if (!device.hasPermission) {
                    CompactBadge("未授权", semanticColors.warnBg, semanticColors.warnFg)
                }
                if (device.isEspNativeUsb) {
                    CompactBadge(
                        text = "原生 USB",
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
            Text(
                text = "${device.vendorIdHex}:${device.productIdHex} · ${device.driverName}",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (!device.hasPermission) {
            Button(
                onClick = onRequestPermission,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
            ) {
                Text("授权")
            }
        } else if (isConnected) {
            OutlinedButton(
                onClick = onDisconnect,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
            ) {
                Text("断开")
            }
        } else {
            FilledTonalButton(
                onClick = onConnect,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
            ) {
                Text("连接")
            }
        }
    }
}
