package com.esp32android.toolkit.core.bridge

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class BridgeSecurityAndStoreTest {

    @Test
    fun `auth manager enforces one-time pairing, scope checks, and revocation`() {
        val auth = BridgeAuthManager(nodeId = "node-test-1")
        val session = auth.createPairingSession(
            nodeName = "Pixel8",
            endpoints = listOf("lan=https://192.168.1.10:48322"),
            certSha256 = "abcd".repeat(16),
        )
        assertTrue(session.uri.startsWith("espbridge://pair?"))

        val firstExchange = auth.exchangePairCode(
            PairExchangeRequest(
                pairCode = session.pairCode,
                clientName = "dev-laptop",
                requestedScope = BridgePermissionScope.MONITOR_ONLY.cliValue,
            ),
        ).getOrThrow()
        assertTrue(firstExchange.token.startsWith("esp_tok_"))
        assertEquals(BridgePermissionScope.MONITOR_ONLY.cliValue, firstExchange.scope)

        // 同一 pairCode 重放必须失败
        assertTrue(
            auth.exchangePairCode(
                PairExchangeRequest(pairCode = session.pairCode, clientName = "replay"),
            ).isFailure,
        )

        val header = "Bearer ${firstExchange.token}"
        assertTrue(auth.authenticate(header, BridgePermissionScope.MONITOR_ONLY) is AuthResult.Authorized)
        assertTrue(auth.authenticate(header, BridgePermissionScope.FULL_CONTROL) is AuthResult.Forbidden)

        // 升级权限后应允许 FULL_CONTROL
        auth.updateClientScope(firstExchange.clientId, BridgePermissionScope.FULL_CONTROL)
        assertTrue(auth.authenticate(header, BridgePermissionScope.FULL_CONTROL) is AuthResult.Authorized)

        // 吊销后应立即返回 Unauthorized
        auth.revokeClient(firstExchange.clientId)
        assertTrue(auth.authenticate(header, BridgePermissionScope.MONITOR_ONLY) is AuthResult.Unauthorized)
    }

    @Test
    fun `blob store verifies sha256 and evicts oldest entries by LRU limit`() {
        val tempDir = Files.createTempDirectory("espbridge_blob_test").toFile()
        try {
            val store = BlobStore(cacheDir = tempDir, maxTotalBytes = 100L)
            val data1 = ByteArray(60) { 0x11 }
            val sha1 = BlobStore.sha256Hex(data1)

            // 校验错误摘要必须拒绝
            assertTrue(store.put("0".repeat(64), data1).isFailure)
            assertFalse(store.exists(sha1))

            assertTrue(store.put(sha1, data1).isSuccess)
            assertTrue(store.exists(sha1))
            assertArrayEquals(data1, store.readBytes(sha1))

            // 写入第二个 60 字节文件（总计 120 > 100），应自动淘汰第一个
            Thread.sleep(20L)
            val data2 = ByteArray(60) { 0x22 }
            val sha2 = store.putAndHash(data2)
            assertTrue(store.exists(sha2))
            assertFalse(store.exists(sha1))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `lease manager prevents concurrent contention unless force is passed`() {
        val mgr = DeviceLeaseManager()
        val leaseA = mgr.acquireOrRenew(
            deviceId = 1,
            clientId = "agent-a",
            clientName = "AgentA",
            ttlSeconds = 60,
            force = false,
        )
        assertTrue(leaseA.isSuccess)
        assertTrue(mgr.ensureCanOperate(1, "agent-a"))
        assertFalse(mgr.ensureCanOperate(1, "agent-b"))

        // AgentB 不带 force 抢占应失败
        assertTrue(mgr.acquireOrRenew(1, "agent-b", "AgentB", 60, force = false).isFailure)

        // AgentB 带 force=true 抢占成功
        assertTrue(mgr.acquireOrRenew(1, "agent-b", "AgentB", 60, force = true).isSuccess)
        assertTrue(mgr.ensureCanOperate(1, "agent-b"))
        assertFalse(mgr.ensureCanOperate(1, "agent-a"))

        assertTrue(mgr.release(1, "agent-b"))
        assertTrue(mgr.ensureCanOperate(1, "agent-a"))
    }

    @Test
    fun `auth manager tracks client lastChannel and lastAccess across transports`() {
        val auth = BridgeAuthManager(nodeId = "node-test-channel")
        val session = auth.createPairingSession(
            nodeName = "TestPhone",
            endpoints = listOf("adb=http://127.0.0.1:48321"),
            certSha256 = "",
        )
        val exchange = auth.exchangePairCode(
            PairExchangeRequest(
                pairCode = session.pairCode,
                clientName = "win-workstation",
                requestedScope = BridgePermissionScope.FULL_CONTROL.cliValue,
            ),
        ).getOrThrow()

        val header = "Bearer ${exchange.token}"
        assertTrue(auth.authenticate(header, BridgePermissionScope.MONITOR_ONLY, "tailnet") is AuthResult.Authorized)
        assertEquals("tailnet", auth.clients.value.single().lastChannel)
        assertEquals("tailnet", auth.lastAccess.value?.channel)
        assertEquals("win-workstation", auth.lastAccess.value?.clientName)

        // 空通道头不会清空已记忆通道
        assertTrue(auth.authenticate(header, BridgePermissionScope.MONITOR_ONLY, "") is AuthResult.Authorized)
        assertEquals("tailnet", auth.clients.value.single().lastChannel)

        // 切换为 LAN 后自动规范化并刷新最近接入记录
        assertTrue(auth.authenticate(header, BridgePermissionScope.FULL_CONTROL, " LAN ") is AuthResult.Authorized)
        assertEquals("lan", auth.clients.value.single().lastChannel)
        assertEquals("lan", auth.lastAccess.value?.channel)

        // 吊销后清理最近接入显示
        auth.revokeClient(exchange.clientId)
        assertNull(auth.lastAccess.value)
    }

    @Test
    fun `auth manager manages idempotent local MCP token rotation and channel tracking`() {
        var persistedCount = 0
        val auth = BridgeAuthManager(
            nodeId = "node-mcp",
            onClientsChanged = { persistedCount = it.size },
        )
        assertNull(auth.findLocalMcpClient())

        val first = auth.getOrCreateLocalMcpClient()
        assertEquals(BridgeAuthManager.LOCAL_MCP_CLIENT_ID, first.clientId)
        assertTrue(first.token.startsWith("esp_tok_"))
        assertEquals(1, persistedCount)

        // 幂等获取不重复新增或更换 Token
        val second = auth.getOrCreateLocalMcpClient()
        assertEquals(first.token, second.token)
        assertEquals(1, auth.clients.value.size)

        // 使用 mcp-local / local / cli-local 通道鉴权会刷新 lastAccess 并保留规范名称
        assertTrue(
            auth.authenticate("Bearer ${first.token}", BridgePermissionScope.FULL_CONTROL, "mcp-local") is AuthResult.Authorized,
        )
        assertEquals("mcp-local", auth.lastAccess.value?.channel)
        assertEquals(BridgeAuthManager.LOCAL_MCP_CLIENT_NAME, auth.lastAccess.value?.clientName)

        assertTrue(
            auth.authenticate("Bearer ${first.token}", BridgePermissionScope.FULL_CONTROL, "local") is AuthResult.Authorized,
        )
        assertEquals("local", auth.lastAccess.value?.channel)

        assertTrue(
            auth.authenticate("Bearer ${first.token}", BridgePermissionScope.MONITOR_ONLY, "cli-local") is AuthResult.Authorized,
        )
        assertEquals("cli-local", auth.lastAccess.value?.channel)

        // 轮换 Token 后旧令牌立即失效，新令牌生效
        val rotated = auth.rotateLocalMcpToken()
        assertFalse(rotated.token == first.token)
        assertTrue(
            auth.authenticate("Bearer ${first.token}", BridgePermissionScope.MONITOR_ONLY, "mcp-local") is AuthResult.Unauthorized,
        )
        assertTrue(
            auth.authenticate("Bearer ${rotated.token}", BridgePermissionScope.FULL_CONTROL, "mcp-local") is AuthResult.Authorized,
        )
    }
}
