package com.esp32android.toolkit.core.tunnel

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.security.auth.x500.X500Principal

/**
 * 局域网 TLS 1.3/1.2 加密透传代理：
 * - 使用 AndroidKeyStore 自动签发并持久化本机自签名 X.509 证书；
 * - 暴露 SHA-256 指纹用于配对二维码 Pinning 校验；
 * - 将入站 TLS 流量全双工透传至本地 127.0.0.1 Ktor Bridge（完整兼容 HTTP/1.1 + WebSocket）。
 */
class LanTlsProxy(
    private val scope: CoroutineScope,
    val listenPort: Int = DEFAULT_TLS_PORT,
) : TunnelAdapter {

    override val kind: TunnelKind = TunnelKind.LAN_TLS

    private val _state = MutableStateFlow<TunnelState>(TunnelState.Stopped)
    override val state: StateFlow<TunnelState> = _state.asStateFlow()

    private val _certSha256 = MutableStateFlow("")
    val certSha256: StateFlow<String> = _certSha256.asStateFlow()

    private var acceptJob: Job? = null
    private var serverSocket: SSLServerSocket? = null

    fun ensureCertificateSha256(): String {
        val ks = loadOrGenerateKeyStore()
        val cert = ks.getCertificate(KEY_ALIAS) ?: return ""
        val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        val hex = digest.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        _certSha256.value = hex
        return hex
    }

    override suspend fun start(localTargetPort: Int) {
        if (acceptJob != null) return
        _state.value = TunnelState.Starting

        runCatching {
            val ks = loadOrGenerateKeyStore()
            val cert = ks.getCertificate(KEY_ALIAS)
            if (cert != null) {
                val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
                _certSha256.value = digest.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
            }

            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
                init(ks, null)
            }
            val sslContext = SSLContext.getInstance("TLS").apply {
                init(kmf.keyManagers, null, null)
            }
            val server = sslContext.serverSocketFactory.createServerSocket(listenPort) as SSLServerSocket
            server.enabledProtocols = server.supportedProtocols.filter {
                it == "TLSv1.3" || it == "TLSv1.2"
            }.toTypedArray()
            serverSocket = server

            val lanIp = findLanIpv4Address() ?: "127.0.0.1"
            _state.value = TunnelState.Running(
                endpoint = "https://$lanIp:$listenPort",
                detail = "指纹: ${_certSha256.value.take(16)}...",
            )

            acceptJob = scope.launch(Dispatchers.IO) {
                while (isActive && !server.isClosed) {
                    val client = try {
                        server.accept()
                    } catch (_: Throwable) {
                        if (server.isClosed || !isActive) break else continue
                    }
                    launch(Dispatchers.IO) {
                        proxyConnection(client, localTargetPort)
                    }
                }
            }
        }.onFailure { err ->
            _state.value = TunnelState.Error("LAN TLS 启动失败: ${err.message}")
            stop()
        }
    }

    override suspend fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        _state.value = TunnelState.Stopped
    }

    private suspend fun proxyConnection(client: Socket, localTargetPort: Int) {
        var upstream: Socket? = null
        try {
            upstream = Socket("127.0.0.1", localTargetPort)
            val cIn = client.getInputStream()
            val cOut = client.getOutputStream()
            val uIn = upstream.getInputStream()
            val uOut = upstream.getOutputStream()

            val upJob = scope.launch(Dispatchers.IO) { copyStream(cIn, uOut) }
            val downJob = scope.launch(Dispatchers.IO) { copyStream(uIn, cOut) }
            upJob.join()
            downJob.join()
        } catch (_: Throwable) {
            // 忽略单连接异常关闭
        } finally {
            runCatching { client.close() }
            runCatching { upstream?.close() }
        }
    }

    private fun copyStream(input: InputStream, output: OutputStream) {
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = runCatching { input.read(buf) }.getOrDefault(-1)
            if (n <= 0) break
            runCatching {
                output.write(buf, 0, n)
                output.flush()
            }.onFailure { return }
        }
        runCatching { output.flush() }
    }

    private fun loadOrGenerateKeyStore(): KeyStore {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        runCatching {
            if (ks.containsAlias(LEGACY_KEY_ALIAS)) {
                ks.deleteEntry(LEGACY_KEY_ALIAS)
            }
        }
        if (!ks.containsAlias(KEY_ALIAS)) {
            val now = System.currentTimeMillis()
            val end = now + 3650L * 24L * 3600L * 1000L
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY or KeyProperties.PURPOSE_DECRYPT,
            )
                .setKeySize(2048)
                .setCertificateSubject(X500Principal("CN=ESPBridge Android Node"))
                .setCertificateSerialNumber(BigInteger.valueOf(now))
                .setCertificateNotBefore(Date(now))
                .setCertificateNotAfter(Date(end))
                .setDigests(
                    KeyProperties.DIGEST_NONE,
                    KeyProperties.DIGEST_SHA1,
                    KeyProperties.DIGEST_SHA256,
                    KeyProperties.DIGEST_SHA384,
                    KeyProperties.DIGEST_SHA512,
                )
                .setSignaturePaddings(
                    KeyProperties.SIGNATURE_PADDING_RSA_PKCS1,
                    KeyProperties.SIGNATURE_PADDING_RSA_PSS,
                )
                .setEncryptionPaddings(
                    KeyProperties.ENCRYPTION_PADDING_NONE,
                    KeyProperties.ENCRYPTION_PADDING_RSA_PKCS1,
                )
                .build()

            val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore")
            kpg.initialize(spec)
            kpg.generateKeyPair()
        }
        return ks
    }

    companion object {
        const val DEFAULT_TLS_PORT = 48322
        private const val LEGACY_KEY_ALIAS = "espbridge_lan_tls_v1"
        private const val KEY_ALIAS = "espbridge_lan_tls_v2"

        fun findLanIpv4Address(): String? {
            val interfaces = runCatching { NetworkInterface.getNetworkInterfaces() }.getOrNull() ?: return null
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        return addr.hostAddress
                    }
                }
            }
            return null
        }
    }
}
