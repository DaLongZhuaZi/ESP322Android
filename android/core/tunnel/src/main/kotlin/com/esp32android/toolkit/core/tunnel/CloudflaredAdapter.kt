package com.esp32android.toolkit.core.tunnel

import android.content.Context
import android.net.ConnectivityManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.Inet4Address

/**
 * Cloudflare Tunnel (`libcloudflared.so`) W^X 合规托管适配器：
 * - Quick 模式：免账号生成临时 `*.trycloudflare.com` HTTPS/WSS 通道；
 * - Named 模式：使用用户自有 Tunnel Token 挂载正式私有域名。
 */
class CloudflaredAdapter(
    context: Context,
    private val scope: CoroutineScope,
) : TunnelAdapter {

    private val appContext = context.applicationContext
    override val kind: TunnelKind = TunnelKind.CLOUDFLARED

    private val _state = MutableStateFlow<TunnelState>(TunnelState.Stopped)
    override val state: StateFlow<TunnelState> = _state.asStateFlow()

    private val _recentLogs = MutableStateFlow<List<String>>(emptyList())
    val recentLogs: StateFlow<List<String>> = _recentLogs.asStateFlow()

    private var process: Process? = null
    private var readerJob: Job? = null
    private var activeConfig: CloudflaredTunnelConfig = CloudflaredTunnelConfig()

    fun updateConfig(config: CloudflaredTunnelConfig) {
        activeConfig = config
    }

    override suspend fun start(localTargetPort: Int) {
        startWithConfig(activeConfig, localTargetPort)
    }

    suspend fun startWithConfig(config: CloudflaredTunnelConfig, localTargetPort: Int) {
        stop()
        activeConfig = config
        _state.value = TunnelState.Starting
        _recentLogs.value = emptyList()

        withContext(Dispatchers.IO) {
            runCatching {
                val bin = File(appContext.applicationInfo.nativeLibraryDir, "libcloudflared.so")
                if (!bin.exists()) {
                    error("未找到 libcloudflared.so（当前包仅包含 arm64-v8a 原生库）")
                }

                val cmd = mutableListOf(
                    bin.absolutePath,
                    "tunnel",
                    "--no-autoupdate",
                    "--protocol",
                    "http2",
                )
                if (config.mode == "named") {
                    if (config.tunnelToken.isBlank()) {
                        error("Named Tunnel 模式必须填写 Cloudflare Tunnel Token")
                    }
                    cmd += listOf("run", "--token", config.tunnelToken.trim())
                } else {
                    cmd += listOf("--url", "http://127.0.0.1:$localTargetPort")
                }

                val pb = ProcessBuilder(cmd).redirectErrorStream(true)
                val env = pb.environment()
                env["SSL_CERT_DIR"] = "/apex/com.android.conscrypt/cacerts:/system/etc/security/cacerts"
                env["HOME"] = appContext.filesDir.absolutePath
                env["TMPDIR"] = appContext.cacheDir.absolutePath
                env["ESPBRIDGE_DNS_SERVERS"] = resolveActiveDnsServers()
                val proc = pb.start()
                process = proc

                readerJob = scope.launch(Dispatchers.IO) {
                    val quickRegex = Regex("""https://[a-zA-Z0-9-]+\.trycloudflare\.com""")
                    runCatching {
                        proc.inputStream.bufferedReader(Charsets.UTF_8).forEachLine { line ->
                            val updatedLogs = (_recentLogs.value + line).takeLast(20)
                            _recentLogs.value = updatedLogs

                            val match = quickRegex.find(line)
                            if (match != null) {
                                _state.value = TunnelState.Running(
                                    endpoint = match.value,
                                    detail = "Quick Tunnel 临时公网加密通道",
                                )
                            } else if (config.mode == "named" &&
                                line.contains("Registered tunnel connection", ignoreCase = true)
                            ) {
                                val ep = config.customDomain.trim().let {
                                    when {
                                        it.isEmpty() -> "Cloudflare Named Tunnel 已上线"
                                        it.startsWith("http://") || it.startsWith("https://") -> it
                                        else -> "https://$it"
                                    }
                                }
                                _state.value = TunnelState.Running(
                                    endpoint = ep,
                                    detail = "Named Tunnel 私有隧道已注册",
                                )
                            }
                        }
                    }
                    if (_state.value !is TunnelState.Stopped) {
                        val exitCode = runCatching { proc.waitFor() }.getOrDefault(-1)
                        if (_state.value !is TunnelState.Error) {
                            val tail = _recentLogs.value.lastOrNull()?.take(120)
                            val msg = if (tail.isNullOrBlank()) {
                                "cloudflared 已退出 (code=$exitCode)"
                            } else {
                                "cloudflared 已退出 (code=$exitCode): $tail"
                            }
                            _state.value = TunnelState.Error(msg)
                        }
                    }
                }
            }.onFailure { err ->
                _state.value = TunnelState.Error("启动 cloudflared 失败: ${err.message}")
            }
        }
    }

    override suspend fun stop() {
        _state.value = TunnelState.Stopped
        readerJob?.cancel()
        readerJob = null
        withContext(Dispatchers.IO) {
            runCatching { process?.destroy() }
        }
        process = null
    }

    private fun resolveActiveDnsServers(): String {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val list = linkedSetOf<String>()
        val lp = cm?.activeNetwork?.let { cm.getLinkProperties(it) }
        lp?.dnsServers?.forEach { addr ->
            if (addr is Inet4Address && !addr.isLoopbackAddress) {
                addr.hostAddress?.let { list += it }
            }
        }
        list += "223.5.5.5"
        list += "1.1.1.1"
        list += "8.8.8.8"
        return list.joinToString(",")
    }
}
