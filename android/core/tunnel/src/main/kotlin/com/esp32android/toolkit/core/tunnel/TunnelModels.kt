package com.esp32android.toolkit.core.tunnel

import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/**
 * 5 大加密/本地直连隧道类型（对应规格书第 9 节）。
 */
@Serializable
enum class TunnelKind(val displayName: String) {
    ADB_FORWARD("ADB 端口转发"),
    LAN_TLS("LAN TLS 1.3 + mDNS"),
    TAILNET_HEADSCALE("Tailnet / Headscale (内置 tsnet)"),
    CLOUDFLARED("Cloudflare Tunnel"),
    SSH_REVERSE("反向 SSH 隧道"),
}

sealed interface TunnelState {
    data object Stopped : TunnelState
    data object Starting : TunnelState
    data class Running(val endpoint: String, val detail: String = "") : TunnelState
    data class Error(val message: String) : TunnelState
}

/**
 * 统一接入适配器抽象接口（Ingress Adapter）。
 */
interface TunnelAdapter {
    val kind: TunnelKind
    val state: StateFlow<TunnelState>

    suspend fun start(localTargetPort: Int)
    suspend fun stop()
}
