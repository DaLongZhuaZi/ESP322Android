package com.esp32android.toolkit.core.tunnel

import kotlinx.serialization.Serializable

@Serializable
data class TailnetTunnelConfig(
    val hostname: String = "espbridge-android",
    val controlUrl: String = "",
    val authKey: String = "",
    val listenPort: Int = 48321,
    val lastDnsName: String = "",
    val lastIps: List<String> = emptyList(),
    val lastEndpoint: String = "",
    val lastConnectedAtMs: Long = 0L,
)

@Serializable
data class CloudflaredTunnelConfig(
    val mode: String = "quick", // "quick" | "named"
    val tunnelToken: String = "",
    val customDomain: String = "",
    val lastEndpoint: String = "",
    val lastConnectedAtMs: Long = 0L,
)

@Serializable
data class ReverseSshTunnelConfig(
    val serverAddr: String = "",
    val user: String = "",
    val privateKeyPem: String = "",
    val password: String = "",
    val hostKeySha256: String = "",
    val remoteBindAddr: String = "127.0.0.1:48321",
    val lastConnectedEndpoint: String = "",
    val lastHostFingerprint: String = "",
    val lastConnectedAtMs: Long = 0L,
)

@Serializable
data class TailnetDaemonStatus(
    val running: Boolean = false,
    val backendState: String = "Stopped",
    val authUrl: String = "",
    val dnsName: String = "",
    val tailscaleIps: List<String> = emptyList(),
    val endpoint: String = "",
    val controlUrl: String = "",
    val lastError: String = "",
)

@Serializable
data class SshDaemonStatus(
    val running: Boolean = false,
    val connected: Boolean = false,
    val serverAddr: String = "",
    val remoteBindAddr: String = "",
    val remoteHostFingerprint: String = "",
    val lastError: String = "",
)

@Serializable
data class TunnelDaemonStatus(
    val version: String = "",
    val stateDir: String = "",
    val localBridgeAddr: String = "",
    val dnsServers: List<String> = emptyList(),
    val interfaceCount: Int = 0,
    val tailnet: TailnetDaemonStatus = TailnetDaemonStatus(),
    val ssh: SshDaemonStatus = SshDaemonStatus(),
)
