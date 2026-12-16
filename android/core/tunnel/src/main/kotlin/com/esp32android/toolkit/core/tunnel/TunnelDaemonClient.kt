package com.esp32android.toolkit.core.tunnel

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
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
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.URL
import java.security.SecureRandom

/**
 * 托管 `libtunneld.so` 子进程与本地控制面通信，同时监听系统网络切换同步最新 DNS 服务器。
 */
class TunnelDaemonClient(
    context: Context,
    private val scope: CoroutineScope,
    private val controlPort: Int = DEFAULT_CONTROL_PORT,
) {
    private val appContext = context.applicationContext
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val controlToken: String = ByteArray(16).let { buf ->
        SecureRandom().nextBytes(buf)
        buf.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    private var process: Process? = null
    private var pollJob: Job? = null
    private var networkCallbackRegistered = false
    @Volatile
    private var tailnetDesiredRunning = false
    @Volatile
    private var sshDesiredRunning = false

    private val _daemonStatus = MutableStateFlow<TunnelDaemonStatus?>(null)
    val daemonStatus: StateFlow<TunnelDaemonStatus?> = _daemonStatus.asStateFlow()

    private val _tailnetState = MutableStateFlow<TunnelState>(TunnelState.Stopped)
    val tailnetState: StateFlow<TunnelState> = _tailnetState.asStateFlow()

    private val _sshState = MutableStateFlow<TunnelState>(TunnelState.Stopped)
    val sshState: StateFlow<TunnelState> = _sshState.asStateFlow()

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            pushDnsList(extractDnsCsv(linkProperties))
            pushInterfacesJson(extractInterfacesJson(linkProperties))
        }

        override fun onAvailable(network: Network) {
            val lp = connectivityManager?.getLinkProperties(network)
            if (lp != null) {
                pushDnsList(extractDnsCsv(lp))
                pushInterfacesJson(extractInterfacesJson(lp))
            }
        }
    }

    suspend fun ensureStarted(localBridgePort: Int = 48321): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val current = process
            if (current != null && current.isAlive) {
                return@runCatching
            }
            val binFile = File(appContext.applicationInfo.nativeLibraryDir, "libtunneld.so")
            if (!binFile.exists()) {
                error("未找到内嵌隧道守护程序 libtunneld.so（请确认设备为 arm64-v8a 架构）")
            }

            val stateDir = File(appContext.filesDir, "tunnel_state").apply { mkdirs() }
            val pb = ProcessBuilder(
                binFile.absolutePath,
                "-listen", "127.0.0.1:$controlPort",
                "-state", stateDir.absolutePath,
                "-target", "127.0.0.1:$localBridgePort",
                "-token", controlToken,
            ).redirectErrorStream(true)
            pb.environment().apply {
                put("SSL_CERT_DIR", "/apex/com.android.conscrypt/cacerts:/system/etc/security/cacerts")
                put("HOME", appContext.filesDir.absolutePath)
                put("TMPDIR", appContext.cacheDir.absolutePath)
            }

            val proc = pb.start()
            process = proc
            scope.launch(Dispatchers.IO) {
                runCatching { proc.inputStream.bufferedReader().forEachLine { } }
            }

            // 等待本地 HTTP 控制端口就绪
            var ready = false
            repeat(20) {
                if (runCatching { fetchStatus() }.isSuccess) {
                    ready = true
                    return@repeat
                }
                delay(100L)
            }
            if (!ready) {
                error("tunneld 本地控制面启动超时")
            }

            registerDnsMonitor()
            syncCurrentSystemDns()
            syncCurrentSystemInterfacesNow()
            startPolling()
        }
    }

    suspend fun startTailnet(config: TailnetTunnelConfig, localBridgePort: Int = 48321): Result<Unit> {
        tailnetDesiredRunning = true
        ensureStarted(localBridgePort).onFailure { return Result.failure(it) }
        syncCurrentSystemInterfacesNow()
        _tailnetState.value = TunnelState.Starting
        return postJson("/tailnet/start", json.encodeToString(config)).onFailure {
            _tailnetState.value = TunnelState.Error(it.message ?: "启动 Tailnet 失败")
        }
    }

    suspend fun stopTailnet(): Result<Unit> {
        tailnetDesiredRunning = false
        _tailnetState.value = TunnelState.Stopped
        return if (process?.isAlive == true) postJson("/tailnet/stop", "{}") else Result.success(Unit)
    }

    suspend fun startReverseSsh(config: ReverseSshTunnelConfig, localBridgePort: Int = 48321): Result<Unit> {
        sshDesiredRunning = true
        ensureStarted(localBridgePort).onFailure { return Result.failure(it) }
        _sshState.value = TunnelState.Starting
        return postJson("/ssh/start", json.encodeToString(config)).onFailure {
            _sshState.value = TunnelState.Error(it.message ?: "启动反向 SSH 失败")
        }
    }

    suspend fun stopReverseSsh(): Result<Unit> {
        sshDesiredRunning = false
        _sshState.value = TunnelState.Stopped
        return if (process?.isAlive == true) postJson("/ssh/stop", "{}") else Result.success(Unit)
    }

    suspend fun stopAll() {
        tailnetDesiredRunning = false
        sshDesiredRunning = false
        pollJob?.cancel()
        pollJob = null
        unregisterDnsMonitor()
        if (process?.isAlive == true) {
            withContext(Dispatchers.IO) {
                runCatching { postJson("/stop-all", "{}") }
                runCatching { process?.destroy() }
            }
        }
        process = null
        _daemonStatus.value = null
        _tailnetState.value = TunnelState.Stopped
        _sshState.value = TunnelState.Stopped
    }

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = scope.launch(Dispatchers.IO) {
            while (isActive && process?.isAlive == true) {
                runCatching { fetchStatus() }.onSuccess { st ->
                    _daemonStatus.value = st
                    _tailnetState.value = if (tailnetDesiredRunning) {
                        mapTailnetState(st.tailnet)
                    } else {
                        TunnelState.Stopped
                    }
                    _sshState.value = if (sshDesiredRunning) {
                        mapSshState(st.ssh)
                    } else {
                        TunnelState.Stopped
                    }
                }
                delay(1800L)
            }
        }
    }

    private fun mapTailnetState(ts: TailnetDaemonStatus): TunnelState = when {
        ts.lastError.isNotBlank() -> TunnelState.Error(ts.lastError)
        !ts.running && ts.backendState == "Stopped" -> TunnelState.Stopped
        ts.endpoint.isNotBlank() && ts.backendState == "Running" ->
            TunnelState.Running(endpoint = ts.endpoint, detail = ts.dnsName)
        ts.authUrl.isNotBlank() ->
            TunnelState.Starting
        else -> TunnelState.Starting
    }

    private fun mapSshState(ssh: SshDaemonStatus): TunnelState = when {
        !ssh.running && ssh.lastError.isNotBlank() -> TunnelState.Error(ssh.lastError)
        !ssh.running -> TunnelState.Stopped
        ssh.connected -> TunnelState.Running(
            endpoint = ssh.remoteBindAddr,
            detail = "服务器: ${ssh.serverAddr} | 指纹: ${ssh.remoteHostFingerprint}",
        )
        ssh.lastError.isNotBlank() -> TunnelState.Error(ssh.lastError)
        else -> TunnelState.Starting
    }

    private fun registerDnsMonitor() {
        if (networkCallbackRegistered) return
        runCatching {
            connectivityManager?.registerDefaultNetworkCallback(networkCallback)
            networkCallbackRegistered = true
        }
    }

    private fun unregisterDnsMonitor() {
        if (!networkCallbackRegistered) return
        runCatching { connectivityManager?.unregisterNetworkCallback(networkCallback) }
        networkCallbackRegistered = false
    }

    private fun syncCurrentSystemDns() {
        val cm = connectivityManager ?: return
        val active = cm.activeNetwork ?: return
        val lp = cm.getLinkProperties(active) ?: return
        pushDnsList(extractDnsCsv(lp))
    }

    private suspend fun syncCurrentSystemInterfacesNow() {
        if (process?.isAlive != true) return
        val lp = connectivityManager?.activeNetwork?.let { connectivityManager.getLinkProperties(it) }
        val payload = if (lp != null) extractInterfacesJson(lp) else defaultLoopbackInterfacesJson()
        postJson("/interfaces", payload)
    }

    private fun extractDnsCsv(lp: LinkProperties): String {
        val v4 = lp.dnsServers
            .filterIsInstance<Inet4Address>()
            .mapNotNull { it.hostAddress }
        val all = v4.ifEmpty { lp.dnsServers.mapNotNull { it.hostAddress } }
        return all.joinToString(",")
    }

    private fun extractInterfacesJson(lp: LinkProperties): String {
        val ifName = lp.interfaceName?.takeIf { it.isNotBlank() } ?: "wlan0"
        val addrs = lp.linkAddresses.mapNotNull { linkAddr ->
            val host = linkAddr.address?.hostAddress?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val cleanHost = host.substringBefore('%')
            "$cleanHost/${linkAddr.prefixLength}"
        }
        return buildJsonArray {
            if (addrs.isNotEmpty()) {
                addJsonObject {
                    put("name", ifName)
                    put("index", 2)
                    put("up", true)
                    put("loopback", false)
                    put(
                        "addrs",
                        buildJsonArray {
                            addrs.forEach { add(it) }
                        },
                    )
                }
            }
            addJsonObject {
                put("name", "lo")
                put("index", 1)
                put("up", true)
                put("loopback", true)
                put(
                    "addrs",
                    buildJsonArray {
                        add("127.0.0.1/8")
                        add("::1/128")
                    },
                )
            }
        }.toString()
    }

    private fun defaultLoopbackInterfacesJson(): String = buildJsonArray {
        addJsonObject {
            put("name", "lo")
            put("index", 1)
            put("up", true)
            put("loopback", true)
            put(
                "addrs",
                buildJsonArray {
                    add("127.0.0.1/8")
                    add("::1/128")
                },
            )
        }
    }.toString()

    private fun pushDnsList(csv: String) {
        if (csv.isBlank() || process?.isAlive != true) return
        scope.launch(Dispatchers.IO) {
            val payload = buildJsonObject { put("servers", csv) }.toString()
            runCatching { postJson("/dns", payload) }
        }
    }

    private fun pushInterfacesJson(payload: String) {
        if (payload.isBlank() || process?.isAlive != true) return
        scope.launch(Dispatchers.IO) {
            runCatching { postJson("/interfaces", payload) }
        }
    }

    private fun fetchStatus(): TunnelDaemonStatus {
        val conn = (URL("http://127.0.0.1:$controlPort/status").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 1500
            readTimeout = 1500
            setRequestProperty("X-Tunnel-Token", controlToken)
        }
        return try {
            val code = conn.responseCode
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            if (code !in 200..299) error("status HTTP $code")
            json.decodeFromString<TunnelDaemonStatus>(text)
        } finally {
            conn.disconnect()
        }
    }

    private suspend fun postJson(path: String, body: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URL("http://127.0.0.1:$controlPort$path").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 2000
                readTimeout = 4000
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("X-Tunnel-Token", controlToken)
            }
            try {
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                if (code !in 200..299) {
                    val errText = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    error(errText.ifBlank { "HTTP $code" })
                }
            } finally {
                conn.disconnect()
            }
        }
    }

    fun hasPersistedTailnetLogin(): Boolean {
        val tsnetDir = File(appContext.filesDir, "tunnel_state/tsnet")
        if (!tsnetDir.isDirectory) return false
        val stateFile = File(tsnetDir, "tailscaled.state")
        if (stateFile.isFile && stateFile.length() > 0L) return true
        return tsnetDir.listFiles()?.any { it.isFile && it.name.endsWith(".state") && it.length() > 0L } == true
    }

    fun clearTailnetLoginState() {
        runCatching {
            File(appContext.filesDir, "tunnel_state/tsnet").deleteRecursively()
        }
    }

    companion object {
        const val DEFAULT_CONTROL_PORT = 48329
    }
}
