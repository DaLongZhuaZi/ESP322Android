package com.esp32android.toolkit.ui.bridge

import com.esp32android.toolkit.core.tunnel.CloudflaredTunnelConfig
import com.esp32android.toolkit.core.tunnel.ReverseSshTunnelConfig
import com.esp32android.toolkit.core.tunnel.TailnetTunnelConfig
import com.esp32android.toolkit.core.tunnel.TunnelState

/**
 * 隧道页面支持的 5 类连接通道标识。
 */
enum class TunnelChannelId {
    LAN,
    ADB,
    TAILNET,
    CLOUDFLARED,
    REVERSE_SSH,
}

/**
 * 通道当前实时运行状态徽章。
 */
enum class ChannelRunBadge {
    RUNNING,
    STARTING,
    ERROR,
    STOPPED,
}

/**
 * 通道当前参数配置状态徽章。
 */
enum class ChannelConfigBadge {
    ZERO_CONFIG,
    CONFIGURED,
    UNCONFIGURED,
}

/**
 * 单个通道在 UI 矩阵与总览条中的汇总视图数据。
 */
data class TunnelChannelSummary(
    val id: TunnelChannelId,
    val runBadge: ChannelRunBadge,
    val configBadge: ChannelConfigBadge,
    val configSummary: String,
    val endpoint: String = "",
    val errorDetail: String = "",
)

/**
 * 根据网关与隧道实时状态，统一计算 5 个通道的「运行态 × 配置态 × 端点」三维摘要。
 */
fun evaluateChannelSummaries(
    uiState: BridgeUiState,
    bridgePort: Int = 48321,
): List<TunnelChannelSummary> {
    val lanSummary = buildLanSummary(uiState)
    val adbSummary = buildAdbSummary(uiState, bridgePort)
    val tailnetSummary = buildTailnetSummary(uiState)
    val cfSummary = buildCloudflaredSummary(uiState)
    val sshSummary = buildReverseSshSummary(uiState)
    return listOf(lanSummary, adbSummary, tailnetSummary, cfSummary, sshSummary)
}

/**
 * 返回所有正在运行或连接启动中的通道，用于顶部总览胶囊展示。
 */
fun runningChannelSummaries(summaries: List<TunnelChannelSummary>): List<TunnelChannelSummary> =
    summaries.filter { it.runBadge == ChannelRunBadge.RUNNING || it.runBadge == ChannelRunBadge.STARTING }

/**
 * 返回所有处于异常状态的通道，用于顶部异常提示栏直达定位。
 */
fun errorChannelSummaries(summaries: List<TunnelChannelSummary>): List<TunnelChannelSummary> =
    summaries.filter { it.runBadge == ChannelRunBadge.ERROR }

/**
 * 顶部主卡片展示的当前总体对外连接模式。
 */
enum class PrimaryModeKind {
    STOPPED,
    LOCAL_ONLY,
    REMOTE_STARTING,
    REMOTE_ACTIVE,
}

data class PrimaryConnectionMode(
    val kind: PrimaryModeKind,
    val activeRemoteIds: List<TunnelChannelId> = emptyList(),
    val startingRemoteIds: List<TunnelChannelId> = emptyList(),
)

private val REMOTE_CHANNEL_IDS = setOf(
    TunnelChannelId.TAILNET,
    TunnelChannelId.CLOUDFLARED,
    TunnelChannelId.REVERSE_SSH,
)

/**
 * 根据网关开关与 3 条远程隧道实时状态，计算出唯一明确的主连接模式。
 */
fun resolvePrimaryConnectionMode(
    uiState: BridgeUiState,
    summaries: List<TunnelChannelSummary>,
): PrimaryConnectionMode {
    val remoteSummaries = summaries.filter { it.id in REMOTE_CHANNEL_IDS }
    val activeRemoteIds = remoteSummaries
        .filter { it.runBadge == ChannelRunBadge.RUNNING }
        .map { it.id }
    val startingRemoteIds = remoteSummaries
        .filter { it.runBadge == ChannelRunBadge.STARTING }
        .map { it.id }

    return when {
        activeRemoteIds.isNotEmpty() -> PrimaryConnectionMode(
            kind = PrimaryModeKind.REMOTE_ACTIVE,
            activeRemoteIds = activeRemoteIds,
            startingRemoteIds = startingRemoteIds,
        )
        startingRemoteIds.isNotEmpty() -> PrimaryConnectionMode(
            kind = PrimaryModeKind.REMOTE_STARTING,
            startingRemoteIds = startingRemoteIds,
        )
        uiState.serverRunning -> PrimaryConnectionMode(kind = PrimaryModeKind.LOCAL_ONLY)
        else -> PrimaryConnectionMode(kind = PrimaryModeKind.STOPPED)
    }
}

private fun buildLanSummary(uiState: BridgeUiState): TunnelChannelSummary {
    val runBadge = if (!uiState.serverRunning || !uiState.lanTlsEnabled) {
        ChannelRunBadge.STOPPED
    } else {
        mapTunnelRunBadge(uiState.lanTlsState)
    }
    val summaryText = if (uiState.lanTlsEnabled) {
        if (uiState.nsdAdvertising) "TLS 1.3 + mDNS (广播中)" else "TLS 1.3 + mDNS"
    } else {
        "局域网 TLS 已关闭"
    }
    return TunnelChannelSummary(
        id = TunnelChannelId.LAN,
        runBadge = runBadge,
        configBadge = ChannelConfigBadge.ZERO_CONFIG,
        configSummary = summaryText,
        endpoint = (uiState.lanTlsState as? TunnelState.Running)?.endpoint.orEmpty(),
        errorDetail = (uiState.lanTlsState as? TunnelState.Error)?.message.orEmpty(),
    )
}

private fun buildAdbSummary(uiState: BridgeUiState, bridgePort: Int): TunnelChannelSummary {
    return TunnelChannelSummary(
        id = TunnelChannelId.ADB,
        runBadge = if (uiState.serverRunning) ChannelRunBadge.RUNNING else ChannelRunBadge.STOPPED,
        configBadge = ChannelConfigBadge.ZERO_CONFIG,
        configSummary = "USB ADB 转发 :$bridgePort",
        endpoint = "http://127.0.0.1:$bridgePort",
    )
}

private fun buildTailnetSummary(uiState: BridgeUiState): TunnelChannelSummary {
    val cfg = uiState.tailnetConfig
    val host = cfg.hostname.trim().ifBlank { "espbridge-android" }
    val hasControlUrl = cfg.controlUrl.isNotBlank()
    val hasAuthKey = cfg.authKey.isNotBlank()
    val hasCustomHost = cfg.hostname.isNotBlank() && cfg.hostname.trim() != "espbridge-android"
    val lastDns = cfg.lastDnsName.trim()
    val hasLoggedIn = uiState.tailnetHasLocalLogin || lastDns.isNotBlank() || cfg.lastEndpoint.isNotBlank()

    val configBadge = if (hasLoggedIn || hasControlUrl || hasAuthKey || hasCustomHost) {
        ChannelConfigBadge.CONFIGURED
    } else {
        ChannelConfigBadge.ZERO_CONFIG
    }

    val configSummary = when {
        hasControlUrl && lastDns.isNotBlank() -> "Headscale · $lastDns"
        hasControlUrl -> "Headscale · $host"
        lastDns.isNotBlank() -> "已登录 · $lastDns"
        uiState.tailnetHasLocalLogin -> "已登录 · $host"
        hasAuthKey -> "Auth Key · $host"
        hasCustomHost -> "Tailscale · $host"
        else -> "官方 Tailscale (浏览器登录)"
    }

    return TunnelChannelSummary(
        id = TunnelChannelId.TAILNET,
        runBadge = mapTunnelRunBadge(uiState.tailnetState),
        configBadge = configBadge,
        configSummary = configSummary,
        endpoint = (uiState.tailnetState as? TunnelState.Running)?.endpoint.orEmpty(),
        errorDetail = (uiState.tailnetState as? TunnelState.Error)?.message.orEmpty(),
    )
}

private fun buildCloudflaredSummary(uiState: BridgeUiState): TunnelChannelSummary {
    val cfg = uiState.cloudflaredConfig
    val isNamed = cfg.mode.equals("named", ignoreCase = true)
    val configBadge: ChannelConfigBadge
    val configSummary: String

    if (isNamed) {
        if (cfg.tunnelToken.isNotBlank()) {
            configBadge = ChannelConfigBadge.CONFIGURED
            val domain = cfg.customDomain.trim()
            configSummary = if (domain.isNotBlank()) "Named · $domain" else "Named · Token 已配置"
        } else {
            configBadge = ChannelConfigBadge.UNCONFIGURED
            configSummary = "Named · 缺少 Token"
        }
    } else {
        configBadge = ChannelConfigBadge.ZERO_CONFIG
        configSummary = "Quick · *.trycloudflare.com"
    }

    return TunnelChannelSummary(
        id = TunnelChannelId.CLOUDFLARED,
        runBadge = mapTunnelRunBadge(uiState.cloudflaredState),
        configBadge = configBadge,
        configSummary = configSummary,
        endpoint = (uiState.cloudflaredState as? TunnelState.Running)?.endpoint.orEmpty(),
        errorDetail = (uiState.cloudflaredState as? TunnelState.Error)?.message.orEmpty(),
    )
}

private fun buildReverseSshSummary(uiState: BridgeUiState): TunnelChannelSummary {
    val cfg = uiState.reverseSshConfig
    val server = cfg.serverAddr.trim()
    val user = cfg.user.trim()
    val hasKey = cfg.privateKeyPem.isNotBlank()
    val hasPass = cfg.password.isNotBlank()
    val ready = server.isNotBlank() && user.isNotBlank() && (hasKey || hasPass)

    val configBadge = if (ready) ChannelConfigBadge.CONFIGURED else ChannelConfigBadge.UNCONFIGURED
    val configSummary = if (ready) {
        val authKind = if (hasKey) "私钥" else "密码"
        "$user@$server ($authKind)"
    } else {
        "未配置服务器/凭据"
    }

    return TunnelChannelSummary(
        id = TunnelChannelId.REVERSE_SSH,
        runBadge = mapTunnelRunBadge(uiState.sshState),
        configBadge = configBadge,
        configSummary = configSummary,
        endpoint = (uiState.sshState as? TunnelState.Running)?.endpoint.orEmpty(),
        errorDetail = (uiState.sshState as? TunnelState.Error)?.message.orEmpty(),
    )
}

private fun mapTunnelRunBadge(state: TunnelState): ChannelRunBadge = when (state) {
    TunnelState.Stopped -> ChannelRunBadge.STOPPED
    TunnelState.Starting -> ChannelRunBadge.STARTING
    is TunnelState.Running -> ChannelRunBadge.RUNNING
    is TunnelState.Error -> ChannelRunBadge.ERROR
}

data class StartupTunnelPlan(
    val startLocalBridge: Boolean = true,
    val remoteChannelsToStart: Set<TunnelChannelId> = emptySet(),
)

/**
 * 解析 App 启动时的隧道自动恢复策略：
 * 1. 始终自动启动本地安全网关（LAN TLS + mDNS + ADB 监听）；
 * 2. 若本地记录了上次成功连接过的远程隧道，则自动拉起可启动的通道；
 * 3. 若为全新安装（从未成功连接过远程隧道且无记录），仅启动本地隧道。
 */
fun resolveStartupTunnelPlan(
    persistedRemotesRaw: String?,
    tailnetConfig: TailnetTunnelConfig,
    cloudflaredConfig: CloudflaredTunnelConfig,
    reverseSshConfig: ReverseSshTunnelConfig,
): StartupTunnelPlan {
    val canStartCloudflared = !cloudflaredConfig.mode.equals("named", ignoreCase = true) ||
        cloudflaredConfig.tunnelToken.isNotBlank()
    val canStartSsh = reverseSshConfig.serverAddr.isNotBlank() &&
        reverseSshConfig.user.isNotBlank() &&
        (reverseSshConfig.privateKeyPem.isNotBlank() || reverseSshConfig.password.isNotBlank())

    val remotes = LinkedHashSet<TunnelChannelId>()
    if (persistedRemotesRaw != null) {
        for (token in persistedRemotesRaw.split(',')) {
            when (token.trim().lowercase()) {
                "tailnet" -> remotes.add(TunnelChannelId.TAILNET)
                "cloudflared" -> if (canStartCloudflared) remotes.add(TunnelChannelId.CLOUDFLARED)
                "ssh", "reverse_ssh" -> if (canStartSsh) remotes.add(TunnelChannelId.REVERSE_SSH)
            }
        }
    } else {
        if (tailnetConfig.lastConnectedAtMs > 0L) remotes.add(TunnelChannelId.TAILNET)
        if (cloudflaredConfig.lastConnectedAtMs > 0L && canStartCloudflared) remotes.add(TunnelChannelId.CLOUDFLARED)
        if (reverseSshConfig.lastConnectedAtMs > 0L && canStartSsh) remotes.add(TunnelChannelId.REVERSE_SSH)
    }
    return StartupTunnelPlan(startLocalBridge = true, remoteChannelsToStart = remotes)
}
