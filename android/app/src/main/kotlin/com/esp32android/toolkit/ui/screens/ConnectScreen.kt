package com.esp32android.toolkit.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.esp32android.toolkit.core.usb.DeviceDiagnostics
import com.esp32android.toolkit.core.usb.ResetStrategy
import com.esp32android.toolkit.core.usb.UsbDeviceInfo
import com.esp32android.toolkit.core.usb.UsbSessionMode
import com.esp32android.toolkit.di.AppContainer
import com.esp32android.toolkit.ui.i18n.LocalAppStrings
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConnectScreen(
    appContainer: AppContainer,
    onOpenTerminal: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val strings = LocalAppStrings.current

    val devices by appContainer.usbDeviceManager.devices.collectAsStateWithLifecycle()
    val connectionState by appContainer.usbSessionManager.state.collectAsStateWithLifecycle()
    val currentSerialConfig by appContainer.terminalController.serialConfig.collectAsStateWithLifecycle()

    var diagnostics by remember { mutableStateOf(DeviceDiagnostics.collect(context)) }
    var permissionHint by remember { mutableStateOf<String?>(null) }
    var showHardwareChecklist by remember { mutableStateOf(false) }

    // 授权通过后自动建立连接
    LaunchedEffect(Unit) {
        appContainer.usbDeviceManager.permissionEvents.collect { event ->
            if (event.granted) {
                permissionHint = "USB 授权已通过，正在连接串口..."
                appContainer.usbSessionManager.connect(event.deviceId, currentSerialConfig)
            } else {
                permissionHint = "用户拒绝了 USB 访问权限，无法打开串口。"
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = strings.connectTitle, style = MaterialTheme.typography.headlineSmall)
                Text(
                    text = strings.connectSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(onClick = {
                appContainer.usbDeviceManager.refreshDevices()
                diagnostics = DeviceDiagnostics.collect(context)
            }) {
                Text(strings.connectRefresh)
            }
        }

        // 快捷 3 步指引卡片
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(text = strings.connectQuickGuideTitle, style = MaterialTheme.typography.titleSmall)
                Text(
                    text = strings.connectQuickGuideBody,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // 实时链路体检卡片
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(text = "手机端链路体检", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "USB Host 支持：${if (diagnostics.usbHostSupported) "已支持" else "未检测到系统特性"}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                val batteryStr = if (diagnostics.batteryPercent >= 0) "${diagnostics.batteryPercent}%" else "未知"
                Text(
                    text = "当前电量：$batteryStr（品牌：${diagnostics.manufacturer}）",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (diagnostics.isLowBatteryWarning) {
                    Text(
                        text = "警告：手机电量低于 15%，部分机型会切断 OTG 反向供电！",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Text(
                    text = "已识别串口设备：${devices.size} 个",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        permissionHint?.let { msg ->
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

        connectionState.errorMessage?.let { err ->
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

        connectionState.warningMessage?.let { warn ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "提示：$warn",
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        // 当前已连接会话摘要
        connectionState.connectedDevice?.let { active ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "当前已连接：${active.productName ?: active.driverName}",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = "VID/PID: ${active.vendorIdHex}:${active.productIdHex} | 驱动: ${active.driverName}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        text = "波特率: ${connectionState.config.baudRate}bps | DTR=${connectionState.dtr} | RTS=${connectionState.rts} | 模式=${connectionState.mode.name}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(onClick = onOpenTerminal) {
                            Text("打开串口终端")
                        }
                        OutlinedButton(onClick = {
                            scope.launch { appContainer.usbSessionManager.hardResetTarget() }
                        }) {
                            Text("硬复位")
                        }
                        OutlinedButton(onClick = {
                            scope.launch {
                                appContainer.usbSessionManager.resetTarget(ResetStrategy.AUTO)
                            }
                        }) {
                            Text("进下载模式")
                        }
                    }
                }
            }
        }

        // USB 设备枚举列表
        Text(text = "USB 设备列表", style = MaterialTheme.typography.titleMedium)
        if (devices.isEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("暂未发现可识别的 ESP32 / USB-UART 设备", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "请插入 C2C 数据线连接开发板后点击「刷新设备」，或参照下方 OTG 与硬件排查向导。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            devices.forEach { dev ->
                UsbDeviceItemCard(
                    device = dev,
                    isConnected = connectionState.connectedDevice?.deviceId == dev.deviceId &&
                        connectionState.mode != UsbSessionMode.DISCONNECTED,
                    onRequestPermission = {
                        appContainer.usbDeviceManager.requestPermission(dev.deviceId)
                    },
                    onConnect = {
                        scope.launch {
                            appContainer.usbSessionManager.connect(dev.deviceId, currentSerialConfig)
                        }
                    },
                    onDisconnect = {
                        scope.launch { appContainer.usbSessionManager.disconnect() }
                    },
                )
            }
        }

        // 国产 ROM OTG 引导与 C2C 硬件排查
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(text = "国产 ROM 与 C2C 硬件排障向导", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = diagnostics.romOtgHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(onClick = { DeviceDiagnostics.openOtgSettings(context) }) {
                        Text("跳转系统设置开启 OTG")
                    }
                    TextButton(onClick = { showHardwareChecklist = !showHardwareChecklist }) {
                        Text(if (showHardwareChecklist) "收起硬件排查" else "展开 C2C 排查清单")
                    }
                }
                AnimatedVisibility(visible = showHardwareChecklist) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("1. 5.1kΩ CC 下拉电阻：部分廉价开发板缺失 CC1/CC2 下拉电阻会导致 C2C 无反应，可改用 A2C 线 + OTG 转接头验证。", style = MaterialTheme.typography.bodySmall)
                        Text("2. 纯充电 C2C 线：缺失 D+/D- 数据线，仅能供电无法枚举串口，请更换全功能数据线。", style = MaterialTheme.typography.bodySmall)
                        Text("3. 外设过流保护：若开发板接有屏幕/电机等大负载导致闪断，请断开外设或独立供电。", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun UsbDeviceItemCard(
    device: UsbDeviceInfo,
    isConnected: Boolean,
    onRequestPermission: () -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = device.productName ?: "USB 串口设备 #${device.deviceId}",
                    style = MaterialTheme.typography.titleSmall,
                )
                if (device.isEspNativeUsb) {
                    AssistChip(onClick = {}, label = { Text("乐鑫原生 USB") })
                }
            }
            Text(
                text = "VID: ${device.vendorIdHex} (${device.vendorId}) | PID: ${device.productIdHex} (${device.productId})",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = "驱动: ${device.driverName} | 权限: ${if (device.hasPermission) "已授权" else "未授权"}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row {
                if (!device.hasPermission) {
                    Button(onClick = onRequestPermission) {
                        Text("申请 USB 权限")
                    }
                } else if (isConnected) {
                    OutlinedButton(onClick = onDisconnect) {
                        Text("断开连接")
                    }
                } else {
                    Button(onClick = onConnect) {
                        Text("连接串口")
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
            }
        }
    }
}
