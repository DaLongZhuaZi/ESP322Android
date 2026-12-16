package com.esp32android.toolkit.core.tunnel

import android.content.Context
import android.net.ConnectivityManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.Inet4Address
import java.util.concurrent.TimeUnit

/**
 * Cloudflare Tunnel (`libcloudflared.so`) W^X 合规托管适配器：
 * - Quick 模式：免账号生成临时 `*.trycloudflare.com` HTTPS/WSS 通道，并内置 HTTP 429 限流退避重试；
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
    private var supervisorJob: Job? = null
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

        supervisorJob = scope.launch(Dispatchers.IO) {
            val backoffDelaysMs = longArrayOf(4000L, 8000L)
            val maxAttempts = if (config.mode == "named") 1 else 1 + backoffDelaysMs.size

            for (attempt in 1..maxAttempts) {
                if (!isActive || _state.value is TunnelState.Stopped) return@launch
                val attemptResult = runSingleProcessAttempt(config, localTargetPort)
                if (!isActive || _state.value is TunnelState.Stopped) return@launch

                val shouldRetryRateLimit =
                    config.mode != "named" &&
                        attempt < maxAttempts &&
                        attemptResult.isRateLimited

                if (shouldRetryRateLimit) {
                    val waitMs = backoffDelaysMs[attempt - 1]
                    appendLog("[espbridge] Cloudflare Quick 临时隧道限流 (429)，${waitMs / 1000}s 后自动重试 ($attempt/${backoffDelaysMs.size})...")
                    _state.value = TunnelState.Starting
                    delay(waitMs)
                    continue
                }

                if (_state.value !is TunnelState.Error && _state.value !is TunnelState.Stopped) {
                    val msg = if (attemptResult.isRateLimited) {
                        "Cloudflare Quick 临时隧道触发官方限流 (HTTP 429)，请稍候几秒重试，或切换至 Named Tunnel 自有域名模式"
                    } else if (attemptResult.errorMessage.isNotBlank()) {
                        attemptResult.errorMessage
                    } else {
                        val tail = _recentLogs.value.lastOrNull()?.take(120)
                        if (tail.isNullOrBlank()) {
                            "cloudflared 已退出 (code=${attemptResult.exitCode})"
                        } else {
                            "cloudflared 已退出 (code=${attemptResult.exitCode}): $tail"
                        }
                    }
                    _state.value = TunnelState.Error(msg)
                }
                return@launch
            }
        }
    }

    override suspend fun stop() {
        _state.value = TunnelState.Stopped
        supervisorJob?.cancel()
        supervisorJob = null
        withContext(Dispatchers.IO) {
            destroyProcessSafely(process)
        }
        process = null
    }

    private fun runSingleProcessAttempt(
        config: CloudflaredTunnelConfig,
        localTargetPort: Int,
    ): AttemptOutcome {
        return try {
            val bin = File(appContext.applicationInfo.nativeLibraryDir, "libcloudflared.so")
            if (!bin.exists()) {
                return AttemptOutcome(errorMessage = "未找到 libcloudflared.so（当前包仅包含 arm64-v8a 原生库）")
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
                    return AttemptOutcome(errorMessage = "Named Tunnel 模式必须填写 Cloudflare Tunnel Token")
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

            val quickRegex = Regex("""https://[a-zA-Z0-9-]+\.trycloudflare\.com""")
            var sawRateLimit = false

            runCatching {
                proc.inputStream.bufferedReader(Charsets.UTF_8).forEachLine { line ->
                    appendLog(line)
                    if (isRateLimitLine(line)) {
                        sawRateLimit = true
                    }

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

            val exitCode = runCatching { proc.waitFor() }.getOrDefault(-1)
            if (process === proc) {
                process = null
            }
            AttemptOutcome(
                exitCode = exitCode,
                isRateLimited = sawRateLimit,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            AttemptOutcome(errorMessage = "启动 cloudflared 失败: ${err.message}")
        }
    }

    private fun destroyProcessSafely(proc: Process?) {
        if (proc == null) return
        runCatching { proc.destroy() }
        val exited = runCatching { proc.waitFor(300, TimeUnit.MILLISECONDS) }.getOrDefault(true)
        if (!exited) {
            runCatching { proc.destroyForcibly() }
        }
    }

    private fun appendLog(line: String) {
        _recentLogs.value = (_recentLogs.value + line).takeLast(30)
    }

    private fun isRateLimitLine(line: String): Boolean {
        return line.contains("status 429", ignoreCase = true) ||
            line.contains("429 Too Many Requests", ignoreCase = true) ||
            line.contains("Tunnelstore request failed", ignoreCase = true)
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

    private data class AttemptOutcome(
        val exitCode: Int = -1,
        val isRateLimited: Boolean = false,
        val errorMessage: String = "",
    )
}
