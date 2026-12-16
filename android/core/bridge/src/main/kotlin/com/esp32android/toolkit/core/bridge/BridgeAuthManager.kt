package com.esp32android.toolkit.core.bridge

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.UUID

@Serializable
data class StoredPairedClient(
    val clientId: String,
    val name: String,
    val token: String,
    val scope: String,
    val createdAtMs: Long,
    val lastSeenMs: Long,
    val lastChannel: String = "",
)

data class PairingSession(
    val pairCode: String,
    val uri: String,
    val expiresAtMs: Long,
)

sealed interface AuthResult {
    data class Authorized(val client: StoredPairedClient) : AuthResult
    data class Unauthorized(val reason: String) : AuthResult
    data class Forbidden(val reason: String) : AuthResult
}

/**
 * 零信任配对与 Bearer Token 鉴权管理器：
 * - 一次性 pairCode 5 分钟有效；
 * - 换取 256-bit Bearer Token；
 * - 支持 monitor-only / full-control 权限分级与即时吊销。
 */
class BridgeAuthManager(
    val nodeId: String,
    private val onClientsChanged: (List<StoredPairedClient>) -> Unit = {},
) {
    private val random = SecureRandom()
    private val lock = Any()
    private val clientsByToken = LinkedHashMap<String, StoredPairedClient>()
    private val activePairSessions = HashMap<String, Pair<String, Long>>() // pairCode -> (nodeName, expiresAtMs)

    private val _clients = MutableStateFlow<List<PairedClientDto>>(emptyList())
    val clients: StateFlow<List<PairedClientDto>> = _clients.asStateFlow()

    private val _lastAccess = MutableStateFlow<ActiveClientAccess?>(null)
    val lastAccess: StateFlow<ActiveClientAccess?> = _lastAccess.asStateFlow()

    fun restoreClients(saved: List<StoredPairedClient>) {
        synchronized(lock) {
            clientsByToken.clear()
            for (c in saved) {
                val normalized = if (c.clientId == LOCAL_MCP_CLIENT_ID && c.name != LOCAL_MCP_CLIENT_NAME) {
                    c.copy(name = LOCAL_MCP_CLIENT_NAME)
                } else {
                    c
                }
                clientsByToken[normalized.token] = normalized
            }
            emitClientsLocked()
        }
    }

    fun createPairingSession(
        nodeName: String,
        endpoints: List<String>,
        certSha256: String,
        ttlMs: Long = 300_000L,
    ): PairingSession {
        val codeBytes = ByteArray(16)
        random.nextBytes(codeBytes)
        val pairCode = codeBytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        val expiresAt = System.currentTimeMillis() + ttlMs
        synchronized(lock) {
            activePairSessions.entries.removeIf { it.value.second < System.currentTimeMillis() }
            activePairSessions[pairCode] = nodeName to expiresAt
        }

        val enc = { s: String -> URLEncoder.encode(s, "UTF-8") }
        val epCsv = endpoints.joinToString(",")
        val uri = buildString {
            append("espbridge://pair?v=1")
            append("&nodeId=").append(enc(nodeId))
            append("&name=").append(enc(nodeName))
            append("&endpoints=").append(enc(epCsv))
            if (certSha256.isNotBlank()) {
                append("&certSha256=").append(enc(certSha256))
            }
            append("&pairCode=").append(enc(pairCode))
        }
        return PairingSession(pairCode = pairCode, uri = uri, expiresAtMs = expiresAt)
    }

    fun exchangePairCode(req: PairExchangeRequest): Result<PairExchangeResponse> {
        val now = System.currentTimeMillis()
        val session = synchronized(lock) {
            activePairSessions.remove(req.pairCode)
        } ?: return Result.failure(IllegalArgumentException("配对码无效或已被使用"))

        val (nodeName, expiresAt) = session
        if (now > expiresAt) {
            return Result.failure(IllegalArgumentException("配对码已过期，请在手机端重新生成"))
        }

        val normalizedScope = when (req.requestedScope) {
            BridgePermissionScope.MONITOR_ONLY.cliValue -> BridgePermissionScope.MONITOR_ONLY.cliValue
            else -> BridgePermissionScope.FULL_CONTROL.cliValue
        }

        val tokenBytes = ByteArray(32)
        random.nextBytes(tokenBytes)
        val token = "esp_tok_" + tokenBytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        val clientId = UUID.randomUUID().toString()
        val record = StoredPairedClient(
            clientId = clientId,
            name = req.clientName.ifBlank { "desktop-cli" },
            token = token,
            scope = normalizedScope,
            createdAtMs = now,
            lastSeenMs = now,
        )

        synchronized(lock) {
            clientsByToken[token] = record
            emitClientsLocked()
            onClientsChanged(clientsByToken.values.toList())
        }

        return Result.success(
            PairExchangeResponse(
                clientId = clientId,
                token = token,
                scope = normalizedScope,
                nodeId = nodeId,
                nodeName = nodeName,
            ),
        )
    }

    fun authenticate(
        authHeader: String?,
        requiredScope: BridgePermissionScope,
        channel: String = "",
    ): AuthResult {
        if (authHeader.isNullOrBlank() || !authHeader.startsWith("Bearer ", ignoreCase = true)) {
            return AuthResult.Unauthorized("缺少 Authorization Bearer Token")
        }
        val token = authHeader.substring(7).trim()
        val now = System.currentTimeMillis()
        val incomingChannel = normalizeChannel(channel)
        val client = synchronized(lock) {
            val found = clientsByToken[token] ?: return@synchronized null
            val nextChannel = incomingChannel.ifBlank { found.lastChannel }
            val channelChanged = incomingChannel.isNotBlank() && incomingChannel != found.lastChannel
            val updated = found.copy(lastSeenMs = now, lastChannel = nextChannel)
            clientsByToken[token] = updated
            emitClientsLocked()
            if (channelChanged) {
                onClientsChanged(clientsByToken.values.toList())
            }
            updated
        } ?: return AuthResult.Unauthorized("无效或已被吊销的访问令牌")

        if (requiredScope == BridgePermissionScope.FULL_CONTROL &&
            client.scope != BridgePermissionScope.FULL_CONTROL.cliValue
        ) {
            return AuthResult.Forbidden("当前客户端仅具备只读监控权限 (monitor-only)")
        }
        val activeChannel = incomingChannel.ifBlank { client.lastChannel }
        if (activeChannel.isNotBlank()) {
            _lastAccess.value = ActiveClientAccess(
                clientId = client.clientId,
                clientName = client.name,
                channel = activeChannel,
                atMs = now,
            )
        }
        return AuthResult.Authorized(client)
    }

    private fun normalizeChannel(raw: String): String {
        val trimmed = raw.trim().lowercase()
        if (trimmed.isEmpty()) return ""
        return when (trimmed) {
            "adb", "lan", "tailnet", "cloudflared", "ssh", "direct", "mcp", "mcp-local", "local", "cli-local" -> trimmed
            else -> trimmed.take(24)
        }
    }

    /**
     * 查询固定 clientId 的本机 MCP 客户端凭证（不触发新建）。
     */
    fun findLocalMcpClient(): StoredPairedClient? {
        synchronized(lock) {
            return clientsByToken.values.firstOrNull { it.clientId == LOCAL_MCP_CLIENT_ID }
        }
    }

    /**
     * 幂等获取或创建本机 MCP 客户端持久 Token（供 DSH Go / Termux 等本机应用直连 127.0.0.1/mcp）。
     */
    fun getOrCreateLocalMcpClient(
        defaultScope: BridgePermissionScope = BridgePermissionScope.FULL_CONTROL,
    ): StoredPairedClient {
        synchronized(lock) {
            val existing = clientsByToken.values.firstOrNull { it.clientId == LOCAL_MCP_CLIENT_ID }
            if (existing != null) return existing
            val now = System.currentTimeMillis()
            val token = generateAccessTokenLocked()
            val created = StoredPairedClient(
                clientId = LOCAL_MCP_CLIENT_ID,
                name = LOCAL_MCP_CLIENT_NAME,
                token = token,
                scope = defaultScope.cliValue,
                createdAtMs = now,
                lastSeenMs = now,
                lastChannel = "mcp-local",
            )
            clientsByToken[token] = created
            emitClientsLocked()
            onClientsChanged(clientsByToken.values.toList())
            return created
        }
    }

    /**
     * 轮换（重新生成）本机 MCP 客户端的 Bearer Token，旧 Token 立即失效。
     */
    fun rotateLocalMcpToken(
        scopeOverride: BridgePermissionScope? = null,
    ): StoredPairedClient {
        synchronized(lock) {
            val existing = clientsByToken.values.firstOrNull { it.clientId == LOCAL_MCP_CLIENT_ID }
            if (existing != null) {
                clientsByToken.remove(existing.token)
            }
            val now = System.currentTimeMillis()
            val newToken = generateAccessTokenLocked()
            val nextScope = scopeOverride?.cliValue
                ?: existing?.scope
                ?: BridgePermissionScope.FULL_CONTROL.cliValue
            val rotated = StoredPairedClient(
                clientId = LOCAL_MCP_CLIENT_ID,
                name = existing?.name ?: LOCAL_MCP_CLIENT_NAME,
                token = newToken,
                scope = nextScope,
                createdAtMs = existing?.createdAtMs ?: now,
                lastSeenMs = now,
                lastChannel = existing?.lastChannel?.ifBlank { "mcp-local" } ?: "mcp-local",
            )
            clientsByToken[newToken] = rotated
            if (_lastAccess.value?.clientId == LOCAL_MCP_CLIENT_ID) {
                _lastAccess.value = null
            }
            emitClientsLocked()
            onClientsChanged(clientsByToken.values.toList())
            return rotated
        }
    }

    private fun generateAccessTokenLocked(): String {
        val tokenBytes = ByteArray(32)
        random.nextBytes(tokenBytes)
        return "esp_tok_" + tokenBytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    companion object {
        const val LOCAL_MCP_CLIENT_ID = "local-mcp-agent"
        const val LOCAL_MCP_CLIENT_NAME = "本机 MCP/CLI"
    }

    fun updateClientScope(clientId: String, scope: BridgePermissionScope) {
        synchronized(lock) {
            val entry = clientsByToken.entries.firstOrNull { it.value.clientId == clientId } ?: return
            clientsByToken[entry.key] = entry.value.copy(scope = scope.cliValue)
            emitClientsLocked()
            onClientsChanged(clientsByToken.values.toList())
        }
    }

    fun revokeClient(clientId: String) {
        synchronized(lock) {
            val removed = clientsByToken.entries.removeIf { it.value.clientId == clientId }
            if (removed) {
                if (_lastAccess.value?.clientId == clientId) {
                    _lastAccess.value = null
                }
                emitClientsLocked()
                onClientsChanged(clientsByToken.values.toList())
            }
        }
    }

    private fun emitClientsLocked() {
        _clients.value = clientsByToken.values.map {
            PairedClientDto(
                clientId = it.clientId,
                name = it.name,
                scope = it.scope,
                createdAtMs = it.createdAtMs,
                lastSeenMs = it.lastSeenMs,
                lastChannel = it.lastChannel,
            )
        }
    }
}
