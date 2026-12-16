package com.esp32android.toolkit.core.bridge

import com.esp32android.toolkit.core.protocol.engine.AfterResetMode
import com.esp32android.toolkit.core.protocol.engine.BeforeResetMode
import com.esp32android.toolkit.core.protocol.engine.FlashFreq
import com.esp32android.toolkit.core.protocol.engine.FlashMode
import com.esp32android.toolkit.core.protocol.engine.FlashOptions
import com.esp32android.toolkit.core.terminal.BinaryFrameBuilder
import com.esp32android.toolkit.core.terminal.BinaryFrameSpec
import com.esp32android.toolkit.core.terminal.ChecksumAlgorithm
import com.esp32android.toolkit.core.terminal.ChecksumScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.util.Base64

/**
 * MCP 请求分发响应封装，携带可选签发/复用的 `Mcp-Session-Id`。
 */
data class McpDispatchResult(
    val responseJson: String?,
    val sessionId: String? = null,
    val isInitialize: Boolean = false,
)

/**
 * 轻量 MCP Streamable HTTP 会话与在途协程追踪器：
 * - 为 `initialize` 签发或复用 `Mcp-Session-Id`；
 * - 记录每个会话下的在途 `Job`，收到 `DELETE /mcp` 时即时取消并清理设备租约。
 */
private class McpSessionTracker {
    private val sessions = ConcurrentHashMap<String, String>() // sessionId -> clientId
    private val activeJobs = ConcurrentHashMap<String, MutableSet<Job>>() // sessionKey -> Jobs

    fun openOrReuse(incomingSessionId: String?, clientId: String): String {
        val clean = incomingSessionId?.trim().orEmpty()
        if (clean.isNotEmpty() && sessions[clean] == clientId) {
            return clean
        }
        val created = UUID.randomUUID().toString()
        sessions[created] = clientId
        return created
    }

    fun resolveSessionKey(incomingSessionId: String?, clientId: String): String {
        val clean = incomingSessionId?.trim().orEmpty()
        return if (clean.isNotEmpty()) clean else "client:$clientId"
    }

    fun registerJob(sessionKey: String, job: Job) {
        val set = activeJobs.computeIfAbsent(sessionKey) {
            Collections.newSetFromMap(ConcurrentHashMap<Job, Boolean>())
        }
        set.add(job)
    }

    fun unregisterJob(sessionKey: String, job: Job) {
        activeJobs[sessionKey]?.remove(job)
    }

    fun terminate(sessionId: String?, clientId: String): Int {
        var cancelled = 0
        val cleanSid = sessionId?.trim().orEmpty()
        if (cleanSid.isNotEmpty()) {
            sessions.remove(cleanSid)
            cancelled += cancelJobsForKey(cleanSid)
        } else {
            val matchedSids = sessions.entries.filter { it.value == clientId }.map { it.key }
            matchedSids.forEach { sid ->
                sessions.remove(sid)
                cancelled += cancelJobsForKey(sid)
            }
        }
        cancelled += cancelJobsForKey("client:$clientId")
        return cancelled
    }

    fun cancelAll() {
        val keys = activeJobs.keys.toList()
        keys.forEach { key -> cancelJobsForKey(key) }
        sessions.clear()
    }

    private fun cancelJobsForKey(key: String): Int {
        val jobs = activeJobs.remove(key) ?: return 0
        var count = 0
        jobs.forEach { job ->
            if (job.isActive) {
                job.cancel(CancellationException("MCP 会话已由客户端终止"))
                count++
            }
        }
        return count
    }
}

/**
 * Android 原生 MCP（Model Context Protocol，模型上下文协议）Streamable HTTP 处理器。
 *
 * 复用 [BridgeHardwareDelegate]、[BlobStore]、[DeviceLeaseManager] 与 [BinaryFrameBuilder]，
 * 让本机 DSH Go / Termux 与远程已配对 Agent 无需跨 App 文件路径权限即可直连操控 ESP32。
 */
class McpBridgeHandler(
    private val hardwareDelegate: BridgeHardwareDelegate?,
    private val blobStore: BlobStore?,
    private val leaseManager: DeviceLeaseManager = DeviceLeaseManager(),
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    },
) {
    private val sessionTracker = McpSessionTracker()

    /**
     * 处理单个或批量 JSON-RPC 2.0 请求文本（兼容旧调用签名）。
     */
    suspend fun handlePayload(rawBody: String, client: StoredPairedClient): String? =
        handleRequest(rawBody, client, incomingSessionId = null).responseJson

    /**
     * 处理单个或批量 JSON-RPC 2.0 请求文本，并在 `Dispatchers.IO` 上执行、追踪会话与超时护栏。
     *
     * @return [McpDispatchResult]；当请求全为通知（Notification）时 `responseJson` 为 `null`（应回 202）。
     */
    suspend fun handleRequest(
        rawBody: String,
        client: StoredPairedClient,
        incomingSessionId: String? = null,
    ): McpDispatchResult {
        if (rawBody.isBlank()) {
            return McpDispatchResult(
                responseJson = json.encodeToString(errorResponse(JsonNull, -32600, "Invalid Request: 请求体为空")),
                sessionId = incomingSessionId,
            )
        }
        val element = runCatching { json.parseToJsonElement(rawBody) }.getOrElse { err ->
            return McpDispatchResult(
                responseJson = json.encodeToString(errorResponse(JsonNull, -32700, "Parse error: ${err.message ?: "JSON 格式错误"}")),
                sessionId = incomingSessionId,
            )
        }

        val sessionKey = sessionTracker.resolveSessionKey(incomingSessionId, client.clientId)
        return withContext(Dispatchers.IO) {
            val currentJob = kotlin.coroutines.coroutineContext[Job]
            if (currentJob != null) {
                sessionTracker.registerJob(sessionKey, currentJob)
            }
            try {
                var assignedSessionId: String? = incomingSessionId?.trim()?.takeIf { it.isNotEmpty() }
                var initFlag = false
                when (element) {
                    is JsonObject -> {
                        val single = handleSingle(element, client)
                        if (single.isInitialize) {
                            initFlag = true
                            assignedSessionId = sessionTracker.openOrReuse(incomingSessionId, client.clientId)
                        }
                        McpDispatchResult(
                            responseJson = single.reply?.let { json.encodeToString(it) },
                            sessionId = assignedSessionId,
                            isInitialize = initFlag,
                        )
                    }
                    is JsonArray -> {
                        if (element.isEmpty()) {
                            return@withContext McpDispatchResult(
                                responseJson = json.encodeToString(errorResponse(JsonNull, -32600, "Invalid Request: 批量请求数组不能为空")),
                                sessionId = assignedSessionId,
                            )
                        }
                        val replies = buildList {
                            for (item in element) {
                                if (item is JsonObject) {
                                    val single = handleSingle(item, client)
                                    if (single.isInitialize) {
                                        initFlag = true
                                        assignedSessionId = sessionTracker.openOrReuse(incomingSessionId, client.clientId)
                                    }
                                    single.reply?.let(::add)
                                } else {
                                    add(errorResponse(JsonNull, -32600, "Invalid Request: 批量元素必须为 JSON 对象"))
                                }
                            }
                        }
                        McpDispatchResult(
                            responseJson = if (replies.isEmpty()) null else json.encodeToString(JsonArray(replies)),
                            sessionId = assignedSessionId,
                            isInitialize = initFlag,
                        )
                    }
                    else -> McpDispatchResult(
                        responseJson = json.encodeToString(errorResponse(JsonNull, -32600, "Invalid Request: 根节点必须为 JSON 对象或数组")),
                        sessionId = assignedSessionId,
                    )
                }
            } finally {
                if (currentJob != null) {
                    sessionTracker.unregisterJob(sessionKey, currentJob)
                }
            }
        }
    }

    /**
     * 处理 `DELETE /mcp` 会话终止请求：立即取消该会话在途协程并清理该客户端残余设备租约。
     */
    fun terminateSession(sessionId: String?, clientId: String): Pair<Int, Int> {
        val cancelledJobs = sessionTracker.terminate(sessionId, clientId)
        val releasedLeases = leaseManager.releaseAllForClient(clientId)
        return cancelledJobs to releasedLeases
    }

    /**
     * 在服务停止时取消全部在途 MCP 请求。
     */
    fun cancelAll() {
        sessionTracker.cancelAll()
    }

    private data class SingleHandleOutcome(
        val reply: JsonObject?,
        val isInitialize: Boolean = false,
    )

    private suspend fun handleSingle(req: JsonObject, client: StoredPairedClient): SingleHandleOutcome {
        val hasId = req.containsKey("id")
        val id = req["id"] ?: JsonNull
        val jsonrpc = req["jsonrpc"]?.let { it as? JsonPrimitive }?.contentOrNull
        val method = req["method"]?.let { it as? JsonPrimitive }?.contentOrNull

        if (jsonrpc != "2.0" || method.isNullOrBlank()) {
            return SingleHandleOutcome(
                if (hasId) errorResponse(id, -32600, "Invalid Request: 缺少合法 jsonrpc 或 method") else null,
            )
        }

        // JSON-RPC 通知（无 id）或 MCP notifications/* 不产生响应体
        if (!hasId || method.startsWith("notifications/")) {
            return SingleHandleOutcome(null)
        }

        val params = (req["params"] as? JsonObject) ?: EMPTY_OBJECT
        return try {
            when (method) {
                "initialize" -> SingleHandleOutcome(resultResponse(id, handleInitialize(params)), isInitialize = true)
                "ping" -> SingleHandleOutcome(resultResponse(id, EMPTY_OBJECT))
                "tools/list" -> SingleHandleOutcome(resultResponse(id, buildJsonObject { put("tools", toolSchemas) }))
                "tools/call" -> SingleHandleOutcome(handleToolCall(id, params, client))
                "resources/list" -> SingleHandleOutcome(resultResponse(id, buildJsonObject { put("resources", resourceSchemas) }))
                "resources/read" -> SingleHandleOutcome(handleResourceRead(id, params))
                "prompts/list" -> SingleHandleOutcome(resultResponse(id, buildJsonObject { put("prompts", promptSchemas) }))
                "prompts/get" -> SingleHandleOutcome(handlePromptGet(id, params))
                else -> SingleHandleOutcome(errorResponse(id, -32601, "Method not found: $method"))
            }
        } catch (err: McpRpcException) {
            SingleHandleOutcome(errorResponse(id, err.code, err.message))
        } catch (to: TimeoutCancellationException) {
            SingleHandleOutcome(errorResponse(id, -32603, "请求执行超时: ${to.message ?: "请检查 USB 连接后重试"}"))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            SingleHandleOutcome(errorResponse(id, -32603, t.message ?: "内部执行错误"))
        }
    }

    private fun handleInitialize(params: JsonObject): JsonObject {
        val requested = params.str("protocolVersion").orEmpty()
        val version = if (requested in SUPPORTED_PROTOCOL_VERSIONS) requested else LATEST_PROTOCOL_VERSION
        return buildJsonObject {
            put("protocolVersion", version)
            put(
                "capabilities",
                buildJsonObject {
                    put("tools", EMPTY_OBJECT)
                    put("resources", EMPTY_OBJECT)
                    put("prompts", EMPTY_OBJECT)
                },
            )
            put(
                "serverInfo",
                buildJsonObject {
                    put("name", SERVER_NAME)
                    put("version", SERVER_VERSION)
                },
            )
            put(
                "instructions",
                "ESP322Android 原生 Android USB-OTG MCP 服务。" +
                    "1. 先调用 list_devices 获取或确认目标 deviceId（单台设备时可省略 deviceId 自动选中）。" +
                    "2. 刷写 (flash_blobs) 与擦除 (erase_flash)、写入串口 (send_serial_frame) 等修改操作需要 full-control 权限。" +
                    "3. 固件镜像直接通过 flash_blobs 的 regions[].dataBase64 传入，无需跨应用文件路径权限。" +
                    "4. 全片擦除 (eraseAll=true) 必须同时传入 confirm=true（或 confirmEraseAll=true）。",
            )
        }
    }

    private suspend fun handleToolCall(
        id: JsonElement,
        params: JsonObject,
        client: StoredPairedClient,
    ): JsonObject {
        val name = params.str("name")
            ?: throw McpRpcException(-32602, "缺少必填参数 name")
        if (name !in TOOL_NAMES) {
            throw McpRpcException(-32602, "未知工具: $name")
        }
        val args = (params["arguments"] as? JsonObject) ?: EMPTY_OBJECT
        val result = try {
            when (name) {
                "node_status" -> callNodeStatus()
                "list_devices" -> callListDevices()
                "probe_chip" -> callProbeChip(args)
                "read_partitions" -> callReadPartitions(args)
                "read_serial_until" -> callReadSerialUntil(args)
                "send_serial_frame" -> {
                    requireFullControl(client)
                    callSendSerialFrame(args, client)
                }
                "reset_device" -> {
                    requireFullControl(client)
                    callResetDevice(args, client)
                }
                "dump_flash" -> {
                    requireFullControl(client)
                    callDumpFlash(args, client)
                }
                "erase_flash" -> {
                    requireFullControl(client)
                    callEraseFlash(args, client)
                }
                "flash_blobs" -> {
                    requireFullControl(client)
                    callFlashBlobs(args, client)
                }
                else -> throw McpRpcException(-32602, "未知工具: $name")
            }
        } catch (err: McpToolError) {
            toolResult(err.message, isError = true)
        } catch (_: TimeoutCancellationException) {
            toolResult("工具 `$name` 执行超时，已中断保护；若目标板卡死，可检查 USB 连接或复位后重试。", isError = true)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            toolResult(t.message ?: "工具执行失败", isError = true)
        }
        return resultResponse(id, result)
    }

    private suspend fun callNodeStatus(): JsonObject {
        val delegate = requireDelegate()
        val info = withTimeout(10_000L) { delegate.getNodeInfo() }
        return toolJsonResult(json.encodeToString(info))
    }

    private suspend fun callListDevices(): JsonObject {
        val delegate = requireDelegate()
        val devices = withTimeout(10_000L) { delegate.listDevices() }
        val payload = buildJsonObject {
            put("count", devices.size)
            put("devices", json.parseToJsonElement(json.encodeToString(devices)))
        }
        return toolJsonResult(json.encodeToString(payload))
    }

    private suspend fun callProbeChip(args: JsonObject): JsonObject {
        val delegate = requireDelegate()
        val deviceId = resolveDeviceId(delegate, args)
        val res = withTimeout(30_000L) { delegate.probeDevice(deviceId) }
        val payload = buildJsonObject {
            put("deviceId", deviceId)
            put("probe", json.parseToJsonElement(json.encodeToString(res)))
        }
        return toolJsonResult(json.encodeToString(payload))
    }

    private suspend fun callReadPartitions(args: JsonObject): JsonObject {
        val delegate = requireDelegate()
        val deviceId = resolveDeviceId(delegate, args)
        val partitions = withTimeout(30_000L) { delegate.readPartitions(deviceId) }
        val payload = buildJsonObject {
            put("deviceId", deviceId)
            put("partitions", json.parseToJsonElement(json.encodeToString(partitions)))
        }
        return toolJsonResult(json.encodeToString(payload))
    }

    private suspend fun callReadSerialUntil(args: JsonObject): JsonObject {
        val delegate = requireDelegate()
        val deviceId = resolveDeviceId(delegate, args)
        val baudRate = args.intVal("baudRate")
        val timeoutMs = (args.intVal("timeoutMs") ?: 3000).coerceIn(100, 30_000)
        val maxBytes = (args.intVal("maxBytes") ?: 16_384).coerceIn(64, 262_144)
        val untilPattern = args.str("untilPattern")?.takeIf { it.isNotEmpty() }

        val handle = delegate.openSerialSession(deviceId, baudRate)
        val buffer = ByteArrayOutputStream()
        var reason = "timeout"
        var matched = false

        try {
            try {
                withTimeout(timeoutMs.toLong()) {
                    handle.incomingBytes.collect { chunk ->
                        if (chunk.isNotEmpty()) {
                            val remaining = maxBytes - buffer.size()
                            if (remaining > 0) {
                                val toWrite = minOf(remaining, chunk.size)
                                buffer.write(chunk, 0, toWrite)
                            }
                            if (untilPattern != null) {
                                val textSoFar = buffer.toByteArray().toString(Charsets.UTF_8)
                                if (textSoFar.contains(untilPattern)) {
                                    matched = true
                                    reason = "pattern"
                                    throw StopCollectSignal()
                                }
                            }
                            if (buffer.size() >= maxBytes) {
                                reason = "max_bytes"
                                throw StopCollectSignal()
                            }
                        }
                    }
                }
            } catch (_: StopCollectSignal) {
                // 正常命中终止条件
            } catch (_: TimeoutCancellationException) {
                // 超时退出
            }
        } finally {
            runCatching { handle.close() }
        }

        val bytes = buffer.toByteArray()
        val payload = buildJsonObject {
            put("deviceId", deviceId)
            put("matched", matched)
            put("reason", reason)
            put("byteCount", bytes.size)
            put("text", bytes.toString(Charsets.UTF_8))
            put("dataBase64", Base64.getEncoder().encodeToString(bytes))
        }
        return toolJsonResult(json.encodeToString(payload))
    }

    private suspend fun callSendSerialFrame(args: JsonObject, client: StoredPairedClient): JsonObject {
        val delegate = requireDelegate()
        val deviceId = resolveDeviceId(delegate, args)
        val mode = args.str("mode")?.lowercase() ?: when {
            args.containsKey("headerHex") || args.containsKey("checksumAlgorithm") -> "binary_frame"
            args.containsKey("hex") -> "hex"
            else -> "text"
        }

        val bytesToSend: ByteArray = when (mode) {
            "text" -> {
                val text = args.str("text")
                    ?: throw McpToolError("mode=text 时必须提供 text 字段")
                val appendNl = args.boolVal("appendNewline") ?: false
                val finalText = if (appendNl && !text.endsWith("\n")) "$text\r\n" else text
                finalText.toByteArray(Charsets.UTF_8)
            }
            "hex" -> {
                val hex = args.str("hex")
                    ?: throw McpToolError("mode=hex 时必须提供 hex 字段")
                BinaryFrameBuilder.parseHexString(hex).getOrElse {
                    throw McpToolError("HEX 解析失败: ${it.message}")
                }
            }
            "binary_frame" -> {
                val algoRaw = args.str("checksumAlgorithm")?.lowercase() ?: "none"
                val algo = ChecksumAlgorithm.entries.firstOrNull { it.cliName == algoRaw }
                    ?: throw McpToolError("不支持的 checksumAlgorithm: $algoRaw")
                val scope = when (args.str("checksumScope")?.lowercase()) {
                    "payload_only" -> ChecksumScope.PAYLOAD_ONLY
                    else -> ChecksumScope.HEADER_AND_PAYLOAD
                }
                val spec = BinaryFrameSpec(
                    headerHex = args.str("headerHex").orEmpty(),
                    payloadText = args.str("payloadText").orEmpty(),
                    payloadIsHex = args.boolVal("payloadIsHex") ?: true,
                    checksumAlgorithm = algo,
                    checksumScope = scope,
                    tailHex = args.str("tailHex").orEmpty(),
                )
                BinaryFrameBuilder.build(spec).getOrElse {
                    throw McpToolError("组装二进制帧失败: ${it.message}")
                }
            }
            else -> throw McpToolError("不支持的发送模式 mode=$mode（可选 text / hex / binary_frame）")
        }

        if (bytesToSend.isEmpty()) {
            throw McpToolError("待发送字节为空")
        }

        val baudRate = args.intVal("baudRate")
        val readAfterMs = (args.intVal("readAfterMs") ?: 0).coerceIn(0, 5_000)

        return withDeviceLease(deviceId, client, ttlSeconds = 60) {
            val handle = delegate.openSerialSession(deviceId, baudRate)
            val rxBuffer = ByteArrayOutputStream()
            try {
                if (readAfterMs > 0) {
                    coroutineScope {
                        val collector = launch {
                            handle.incomingBytes.collect { chunk ->
                                if (chunk.isNotEmpty() && rxBuffer.size() < 65_536) {
                                    rxBuffer.write(chunk, 0, minOf(chunk.size, 65_536 - rxBuffer.size()))
                                }
                            }
                        }
                        delay(40)
                        handle.writeBytes(bytesToSend)
                        delay(readAfterMs.toLong())
                        collector.cancel()
                    }
                } else {
                    handle.writeBytes(bytesToSend)
                }
            } finally {
                runCatching { handle.close() }
            }

            val payload = buildJsonObject {
                put("ok", true)
                put("deviceId", deviceId)
                put("mode", mode)
                put("bytesSent", bytesToSend.size)
                put("hexSent", BinaryFrameBuilder.formatHex(bytesToSend))
                if (readAfterMs > 0) {
                    val rx = rxBuffer.toByteArray()
                    put("replyByteCount", rx.size)
                    put("replyText", rx.toString(Charsets.UTF_8))
                    put("replyHex", BinaryFrameBuilder.formatHex(rx))
                }
            }
            toolJsonResult(json.encodeToString(payload))
        }
    }

    private suspend fun callResetDevice(args: JsonObject, client: StoredPairedClient): JsonObject {
        val delegate = requireDelegate()
        val deviceId = resolveDeviceId(delegate, args)
        val req = ResetRequest(
            mode = args.str("mode") ?: "hard_reset",
            dtr = args.boolVal("dtr"),
            rts = args.boolVal("rts"),
        )
        return withDeviceLease(deviceId, client, ttlSeconds = 30) {
            withTimeout(15_000L) { delegate.resetDevice(deviceId, req) }
            val payload = buildJsonObject {
                put("ok", true)
                put("deviceId", deviceId)
                put("mode", req.mode)
            }
            toolJsonResult(json.encodeToString(payload))
        }
    }

    private suspend fun callDumpFlash(args: JsonObject, client: StoredPairedClient): JsonObject {
        val delegate = requireDelegate()
        val store = requireBlobStore()
        val deviceId = resolveDeviceId(delegate, args)
        val offset = args.longFlexible("offset")
            ?: throw McpToolError("必须提供 offset（十进制字节偏移或 0x... 十六进制字符串）")
        val size = args.longFlexible("size")
            ?: throw McpToolError("必须提供 size（字节长度）")
        if (offset < 0 || size <= 0) {
            throw McpToolError("offset 必须 >= 0 且 size 必须 > 0")
        }
        if (size > MAX_INLINE_DUMP_BYTES) {
            throw McpToolError("单次 MCP dump_flash 最大支持 $MAX_INLINE_DUMP_BYTES 字节（1 MiB），大分区请分段读取")
        }

        return withDeviceLease(deviceId, client, ttlSeconds = 120) {
            val res = withTimeout(90_000L) { delegate.dumpFlash(deviceId, DumpRequest(offset = offset, size = size), store) }
            val raw = store.readBytes(res.sha256)
                ?: throw McpToolError("转储成功但无法从缓存读取 sha256=${res.sha256}")
            val payload = buildJsonObject {
                put("ok", true)
                put("deviceId", deviceId)
                put("offset", offset)
                put("size", res.size)
                put("sha256", res.sha256)
                put("dataBase64", Base64.getEncoder().encodeToString(raw))
            }
            toolJsonResult(json.encodeToString(payload))
        }
    }

    private suspend fun callEraseFlash(args: JsonObject, client: StoredPairedClient): JsonObject {
        val delegate = requireDelegate()
        val deviceId = resolveDeviceId(delegate, args)
        val eraseAll = args.boolVal("eraseAll") ?: false
        val confirm = args.boolVal("confirm") ?: false
        if (eraseAll && !confirm) {
            throw McpToolError("高危操作拦截：全片擦除 (eraseAll=true) 必须显式传入 confirm=true 才允许执行。")
        }

        val req = EraseRequest(
            eraseAll = eraseAll,
            offset = args.longFlexible("offset"),
            size = args.longFlexible("size"),
            partitionLabel = args.str("partitionLabel"),
        )
        if (!req.eraseAll && req.partitionLabel.isNullOrBlank() && (req.offset == null || req.size == null)) {
            throw McpToolError("必须指定 eraseAll=true，或提供 partitionLabel，或同时提供 offset 与 size")
        }

        return withDeviceLease(deviceId, client, ttlSeconds = 120) {
            withTimeout(120_000L) { delegate.eraseDevice(deviceId, req) }
            val payload = buildJsonObject {
                put("ok", true)
                put("deviceId", deviceId)
                put("eraseAll", req.eraseAll)
                req.partitionLabel?.let { put("partitionLabel", it) }
                req.offset?.let { put("offset", it) }
                req.size?.let { put("size", it) }
            }
            toolJsonResult(json.encodeToString(payload))
        }
    }

    private suspend fun callFlashBlobs(args: JsonObject, client: StoredPairedClient): JsonObject {
        val delegate = requireDelegate()
        val store = requireBlobStore()
        val deviceId = resolveDeviceId(delegate, args)

        val regionsArr = args["regions"] as? JsonArray
            ?: throw McpToolError("必须提供 regions 数组，每项含 offset 与 dataBase64（或 sha256）")
        if (regionsArr.isEmpty()) {
            throw McpToolError("regions 不能为空")
        }

        val eraseAll = args.boolVal("eraseAll") ?: false
        val confirmEraseAll = args.boolVal("confirmEraseAll") ?: false
        if (eraseAll && !confirmEraseAll) {
            throw McpToolError("高危操作拦截：刷写附带全片擦除 (eraseAll=true) 必须显式传入 confirmEraseAll=true。")
        }

        val decoder = Base64.getDecoder()
        val refs = buildList {
            regionsArr.forEachIndexed { idx, item ->
                val obj = item as? JsonObject
                    ?: throw McpToolError("regions[$idx] 必须为 JSON 对象")
                val offset = obj.longFlexible("offset")
                    ?: throw McpToolError("regions[$idx] 缺少合法 offset")
                if (offset < 0) {
                    throw McpToolError("regions[$idx].offset 不能为负数")
                }
                val label = obj.str("label").orEmpty()
                val givenSha = obj.str("sha256")?.trim()?.lowercase()
                val dataB64 = obj.str("dataBase64")?.trim()

                val resolvedSha = when {
                    !dataB64.isNullOrEmpty() -> {
                        val bytes = runCatching { decoder.decode(dataB64) }.getOrElse { err ->
                            throw McpToolError("regions[$idx].dataBase64 Base64 解码失败: ${err.message}")
                        }
                        if (bytes.isEmpty()) {
                            throw McpToolError("regions[$idx] 镜像字节不能为空")
                        }
                        if (!givenSha.isNullOrEmpty()) {
                            store.put(givenSha, bytes).getOrElse { err ->
                                throw McpToolError("regions[$idx] 校验失败: ${err.message}")
                            }
                            givenSha
                        } else {
                            store.putAndHash(bytes)
                        }
                    }
                    !givenSha.isNullOrEmpty() -> {
                        if (!store.exists(givenSha)) {
                            throw McpToolError("regions[$idx] sha256=$givenSha 在手机缓存中不存在，请补充 dataBase64")
                        }
                        givenSha
                    }
                    else -> throw McpToolError("regions[$idx] 必须提供 dataBase64 或已存在的 sha256")
                }
                add(FlashRegionRefDto(offset = offset, sha256 = resolvedSha, label = label))
            }
        }

        val options = parseFlashOptions(args, eraseAll)
        val waitTimeoutSec = (args.intVal("waitTimeoutSeconds") ?: 180).coerceIn(10, 600)

        return withDeviceLease(deviceId, client, ttlSeconds = maxOf(waitTimeoutSec + 30, 120)) {
            val jobId = delegate.startFlashJob(deviceId, FlashJobRequest(regions = refs, options = options), store)
            val finalStatus = awaitFlashJob(delegate, jobId, waitTimeoutSec)
            if (finalStatus == null) {
                val partial = delegate.getJobStatus(jobId)
                val payload = buildJsonObject {
                    put("ok", false)
                    put("timedOut", true)
                    put("deviceId", deviceId)
                    put("jobId", jobId)
                    if (partial != null) {
                        put("status", json.parseToJsonElement(json.encodeToString(partial)))
                    }
                }
                return@withDeviceLease toolResult(json.encodeToString(payload), isError = true)
            }
            if (!finalStatus.success) {
                val payload = buildJsonObject {
                    put("ok", false)
                    put("deviceId", deviceId)
                    put("jobId", jobId)
                    put("status", json.parseToJsonElement(json.encodeToString(finalStatus)))
                }
                return@withDeviceLease toolResult(json.encodeToString(payload), isError = true)
            }

            val payload = buildJsonObject {
                put("ok", true)
                put("deviceId", deviceId)
                put("jobId", jobId)
                put("regionCount", refs.size)
                put("status", json.parseToJsonElement(json.encodeToString(finalStatus)))
            }
            toolJsonResult(json.encodeToString(payload))
        }
    }

    private suspend fun awaitFlashJob(
        delegate: BridgeHardwareDelegate,
        jobId: String,
        waitTimeoutSec: Int,
    ): FlashJobStatusDto? {
        val timeoutMs = waitTimeoutSec * 1000L
        return try {
            withTimeout(timeoutMs) {
                val flow = delegate.observeJobEvents(jobId)
                if (flow != null) {
                    flow.first { it.done }
                } else {
                    while (true) {
                        val status = delegate.getJobStatus(jobId)
                        if (status != null && status.done) {
                            return@withTimeout status
                        }
                        delay(250)
                    }
                    @Suppress("UNREACHABLE_CODE")
                    null
                }
            }
        } catch (_: TimeoutCancellationException) {
            null
        }
    }

    private suspend fun handleResourceRead(id: JsonElement, params: JsonObject): JsonObject {
        val uri = params.str("uri") ?: throw McpRpcException(-32602, "缺少必填参数 uri")
        val delegate = hardwareDelegate
        val (mimeType, text) = when (uri) {
            "espbridge://node" -> {
                if (delegate == null) {
                    "application/json" to """{"error":"硬件委托尚未就绪"}"""
                } else {
                    "application/json" to json.encodeToString(withTimeout(10_000L) { delegate.getNodeInfo() })
                }
            }
            "espbridge://devices" -> {
                if (delegate == null) {
                    "application/json" to """{"devices":[]}"""
                } else {
                    "application/json" to json.encodeToString(withTimeout(10_000L) { delegate.listDevices() })
                }
            }
            "espbridge://guide" -> "text/markdown" to GUIDE_MARKDOWN
            else -> throw McpRpcException(-32002, "Resource not found: $uri")
        }

        val result = buildJsonObject {
            put(
                "contents",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("uri", uri)
                            put("mimeType", mimeType)
                            put("text", text)
                        },
                    )
                },
            )
        }
        return resultResponse(id, result)
    }

    private fun handlePromptGet(id: JsonElement, params: JsonObject): JsonObject {
        val name = params.str("name") ?: throw McpRpcException(-32602, "缺少必填参数 name")
        val args = (params["arguments"] as? JsonObject) ?: EMPTY_OBJECT
        val deviceHint = args.str("deviceId")?.let { "deviceId=$it" } ?: "当前唯一已连接的 ESP32 设备"

        val (description, userText) = when (name) {
            "diagnose-device" -> "系统诊断连接的 ESP32 芯片、分区表与串口输出" to
                "请对 $deviceHint 执行诊断：1) 调用 list_devices 和 node_status；" +
                "2) 调用 probe_chip 探测芯片类型、Stub 状态与 eFuse 安全位；" +
                "3) 调用 read_partitions 读取分区表；" +
                "4) 调用 read_serial_until 读取约 2 秒启动/业务日志并总结排查结论。"
            "safe-flash" -> "经过芯片探测、分区核对与偏移校验的安全固件烧录流程" to
                "请在确认固件偏移与内容前执行安全刷写（目标：$deviceHint）：" +
                "1) 先用 list_devices 与 probe_chip 确认芯片架构；" +
                "2) 调用 read_partitions 核对目标分区偏移；" +
                "3) 通过 flash_blobs 传入 regions[].dataBase64 与准确 offset；" +
                "4) 仅在用户明确授权时才传 eraseAll=true 与 confirmEraseAll=true；" +
                "5) 刷写结束后用 read_serial_until 验证固件启动输出。"
            else -> throw McpRpcException(-32602, "未知 Prompt: $name")
        }

        val result = buildJsonObject {
            put("description", description)
            put(
                "messages",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put(
                                "content",
                                buildJsonObject {
                                    put("type", "text")
                                    put("text", userText)
                                },
                            )
                        },
                    )
                },
            )
        }
        return resultResponse(id, result)
    }

    private fun parseFlashOptions(args: JsonObject, eraseAll: Boolean): FlashOptions {
        val baudRate = (args.intVal("baudRate") ?: 921600).coerceIn(9600, 4_000_000)
        val flashModeRaw = args.str("flashMode")?.lowercase()
        val flashMode = if (flashModeRaw != null) {
            FlashMode.entries.firstOrNull { it.cliValue == flashModeRaw }
                ?: throw McpToolError("非法 flashMode=$flashModeRaw")
        } else {
            FlashMode.KEEP
        }
        val flashFreqRaw = args.str("flashFreq")?.lowercase()
        val flashFreq = if (flashFreqRaw != null) {
            FlashFreq.entries.firstOrNull { it.cliValue == flashFreqRaw }
                ?: throw McpToolError("非法 flashFreq=$flashFreqRaw")
        } else {
            FlashFreq.KEEP
        }
        val beforeRaw = args.str("beforeReset")?.lowercase()
        val beforeReset = if (beforeRaw != null) {
            BeforeResetMode.entries.firstOrNull { it.cliValue == beforeRaw }
                ?: throw McpToolError("非法 beforeReset=$beforeRaw")
        } else {
            BeforeResetMode.DEFAULT_RESET
        }
        val afterRaw = args.str("afterReset")?.lowercase()
        val afterReset = if (afterRaw != null) {
            AfterResetMode.entries.firstOrNull { it.cliValue == afterRaw }
                ?: throw McpToolError("非法 afterReset=$afterRaw")
        } else {
            AfterResetMode.HARD_RESET
        }

        return FlashOptions(
            baudRate = baudRate,
            flashMode = flashMode,
            flashFreq = flashFreq,
            flashSize = args.str("flashSize") ?: "detect",
            beforeReset = beforeReset,
            afterReset = afterReset,
            useStub = args.boolVal("useStub") ?: true,
            compress = args.boolVal("compress") ?: true,
            verifyMd5 = args.boolVal("verifyMd5") ?: true,
            eraseAll = eraseAll,
        )
    }

    private fun requireDelegate(): BridgeHardwareDelegate =
        hardwareDelegate ?: throw McpToolError("Android 硬件转接网关委托尚未就绪")

    private fun requireBlobStore(): BlobStore =
        blobStore ?: throw McpToolError("Android 固件缓存 BlobStore 尚未初始化")

    private fun requireFullControl(client: StoredPairedClient) {
        if (client.scope != BridgePermissionScope.FULL_CONTROL.cliValue) {
            throw McpToolError(
                "当前客户端仅具备只读权限 (${client.scope})，无法执行变更或写操作；" +
                    "请在 EspBridge App 隧道页「本机 MCP」或授权设备管理中切换为 full-control。",
            )
        }
    }

    private suspend fun resolveDeviceId(delegate: BridgeHardwareDelegate, args: JsonObject): Int {
        val explicit = args.intVal("deviceId")
        if (explicit != null) return explicit

        val devices = delegate.listDevices()
        if (devices.isEmpty()) {
            throw McpToolError("当前未检测到任何已插入手机 USB-OTG 的设备，请连接 ESP32 开发板并在手机端授予 USB 权限")
        }
        if (devices.size == 1) {
            return devices.first().deviceId
        }
        val connected = devices.filter { it.isConnected }
        if (connected.size == 1) {
            return connected.first().deviceId
        }
        val summary = devices.joinToString { "${it.deviceId}(${it.productName ?: it.driverName})" }
        throw McpToolError("检测到多台 USB 设备，请显式传入 deviceId：$summary")
    }

    private suspend inline fun <T> withDeviceLease(
        deviceId: Int,
        client: StoredPairedClient,
        ttlSeconds: Int,
        block: () -> T,
    ): T {
        val existing = leaseManager.getActiveLease(deviceId)
        val alreadyOwned = existing != null && existing.ownerClientId == client.clientId
        if (!alreadyOwned) {
            leaseManager.acquireOrRenew(
                deviceId = deviceId,
                clientId = client.clientId,
                clientName = client.name,
                ttlSeconds = ttlSeconds,
                force = false,
            ).getOrElse { err ->
                throw McpToolError(err.message ?: "设备当前正被其他客户端租约锁定")
            }
        }
        return try {
            block()
        } finally {
            if (!alreadyOwned) {
                leaseManager.release(deviceId, client.clientId)
            }
        }
    }

    private fun toolJsonResult(jsonText: String): JsonObject = toolResult(jsonText, isError = false)

    private fun toolResult(text: String, isError: Boolean): JsonObject = buildJsonObject {
        put(
            "content",
            buildJsonArray {
                add(
                    buildJsonObject {
                        put("type", "text")
                        put("text", text)
                    },
                )
            },
        )
        if (isError) {
            put("isError", true)
        }
    }

    private fun resultResponse(id: JsonElement, result: JsonElement): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("result", result)
    }

    private fun errorResponse(id: JsonElement, code: Int, message: String): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put(
            "error",
            buildJsonObject {
                put("code", code)
                put("message", message)
            },
        )
    }

    private class McpRpcException(val code: Int, override val message: String) : RuntimeException(message)
    private class McpToolError(override val message: String) : RuntimeException(message)
    private class StopCollectSignal : RuntimeException()

    companion object {
        const val LATEST_PROTOCOL_VERSION = "2025-03-26"
        val SUPPORTED_PROTOCOL_VERSIONS = setOf("2025-03-26", "2024-11-05")
        const val SERVER_NAME = "espbridge-android-mcp"
        const val SERVER_VERSION = "1.0.0"
        const val MAX_INLINE_DUMP_BYTES = 1024 * 1024L

        private val EMPTY_OBJECT = JsonObject(emptyMap())

        val TOOL_NAMES = listOf(
            "node_status",
            "list_devices",
            "probe_chip",
            "read_partitions",
            "read_serial_until",
            "send_serial_frame",
            "reset_device",
            "dump_flash",
            "erase_flash",
            "flash_blobs",
        )

        private val GUIDE_MARKDOWN = """
            # ESP322Android 本机 MCP 接入指引

            - 端点: `http://127.0.0.1:48321/mcp`（Streamable HTTP / JSON-RPC 2.0）
            - 鉴权: 请求头携带 `Authorization: Bearer <token>`（在隧道页「本机 MCP」查看/复制）
            - 免文件路径依赖: `flash_blobs` 支持在 `regions[].dataBase64` 中直接传入固件字节（Base64），无需 Android 外部存储权限。
            - 串口交互: `read_serial_until` 支持匹配终止符 `untilPattern`，`send_serial_frame` 支持纯文本、HEX 与含 CRC 校验的自定义二进制帧，并可设置 `readAfterMs` 立即收包。
            - 高危保护: `erase_flash` 全片擦除 (`eraseAll=true`) 需传入 `confirm=true`；`flash_blobs` 附带 `eraseAll=true` 需传入 `confirmEraseAll=true`。
        """.trimIndent()

        private fun prop(type: String, description: String): JsonObject = buildJsonObject {
            put("type", type)
            put("description", description)
        }

        private fun objSchema(
            properties: JsonObject,
            required: List<String> = emptyList(),
        ): JsonObject = buildJsonObject {
            put("type", "object")
            put("properties", properties)
            if (required.isNotEmpty()) {
                put("required", buildJsonArray { required.forEach { add(JsonPrimitive(it)) } })
            }
        }

        private fun toolDef(
            name: String,
            title: String,
            description: String,
            inputSchema: JsonObject,
            readOnly: Boolean,
            destructive: Boolean,
            idempotent: Boolean,
        ): JsonObject = buildJsonObject {
            put("name", name)
            put("title", title)
            put("description", description)
            put("inputSchema", inputSchema)
            put(
                "annotations",
                buildJsonObject {
                    put("title", title)
                    put("readOnlyHint", readOnly)
                    put("destructiveHint", destructive)
                    put("idempotentHint", idempotent)
                    put("openWorldHint", false)
                },
            )
        }

        private val toolSchemas: JsonArray = buildJsonArray {
            add(
                toolDef(
                    name = "node_status",
                    title = "查询节点状态",
                    description = "查看当前 Android USB-OTG 转接节点信息、电量、活动隧道端点与接入设备数。",
                    inputSchema = objSchema(EMPTY_OBJECT),
                    readOnly = true,
                    destructive = false,
                    idempotent = true,
                ),
            )
            add(
                toolDef(
                    name = "list_devices",
                    title = "列出 USB 设备",
                    description = "列出当前连接到手机 USB-OTG 的所有 ESP32 / 串口芯片设备、权限与租约占用情况。",
                    inputSchema = objSchema(EMPTY_OBJECT),
                    readOnly = true,
                    destructive = false,
                    idempotent = true,
                ),
            )
            add(
                toolDef(
                    name = "probe_chip",
                    title = "探测 ESP 芯片",
                    description = "同步连接并识别目标 ESP 芯片型号、架构、Stub 状态及 eFuse 安全配置。",
                    inputSchema = objSchema(
                        buildJsonObject {
                            put("deviceId", prop("integer", "目标 USB 设备 ID（单设备时可省略自动选取）"))
                        },
                    ),
                    readOnly = true,
                    destructive = false,
                    idempotent = true,
                ),
            )
            add(
                toolDef(
                    name = "read_partitions",
                    title = "读取分区表",
                    description = "从 ESP32 Flash 0x8000 读取并解析当前分区表（标签、类型、偏移与大小）。",
                    inputSchema = objSchema(
                        buildJsonObject {
                            put("deviceId", prop("integer", "目标 USB 设备 ID（单设备时可省略自动选取）"))
                        },
                    ),
                    readOnly = true,
                    destructive = false,
                    idempotent = true,
                ),
            )
            add(
                toolDef(
                    name = "read_serial_until",
                    title = "读取串口日志",
                    description = "按超时、最大字节或匹配关键字窗口读取设备串口输出，适用于查启动日志或调试回包。",
                    inputSchema = objSchema(
                        buildJsonObject {
                            put("deviceId", prop("integer", "目标 USB 设备 ID（单设备时可省略）"))
                            put("baudRate", prop("integer", "串口波特率（可选，默认沿用或 115200）"))
                            put("timeoutMs", prop("integer", "等待读取超时毫秒数（100..30000，默认 3000）"))
                            put("maxBytes", prop("integer", "最大读取字节数（64..262144，默认 16384）"))
                            put("untilPattern", prop("string", "可选匹配文本子串，命中即提前返回"))
                        },
                    ),
                    readOnly = true,
                    destructive = false,
                    idempotent = false,
                ),
            )
            add(
                toolDef(
                    name = "send_serial_frame",
                    title = "发送串口数据/自定义帧",
                    description = "向设备串口发送文本、HEX 或带校验码的自定义二进制协议帧，可选立即回读响应（需 full-control）。",
                    inputSchema = objSchema(
                        buildJsonObject {
                            put("deviceId", prop("integer", "目标 USB 设备 ID（单设备时可省略）"))
                            put("mode", prop("string", "发送模式：text / hex / binary_frame"))
                            put("text", prop("string", "mode=text 时发送的文本"))
                            put("appendNewline", prop("boolean", "mode=text 时是否自动追加 \\r\\n（默认 false）"))
                            put("hex", prop("string", "mode=hex 时发送的十六进制字符串（如 'AA BB 01'）"))
                            put("headerHex", prop("string", "mode=binary_frame 时的帧头 HEX"))
                            put("payloadText", prop("string", "mode=binary_frame 时的负载内容（默认视为 HEX）"))
                            put("payloadIsHex", prop("boolean", "mode=binary_frame 时 payloadText 是否按 HEX 解析（默认 true）"))
                            put("checksumAlgorithm", prop("string", "校验算法：none / crc16-modbus / crc8 / xor / sum8"))
                            put("checksumScope", prop("string", "校验范围：header_and_payload / payload_only"))
                            put("tailHex", prop("string", "mode=binary_frame 时的帧尾 HEX"))
                            put("baudRate", prop("integer", "可选目标波特率"))
                            put("readAfterMs", prop("integer", "发送后等待回读响应毫秒数（0..5000，默认 0）"))
                        },
                    ),
                    readOnly = false,
                    destructive = false,
                    idempotent = false,
                ),
            )
            add(
                toolDef(
                    name = "reset_device",
                    title = "复位设备",
                    description = "控制串口 DTR/RTS 引脚对 ESP32 执行硬复位或重启进入下载模式（需 full-control）。",
                    inputSchema = objSchema(
                        buildJsonObject {
                            put("deviceId", prop("integer", "目标 USB 设备 ID（单设备时可省略）"))
                            put("mode", prop("string", "复位模式：hard_reset / bootloader / custom（默认 hard_reset）"))
                            put("dtr", prop("boolean", "custom 模式时的 DTR 引脚电平"))
                            put("rts", prop("boolean", "custom 模式时的 RTS 引脚电平"))
                        },
                    ),
                    readOnly = false,
                    destructive = false,
                    idempotent = true,
                ),
            )
            add(
                toolDef(
                    name = "dump_flash",
                    title = "读取 Flash 转储",
                    description = "从指定 Flash 偏移读取指定字节数并以 Base64 与 SHA-256 返回，单次上限 1 MiB（需 full-control）。",
                    inputSchema = objSchema(
                        buildJsonObject {
                            put("deviceId", prop("integer", "目标 USB 设备 ID（单设备时可省略）"))
                            put("offset", prop("string", "Flash 起始字节偏移（整数或 '0x10000' 格式）"))
                            put("size", prop("string", "读取字节长度（1..1048576）"))
                        },
                        required = listOf("offset", "size"),
                    ),
                    readOnly = true,
                    destructive = false,
                    idempotent = true,
                ),
            )
            add(
                toolDef(
                    name = "erase_flash",
                    title = "擦除 Flash",
                    description = "按分区标签、偏移区间或全片擦除 ESP32 Flash；全片擦除必须传 confirm=true（需 full-control）。",
                    inputSchema = objSchema(
                        buildJsonObject {
                            put("deviceId", prop("integer", "目标 USB 设备 ID（单设备时可省略）"))
                            put("eraseAll", prop("boolean", "是否全片擦除"))
                            put("confirm", prop("boolean", "当 eraseAll=true 时必须为 true 才允许执行"))
                            put("partitionLabel", prop("string", "待擦除的分区名（如 nvs / ota_0）"))
                            put("offset", prop("string", "区间擦除起始偏移（4KB 对齐）"))
                            put("size", prop("string", "区间擦除字节大小（4KB 对齐）"))
                        },
                    ),
                    readOnly = false,
                    destructive = true,
                    idempotent = true,
                ),
            )
            add(
                toolDef(
                    name = "flash_blobs",
                    title = "烧录固件镜像",
                    description = "通过 Base64 字节或已缓存 SHA-256 向 ESP32 烧录一个或多个固件分区并等待完成（需 full-control）。",
                    inputSchema = objSchema(
                        buildJsonObject {
                            put("deviceId", prop("integer", "目标 USB 设备 ID（单设备时可省略）"))
                            put(
                                "regions",
                                buildJsonObject {
                                    put("type", "array")
                                    put("description", "待烧录分区列表")
                                    put(
                                        "items",
                                        objSchema(
                                            buildJsonObject {
                                                put("offset", prop("string", "目标烧录地址（十进制或 '0x10000' 格式）"))
                                                put("dataBase64", prop("string", "固件二进制内容的 Base64 编码（推荐直传）"))
                                                put("sha256", prop("string", "已缓存固件的 SHA-256（可选，未传 dataBase64 时必填）"))
                                                put("label", prop("string", "可选分区备注名"))
                                            },
                                            required = listOf("offset"),
                                        ),
                                    )
                                },
                            )
                            put("baudRate", prop("integer", "烧录波特率（默认 921600）"))
                            put("flashMode", prop("string", "keep / qio / qout / dio / dout"))
                            put("flashFreq", prop("string", "keep / 80m / 40m / 26m / 20m"))
                            put("flashSize", prop("string", "detect / 2MB / 4MB / 8MB / 16MB 等"))
                            put("beforeReset", prop("string", "default_reset / usb_reset / no_reset"))
                            put("afterReset", prop("string", "hard_reset / no_reset / no_reset_stub"))
                            put("useStub", prop("boolean", "是否启用 RAM Stub（默认 true）"))
                            put("compress", prop("boolean", "是否启用 zlib 压缩传输（默认 true）"))
                            put("verifyMd5", prop("boolean", "烧录后是否校验 MD5（默认 true）"))
                            put("eraseAll", prop("boolean", "烧录前是否全片擦除（默认 false）"))
                            put("confirmEraseAll", prop("boolean", "当 eraseAll=true 时必须传 true"))
                            put("waitTimeoutSeconds", prop("integer", "等待烧录完成超时秒数（10..600，默认 180）"))
                        },
                        required = listOf("regions"),
                    ),
                    readOnly = false,
                    destructive = true,
                    idempotent = true,
                ),
            )
        }

        private val resourceSchemas: JsonArray = buildJsonArray {
            add(
                buildJsonObject {
                    put("uri", "espbridge://node")
                    put("name", "Android 网关节点状态")
                    put("description", "实时返回当前手机节点 ID、名称、电量与可用端点列表")
                    put("mimeType", "application/json")
                },
            )
            add(
                buildJsonObject {
                    put("uri", "espbridge://devices")
                    put("name", "已连接 USB 设备列表")
                    put("description", "实时返回所有已识别的 USB-OTG 设备、权限和租约占用状态")
                    put("mimeType", "application/json")
                },
            )
            add(
                buildJsonObject {
                    put("uri", "espbridge://guide")
                    put("name", "本机 MCP 接入指引")
                    put("description", "Android 沙箱下通过 HTTP Streamable MCP 操控 ESP32 的协议与工具约束说明")
                    put("mimeType", "text/markdown")
                },
            )
        }

        private val promptSchemas: JsonArray = buildJsonArray {
            add(
                buildJsonObject {
                    put("name", "diagnose-device")
                    put("description", "全面诊断 ESP32 芯片型号、分区表与串口输出")
                    put(
                        "arguments",
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("name", "deviceId")
                                    put("description", "可选目标 USB 设备 ID")
                                    put("required", false)
                                },
                            )
                        },
                    )
                },
            )
            add(
                buildJsonObject {
                    put("name", "safe-flash")
                    put("description", "先核对芯片与分区表再安全烧录固件的引导流程")
                    put(
                        "arguments",
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("name", "deviceId")
                                    put("description", "可选目标 USB 设备 ID")
                                    put("required", false)
                                },
                            )
                        },
                    )
                },
            )
        }
    }
}

private fun JsonObject.str(key: String): String? {
    val el = this[key] ?: return null
    if (el is JsonNull) return null
    return (el as? JsonPrimitive)?.contentOrNull
}

private fun JsonObject.intVal(key: String): Int? {
    val prim = this[key] as? JsonPrimitive ?: return null
    return prim.intOrNull ?: prim.contentOrNull?.trim()?.let(::parseFlexibleLong)?.toInt()
}

private fun JsonObject.boolVal(key: String): Boolean? {
    val prim = this[key] as? JsonPrimitive ?: return null
    return prim.booleanOrNull
}

private fun JsonObject.longFlexible(key: String): Long? {
    val prim = this[key] as? JsonPrimitive ?: return null
    return prim.longOrNull ?: prim.contentOrNull?.trim()?.let(::parseFlexibleLong)
}

private fun parseFlexibleLong(raw: String): Long? {
    if (raw.isEmpty()) return null
    return if (raw.startsWith("0x", ignoreCase = true)) {
        raw.substring(2).toLongOrNull(16)
    } else {
        raw.toLongOrNull()
    }
}
