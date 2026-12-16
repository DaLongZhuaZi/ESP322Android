package com.esp32android.toolkit.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.esp32android.toolkit.core.bridge.BridgePermissionScope
import com.esp32android.toolkit.core.tunnel.CloudflaredTunnelConfig
import com.esp32android.toolkit.core.tunnel.ReverseSshTunnelConfig
import com.esp32android.toolkit.core.tunnel.TailnetTunnelConfig
import com.esp32android.toolkit.di.AppContainer
import com.esp32android.toolkit.ui.bridge.BridgeController
import com.esp32android.toolkit.ui.bridge.BridgeUiState
import com.esp32android.toolkit.ui.bridge.ChannelConfigBadge
import com.esp32android.toolkit.ui.bridge.ChannelRunBadge
import com.esp32android.toolkit.ui.bridge.PrimaryConnectionMode
import com.esp32android.toolkit.ui.bridge.PrimaryModeKind
import com.esp32android.toolkit.ui.bridge.TunnelChannelId
import com.esp32android.toolkit.ui.bridge.TunnelChannelSummary
import com.esp32android.toolkit.ui.bridge.evaluateChannelSummaries
import com.esp32android.toolkit.ui.bridge.resolvePrimaryConnectionMode
import com.esp32android.toolkit.ui.components.QrCodeImage
import com.esp32android.toolkit.ui.i18n.AppStrings
import com.esp32android.toolkit.ui.i18n.LocalAppStrings
import kotlinx.coroutines.delay

private data class ChannelSemanticColors(
    val runningDot: Color,
    val startingDot: Color,
    val errorDot: Color,
    val stoppedDot: Color,
    val configuredBg: Color,
    val configuredFg: Color,
    val unconfiguredBg: Color,
    val unconfiguredFg: Color,
)

@Composable
private fun rememberChannelSemanticColors(): ChannelSemanticColors {
    val isDark = isSystemInDarkTheme()
    val scheme = MaterialTheme.colorScheme
    return remember(isDark, scheme) {
        if (isDark) {
            ChannelSemanticColors(
                runningDot = Color(0xFF4CD97B),
                startingDot = Color(0xFFFFCA58),
                errorDot = scheme.error,
                stoppedDot = scheme.outline,
                configuredBg = Color(0xFF0E3E2E),
                configuredFg = Color(0xFF7BE8B4),
                unconfiguredBg = Color(0xFF422C0A),
                unconfiguredFg = Color(0xFFFFCC80),
            )
        } else {
            ChannelSemanticColors(
                runningDot = Color(0xFF168A45),
                startingDot = Color(0xFFB77900),
                errorDot = scheme.error,
                stoppedDot = scheme.outline,
                configuredBg = Color(0xFFD7F3E3),
                configuredFg = Color(0xFF0A5C32),
                unconfiguredBg = Color(0xFFFFECC8),
                unconfiguredFg = Color(0xFF8A4B00),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BridgeTunnelScreen(
    appContainer: AppContainer,
    onOpenDocs: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val controller = appContainer.bridgeController
    val uiState by controller.uiState.collectAsStateWithLifecycle()
    val strings = LocalAppStrings.current
    val semanticColors = rememberChannelSemanticColors()

    var activeConfigSheet by rememberSaveable { mutableStateOf<TunnelChannelId?>(null) }
    var showPairingSheet by rememberSaveable { mutableStateOf(false) }
    var showLocalMcpSheet by rememberSaveable { mutableStateOf(false) }
    var showClientsSheet by rememberSaveable { mutableStateOf(false) }
    var copiedNotice by remember { mutableStateOf<String?>(null) }

    // 表单草稿状态：直接从持久化配置初始化，并在每次打开抽屉时强制同步回填
    var tsHostname by remember { mutableStateOf(uiState.tailnetConfig.hostname.ifBlank { "espbridge-android" }) }
    var tsControlUrl by remember { mutableStateOf(uiState.tailnetConfig.controlUrl) }
    var tsAuthKey by remember { mutableStateOf(uiState.tailnetConfig.authKey) }
    var tsShowAuthKey by remember { mutableStateOf(false) }

    var cfMode by remember { mutableStateOf(uiState.cloudflaredConfig.mode) }
    var cfToken by remember { mutableStateOf(uiState.cloudflaredConfig.tunnelToken) }
    var cfDomain by remember { mutableStateOf(uiState.cloudflaredConfig.customDomain) }
    var cfShowToken by remember { mutableStateOf(false) }
    var cfShowLogs by remember { mutableStateOf(false) }

    var sshServer by remember { mutableStateOf(uiState.reverseSshConfig.serverAddr) }
    var sshUser by remember { mutableStateOf(uiState.reverseSshConfig.user) }
    var sshBind by remember { mutableStateOf(uiState.reverseSshConfig.remoteBindAddr.ifBlank { "127.0.0.1:48321" }) }
    var sshAuthMode by remember {
        mutableStateOf(
            if (uiState.reverseSshConfig.privateKeyPem.isBlank() && uiState.reverseSshConfig.password.isNotBlank()) {
                "password"
            } else {
                "key"
            },
        )
    }
    var sshPrivKey by remember { mutableStateOf(uiState.reverseSshConfig.privateKeyPem) }
    var sshPassword by remember { mutableStateOf(uiState.reverseSshConfig.password) }
    var sshShowPassword by remember { mutableStateOf(false) }
    var sshHostFp by remember { mutableStateOf(uiState.reverseSshConfig.hostKeySha256) }

    LaunchedEffect(activeConfigSheet, uiState.tailnetConfig) {
        if (activeConfigSheet == null || activeConfigSheet == TunnelChannelId.TAILNET) {
            tsHostname = uiState.tailnetConfig.hostname.ifBlank { "espbridge-android" }
            tsControlUrl = uiState.tailnetConfig.controlUrl
            tsAuthKey = uiState.tailnetConfig.authKey
            tsShowAuthKey = false
        }
    }
    LaunchedEffect(activeConfigSheet, uiState.cloudflaredConfig) {
        if (activeConfigSheet == null || activeConfigSheet == TunnelChannelId.CLOUDFLARED) {
            cfMode = uiState.cloudflaredConfig.mode
            cfToken = uiState.cloudflaredConfig.tunnelToken
            cfDomain = uiState.cloudflaredConfig.customDomain
            cfShowToken = false
        }
    }
    LaunchedEffect(activeConfigSheet, uiState.reverseSshConfig) {
        if (activeConfigSheet == null || activeConfigSheet == TunnelChannelId.REVERSE_SSH) {
            val cfg = uiState.reverseSshConfig
            sshServer = cfg.serverAddr
            sshUser = cfg.user
            sshBind = cfg.remoteBindAddr.ifBlank { "127.0.0.1:48321" }
            sshPrivKey = cfg.privateKeyPem
            sshPassword = cfg.password
            sshHostFp = cfg.hostKeySha256
            sshAuthMode = if (cfg.privateKeyPem.isBlank() && cfg.password.isNotBlank()) "password" else "key"
            sshShowPassword = false
        }
    }

    val copyText: (String, String) -> Unit = { label, text ->
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        copiedNotice = "已复制$label"
    }

    val openUrl: (String) -> Unit = { url ->
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    val summaries = remember(uiState, controller.bridgeConfig.port) {
        evaluateChannelSummaries(uiState, controller.bridgeConfig.port)
    }
    val primaryMode = remember(uiState, summaries) {
        resolvePrimaryConnectionMode(uiState, summaries)
    }
    val lanSummary = summaries.first { it.id == TunnelChannelId.LAN }
    val remoteSummaries = remember(summaries) {
        summaries.filter {
            it.id == TunnelChannelId.TAILNET ||
                it.id == TunnelChannelId.CLOUDFLARED ||
                it.id == TunnelChannelId.REVERSE_SSH
        }
    }

    val buildTailnetConfig = {
        TailnetTunnelConfig(
            hostname = tsHostname.trim().ifBlank { "espbridge-android" },
            controlUrl = tsControlUrl.trim(),
            authKey = tsAuthKey.trim(),
            listenPort = controller.bridgeConfig.port,
        )
    }
    val buildCloudflaredConfig = {
        CloudflaredTunnelConfig(
            mode = cfMode,
            tunnelToken = cfToken.trim(),
            customDomain = cfDomain.trim(),
        )
    }
    val buildReverseSshConfig = {
        ReverseSshTunnelConfig(
            serverAddr = sshServer.trim(),
            user = sshUser.trim(),
            privateKeyPem = if (sshAuthMode == "key") sshPrivKey.trim() else "",
            password = if (sshAuthMode == "password") sshPassword else "",
            hostKeySha256 = sshHostFp.trim(),
            remoteBindAddr = sshBind.trim().ifBlank { "127.0.0.1:48321" },
        )
    }

    // 极简 1 屏主内容
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = strings.tunnelTitle, style = MaterialTheme.typography.headlineSmall)
            TextButton(
                onClick = { onOpenDocs("skill") },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text("文档与 Skills", maxLines = 1)
            }
        }

        copiedNotice?.let { msg ->
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    TextButton(
                        onClick = { copiedNotice = null },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Text(strings.actionClose)
                    }
                }
            }
        }

        // 区域 1：当前对外连接状态主卡片（总开关 + 唯一生效方式 + 配对/授权抽屉入口）
        ActiveConnectionCard(
            uiState = uiState,
            controller = controller,
            primaryMode = primaryMode,
            lanSummary = lanSummary,
            remoteSummaries = remoteSummaries,
            strings = strings,
            semanticColors = semanticColors,
            onCopyText = copyText,
            onOpenUrl = openUrl,
            onOpenLanSettings = { activeConfigSheet = TunnelChannelId.LAN },
            onOpenPairing = {
                if (uiState.serverRunning && uiState.activePairing == null) {
                    controller.generatePairingSession()
                }
                showPairingSheet = true
            },
            onOpenLocalMcp = {
                controller.ensureLocalMcpToken()
                showLocalMcpSheet = true
            },
            onOpenClients = { showClientsSheet = true },
        )

        // 区域 2：远程穿透隧道 3 行紧凑控制卡
        Text(
            text = "远程穿透隧道",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.fillMaxWidth()) {
                remoteSummaries.forEachIndexed { index, item ->
                    if (index > 0) {
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp))
                    }
                    RemoteTunnelCompactRow(
                        summary = item,
                        tailnetAuthUrl = if (item.id == TunnelChannelId.TAILNET) {
                            uiState.daemonStatus?.tailnet?.authUrl.orEmpty()
                        } else {
                            ""
                        },
                        strings = strings,
                        semanticColors = semanticColors,
                        onOpenConfig = { activeConfigSheet = item.id },
                        onToggle = { enabled ->
                            when (item.id) {
                                TunnelChannelId.TAILNET -> {
                                    if (enabled) {
                                        controller.startTailnetWithSavedConfig()
                                    } else {
                                        controller.stopTailnet()
                                    }
                                }
                                TunnelChannelId.CLOUDFLARED -> {
                                    if (!enabled) {
                                        controller.stopCloudflared()
                                    } else if (item.configBadge == ChannelConfigBadge.UNCONFIGURED) {
                                        activeConfigSheet = TunnelChannelId.CLOUDFLARED
                                    } else {
                                        controller.startCloudflaredWithSavedConfig()
                                    }
                                }
                                TunnelChannelId.REVERSE_SSH -> {
                                    if (!enabled) {
                                        controller.stopReverseSsh()
                                    } else if (item.configBadge == ChannelConfigBadge.UNCONFIGURED) {
                                        activeConfigSheet = TunnelChannelId.REVERSE_SSH
                                    } else {
                                        controller.startReverseSshWithSavedConfig()
                                    }
                                }
                                else -> Unit
                            }
                        },
                    )
                }
            }
        }
    }

    // 抽屉 1：按需弹出的通道配置 & 诊断抽屉
    val sheetChannel = activeConfigSheet
    if (sheetChannel != null) {
        val sheetSummary = summaries.first { it.id == sheetChannel }
        ModalBottomSheet(
            onDismissRequest = { activeConfigSheet = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            ChannelConfigSheetContent(
                summary = sheetSummary,
                uiState = uiState,
                controller = controller,
                strings = strings,
                semanticColors = semanticColors,
                onCopyText = copyText,
                onOpenUrl = openUrl,
                onDismiss = { activeConfigSheet = null },
                // Tailnet
                tsHostname = tsHostname,
                onTsHostnameChange = { tsHostname = it },
                tsControlUrl = tsControlUrl,
                onTsControlUrlChange = { tsControlUrl = it },
                tsAuthKey = tsAuthKey,
                onTsAuthKeyChange = { tsAuthKey = it },
                tsShowAuthKey = tsShowAuthKey,
                onToggleTsShowAuthKey = { tsShowAuthKey = !tsShowAuthKey },
                onSaveTailnet = {
                    controller.saveTailnetConfig(buildTailnetConfig())
                    copiedNotice = "已保存 Tailnet 配置"
                    activeConfigSheet = null
                },
                onSaveAndStartTailnet = {
                    controller.saveAndStartTailnet(buildTailnetConfig())
                    activeConfigSheet = null
                },
                onClearTailnet = {
                    controller.clearTailnetConfig()
                    copiedNotice = "已清空 Tailnet 配置"
                    activeConfigSheet = null
                },
                // Cloudflare
                cfMode = cfMode,
                onCfModeChange = { cfMode = it },
                cfToken = cfToken,
                onCfTokenChange = { cfToken = it },
                cfDomain = cfDomain,
                onCfDomainChange = { cfDomain = it },
                cfShowToken = cfShowToken,
                onToggleCfShowToken = { cfShowToken = !cfShowToken },
                cfShowLogs = cfShowLogs,
                onToggleCfShowLogs = { cfShowLogs = !cfShowLogs },
                onSaveCloudflared = {
                    controller.saveCloudflaredConfig(buildCloudflaredConfig())
                    copiedNotice = "已保存 Cloudflare 配置"
                    activeConfigSheet = null
                },
                onSaveAndStartCloudflared = {
                    controller.saveAndStartCloudflared(buildCloudflaredConfig())
                    activeConfigSheet = null
                },
                onClearCloudflared = {
                    controller.clearCloudflaredConfig()
                    copiedNotice = "已重置为 Quick 免配置"
                    activeConfigSheet = null
                },
                // Reverse SSH
                sshServer = sshServer,
                onSshServerChange = { sshServer = it },
                sshUser = sshUser,
                onSshUserChange = { sshUser = it },
                sshBind = sshBind,
                onSshBindChange = { sshBind = it },
                sshAuthMode = sshAuthMode,
                onSshAuthModeChange = { sshAuthMode = it },
                sshPrivKey = sshPrivKey,
                onSshPrivKeyChange = { sshPrivKey = it },
                sshPassword = sshPassword,
                onSshPasswordChange = { sshPassword = it },
                sshShowPassword = sshShowPassword,
                onToggleSshShowPassword = { sshShowPassword = !sshShowPassword },
                sshHostFp = sshHostFp,
                onSshHostFpChange = { sshHostFp = it },
                onSaveReverseSsh = {
                    controller.saveReverseSshConfig(buildReverseSshConfig())
                    copiedNotice = "已保存反向 SSH 配置"
                    activeConfigSheet = null
                },
                onSaveAndStartReverseSsh = {
                    controller.saveAndStartReverseSsh(buildReverseSshConfig())
                    activeConfigSheet = null
                },
                onClearReverseSsh = {
                    controller.clearReverseSshConfig()
                    copiedNotice = "已清空反向 SSH 凭据"
                    activeConfigSheet = null
                },
            )
        }
    }

    // 抽屉 2：扫码配对抽屉
    if (showPairingSheet) {
        ModalBottomSheet(
            onDismissRequest = { showPairingSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            PairingSheetContent(
                uiState = uiState,
                controller = controller,
                summaries = summaries,
                strings = strings,
                onCopyText = copyText,
                onOpenDocs = { section ->
                    showPairingSheet = false
                    onOpenDocs(section)
                },
            )
        }
    }

    // 抽屉 3：已授权桌面端与活跃租约抽屉
    if (showClientsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showClientsSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            ClientsAndLeasesSheetContent(
                uiState = uiState,
                controller = controller,
                strings = strings,
            )
        }
    }

    // 抽屉 4：本机 MCP (DSH Go / Termux) 一键接入抽屉
    if (showLocalMcpSheet) {
        ModalBottomSheet(
            onDismissRequest = { showLocalMcpSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            LocalMcpSheetContent(
                uiState = uiState,
                controller = controller,
                remoteSummaries = remoteSummaries,
                semanticColors = semanticColors,
                onCopyText = copyText,
                onOpenDocs = { section ->
                    showLocalMcpSheet = false
                    onOpenDocs(section)
                },
            )
        }
    }
}

@Composable
private fun ActiveConnectionCard(
    uiState: BridgeUiState,
    controller: BridgeController,
    primaryMode: PrimaryConnectionMode,
    lanSummary: TunnelChannelSummary,
    remoteSummaries: List<TunnelChannelSummary>,
    strings: AppStrings,
    semanticColors: ChannelSemanticColors,
    onCopyText: (String, String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onOpenLanSettings: () -> Unit,
    onOpenPairing: () -> Unit,
    onOpenLocalMcp: () -> Unit,
    onOpenClients: () -> Unit,
) {
    val (headlineDot, headlineText) = when (primaryMode.kind) {
        PrimaryModeKind.REMOTE_ACTIVE -> {
            val names = primaryMode.activeRemoteIds.joinToString(" + ") { channelShortName(it) }
            semanticColors.runningDot to "远程已就绪 · $names"
        }
        PrimaryModeKind.REMOTE_STARTING -> {
            val names = primaryMode.startingRemoteIds.joinToString(" + ") { channelShortName(it) }
            semanticColors.startingDot to "远程连接中 · $names"
        }
        PrimaryModeKind.LOCAL_ONLY -> semanticColors.runningDot to "仅本地直连 · LAN / ADB"
        PrimaryModeKind.STOPPED -> semanticColors.stoppedDot to strings.bannerBridgeOffline
    }

    val activeRemotes = remember(remoteSummaries) {
        remoteSummaries.filter { it.runBadge == ChannelRunBadge.RUNNING && it.endpoint.isNotBlank() }
    }
    val tailnetAuthUrl = uiState.daemonStatus?.tailnet?.authUrl.orEmpty()
    val lastAccess = uiState.lastClientAccess
    val nowMs by produceState(initialValue = System.currentTimeMillis(), key1 = lastAccess) {
        while (lastAccess != null && System.currentTimeMillis() - lastAccess.atMs < 600_000L) {
            value = System.currentTimeMillis()
            delay(15_000L)
        }
        value = System.currentTimeMillis()
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (uiState.serverRunning) {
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
            // 第一行：唯一主模式标题 + 网关总开关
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
                    Box(
                        modifier = Modifier
                            .size(11.dp)
                            .clip(CircleShape)
                            .background(headlineDot),
                    )
                    Column {
                        Text(
                            text = headlineText,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${uiState.nodeName} · 127.0.0.1:${controller.bridgeConfig.port}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Switch(
                    checked = uiState.serverRunning,
                    onCheckedChange = { enabled ->
                        if (enabled) controller.startBridge() else controller.stopBridge()
                    },
                )
            }

            // 第二块：当前可用入口明细（仅网关开启或存在授权链接时展开）
            if (uiState.serverRunning || activeRemotes.isNotEmpty() || tailnetAuthUrl.isNotBlank()) {
                HorizontalDivider()

                // 活跃远程入口（每条 1 行）
                activeRemotes.forEach { remote ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = channelShortName(remote.id),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = remote.endpoint,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(
                            onClick = { onCopyText(channelShortName(remote.id), remote.endpoint) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        ) {
                            Text("复制")
                        }
                    }
                }

                // Tailnet 待浏览器授权提示（仅待登录时出现 1 行）
                if (tailnetAuthUrl.isNotBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Tailnet 待授权",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = { onOpenUrl(tailnetAuthUrl) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            ) {
                                Text("打开授权")
                            }
                            TextButton(
                                onClick = { onCopyText("Tailnet 授权链接", tailnetAuthUrl) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            ) {
                                Text("复制")
                            }
                        }
                    }
                }

                // 本地入口浓缩 1 行
                val localLine = if (uiState.lanTlsEnabled && lanSummary.endpoint.isNotBlank()) {
                    "本地：ADB · LAN (${lanSummary.endpoint.removePrefix("https://")})"
                } else {
                    "本地：ADB 就绪" + if (uiState.lanTlsEnabled) " · LAN TLS" else " · LAN 已关"
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = localLine,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onOpenLanSettings,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Text("LAN")
                    }
                }

                // 最近桌面接入实时联动（仅 10 分钟内有接入时占 1 行）
                if (lastAccess != null && (nowMs - lastAccess.atMs) in 0L..600_000L) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "最近接入：${lastAccess.clientName} · 经 ${channelDisplayLabel(lastAccess.channel)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = formatRelativeAccessTime(nowMs, lastAccess.atMs),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.78f),
                            )
                        }
                    }
                }

                // 路由优先级一句话解惑
                Text(
                    text = "桌面 espbridge 默认优先本地 (ADB/LAN)，跨网自动走远程隧道（--via 可指定）。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // 第三行：扫码配对 + 本机 MCP + 已授权设备（按需弹抽屉）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledTonalButton(
                    onClick = onOpenPairing,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 6.dp),
                ) {
                    Text(
                        text = strings.tunnelActionPairNow,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                FilledTonalButton(
                    onClick = onOpenLocalMcp,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 6.dp),
                ) {
                    Text(
                        text = "本机 MCP",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val clientBtnLabel = if (uiState.activeLeases.isNotEmpty()) {
                    "已授权(${uiState.clients.size})·锁"
                } else {
                    "已授权 (${uiState.clients.size})"
                }
                OutlinedButton(
                    onClick = onOpenClients,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 6.dp),
                ) {
                    Text(
                        text = clientBtnLabel,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun RemoteTunnelCompactRow(
    summary: TunnelChannelSummary,
    tailnetAuthUrl: String,
    strings: AppStrings,
    semanticColors: ChannelSemanticColors,
    onOpenConfig: () -> Unit,
    onToggle: (Boolean) -> Unit,
) {
    val isChecked = summary.runBadge == ChannelRunBadge.RUNNING || summary.runBadge == ChannelRunBadge.STARTING
    val dotColor = when (summary.runBadge) {
        ChannelRunBadge.RUNNING -> semanticColors.runningDot
        ChannelRunBadge.STARTING -> semanticColors.startingDot
        ChannelRunBadge.ERROR -> semanticColors.errorDot
        ChannelRunBadge.STOPPED -> semanticColors.stoppedDot
    }

    val (cfgBg, cfgFg, cfgText) = when (summary.configBadge) {
        ChannelConfigBadge.ZERO_CONFIG -> Triple(
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurfaceVariant,
            strings.tunnelConfigZero,
        )
        ChannelConfigBadge.CONFIGURED -> Triple(
            semanticColors.configuredBg,
            semanticColors.configuredFg,
            strings.tunnelConfigReady,
        )
        ChannelConfigBadge.UNCONFIGURED -> Triple(
            semanticColors.unconfiguredBg,
            semanticColors.unconfiguredFg,
            strings.tunnelConfigMissing,
        )
    }

    val subtitleText = when (summary.runBadge) {
        ChannelRunBadge.RUNNING -> summary.endpoint.ifBlank { summary.configSummary }
        ChannelRunBadge.STARTING -> if (tailnetAuthUrl.isNotBlank()) "等待浏览器授权..." else "正在建立连接..."
        ChannelRunBadge.ERROR -> summary.errorDetail.ifBlank { "启动异常，请点配置排查" }
        ChannelRunBadge.STOPPED -> summary.configSummary
    }
    val subtitleColor = if (summary.runBadge == ChannelRunBadge.ERROR) {
        semanticColors.errorDot
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Text(
                    text = channelShortName(summary.id),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                Surface(color = cfgBg, shape = RoundedCornerShape(6.dp)) {
                    Text(
                        text = cfgText,
                        style = MaterialTheme.typography.labelSmall,
                        color = cfgFg,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
            }
            Text(
                text = subtitleText,
                style = MaterialTheme.typography.bodySmall,
                color = subtitleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        TextButton(
            onClick = onOpenConfig,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
        ) {
            Text("配置")
        }
        Switch(
            checked = isChecked,
            onCheckedChange = onToggle,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChannelConfigSheetContent(
    summary: TunnelChannelSummary,
    uiState: BridgeUiState,
    controller: BridgeController,
    strings: AppStrings,
    semanticColors: ChannelSemanticColors,
    onCopyText: (String, String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onDismiss: () -> Unit,
    // Tailnet
    tsHostname: String,
    onTsHostnameChange: (String) -> Unit,
    tsControlUrl: String,
    onTsControlUrlChange: (String) -> Unit,
    tsAuthKey: String,
    onTsAuthKeyChange: (String) -> Unit,
    tsShowAuthKey: Boolean,
    onToggleTsShowAuthKey: () -> Unit,
    onSaveTailnet: () -> Unit,
    onSaveAndStartTailnet: () -> Unit,
    onClearTailnet: () -> Unit,
    // Cloudflare
    cfMode: String,
    onCfModeChange: (String) -> Unit,
    cfToken: String,
    onCfTokenChange: (String) -> Unit,
    cfDomain: String,
    onCfDomainChange: (String) -> Unit,
    cfShowToken: Boolean,
    onToggleCfShowToken: () -> Unit,
    cfShowLogs: Boolean,
    onToggleCfShowLogs: () -> Unit,
    onSaveCloudflared: () -> Unit,
    onSaveAndStartCloudflared: () -> Unit,
    onClearCloudflared: () -> Unit,
    // Reverse SSH
    sshServer: String,
    onSshServerChange: (String) -> Unit,
    sshUser: String,
    onSshUserChange: (String) -> Unit,
    sshBind: String,
    onSshBindChange: (String) -> Unit,
    sshAuthMode: String,
    onSshAuthModeChange: (String) -> Unit,
    sshPrivKey: String,
    onSshPrivKeyChange: (String) -> Unit,
    sshPassword: String,
    onSshPasswordChange: (String) -> Unit,
    sshShowPassword: Boolean,
    onToggleSshShowPassword: () -> Unit,
    sshHostFp: String,
    onSshHostFpChange: (String) -> Unit,
    onSaveReverseSsh: () -> Unit,
    onSaveAndStartReverseSsh: () -> Unit,
    onClearReverseSsh: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 抽屉标题 + 状态徽标
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = channelFullTitle(summary.id),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            RunBadgePill(summary.runBadge, strings, semanticColors)
        }

        if (summary.errorDetail.isNotBlank()) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = summary.errorDetail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }

        when (summary.id) {
            TunnelChannelId.LAN -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("LAN TLS 1.3 + mDNS 广播", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "同一 Wi-Fi 下自动广播 _espbridge._tcp 并使用自签名 TLS 加密。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = uiState.lanTlsEnabled,
                        onCheckedChange = { controller.setLanTlsEnabled(it) },
                    )
                }
                if (summary.endpoint.isNotBlank()) {
                    OutlinedTextField(
                        value = summary.endpoint,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("局域网 HTTPS 地址") },
                        trailingIcon = {
                            TextButton(onClick = { onCopyText("LAN 地址", summary.endpoint) }) {
                                Text("复制")
                            }
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (uiState.certSha256.isNotBlank()) {
                    OutlinedTextField(
                        value = uiState.certSha256,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("证书 SHA-256 指纹") },
                        trailingIcon = {
                            TextButton(onClick = { onCopyText("TLS 指纹", uiState.certSha256) }) {
                                Text("复制")
                            }
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                OutlinedButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                    Text(strings.actionClose)
                }
            }

            TunnelChannelId.ADB -> {
                OutlinedButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                    Text(strings.actionClose)
                }
            }

            TunnelChannelId.TAILNET -> {
                val tsDaemon = uiState.daemonStatus?.tailnet
                val savedTs = uiState.tailnetConfig
                val displayDns = tsDaemon?.dnsName.orEmpty().ifBlank { savedTs.lastDnsName }
                val displayIps = tsDaemon?.tailscaleIps?.takeIf { it.isNotEmpty() } ?: savedTs.lastIps
                val displayEp = summary.endpoint.ifBlank { savedTs.lastEndpoint }
                val hasSavedInfo = (tsDaemon?.running == true) ||
                    uiState.tailnetHasLocalLogin ||
                    displayDns.isNotBlank() ||
                    displayEp.isNotBlank() ||
                    savedTs.controlUrl.isNotBlank() ||
                    savedTs.authKey.isNotBlank()

                if (hasSavedInfo) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            val titleText = when {
                                tsDaemon?.running == true -> "运行中 · ${tsDaemon.backendState}"
                                uiState.tailnetHasLocalLogin || displayDns.isNotBlank() -> "已登录 · 本地凭据已保存"
                                savedTs.controlUrl.isNotBlank() -> "已配置自建 Headscale"
                                else -> "已配置 Auth Key"
                            }
                            Text(
                                text = titleText,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            if (displayEp.isNotBlank()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = displayEp,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(
                                        onClick = { onCopyText("Tailnet 地址", displayEp) },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                    ) {
                                        Text("复制")
                                    }
                                }
                            }
                            if (displayDns.isNotBlank()) {
                                Text("DNS: $displayDns", style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                            }
                            if (displayIps.isNotEmpty()) {
                                Text("IP: ${displayIps.joinToString(", ")}", style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                            }
                            if (savedTs.controlUrl.isNotBlank()) {
                                Text("控制面: ${savedTs.controlUrl}", style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                            }
                        }
                    }
                }
                val authUrl = tsDaemon?.authUrl.orEmpty()
                if (authUrl.isNotBlank()) {
                    Button(onClick = { onOpenUrl(authUrl) }, modifier = Modifier.fillMaxWidth()) {
                        Text("打开浏览器完成 Tailnet 登录授权")
                    }
                }
                OutlinedTextField(
                    value = tsHostname,
                    onValueChange = onTsHostnameChange,
                    label = { Text("节点主机名 (Hostname)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = tsControlUrl,
                    onValueChange = onTsControlUrlChange,
                    label = { Text("Control URL（留空=官方，可填 Headscale）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = tsAuthKey,
                    onValueChange = onTsAuthKeyChange,
                    label = { Text("Auth Key（可选，留空走浏览器登录）") },
                    visualTransformation = if (tsShowAuthKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        TextButton(onClick = onToggleTsShowAuthKey) {
                            Text(if (tsShowAuthKey) strings.tunnelHideSecret else strings.tunnelShowSecret)
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                SheetConfigActionRow(
                    strings = strings,
                    onSaveAndStart = onSaveAndStartTailnet,
                    onSave = onSaveTailnet,
                    onClear = onClearTailnet,
                )
            }

            TunnelChannelId.CLOUDFLARED -> {
                val savedCf = uiState.cloudflaredConfig
                val displayEp = summary.endpoint.ifBlank { savedCf.lastEndpoint }
                val hasSavedCf = (savedCf.mode == "named" && savedCf.tunnelToken.isNotBlank()) || displayEp.isNotBlank()
                if (hasSavedCf) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            val modeTag = if (savedCf.mode == "named") {
                                "已保存 · Named (${savedCf.customDomain.ifBlank { "Token 已配置" }})"
                            } else {
                                "上次 Quick 临时地址"
                            }
                            Text(
                                text = modeTag,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            if (displayEp.isNotBlank()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = displayEp,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(
                                        onClick = { onCopyText("Cloudflare 地址", displayEp) },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                    ) {
                                        Text("复制")
                                    }
                                }
                            }
                        }
                    }
                }

                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = cfMode != "named",
                        onClick = { onCfModeChange("quick") },
                        label = { Text("Quick (临时免配置)") },
                    )
                    FilterChip(
                        selected = cfMode == "named",
                        onClick = { onCfModeChange("named") },
                        label = { Text("Named (自有域名)") },
                    )
                }
                if (cfMode == "named") {
                    Text(
                        text = "Zero Trust 指向 http://127.0.0.1:${controller.bridgeConfig.port}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = cfToken,
                        onValueChange = onCfTokenChange,
                        label = { Text("Cloudflare Tunnel Token") },
                        visualTransformation = if (cfShowToken) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            TextButton(onClick = onToggleCfShowToken) {
                                Text(if (cfShowToken) strings.tunnelHideSecret else strings.tunnelShowSecret)
                            }
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = cfDomain,
                        onValueChange = onCfDomainChange,
                        label = { Text("绑定域名（如 esp32.example.com）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Text(
                        text = "免账号生成临时 *.trycloudflare.com 地址",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                SheetConfigActionRow(
                    strings = strings,
                    onSaveAndStart = onSaveAndStartCloudflared,
                    onSave = onSaveCloudflared,
                    onClear = onClearCloudflared,
                )

                if (uiState.cloudflaredLogs.isNotEmpty()) {
                    TextButton(onClick = onToggleCfShowLogs) {
                        Text(
                            if (cfShowLogs) {
                                "收起诊断日志 (${uiState.cloudflaredLogs.size})"
                            } else {
                                "查看最近诊断日志 (${uiState.cloudflaredLogs.size})"
                            },
                        )
                    }
                    AnimatedVisibility(visible = cfShowLogs) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = uiState.cloudflaredLogs.joinToString("\n"),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }
                }
            }

            TunnelChannelId.REVERSE_SSH -> {
                val sshDaemon = uiState.daemonStatus?.ssh
                val savedSsh = uiState.reverseSshConfig
                val displayBind = sshDaemon?.remoteBindAddr.orEmpty().ifBlank { savedSsh.remoteBindAddr }
                val displayFp = sshDaemon?.remoteHostFingerprint.orEmpty().ifBlank { savedSsh.lastHostFingerprint }
                val hasSavedSsh = savedSsh.serverAddr.isNotBlank() ||
                    savedSsh.lastConnectedEndpoint.isNotBlank() ||
                    displayFp.isNotBlank() ||
                    (sshDaemon?.connected == true)

                if (hasSavedSsh) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            val titleText = if (sshDaemon?.connected == true) {
                                "已连接 · ${savedSsh.user}@${savedSsh.serverAddr}"
                            } else if (savedSsh.serverAddr.isNotBlank()) {
                                val authKind = if (savedSsh.privateKeyPem.isNotBlank()) "私钥" else if (savedSsh.password.isNotBlank()) "密码" else "未填凭据"
                                "已保存 · ${savedSsh.user}@${savedSsh.serverAddr} ($authKind)"
                            } else {
                                "上次连接信息"
                            }
                            Text(
                                text = titleText,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            if (displayBind.isNotBlank()) {
                                Text("远端绑定: $displayBind", style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                            }
                            if (savedSsh.lastConnectedEndpoint.isNotBlank()) {
                                Text("隧道路径: ${savedSsh.lastConnectedEndpoint}", style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                            }
                            if (displayFp.isNotBlank()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "指纹: $displayFp",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(
                                        onClick = { onCopyText("SSH 主机指纹", displayFp) },
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                    ) {
                                        Text("复制")
                                    }
                                    if (sshHostFp != displayFp) {
                                        TextButton(
                                            onClick = { onSshHostFpChange(displayFp) },
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                        ) {
                                            Text("填入")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = sshServer,
                    onValueChange = onSshServerChange,
                    label = { Text("SSH 服务器地址（如 vps.example.com:22）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = sshUser,
                        onValueChange = onSshUserChange,
                        label = { Text("用户名") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = sshBind,
                        onValueChange = onSshBindChange,
                        label = { Text("远端绑定地址") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }

                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = sshAuthMode == "key",
                        onClick = { onSshAuthModeChange("key") },
                        label = { Text("私钥 PEM 认证") },
                    )
                    FilterChip(
                        selected = sshAuthMode == "password",
                        onClick = { onSshAuthModeChange("password") },
                        label = { Text("密码认证") },
                    )
                }

                if (sshAuthMode == "key") {
                    OutlinedTextField(
                        value = sshPrivKey,
                        onValueChange = onSshPrivKeyChange,
                        label = { Text("Ed25519 / RSA 私钥 PEM（无密码口令）") },
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    OutlinedTextField(
                        value = sshPassword,
                        onValueChange = onSshPasswordChange,
                        label = { Text("SSH 登录密码") },
                        visualTransformation = if (sshShowPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            TextButton(onClick = onToggleSshShowPassword) {
                                Text(if (sshShowPassword) strings.tunnelHideSecret else strings.tunnelShowSecret)
                            }
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                OutlinedTextField(
                    value = sshHostFp,
                    onValueChange = onSshHostFpChange,
                    label = { Text("主机 SHA256 指纹（可选 Pinning）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                SheetConfigActionRow(
                    strings = strings,
                    onSaveAndStart = onSaveAndStartReverseSsh,
                    onSave = onSaveReverseSsh,
                    onClear = onClearReverseSsh,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SheetConfigActionRow(
    strings: AppStrings,
    onSaveAndStart: () -> Unit,
    onSave: () -> Unit,
    onClear: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = onSaveAndStart, modifier = Modifier.fillMaxWidth()) {
            Text("保存并启动")
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onSave) {
                Text(strings.tunnelActionSave)
            }
            TextButton(onClick = onClear) {
                Text(strings.tunnelActionClear, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PairingSheetContent(
    uiState: BridgeUiState,
    controller: BridgeController,
    summaries: List<TunnelChannelSummary>,
    strings: AppStrings,
    onCopyText: (String, String) -> Unit,
    onOpenDocs: (String) -> Unit,
) {
    val activeEndpoints = remember(summaries, uiState.serverRunning) {
        if (!uiState.serverRunning) {
            emptyList()
        } else {
            summaries.filter { it.runBadge == ChannelRunBadge.RUNNING && it.endpoint.isNotBlank() }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(strings.tunnelPairTitle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(
            text = strings.tunnelPairHint,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (activeEndpoints.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                activeEndpoints.forEach { ep ->
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(6.dp)) {
                        Text(
                            text = channelShortName(ep.id),
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }
            }
        }

        Button(
            enabled = uiState.serverRunning,
            onClick = { controller.generatePairingSession() },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (uiState.activePairing == null) strings.tunnelGenerateUri else "重新生成配对 URI")
        }

        uiState.activePairing?.let { pairing ->
            val cliCmd = "espbridge pair \"${pairing.uri}\""
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                QrCodeImage(content = pairing.uri, sizeDp = 180.dp)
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
                    .padding(10.dp),
            )
            OutlinedButton(
                onClick = { onCopyText(strings.tunnelPairTitle, cliCmd) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(strings.tunnelCopyCommand)
            }
        }
        TextButton(
            onClick = { onOpenDocs("skill") },
            modifier = Modifier.align(Alignment.CenterHorizontally),
        ) {
            Text("查看桌面 CLI 与 Agent Skills 文档")
        }
    }
}

@Composable
private fun ClientsAndLeasesSheetContent(
    uiState: BridgeUiState,
    controller: BridgeController,
    strings: AppStrings,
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
            text = "${strings.tunnelClientsSectionTitle} (${uiState.clients.size})",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )

        if (uiState.activeLeases.isNotEmpty()) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("设备独占租约", style = MaterialTheme.typography.labelLarge)
                    uiState.activeLeases.values.forEach { lease ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("设备 #${lease.deviceId} -> ${lease.ownerName}", style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { controller.forceReleaseLease(lease.deviceId) }) {
                                Text("强制释放", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }

        if (uiState.clients.isEmpty()) {
            Text(
                text = strings.tunnelNoClientsHint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            uiState.clients.forEach { client ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(client.name, style = MaterialTheme.typography.titleSmall)
                                if (client.lastChannel.isNotBlank()) {
                                    Text(
                                        text = "最近通道：${channelDisplayLabel(client.lastChannel)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                            TextButton(onClick = { controller.revokeClient(client.clientId) }) {
                                Text("吊销", color = MaterialTheme.colorScheme.error)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = client.scope == BridgePermissionScope.MONITOR_ONLY.cliValue,
                                onClick = {
                                    controller.updateClientScope(client.clientId, BridgePermissionScope.MONITOR_ONLY)
                                },
                                label = { Text("仅监控") },
                            )
                            FilterChip(
                                selected = client.scope == BridgePermissionScope.FULL_CONTROL.cliValue,
                                onClick = {
                                    controller.updateClientScope(client.clientId, BridgePermissionScope.FULL_CONTROL)
                                },
                                label = { Text("完全控制") },
                            )
                        }
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LocalMcpSheetContent(
    uiState: BridgeUiState,
    controller: BridgeController,
    remoteSummaries: List<TunnelChannelSummary>,
    semanticColors: ChannelSemanticColors,
    onCopyText: (String, String) -> Unit,
    onOpenDocs: (String) -> Unit,
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var showToken by remember { mutableStateOf(false) }
    var confirmRotate by remember { mutableStateOf(false) }
    var expandJson by remember { mutableStateOf(false) }

    val port = controller.bridgeConfig.port
    val localMcpUrl = "http://127.0.0.1:$port/mcp"
    val token = uiState.localMcpToken
    val maskedToken = remember(token) {
        if (token.length <= 16) "••••••••••••••••"
        else token.take(10) + "••••" + token.takeLast(4)
    }
    val activeRemoteMcpUrls = remember(remoteSummaries) {
        remoteSummaries
            .filter { it.runBadge == ChannelRunBadge.RUNNING && it.endpoint.startsWith("http") }
            .map { summary -> summary.id to "${summary.endpoint.trimEnd('/')}/mcp" }
    }
    val mcpClientJson = remember(localMcpUrl, token) {
        """
        {
          "mcpServers": {
            "espbridge-android": {
              "type": "http",
              "url": "$localMcpUrl",
              "headers": {
                "Authorization": "Bearer $token"
              }
            }
          }
        }
        """.trimIndent()
    }
    val termuxInstallCmd = remember(port, token) {
        """curl -fsSL -H "Authorization: Bearer $token" http://127.0.0.1:$port/v1/cli/install.sh | sh"""
    }
    val agentPrompt = remember(localMcpUrl, token, activeRemoteMcpUrls) {
        buildString {
            appendLine("请接入并使用当前手机上的 ESP322Android 原生 MCP 服务控制 USB-OTG 连接的 ESP32 开发板：")
            appendLine("- MCP 传输方式：Streamable HTTP（type: http）")
            appendLine("- 本机端点：$localMcpUrl")
            activeRemoteMcpUrls.forEach { (chId, remoteUrl) ->
                appendLine("- 远程端点（${channelShortName(chId)}）：$remoteUrl")
            }
            appendLine("- 请求头：Authorization: Bearer $token")
            appendLine()
            appendLine("可用工具（10 项，单设备时可省略 deviceId）：")
            appendLine("- 感知与只读：node_status, list_devices, probe_chip, read_partitions, read_serial_until")
            appendLine("- 控制与烧录：send_serial_frame（支持文本/HEX/CRC 帧及 readAfterMs 回读）, reset_device, dump_flash, erase_flash, flash_blobs")
            appendLine()
            append("安全规范：1) 烧录或擦除前先调用 probe_chip 与 read_partitions 核对；2) 固件通过 flash_blobs 的 regions[].dataBase64 直接传入，无需跨应用文件路径；3) 全片擦除 eraseAll=true 必须显式传 confirm=true。")
        }
    }

    LaunchedEffect(confirmRotate) {
        if (confirmRotate) {
            delay(3500L)
            confirmRotate = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 18.dp, vertical = 6.dp)
            .padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 顶部标题 + 语境跳转文档入口
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "本机 MCP 接入",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            TextButton(
                onClick = { onOpenDocs(if (selectedTab == 0) "skill" else "termux") },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text("文档 →", maxLines = 1)
            }
        }

        // 服务状态 + 单行权限切换条
        if (!uiState.serverRunning) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "网关未启动，127.0.0.1:$port 未监听",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = { controller.startBridge() },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    ) {
                        Text("启动网关")
                    }
                }
            }
        } else {
            val isFullControl = uiState.localMcpScope == BridgePermissionScope.FULL_CONTROL.cliValue
            Surface(
                color = semanticColors.configuredBg,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(semanticColors.runningDot),
                    )
                    Text(
                        text = "127.0.0.1:$port · 就绪",
                        style = MaterialTheme.typography.labelMedium,
                        color = semanticColors.configuredFg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = {
                            val next = if (isFullControl) BridgePermissionScope.MONITOR_ONLY else BridgePermissionScope.FULL_CONTROL
                            controller.updateLocalMcpScope(next)
                        },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                    ) {
                        Text(
                            text = if (isFullControl) "权限: 完全控制 ⇄" else "权限: 仅监控 ⇄",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        // 极简 Token 单行条（左令牌，右 3 个轻文字操作）
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = if (token.isBlank()) "生成中..." else if (showToken) token else maskedToken,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    maxLines = if (showToken) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    enabled = token.isNotBlank(),
                    onClick = { onCopyText("本机 Token", token) },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text("复制", maxLines = 1)
                }
                TextButton(
                    onClick = { showToken = !showToken },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(if (showToken) "隐藏" else "显示", maxLines = 1)
                }
                TextButton(
                    onClick = {
                        if (confirmRotate) {
                            controller.rotateLocalMcpToken()
                            confirmRotate = false
                        } else {
                            confirmRotate = true
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = if (confirmRotate) "确认" else "重置",
                        color = if (confirmRotate) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                    )
                }
            }
        }

        // 本地 Agent / Termux 场景分页
        PrimaryTabRow(selectedTabIndex = selectedTab) {
            Tab(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                text = { Text("本地 Agent", maxLines = 1) },
            )
            Tab(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                text = { Text("Termux", maxLines = 1) },
            )
        }

        if (selectedTab == 0) {
            // 本地 Agent（DSH Go / 同机 Agent）：直接展示开箱即用的提示词
            Text(
                text = "直接发给本地 Agent / DSH Go 的提示词",
                style = MaterialTheme.typography.labelLarge,
            )
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                SelectionContainer {
                    Text(
                        text = agentPrompt,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
            Button(
                enabled = token.isNotBlank(),
                onClick = { onCopyText("Agent 提示词", agentPrompt) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("复制 Agent 提示词", maxLines = 1)
            }

            // 可折叠 MCP JSON 配置（DSH Go / 通用 HTTP MCP 客户端按需展开）
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { expandJson = !expandJson }
                            .padding(vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "MCP 客户端 JSON 配置（mcpServers）",
                            style = MaterialTheme.typography.labelMedium,
                        )
                        Text(
                            text = if (expandJson) "收起 ▲" else "展开 ▾",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    AnimatedVisibility(visible = expandJson) {
                        Column(
                            modifier = Modifier.padding(top = 4.dp, bottom = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SelectionContainer {
                                Text(
                                    text = mcpClientJson,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(8.dp))
                                        .padding(10.dp),
                                )
                            }
                            OutlinedButton(
                                enabled = token.isNotBlank(),
                                onClick = { onCopyText("MCP 客户端 JSON", mcpClientJson) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("复制 JSON", maxLines = 1)
                            }
                        }
                    }
                }
            }

            TextButton(
                onClick = { onOpenDocs("skill") },
                modifier = Modifier.align(Alignment.CenterHorizontally),
            ) {
                Text("查看完整 Agent SKILL.md 与工具参数 →")
            }
        } else {
            // Termux：展示可执行命令与关键参数说明
            TermuxCommandCard(
                title = "1. 一键离线安装并绑定",
                paramHint = "免外网从手机网关拉取 ARM64 espbridge 到 \$PREFIX/bin 并完成 pair-local",
                command = termuxInstallCmd,
                enabled = token.isNotBlank(),
                onCopy = { onCopyText("Termux 安装命令", termuxInstallCmd) },
            )
            TermuxCommandCard(
                title = "2. 探测设备与芯片信息",
                paramHint = "参数：--via local 走本机回环 | devices 列设备 | info 探测 | --json 结构化 | --lang en-US 切英文",
                command = "espbridge --via local info --json",
                enabled = true,
                onCopy = { onCopyText("探测命令", "espbridge --via local info --json") },
            )
            TermuxCommandCard(
                title = "3. 刷写固件镜像",
                paramHint = "参数：--idf-build <目录> 自动解析分区 | --bin 0x10000:app.bin 单文件 | --baud 速率 | --verify 校验 | --force 抢占锁",
                command = "espbridge --via local flash --idf-build ./build --baud 921600",
                enabled = true,
                onCopy = { onCopyText("刷写命令", "espbridge --via local flash --idf-build ./build --baud 921600") },
            )
            TermuxCommandCard(
                title = "4. 虚拟串口桥（PTY + RFC 2217）",
                paramHint = "参数：--pty 免 Root 软链供 picocom | --rfc2217 供 esptool/idf.py | --no-tui 纯日志 | q 退出释锁",
                command = "espbridge --via local serial-bridge --pty ~/ttyESP0 --rfc2217 127.0.0.1:4000",
                enabled = true,
                onCopy = { onCopyText("串口桥命令", "espbridge --via local serial-bridge --pty ~/ttyESP0 --rfc2217 127.0.0.1:4000") },
            )
            val envCmd = "ESPBRIDGE_TOKEN=$token espbridge --via local devices --json"
            TermuxCommandCard(
                title = "5. 环境变量免配置方式",
                paramHint = "无需 ~/.espbridge/config.json，适合容器、脚本与临时会话",
                command = envCmd,
                enabled = token.isNotBlank(),
                onCopy = { onCopyText("环境变量命令", envCmd) },
            )

            TextButton(
                onClick = { onOpenDocs("termux") },
                modifier = Modifier.align(Alignment.CenterHorizontally),
            ) {
                Text("查看 Termux 与串口桥完整文档 →")
            }
        }
    }
}

@Composable
private fun TermuxCommandCard(
    title: String,
    paramHint: String,
    command: String,
    enabled: Boolean,
    onCopy: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    enabled = enabled,
                    onClick = onCopy,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) {
                    Text("复制", maxLines = 1)
                }
            }
            Text(
                text = paramHint,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SelectionContainer {
                Text(
                    text = command,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(8.dp))
                        .padding(8.dp),
                )
            }
        }
    }
}

@Composable
private fun RunBadgePill(
    badge: ChannelRunBadge,
    strings: AppStrings,
    semanticColors: ChannelSemanticColors,
) {
    val (dotColor, label) = when (badge) {
        ChannelRunBadge.RUNNING -> semanticColors.runningDot to strings.tunnelStatusRunning
        ChannelRunBadge.STARTING -> semanticColors.startingDot to strings.tunnelStatusStarting
        ChannelRunBadge.ERROR -> semanticColors.errorDot to strings.tunnelStatusError
        ChannelRunBadge.STOPPED -> semanticColors.stoppedDot to strings.tunnelStatusStopped
    }
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Text(text = label, style = MaterialTheme.typography.labelSmall)
        }
    }
}

private fun channelShortName(id: TunnelChannelId): String = when (id) {
    TunnelChannelId.LAN -> "LAN 局域网"
    TunnelChannelId.ADB -> "ADB"
    TunnelChannelId.TAILNET -> "Tailnet"
    TunnelChannelId.CLOUDFLARED -> "Cloudflare"
    TunnelChannelId.REVERSE_SSH -> "反向 SSH"
}

private fun channelDisplayLabel(channel: String): String = when (channel.lowercase()) {
    "adb" -> "ADB"
    "lan" -> "LAN 局域网"
    "tailnet" -> "Tailnet"
    "cloudflared" -> "Cloudflare"
    "ssh" -> "反向 SSH"
    "mcp-local" -> "MCP 本机"
    "mcp" -> "MCP"
    "local" -> "本机 CLI"
    "cli-local" -> "本机 CLI"
    "direct" -> "直连"
    else -> channel.uppercase()
}

private fun formatRelativeAccessTime(nowMs: Long, atMs: Long): String {
    val diffSec = ((nowMs - atMs) / 1000L).coerceAtLeast(0L)
    return when {
        diffSec < 15L -> "刚刚"
        diffSec < 60L -> "${diffSec}秒前"
        else -> "${diffSec / 60L}分钟前"
    }
}

private fun channelFullTitle(id: TunnelChannelId): String = when (id) {
    TunnelChannelId.LAN -> "LAN 局域网直连设置"
    TunnelChannelId.ADB -> "USB ADB 调试桥"
    TunnelChannelId.TAILNET -> "Tailnet / Headscale 配置"
    TunnelChannelId.CLOUDFLARED -> "Cloudflare Tunnel 配置"
    TunnelChannelId.REVERSE_SSH -> "反向 SSH 隧道配置"
}
