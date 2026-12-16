package com.esp32android.toolkit.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.esp32android.toolkit.BuildConfig
import com.esp32android.toolkit.core.tunnel.TunnelState
import com.esp32android.toolkit.core.usb.DeviceDiagnostics
import com.esp32android.toolkit.core.usb.ResetStrategy
import com.esp32android.toolkit.core.usb.ResetTimings
import com.esp32android.toolkit.data.AppUpdateChecker
import com.esp32android.toolkit.data.AppUpdateResult
import com.esp32android.toolkit.di.AppContainer
import com.esp32android.toolkit.ui.components.CompactBadge
import com.esp32android.toolkit.ui.components.CompactSectionHeader
import com.esp32android.toolkit.ui.i18n.LocalAppStrings
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    appContainer: AppContainer,
    onNotify: (String) -> Unit = {},
    onOpenDocs: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repo = appContainer.settingsRepository
    val strings = LocalAppStrings.current

    val savedStrategy by repo.resetStrategyFlow.collectAsStateWithLifecycle(initialValue = ResetStrategy.AUTO)
    val savedTimings by repo.resetTimingsFlow.collectAsStateWithLifecycle(initialValue = ResetTimings())
    val forceNoStub by repo.forceNoStubFlow.collectAsStateWithLifecycle(initialValue = false)
    val appLanguage by repo.appLanguageFlow.collectAsStateWithLifecycle(initialValue = "system")
    val themeMode by repo.themeModeFlow.collectAsStateWithLifecycle(initialValue = "system")
    val updateApiUrl by repo.updateApiUrlFlow.collectAsStateWithLifecycle(initialValue = "")

    var enDelay by remember { mutableStateOf("100") }
    var gpio0Delay by remember { mutableStateOf("50") }
    var nativeHold by remember { mutableStateOf("50") }
    var reenumTimeout by remember { mutableStateOf("5000") }
    var showTimingSheet by remember { mutableStateOf(false) }

    var checkingUpdate by remember { mutableStateOf(false) }
    var updateStatusText by remember { mutableStateOf<String?>(null) }
    var latestResult by remember { mutableStateOf<AppUpdateResult?>(null) }
    var showLicenseDialog by remember { mutableStateOf(false) }

    LaunchedEffect(savedTimings) {
        enDelay = savedTimings.enLowDelayMs.toString()
        gpio0Delay = savedTimings.gpio0LowDelayMs.toString()
        nativeHold = savedTimings.nativeResetHoldMs.toString()
        reenumTimeout = savedTimings.reenumerationTimeoutMs.toString()
    }

    if (showLicenseDialog) {
        AlertDialog(
            onDismissRequest = { showLicenseDialog = false },
            title = { Text(strings.settingsLicenseDialogTitle) },
            text = {
                Text(
                    text = strings.settingsLicenseDialogBody,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(onClick = { showLicenseDialog = false }) {
                    Text(strings.actionClose)
                }
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = strings.settingsTitle,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
        )

        // 1. 外观与语言
        CompactSectionHeader(strings.settingsLangThemeTitle)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = strings.settingsLanguageLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        listOf(
                            "system" to strings.optionFollowSystem,
                            "zh" to strings.optionLangZh,
                            "en" to strings.optionLangEn,
                        ).forEach { (code, label) ->
                            FilterChip(
                                selected = appLanguage == code,
                                onClick = { scope.launch { repo.saveAppLanguage(code) } },
                                label = { Text(label) },
                            )
                        }
                    }
                }

                HorizontalDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = strings.settingsThemeLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        listOf(
                            "system" to strings.optionFollowSystem,
                            "light" to strings.optionThemeLight,
                            "dark" to strings.optionThemeDark,
                        ).forEach { (code, label) ->
                            FilterChip(
                                selected = themeMode == code,
                                onClick = { scope.launch { repo.saveThemeMode(code) } },
                                label = { Text(label) },
                            )
                        }
                    }
                }
            }
        }

        // 2. 烧录与保活
        CompactSectionHeader(strings.settingsCompatTitle)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(strings.settingsResetStrategyTitle, style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    ResetStrategy.entries.forEach { st ->
                        val title = when (st) {
                            ResetStrategy.AUTO -> if (strings.navConnect == "Connect") "Auto" else "自动识别"
                            ResetStrategy.CLASSIC_UART_BRIDGE -> if (strings.navConnect == "Connect") "UART Bridge" else "外置 UART"
                            ResetStrategy.NATIVE_USB_SERIAL_JTAG -> if (strings.navConnect == "Connect") "USB-JTAG" else "原生 JTAG"
                            ResetStrategy.MANUAL_BOOT -> if (strings.navConnect == "Connect") "Manual BOOT" else "手动 BOOT"
                        }
                        FilterChip(
                            selected = savedStrategy == st,
                            onClick = {
                                scope.launch {
                                    repo.saveResetSettings(st, savedTimings)
                                    onNotify("${strings.settingsResetSaved}: $title")
                                }
                            },
                            label = { Text(title) },
                        )
                    }
                }

                HorizontalDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(strings.settingsAdvancedTimingTitle, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "EN ${savedTimings.enLowDelayMs} · IO0 ${savedTimings.gpio0LowDelayMs} · Hold ${savedTimings.nativeResetHoldMs}ms · ${savedTimings.reenumerationTimeoutMs}ms",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    TextButton(
                        onClick = { showTimingSheet = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Text(strings.settingsAdvancedExpand)
                    }
                }

                HorizontalDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(strings.settingsForceNoStub, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = strings.settingsForceNoStubDesc,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Switch(
                        checked = forceNoStub,
                        onCheckedChange = { checked ->
                            scope.launch { repo.saveForceNoStub(checked) }
                        },
                    )
                }

                HorizontalDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (strings.navConnect == "Connect") "Background Keep-Alive" else "后台保活",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = strings.settingsBatteryWhitelist,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(
                        onClick = {
                            val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            val ok = runCatching {
                                context.startActivity(intent)
                                true
                            }.getOrDefault(false)
                            if (!ok) {
                                runCatching {
                                    context.startActivity(
                                        Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                    )
                                }
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Text(if (strings.navConnect == "Connect") "Open" else "前往")
                    }
                }
            }
        }

        // 3. 关于与诊断
        CompactSectionHeader(strings.settingsAboutTitle)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "ESP322Android",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        CompactBadge(
                            text = String.format(strings.settingsCurrentVersion, BuildConfig.VERSION_NAME),
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    FilledTonalButton(
                        enabled = !checkingUpdate,
                        onClick = {
                            checkingUpdate = true
                            updateStatusText = strings.settingsCheckingUpdate
                            scope.launch {
                                val res = AppUpdateChecker.fetchLatest(BuildConfig.VERSION_NAME, updateApiUrl)
                                checkingUpdate = false
                                res.onSuccess { info ->
                                    latestResult = info
                                    updateStatusText = if (info.hasUpdate) {
                                        String.format(strings.settingsUpdateAvailable, info.latestVersion, info.currentVersion)
                                    } else {
                                        String.format(strings.settingsUpdateUpToDate, info.currentVersion)
                                    }
                                }.onFailure { err ->
                                    updateStatusText = err.message ?: "Update check failed"
                                }
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                    ) {
                        Text(strings.settingsCheckUpdate, maxLines = 1)
                    }
                }

                updateStatusText?.let { status ->
                    Text(
                        text = status,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }

                latestResult?.takeIf { it.hasUpdate && it.releaseUrl.isNotBlank() }?.let { info ->
                    Button(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(info.releaseUrl))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(strings.settingsUpdateOpenRelease)
                    }
                }

                HorizontalDivider()

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onOpenDocs("skill") }
                        .padding(vertical = 8.dp, horizontal = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text("文档与 Agent Skills", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "离线查看 SKILL.md、本机 MCP 与 Termux 参数",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = "打开 →",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }

                HorizontalDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            val diag = DeviceDiagnostics.collect(context)
                            val devs = appContainer.usbDeviceManager.devices.value
                            val bridge = appContainer.bridgeController.uiState.value
                            val report = buildString {
                                appendLine("=== ESP322Android Diagnostics ===")
                                appendLine("AppVersion: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                                appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})")
                                appendLine("USBHost: ${diag.usbHostSupported}, Battery: ${diag.batteryPercent}%")
                                appendLine("USBDevices: ${devs.size}")
                                devs.forEach { d ->
                                    appendLine("  - id=${d.deviceId} ${d.vendorIdHex}:${d.productIdHex} perm=${d.hasPermission}")
                                }
                                appendLine("BridgeRunning: ${bridge.serverRunning}, LanTls: ${bridge.lanTlsState is TunnelState.Running}, PairedClients: ${bridge.clients.size}")
                            }
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("ESP322Android Diagnostics", report))
                            onNotify(strings.settingsDiagCopied)
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(strings.settingsCopyDiag, maxLines = 1)
                    }

                    OutlinedButton(
                        onClick = { showLicenseDialog = true },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(strings.settingsOpenLicenses, maxLines = 1)
                    }
                }
            }
        }
    }

    // 复位脉冲时序微调抽屉
    if (showTimingSheet) {
        ModalBottomSheet(
            onDismissRequest = { showTimingSheet = false },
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
                    text = strings.settingsAdvancedTimingTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = enDelay,
                        onValueChange = { enDelay = it.filter(Char::isDigit) },
                        label = { Text("EN Low") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = gpio0Delay,
                        onValueChange = { gpio0Delay = it.filter(Char::isDigit) },
                        label = { Text("GPIO0 Hold") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = nativeHold,
                        onValueChange = { nativeHold = it.filter(Char::isDigit) },
                        label = { Text("Native Hold") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = reenumTimeout,
                        onValueChange = { reenumTimeout = it.filter(Char::isDigit) },
                        label = { Text("Re-enum ms") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { showTimingSheet = false },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(strings.actionClose)
                    }
                    Button(
                        onClick = {
                            val updated = ResetTimings(
                                enLowDelayMs = enDelay.toLongOrNull()?.coerceIn(10L, 2000L) ?: 100L,
                                gpio0LowDelayMs = gpio0Delay.toLongOrNull()?.coerceIn(10L, 2000L) ?: 50L,
                                nativeResetHoldMs = nativeHold.toLongOrNull()?.coerceIn(10L, 2000L) ?: 50L,
                                reenumerationTimeoutMs = reenumTimeout.toLongOrNull()?.coerceIn(1000L, 15000L) ?: 5000L,
                            )
                            scope.launch {
                                repo.saveResetSettings(savedStrategy, updated)
                                showTimingSheet = false
                                onNotify(strings.settingsTimingsSaved)
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(strings.settingsSaveTimings)
                    }
                }
            }
        }
    }
}
