package com.esp32android.toolkit

import com.esp32android.toolkit.core.tunnel.CloudflaredTunnelConfig
import com.esp32android.toolkit.core.tunnel.ReverseSshTunnelConfig
import com.esp32android.toolkit.core.tunnel.TailnetTunnelConfig
import com.esp32android.toolkit.core.tunnel.TunnelState
import com.esp32android.toolkit.ui.bridge.BridgeUiState
import com.esp32android.toolkit.ui.bridge.ChannelConfigBadge
import com.esp32android.toolkit.ui.bridge.ChannelRunBadge
import com.esp32android.toolkit.ui.bridge.PrimaryModeKind
import com.esp32android.toolkit.ui.bridge.TunnelChannelId
import com.esp32android.toolkit.ui.bridge.errorChannelSummaries
import com.esp32android.toolkit.ui.bridge.evaluateChannelSummaries
import com.esp32android.toolkit.ui.bridge.resolvePrimaryConnectionMode
import com.esp32android.toolkit.ui.bridge.resolveStartupTunnelPlan
import com.esp32android.toolkit.ui.bridge.runningChannelSummaries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TunnelUiOverviewTest {

    @Test
    fun `default stopped state classifies zero-config and unconfigured channels accurately`() {
        val state = BridgeUiState()
        val summaries = evaluateChannelSummaries(state, bridgePort = 48321)
        assertEquals(5, summaries.size)

        val byId = summaries.associateBy { it.id }

        assertEquals(ChannelRunBadge.STOPPED, byId[TunnelChannelId.LAN]?.runBadge)
        assertEquals(ChannelConfigBadge.ZERO_CONFIG, byId[TunnelChannelId.LAN]?.configBadge)

        assertEquals(ChannelRunBadge.STOPPED, byId[TunnelChannelId.ADB]?.runBadge)
        assertEquals(ChannelConfigBadge.ZERO_CONFIG, byId[TunnelChannelId.ADB]?.configBadge)
        assertEquals("http://127.0.0.1:48321", byId[TunnelChannelId.ADB]?.endpoint)

        assertEquals(ChannelRunBadge.STOPPED, byId[TunnelChannelId.TAILNET]?.runBadge)
        assertEquals(ChannelConfigBadge.ZERO_CONFIG, byId[TunnelChannelId.TAILNET]?.configBadge)

        assertEquals(ChannelRunBadge.STOPPED, byId[TunnelChannelId.CLOUDFLARED]?.runBadge)
        assertEquals(ChannelConfigBadge.ZERO_CONFIG, byId[TunnelChannelId.CLOUDFLARED]?.configBadge)

        assertEquals(ChannelRunBadge.STOPPED, byId[TunnelChannelId.REVERSE_SSH]?.runBadge)
        assertEquals(ChannelConfigBadge.UNCONFIGURED, byId[TunnelChannelId.REVERSE_SSH]?.configBadge)

        assertTrue(runningChannelSummaries(summaries).isEmpty())
        assertTrue(errorChannelSummaries(summaries).isEmpty())
    }

    @Test
    fun `custom configurations mark configured or missing token accurately`() {
        val state = BridgeUiState(
            tailnetConfig = TailnetTunnelConfig(
                hostname = "lab-phone",
                controlUrl = "https://hs.example.com",
            ),
            cloudflaredConfig = CloudflaredTunnelConfig(
                mode = "named",
                tunnelToken = "",
                customDomain = "esp32.example.com",
            ),
            reverseSshConfig = ReverseSshTunnelConfig(
                serverAddr = "vps.example.com:22",
                user = "esp",
                password = "secret-password",
            ),
        )
        val byId = evaluateChannelSummaries(state).associateBy { it.id }

        assertEquals(ChannelConfigBadge.CONFIGURED, byId[TunnelChannelId.TAILNET]?.configBadge)
        assertTrue(byId[TunnelChannelId.TAILNET]?.configSummary.orEmpty().contains("Headscale"))

        // Named 模式缺少 Token 时标记待配置
        assertEquals(ChannelConfigBadge.UNCONFIGURED, byId[TunnelChannelId.CLOUDFLARED]?.configBadge)

        // 仅填密码的反向 SSH 也应判定为已配置
        assertEquals(ChannelConfigBadge.CONFIGURED, byId[TunnelChannelId.REVERSE_SSH]?.configBadge)
        assertTrue(byId[TunnelChannelId.REVERSE_SSH]?.configSummary.orEmpty().contains("密码"))

        // 补齐 Token 后变为已配置
        val withToken = state.copy(
            cloudflaredConfig = state.cloudflaredConfig.copy(tunnelToken = "cf-token-123"),
        )
        val cfAfter = evaluateChannelSummaries(withToken).first { it.id == TunnelChannelId.CLOUDFLARED }
        assertEquals(ChannelConfigBadge.CONFIGURED, cfAfter.configBadge)
        assertEquals("Named · esp32.example.com", cfAfter.configSummary)
    }

    @Test
    fun `running starting and error helpers extract matching channels`() {
        val state = BridgeUiState(
            serverRunning = true,
            lanTlsEnabled = true,
            lanTlsState = TunnelState.Running("https://192.168.5.10:48322", "mDNS"),
            tailnetState = TunnelState.Starting,
            cloudflaredState = TunnelState.Running("https://demo.trycloudflare.com"),
            sshState = TunnelState.Error("主机密钥指纹不匹配"),
        )

        val summaries = evaluateChannelSummaries(state)
        val runningIds = runningChannelSummaries(summaries).map { it.id }
        val errorIds = errorChannelSummaries(summaries).map { it.id }

        assertEquals(
            listOf(TunnelChannelId.LAN, TunnelChannelId.ADB, TunnelChannelId.TAILNET, TunnelChannelId.CLOUDFLARED),
            runningIds,
        )
        assertEquals(listOf(TunnelChannelId.REVERSE_SSH), errorIds)
        assertEquals(
            "主机密钥指纹不匹配",
            summaries.first { it.id == TunnelChannelId.REVERSE_SSH }.errorDetail,
        )
    }

    @Test
    fun `resolvePrimaryConnectionMode distinguishes stopped local starting and active remote`() {
        val stoppedState = BridgeUiState()
        val stoppedMode = resolvePrimaryConnectionMode(stoppedState, evaluateChannelSummaries(stoppedState))
        assertEquals(PrimaryModeKind.STOPPED, stoppedMode.kind)

        val localState = BridgeUiState(serverRunning = true, lanTlsEnabled = true)
        val localMode = resolvePrimaryConnectionMode(localState, evaluateChannelSummaries(localState))
        assertEquals(PrimaryModeKind.LOCAL_ONLY, localMode.kind)

        val startingState = BridgeUiState(serverRunning = true, tailnetState = TunnelState.Starting)
        val startingMode = resolvePrimaryConnectionMode(startingState, evaluateChannelSummaries(startingState))
        assertEquals(PrimaryModeKind.REMOTE_STARTING, startingMode.kind)
        assertEquals(listOf(TunnelChannelId.TAILNET), startingMode.startingRemoteIds)

        val activeState = BridgeUiState(
            serverRunning = true,
            tailnetState = TunnelState.Running("http://espbridge-android.tail556b1.ts.net:48321"),
            cloudflaredState = TunnelState.Running("https://demo.trycloudflare.com"),
        )
        val activeMode = resolvePrimaryConnectionMode(activeState, evaluateChannelSummaries(activeState))
        assertEquals(PrimaryModeKind.REMOTE_ACTIVE, activeMode.kind)
        assertEquals(
            listOf(TunnelChannelId.TAILNET, TunnelChannelId.CLOUDFLARED),
            activeMode.activeRemoteIds,
        )
    }

    @Test
    fun `persisted browser login marks zero-config tailnet as configured with node summary`() {
        val state = BridgeUiState(
            tailnetHasLocalLogin = true,
            tailnetConfig = TailnetTunnelConfig(
                lastDnsName = "espbridge-android.tail556b1.ts.net",
                lastIps = listOf("100.78.230.9"),
                lastEndpoint = "http://espbridge-android.tail556b1.ts.net:48321",
            ),
        )
        val tsSummary = evaluateChannelSummaries(state).first { it.id == TunnelChannelId.TAILNET }
        assertEquals(ChannelConfigBadge.CONFIGURED, tsSummary.configBadge)
        assertEquals(ChannelRunBadge.STOPPED, tsSummary.runBadge)
        assertEquals("已登录 · espbridge-android.tail556b1.ts.net", tsSummary.configSummary)
    }

    @Test
    fun `startup plan starts only local bridge on fresh install and restores remembered remote channels`() {
        val defaultTs = TailnetTunnelConfig()
        val defaultCf = CloudflaredTunnelConfig()
        val emptySsh = ReverseSshTunnelConfig()

        // 全新启动（从未持久化记录且无 lastConnectedAtMs）：仅启动本地网关
        val fresh = resolveStartupTunnelPlan(null, defaultTs, defaultCf, emptySsh)
        assertTrue(fresh.startLocalBridge)
        assertTrue(fresh.remoteChannelsToStart.isEmpty())

        // 显式关闭后存为空串：也仅启动本地
        val cleared = resolveStartupTunnelPlan("", defaultTs.copy(lastConnectedAtMs = 100L), defaultCf, emptySsh)
        assertTrue(cleared.startLocalBridge)
        assertTrue(cleared.remoteChannelsToStart.isEmpty())

        // 记忆了 tailnet + ssh，但 ssh 缺少凭据时应跳过 ssh 仅启动 tailnet
        val remembered = resolveStartupTunnelPlan("tailnet,ssh", defaultTs, defaultCf, emptySsh)
        assertEquals(setOf(TunnelChannelId.TAILNET), remembered.remoteChannelsToStart)

        // 若旧版升级尚无 CSV 键但曾经成功连接过 tailnet，自动恢复 tailnet
        val upgraded = resolveStartupTunnelPlan(
            null,
            defaultTs.copy(lastConnectedAtMs = 1700000000L),
            defaultCf,
            emptySsh,
        )
        assertEquals(setOf(TunnelChannelId.TAILNET), upgraded.remoteChannelsToStart)
    }
}
