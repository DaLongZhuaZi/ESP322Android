package com.esp32android.toolkit.core.bridge

import com.esp32android.toolkit.core.protocol.chip.PartitionEntry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.Base64

class McpBridgeHandlerTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun fullClient() = StoredPairedClient(
        clientId = BridgeAuthManager.LOCAL_MCP_CLIENT_ID,
        name = BridgeAuthManager.LOCAL_MCP_CLIENT_NAME,
        token = "esp_tok_test_full",
        scope = BridgePermissionScope.FULL_CONTROL.cliValue,
        createdAtMs = 1000L,
        lastSeenMs = 1000L,
        lastChannel = "mcp-local",
    )

    private fun monitorClient() = fullClient().copy(
        clientId = "monitor-client",
        scope = BridgePermissionScope.MONITOR_ONLY.cliValue,
    )

    private class FakeSerialHandle(
        private val onWrite: suspend (ByteArray, MutableSharedFlow<ByteArray>) -> Unit = { _, _ -> },
    ) : RemoteSerialHandle {
        private val rxFlow = MutableSharedFlow<ByteArray>(replay = 4, extraBufferCapacity = 16)
        override val incomingBytes: Flow<ByteArray> = rxFlow.asSharedFlow()
        val written = mutableListOf<ByteArray>()
        var closed = false

        fun emitRx(bytes: ByteArray) {
            rxFlow.tryEmit(bytes)
        }

        override suspend fun writeBytes(data: ByteArray) {
            written.add(data)
            onWrite(data, rxFlow)
        }

        override suspend fun updateControl(baudRate: Int?, dtr: Boolean?, rts: Boolean?) = Unit

        override suspend fun close() {
            closed = true
        }
    }

    private class FakeHardwareDelegate : BridgeHardwareDelegate {
        var devices = listOf(
            BridgeDeviceDto(
                deviceId = 1001,
                vendorId = 0x303A,
                productId = 0x1001,
                vendorIdHex = "0x303A",
                productIdHex = "0x1001",
                productName = "ESP32-S3 USB JTAG",
                driverName = "CDC/ACM",
                isEspNativeUsb = true,
                hasPermission = true,
                isConnected = true,
            ),
        )
        var lastErase: EraseRequest? = null
        var lastFlashReq: FlashJobRequest? = null
        var lastReset: ResetRequest? = null
        var serialFactory: (Int, Int?) -> FakeSerialHandle = { _, _ -> FakeSerialHandle() }
        private val jobFlows = HashMap<String, MutableStateFlow<FlashJobStatusDto>>()

        override suspend fun getNodeInfo() = NodeInfoDto(
            nodeId = "node-1",
            nodeName = "TestPhone",
            model = "Xiaomi Test",
            batteryPercent = 88,
            usbHostSupported = true,
            activeEndpoints = mapOf("adb" to "http://127.0.0.1:48321"),
            connectedDeviceCount = devices.size,
        )

        override suspend fun listDevices(): List<BridgeDeviceDto> = devices

        override suspend fun probeDevice(deviceId: Int) = ProbeResponseDto(
            chip = "ESP32-S3",
            architecture = "Xtensa LX7",
            inStubMode = true,
            secureBoot = false,
            flashEncryption = false,
        )

        override suspend fun readPartitions(deviceId: Int) = listOf(
            PartitionEntry(type = 1, subtype = 2, typeName = "data", subtypeName = "nvs", offset = 0x9000L, size = 0x5000L, label = "nvs", encrypted = false),
            PartitionEntry(type = 0, subtype = 16, typeName = "app", subtypeName = "ota_0", offset = 0x10000L, size = 0x140000L, label = "app0", encrypted = false),
        )

        override suspend fun startFlashJob(deviceId: Int, req: FlashJobRequest, blobStore: BlobStore): String {
            lastFlashReq = req
            val flow = MutableStateFlow(
                FlashJobStatusDto(
                    jobId = "job-1",
                    phase = "SUCCESS",
                    progressPercent = 100f,
                    speedKBps = 512f,
                    message = "烧录完成",
                    done = true,
                    success = true,
                ),
            )
            jobFlows["job-1"] = flow
            return "job-1"
        }

        override suspend fun getJobStatus(jobId: String): FlashJobStatusDto? = jobFlows[jobId]?.value

        override suspend fun cancelJob(jobId: String): Boolean = false

        override fun observeJobEvents(jobId: String): StateFlow<FlashJobStatusDto>? = jobFlows[jobId]

        override suspend fun resetDevice(deviceId: Int, req: ResetRequest) {
            lastReset = req
        }

        override suspend fun eraseDevice(deviceId: Int, req: EraseRequest) {
            lastErase = req
        }

        override suspend fun dumpFlash(deviceId: Int, req: DumpRequest, blobStore: BlobStore): DumpResponse {
            val payload = ByteArray(req.size.toInt()) { i -> (i and 0xFF).toByte() }
            val sha = blobStore.putAndHash(payload)
            return DumpResponse(sha256 = sha, size = payload.size)
        }

        override suspend fun openSerialSession(deviceId: Int, baudRate: Int?): RemoteSerialHandle {
            return serialFactory(deviceId, baudRate)
        }
    }

    @Test
    fun `mcp handshake, notifications, ping, resources and prompts conform to JSON-RPC 2_0`() = runBlocking {
        val delegate = FakeHardwareDelegate()
        val handler = McpBridgeHandler(delegate, blobStore = null)
        val client = fullClient()

        // 1. initialize 协商旧版本 2024-11-05
        val initResp = handler.handlePayload(
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05"}}""",
            client,
        )!!
        val initObj = json.parseToJsonElement(initResp).jsonObject["result"]!!.jsonObject
        assertEquals("2024-11-05", initObj["protocolVersion"]!!.jsonPrimitive.content)
        assertEquals(McpBridgeHandler.SERVER_NAME, initObj["serverInfo"]!!.jsonObject["name"]!!.jsonPrimitive.content)

        // 2. notification 必须返回 null（对应 HTTP 202）
        val notifResp = handler.handlePayload(
            """{"jsonrpc":"2.0","method":"notifications/initialized"}""",
            client,
        )
        assertNull(notifResp)

        // 3. batch 请求含 1 条通知 + 1 条 ping，仅返回 1 条响应
        val batchResp = handler.handlePayload(
            """[{"jsonrpc":"2.0","method":"notifications/initialized"},{"jsonrpc":"2.0","id":"p1","method":"ping"}]""",
            client,
        )!!
        val batchArr = json.parseToJsonElement(batchResp).jsonArray
        assertEquals(1, batchArr.size)
        assertEquals("p1", batchArr[0].jsonObject["id"]!!.jsonPrimitive.content)

        // 4. tools/list 返回全部 10 个工具
        val toolsResp = handler.handlePayload(
            """{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}""",
            client,
        )!!
        val tools = json.parseToJsonElement(toolsResp).jsonObject["result"]!!
            .jsonObject["tools"]!!.jsonArray
        assertEquals(10, tools.size)
        assertEquals(
            McpBridgeHandler.TOOL_NAMES,
            tools.map { it.jsonObject["name"]!!.jsonPrimitive.content },
        )

        // 5. resources/list & resources/read
        val resRead = handler.handlePayload(
            """{"jsonrpc":"2.0","id":3,"method":"resources/read","params":{"uri":"espbridge://node"}}""",
            client,
        )!!
        val contents = json.parseToJsonElement(resRead).jsonObject["result"]!!
            .jsonObject["contents"]!!.jsonArray
        assertTrue(contents[0].jsonObject["text"]!!.jsonPrimitive.content.contains("TestPhone"))

        // 6. prompts/get
        val promptResp = handler.handlePayload(
            """{"jsonrpc":"2.0","id":4,"method":"prompts/get","params":{"name":"diagnose-device","arguments":{"deviceId":"1001"}}}""",
            client,
        )!!
        val promptMsgs = json.parseToJsonElement(promptResp).jsonObject["result"]!!
            .jsonObject["messages"]!!.jsonArray
        assertTrue(promptMsgs[0].jsonObject["content"]!!.jsonObject["text"]!!.jsonPrimitive.content.contains("deviceId=1001"))
    }

    @Test
    fun `monitor-only blocks mutating tools while allowing reads and serial monitoring`() = runBlocking {
        val tempDir = Files.createTempDirectory("mcp_test_scope").toFile()
        try {
            val delegate = FakeHardwareDelegate()
            delegate.serialFactory = { _, _ ->
                FakeSerialHandle().apply { emitRx("READY OK\r\n".toByteArray()) }
            }
            val handler = McpBridgeHandler(delegate, BlobStore(tempDir))
            val monitor = monitorClient()

            // 允许只读读取芯片与串口
            val probeResp = handler.handlePayload(
                """{"jsonrpc":"2.0","id":10,"method":"tools/call","params":{"name":"probe_chip","arguments":{}}}""",
                monitor,
            )!!
            val probeRes = json.parseToJsonElement(probeResp).jsonObject["result"]!!.jsonObject
            assertNull(probeRes["isError"])
            assertTrue(probeRes["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content.contains("ESP32-S3"))

            val serialResp = handler.handlePayload(
                """{"jsonrpc":"2.0","id":11,"method":"tools/call","params":{"name":"read_serial_until","arguments":{"untilPattern":"READY","timeoutMs":1500}}}""",
                monitor,
            )!!
            val serialText = json.parseToJsonElement(serialResp).jsonObject["result"]!!
                .jsonObject["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
            val serialPayload = json.parseToJsonElement(serialText).jsonObject
            assertTrue(serialPayload["matched"]!!.jsonPrimitive.boolean)
            assertEquals("pattern", serialPayload["reason"]!!.jsonPrimitive.content)

            // 禁止写/擦/刷操作
            for (mutatingTool in listOf("send_serial_frame", "reset_device", "dump_flash", "erase_flash", "flash_blobs")) {
                val blocked = handler.handlePayload(
                    """{"jsonrpc":"2.0","id":12,"method":"tools/call","params":{"name":"$mutatingTool","arguments":{}}}""",
                    monitor,
                )!!
                val res = json.parseToJsonElement(blocked).jsonObject["result"]!!.jsonObject
                assertTrue("Expected $mutatingTool to fail for monitor-only", res["isError"]!!.jsonPrimitive.boolean)
                assertTrue(res["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content.contains("只读权限"))
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `full-control executes binary frame CRC16, erase guard, dump base64 and flash_blobs`() = runBlocking {
        val tempDir = Files.createTempDirectory("mcp_test_exec").toFile()
        try {
            val delegate = FakeHardwareDelegate()
            var lastHandle: FakeSerialHandle? = null
            delegate.serialFactory = { _, _ ->
                FakeSerialHandle { _, rxFlow ->
                    rxFlow.tryEmit(byteArrayOf(0x01, 0x03, 0x00, 0x00))
                }.also { lastHandle = it }
            }
            val store = BlobStore(tempDir)
            val handler = McpBridgeHandler(delegate, store)
            val client = fullClient()

            // 1. send_serial_frame 带 CRC16-Modbus 组帧 + readAfterMs 回读
            val sendResp = handler.handlePayload(
                """
                {
                  "jsonrpc":"2.0","id":20,"method":"tools/call",
                  "params":{
                    "name":"send_serial_frame",
                    "arguments":{
                      "mode":"binary_frame",
                      "headerHex":"01 03",
                      "payloadText":"00 00 00 02",
                      "checksumAlgorithm":"crc16-modbus",
                      "readAfterMs":120
                    }
                  }
                }
                """.trimIndent(),
                client,
            )!!
            val sendRes = json.parseToJsonElement(sendResp).jsonObject["result"]!!.jsonObject
            assertNull(sendRes["isError"])
            val sendBody = json.parseToJsonElement(
                sendRes["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content,
            ).jsonObject
            assertEquals("01 03 00 00 00 02 C4 0B", sendBody["hexSent"]!!.jsonPrimitive.content)
            assertEquals(4, sendBody["replyByteCount"]!!.jsonPrimitive.int)
            assertTrue(lastHandle!!.closed)

            // 2. erase_flash eraseAll 缺 confirm 必须被拦截
            val blockedErase = handler.handlePayload(
                """{"jsonrpc":"2.0","id":21,"method":"tools/call","params":{"name":"erase_flash","arguments":{"eraseAll":true}}}""",
                client,
            )!!
            assertTrue(json.parseToJsonElement(blockedErase).jsonObject["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
            assertNull(delegate.lastErase)

            // 带 confirm=true 放行
            val okErase = handler.handlePayload(
                """{"jsonrpc":"2.0","id":22,"method":"tools/call","params":{"name":"erase_flash","arguments":{"eraseAll":true,"confirm":true}}}""",
                client,
            )!!
            assertNull(json.parseToJsonElement(okErase).jsonObject["result"]!!.jsonObject["isError"])
            assertTrue(delegate.lastErase!!.eraseAll)

            // 3. dump_flash 支持十六进制偏移并返回 Base64
            val dumpResp = handler.handlePayload(
                """{"jsonrpc":"2.0","id":23,"method":"tools/call","params":{"name":"dump_flash","arguments":{"offset":"0x8000","size":"16"}}}""",
                client,
            )!!
            val dumpText = json.parseToJsonElement(dumpResp).jsonObject["result"]!!
                .jsonObject["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
            val dumpBody = json.parseToJsonElement(dumpText).jsonObject
            assertEquals(32768, dumpBody["offset"]!!.jsonPrimitive.int)
            assertEquals(16, Base64.getDecoder().decode(dumpBody["dataBase64"]!!.jsonPrimitive.content).size)

            // 4. flash_blobs 直接传 dataBase64 完成刷写并存入 BlobStore
            val firmwareBytes = byteArrayOf(0xE9.toByte(), 0x02, 0x02, 0x20, 0x55, 0x66)
            val firmwareB64 = Base64.getEncoder().encodeToString(firmwareBytes)
            val flashResp = handler.handlePayload(
                """
                {
                  "jsonrpc":"2.0","id":24,"method":"tools/call",
                  "params":{
                    "name":"flash_blobs",
                    "arguments":{
                      "regions":[{"offset":"0x10000","dataBase64":"$firmwareB64","label":"app"}],
                      "baudRate":460800
                    }
                  }
                }
                """.trimIndent(),
                client,
            )!!
            val flashRes = json.parseToJsonElement(flashResp).jsonObject["result"]!!.jsonObject
            assertNull(flashRes["isError"])
            val reqSent = delegate.lastFlashReq
            assertNotNull(reqSent)
            assertEquals(0x10000L, reqSent!!.regions.single().offset)
            assertEquals(460800, reqSent.options.baudRate)
            assertArrayEquals(firmwareBytes, store.readBytes(reqSent.regions.single().sha256))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `session termination cancels in-flight blocking tool and releases device lease`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val blockingDelegate = object : BridgeHardwareDelegate by FakeHardwareDelegate() {
            override suspend fun eraseDevice(deviceId: Int, req: EraseRequest) {
                started.complete(Unit)
                delay(60_000L)
            }
        }
        val leases = DeviceLeaseManager()
        val handler = McpBridgeHandler(blockingDelegate, blobStore = null, leaseManager = leases)
        val client = fullClient()

        val initOutcome = handler.handleRequest(
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26"}}""",
            client,
        )
        val sessionId = initOutcome.sessionId
        assertNotNull(sessionId)

        var caughtCancellation = false
        val job = launch(Dispatchers.IO) {
            try {
                handler.handleRequest(
                    """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"erase_flash","arguments":{"partitionLabel":"nvs"}}}""",
                    client,
                    incomingSessionId = sessionId,
                )
            } catch (_: kotlinx.coroutines.CancellationException) {
                caughtCancellation = true
            }
        }

        withTimeout(3_000L) { started.await() }
        assertNotNull(leases.getActiveLease(1001))

        val (cancelledCount, releasedCount) = handler.terminateSession(sessionId, client.clientId)
        withTimeout(3_000L) { job.join() }

        assertEquals(1, cancelledCount)
        assertEquals(1, releasedCount)
        assertTrue(caughtCancellation)
        assertNull(leases.getActiveLease(1001))

        // 终止后后续新请求仍立即正常工作
        val after = handler.handleRequest(
            """{"jsonrpc":"2.0","id":3,"method":"ping"}""",
            client,
        )
        assertNotNull(after.responseJson)
    }

    @Test
    fun `real BridgeServer survives unclean TCP disconnects, Keep-Alive 202 and DELETE mcp`() = runBlocking {
        val tempDir = Files.createTempDirectory("mcp_live_server").toFile()
        val port = ServerSocket(0).use { it.localPort }
        val auth = BridgeAuthManager(nodeId = "node-live-test")
        val localClient = auth.getOrCreateLocalMcpClient()
        val leases = DeviceLeaseManager()
        val delegate = FakeHardwareDelegate()
        val server = BridgeServer(
            config = BridgeConfig(host = "127.0.0.1", port = port),
            authManager = auth,
            blobStore = BlobStore(tempDir),
            leaseManager = leases,
            hardwareDelegate = delegate,
            nodeId = "node-live-test",
            nodeName = "TestPhone",
        )

        server.start()
        try {
            // 等待端口监听就绪
            var ready = false
            repeat(30) {
                if (!ready) {
                    runCatching { Socket("127.0.0.1", port).close() }
                        .onSuccess { ready = true }
                        .onFailure { delay(50L) }
                }
            }
            assertTrue("BridgeServer 未在预期时间内开启端口 $port", ready)

            // 1. 制造 6 次暴力异常断连（发送半截请求或空连接即断开，无 DELETE /mcp）
            repeat(3) {
                Socket("127.0.0.1", port).use { sock ->
                    val out = sock.getOutputStream()
                    out.write("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 512\r\n\r\n{\"jsonrpc\":\"2.0\"".toByteArray())
                    out.flush()
                }
                Socket("127.0.0.1", port).close()
            }

            // 2. 用单个 HTTP/1.1 Keep-Alive Socket 连续复用：initialize -> 202 通知 -> tools/list -> DELETE /mcp -> ping
            fun sendHttp(method: String, body: String?, sessionId: String?): Pair<Int, Map<String, String>> {
                val url = URL("http://127.0.0.1:$port/mcp")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = method
                    connectTimeout = 3000
                    readTimeout = 3000
                    setRequestProperty("Authorization", "Bearer ${localClient.token}")
                    if (!sessionId.isNullOrBlank()) {
                        setRequestProperty(BridgeServer.MCP_SESSION_HEADER, sessionId)
                    }
                    if (body != null) {
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json")
                        outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                    }
                }
                val code = conn.responseCode
                val hdrs = conn.headerFields.entries
                    .filter { it.key != null && it.value.isNotEmpty() }
                    .associate { it.key!!.lowercase() to it.value.first() }
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                return code to (hdrs + ("_body" to text))
            }

            val (c1, h1) = sendHttp(
                "POST",
                """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26"}}""",
                null,
            )
            assertEquals(200, c1)
            val sid = h1["mcp-session-id"]
            assertNotNull(sid)
            assertTrue(sid!!.isNotBlank())

            // 通知必须返回 202 且显式 Content-Length: 0（确保不卡 Keep-Alive）
            val (c2, h2) = sendHttp(
                "POST",
                """{"jsonrpc":"2.0","method":"notifications/initialized"}""",
                sid,
            )
            assertEquals(202, c2)
            assertEquals("0", h2["content-length"])
            assertEquals("", h2["_body"])

            // 紧接着同一会话调用 tools/list
            val (c3, h3) = sendHttp(
                "POST",
                """{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}""",
                sid,
            )
            assertEquals(200, c3)
            assertTrue(h3["_body"]!!.contains("probe_chip"))

            // 发送 DELETE /mcp 收尾
            val (c4, h4) = sendHttp("DELETE", null, sid)
            assertEquals(200, c4)
            assertTrue(h4["_body"]!!.contains("\"closed\":true"))

            // DELETE 之后新会话发 ping 依然毫秒级正常响应
            val (c5, h5) = sendHttp("POST", """{"jsonrpc":"2.0","id":3,"method":"ping"}""", null)
            assertEquals(200, c5)
            assertTrue(h5["_body"]!!.contains("\"result\":{}"))
        } finally {
            server.stop()
            tempDir.deleteRecursively()
        }
    }
}
