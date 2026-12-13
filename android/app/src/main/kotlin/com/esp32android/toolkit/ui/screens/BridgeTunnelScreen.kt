package com.esp32android.toolkit.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.esp32android.toolkit.core.bridge.BridgePermissionScope
import com.esp32android.toolkit.core.tunnel.CloudflaredTunnelConfig
import com.esp32android.toolkit.core.tunnel.ReverseSshTunnelConfig
import com.esp32android.toolkit.core.tunnel.TailnetTunnelConfig
import com.esp32android.toolkit.core.tunnel.TunnelState
import com.esp32android.toolkit.di.AppContainer
import com.esp32android.toolkit.ui.components.QrCodeImage
import com.esp32android.toolkit.ui.i18n.LocalAppStrings

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BridgeTunnelScreen(appContainer: AppContainer) {
    val context = LocalContext.current
    val controller = appContainer.bridgeController
    val uiState by controller.uiState.collectAsStateWithLifecycle()
    val strings = LocalAppStrings.current
    var copiedNotice by remember { mutableStateOf<String?>(null) }

    // 隧道卡片编辑草稿与展开状态
    var showTailnetEditor by remember { mutableStateOf(false) }
    var tsHostname by remember { mutableStateOf("espbridge-android") }
    var tsControlUrl by remember { mutableStateOf("") }
    var tsAuthKey by remember { mutableStateOf("") }

    var showCfEditor by remember { mutableStateOf(false) }
    var cfMode by remember { mutableStateOf("quick") }
    var cfToken by remember { mutableStateOf("") }
    var cfDomain by remember { mutableStateOf("") }

    var showSshEditor by remember { mutableStateOf(false) }
    var sshServer by remember { mutableStateOf("") }
    var sshUser by remember { mutableStateOf("") }
    var sshBind by remember { mutableStateOf("127.0.0.1:48321") }
    var sshPrivKey by remember { mutableStateOf("") }
    var sshHostFp by remember { mutableStateOf("") }

    LaunchedEffect(uiState.tailnetConfig) {
        tsHostname = uiState.tailnetConfig.hostname
        tsControlUrl = uiState.tailnetConfig.controlUrl
        tsAuthKey = uiState.tailnetConfig.authKey
    }
    LaunchedEffect(uiState.cloudflaredConfig) {
        cfMode = uiState.cloudflaredConfig.mode
        cfToken = uiState.cloudflaredConfig.tunnelToken
        cfDomain = uiState.cloudflaredConfig.customDomain
    }
    LaunchedEffect(uiState.reverseSshConfig) {
        sshServer = uiState.reverseSshConfig.serverAddr
        sshUser = uiState.reverseSshConfig.user
        sshBind = uiState.reverseSshConfig.remoteBindAddr.ifBlank { "127.0.0.1:48321" }
        sshPrivKey = uiState.reverseSshConfig.privateKeyPem
        sshHostFp = uiState.reverseSshConfig.hostKeySha256
    }

    val copyText: (String, String) -> Unit = { label, text ->
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        copiedNotice = "已复制 $label 到剪贴板"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text = strings.tunnelTitle, style = MaterialTheme.typography.headlineSmall)
        Text(
            text = strings.tunnelSubtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        uiState.errorMessage?.let { err ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = err,
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }

        copiedNotice?.let { msg ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(text = msg, modifier = Modifier.padding(10.dp), style = MaterialTheme.typography.bodySmall)
            }
        }

        // 1. 网关总开关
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
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (uiState.serverRunning) "转接网关运行中" else "转接网关未启动",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = "本地环回监听: ${controller.bridgeConfig.host}:${controller.bridgeConfig.port}",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    Switch(
                        checked = uiState.serverRunning,
                        onCheckedChange = { enabled ->
                            if (enabled) controller.startBridge() else controller.stopBridge()
                        },
                    )
                }
                Text(
                    text = "节点名称: ${uiState.nodeName} | ID: ${uiState.nodeId.take(8)}...",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // 2. 一次性安全配对
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(strings.tunnelPairTitle, style = MaterialTheme.typography.titleMedium)
                Text(
                    text = strings.tunnelPairHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    enabled = uiState.serverRunning,
                    onClick = { controller.generatePairingSession() },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(strings.tunnelGenerateUri)
                }

                uiState.activePairing?.let { pairing ->
                    val cliCmd = "espbridge pair \"${pairing.uri}\""
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        QrCodeImage(content = pairing.uri, sizeDp = 176.dp)
                        Text(
                            text = strings.tunnelQrCaption,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = cliCmd,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.small)
                            .padding(8.dp),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "LAN TLS: ${uiState.certSha256.take(18)}...",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                        )
                        OutlinedButton(onClick = { copyText(strings.tunnelPairTitle, cliCmd) }) {
                            Text(strings.tunnelCopyCommand)
                        }
                    }
                }
            }
        }

        // 3. 本地直连通道 (LAN TLS + ADB)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("本地与局域网通道", style = MaterialTheme.typography.titleMedium)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("LAN TLS 1.3 + mDNS", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = formatTunnelDesc(uiState.lanTlsState) +
                                if (uiState.nsdAdvertising) " (mDNS 广播中)" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = uiState.lanTlsEnabled,
                        onCheckedChange = { controller.setLanTlsEnabled(it) },
                    )
                }
                Text(
                    text = "ADB 转发：桌面运行 `espbridge discover` / `--via adb` 自动转发至 127.0.0.1:${controller.bridgeConfig.port}。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // 4. 内置 Tailnet / Headscale (tsnet)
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
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Tailnet / Headscale (内置 tsnet)", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = formatTunnelDesc(uiState.tailnetState),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { showTailnetEditor = !showTailnetEditor }) {
                        Text(if (showTailnetEditor) "收起" else "配置")
                    }
                }
                Text(
                    text = "纯用户态 gVisor 网络栈，免安装 Tailscale App 且不占用系统 VPN 槽位。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                val authUrl = uiState.daemonStatus?.tailnet?.authUrl.orEmpty()
                if (authUrl.isNotBlank()) {
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(authUrl))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("打开浏览器完成 Tailnet 登录授权")
                    }
                }

                AnimatedVisibility(visible = showTailnetEditor) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = tsHostname,
                            onValueChange = { tsHostname = it },
                            label = { Text("节点主机名 (Hostname)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = tsControlUrl,
                            onValueChange = { tsControlUrl = it },
                            label = { Text("Control URL（留空=官方 Tailscale，可填自建 Headscale）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = tsAuthKey,
                            onValueChange = { tsAuthKey = it },
                            label = { Text("Auth Key（可选，留空将生成浏览器登录链接）") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val running = uiState.tailnetState is TunnelState.Running || uiState.tailnetState is TunnelState.Starting
                    if (running) {
                        OutlinedButton(onClick = { controller.stopTailnet() }) {
                            Text("停止 Tailnet")
                        }
                    } else {
                        Button(onClick = {
                            controller.saveAndStartTailnet(
                                TailnetTunnelConfig(
                                    hostname = tsHostname.ifBlank { "espbridge-android" },
                                    controlUrl = tsControlUrl.trim(),
                                    authKey = tsAuthKey.trim(),
                                    listenPort = controller.bridgeConfig.port,
                                ),
                            )
                        }) {
                            Text("启动 Tailnet")
                        }
                    }
                    val tsEndpoint = (uiState.tailnetState as? TunnelState.Running)?.endpoint
                    if (!tsEndpoint.isNullOrBlank()) {
                        TextButton(onClick = { copyText("Tailnet 地址", tsEndpoint) }) {
                            Text("复制地址")
                        }
                    }
                }
            }
        }

        // 5. 内置 Cloudflare Tunnel (cloudflared)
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
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Cloudflare Tunnel (内置)", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = formatTunnelDesc(uiState.cloudflaredState),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { showCfEditor = !showCfEditor }) {
                        Text(if (showCfEditor) "收起" else "配置")
                    }
                }

                AnimatedVisibility(visible = showCfEditor) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(
                                selected = cfMode == "quick",
                                onClick = { cfMode = "quick" },
                                label = { Text("Quick Tunnel (临时免配置)") },
                            )
                            FilterChip(
                                selected = cfMode == "named",
                                onClick = { cfMode = "named" },
                                label = { Text("Named Tunnel (自有域名)") },
                            )
                        }
                        if (cfMode == "named") {
                            OutlinedTextField(
                                value = cfToken,
                                onValueChange = { cfToken = it },
                                label = { Text("Cloudflare Tunnel Token") },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = cfDomain,
                                onValueChange = { cfDomain = it },
                                label = { Text("绑定域名（如 esp32.example.com）") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val running = uiState.cloudflaredState is TunnelState.Running || uiState.cloudflaredState is TunnelState.Starting
                    if (running) {
                        OutlinedButton(onClick = { controller.stopCloudflared() }) {
                            Text("停止 Cloudflared")
                        }
                    } else {
                        Button(onClick = {
                            controller.saveAndStartCloudflared(
                                CloudflaredTunnelConfig(
                                    mode = cfMode,
                                    tunnelToken = cfToken.trim(),
                                    customDomain = cfDomain.trim(),
                                ),
                            )
                        }) {
                            Text("启动 Cloudflared")
                        }
                    }
                    val cfEndpoint = (uiState.cloudflaredState as? TunnelState.Running)?.endpoint
                    if (!cfEndpoint.isNullOrBlank()) {
                        TextButton(onClick = { copyText("Cloudflared 地址", cfEndpoint) }) {
                            Text("复制地址")
                        }
                    }
                }
            }
        }

        // 6. 内置反向 SSH 隧道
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
                    Column(modifier = Modifier.weight(1f)) {
                        Text("反向 SSH 隧道（跳板机/VPS）", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = formatTunnelDesc(uiState.sshState),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { showSshEditor = !showSshEditor }) {
                        Text(if (showSshEditor) "收起" else "配置")
                    }
                }

                AnimatedVisibility(visible = showSshEditor) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = sshServer,
                            onValueChange = { sshServer = it },
                            label = { Text("SSH 服务器地址（如 vps.example.com:22）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = sshUser,
                                onValueChange = { sshUser = it },
                                label = { Text("用户名") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedTextField(
                                value = sshBind,
                                onValueChange = { sshBind = it },
                                label = { Text("远端监听端口") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        OutlinedTextField(
                            value = sshPrivKey,
                            onValueChange = { sshPrivKey = it },
                            label = { Text("Ed25519 私钥 PEM") },
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = sshHostFp,
                            onValueChange = { sshHostFp = it },
                            label = { Text("主机 SHA256 指纹（可选 Pinning）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val running = uiState.sshState is TunnelState.Running || uiState.sshState is TunnelState.Starting
                    if (running) {
                        OutlinedButton(onClick = { controller.stopReverseSsh() }) {
                            Text("停止反向 SSH")
                        }
                    } else {
                        Button(onClick = {
                            controller.saveAndStartReverseSsh(
                                ReverseSshTunnelConfig(
                                    serverAddr = sshServer.trim(),
                                    user = sshUser.trim(),
                                    privateKeyPem = sshPrivKey.trim(),
                                    hostKeySha256 = sshHostFp.trim(),
                                    remoteBindAddr = sshBind.trim().ifBlank { "127.0.0.1:48321" },
                                ),
                            )
                        }) {
                            Text("启动反向 SSH")
                        }
                    }
                }
            }
        }

        // 7. 活跃租约监控
        if (uiState.activeLeases.isNotEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("设备独占租约", style = MaterialTheme.typography.titleMedium)
                    uiState.activeLeases.values.forEach { lease ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "设备 #${lease.deviceId} -> ${lease.ownerName}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            TextButton(onClick = { controller.forceReleaseLease(lease.deviceId) }) {
                                Text("强制释放", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }

        // 8. 已授权客户端管理
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("已授权桌面端 (${uiState.clients.size})", style = MaterialTheme.typography.titleMedium)
                if (uiState.clients.isEmpty()) {
                    Text(
                        text = strings.tunnelNoClientsHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    uiState.clients.forEach { client ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(client.name, style = MaterialTheme.typography.titleSmall)
                                TextButton(onClick = { controller.revokeClient(client.clientId) }) {
                                    Text("吊销", color = MaterialTheme.colorScheme.error)
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(
                                    selected = client.scope == BridgePermissionScope.MONITOR_ONLY.cliValue,
                                    onClick = {
                                        controller.updateClientScope(client.clientId, BridgePermissionScope.MONITOR_ONLY)
                                    },
                                    label = { Text("仅监控 (monitor-only)") },
                                )
                                FilterChip(
                                    selected = client.scope == BridgePermissionScope.FULL_CONTROL.cliValue,
                                    onClick = {
                                        controller.updateClientScope(client.clientId, BridgePermissionScope.FULL_CONTROL)
                                    },
                                    label = { Text("完全控制 (full-control)") },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatTunnelDesc(state: TunnelState): String = when (state) {
    TunnelState.Stopped -> "未运行"
    TunnelState.Starting -> "正在连接并初始化隧道..."
    is TunnelState.Running -> if (state.detail.isNotBlank()) "${state.endpoint} (${state.detail})" else state.endpoint
    is TunnelState.Error -> "错误: ${state.message}"
}
