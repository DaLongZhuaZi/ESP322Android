package com.esp32android.toolkit.core.bridge

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.receive
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondFile
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.head
import io.ktor.server.routing.options
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.utils.io.toByteArray
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.net.URI
import java.util.Base64

/**
 * 基于 Ktor CIO 的零信任硬件转接网关（默认仅绑定 127.0.0.1:48321）。
 */
class BridgeServer(
    private val config: BridgeConfig = BridgeConfig(),
    private val authManager: BridgeAuthManager? = null,
    private val blobStore: BlobStore? = null,
    private val leaseManager: DeviceLeaseManager = DeviceLeaseManager(),
    private val hardwareDelegate: BridgeHardwareDelegate? = null,
    private val nodeId: String = "",
    private val nodeName: String = "",
    private val cliBinaryProvider: (() -> File?)? = null,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val mcpJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private val mcpHandler by lazy {
        McpBridgeHandler(
            hardwareDelegate = hardwareDelegate,
            blobStore = blobStore,
            leaseManager = leaseManager,
            json = mcpJson,
        )
    }

    private var server: EmbeddedServer<*, *>? = null
    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    fun start() {
        if (server != null) return
        val instance = embeddedServer(
            CIO,
            configure = {
                connector {
                    host = config.host
                    port = config.port
                }
                reuseAddress = true
                connectionIdleTimeoutSeconds = 15
                connectionGroupSize = 2
                workerGroupSize = 4
                callGroupSize = 8
            },
        ) {
            install(ContentNegotiation) {
                json(json)
            }
            install(WebSockets)

            routing {
                get("/v1/health") {
                    call.respond(
                        HealthResponse(
                            status = "ok",
                            apiVersion = "v1",
                            nodeId = nodeId,
                            nodeName = nodeName,
                        ),
                    )
                }

                post("/v1/pair/exchange") {
                    val auth = authManager ?: return@post call.respondError(
                        HttpStatusCode.ServiceUnavailable,
                        "INTERNAL_ERROR",
                        "鉴权服务未初始化",
                    )
                    val req = runCatching { call.receive<PairExchangeRequest>() }.getOrElse {
                        return@post call.respondError(HttpStatusCode.BadRequest, "BAD_REQUEST", "配对请求体格式错误")
                    }
                    auth.exchangePairCode(req).fold(
                        onSuccess = { call.respond(it) },
                        onFailure = { call.respondError(HttpStatusCode.Unauthorized, "UNAUTHORIZED", it.message ?: "配对失败") },
                    )
                }

                get("/v1/node") {
                    authenticateOrRespond(call, BridgePermissionScope.MONITOR_ONLY) ?: return@get
                    val delegate = hardwareDelegate ?: return@get call.respondError(
                        HttpStatusCode.ServiceUnavailable,
                        "INTERNAL_ERROR",
                        "硬件委托未初始化",
                    )
                    call.respond(delegate.getNodeInfo())
                }

                get("/v1/devices") {
                    authenticateOrRespond(call, BridgePermissionScope.MONITOR_ONLY) ?: return@get
                    val delegate = hardwareDelegate ?: return@get call.respondError(
                        HttpStatusCode.ServiceUnavailable,
                        "INTERNAL_ERROR",
                        "硬件委托未初始化",
                    )
                    call.respond(delegate.listDevices())
                }

                post("/v1/devices/{id}/lease") {
                    val client = authenticateOrRespond(call, BridgePermissionScope.FULL_CONTROL) ?: return@post
                    val deviceId = call.parameters["id"]?.toIntOrNull()
                        ?: return@post call.respondError(HttpStatusCode.BadRequest, "BAD_REQUEST", "无效 deviceId")
                    val req = runCatching { call.receive<LeaseRequest>() }.getOrDefault(LeaseRequest())
                    leaseManager.acquireOrRenew(
                        deviceId = deviceId,
                        clientId = client.clientId,
                        clientName = client.name,
                        ttlSeconds = req.ttlSeconds,
                        force = req.force,
                    ).fold(
                        onSuccess = { call.respond(it) },
                        onFailure = { call.respondError(HttpStatusCode.Conflict, "DEVICE_LOCKED", it.message ?: "设备已被占用") },
                    )
                }

                delete("/v1/devices/{id}/lease") {
                    val client = authenticateOrRespond(call, BridgePermissionScope.FULL_CONTROL) ?: return@delete
                    val deviceId = call.parameters["id"]?.toIntOrNull()
                        ?: return@delete call.respondError(HttpStatusCode.BadRequest, "BAD_REQUEST", "无效 deviceId")
                    leaseManager.release(deviceId, client.clientId)
                    call.respond(mapOf("released" to true))
                }

                post("/v1/devices/{id}/probe") {
                    val client = authenticateOrRespond(call, BridgePermissionScope.FULL_CONTROL) ?: return@post
                    val deviceId = checkDeviceAndLease(call, client.clientId) ?: return@post
                    val delegate = hardwareDelegate ?: return@post
                    runGuardedHardwareCall(call) {
                        call.respond(delegate.probeDevice(deviceId))
                    }
                }

                get("/v1/devices/{id}/partitions") {
                    val client = authenticateOrRespond(call, BridgePermissionScope.FULL_CONTROL) ?: return@get
                    val deviceId = checkDeviceAndLease(call, client.clientId) ?: return@get
                    val delegate = hardwareDelegate ?: return@get
                    runGuardedHardwareCall(call) {
                        call.respond(PartitionsResponseDto(delegate.readPartitions(deviceId)))
                    }
                }

                head("/v1/blobs/{sha256}") {
                    authenticateOrRespond(call, BridgePermissionScope.FULL_CONTROL) ?: return@head
                    val store = blobStore ?: return@head call.respond(HttpStatusCode.ServiceUnavailable)
                    val sha = call.parameters["sha256"].orEmpty()
                    if (store.exists(sha)) {
                        call.respond(HttpStatusCode.OK)
                    } else {
                        call.respond(HttpStatusCode.NotFound)
                    }
                }

                put("/v1/blobs/{sha256}") {
                    authenticateOrRespond(call, BridgePermissionScope.FULL_CONTROL) ?: return@put
                    val store = blobStore ?: return@put call.respondError(
                        HttpStatusCode.ServiceUnavailable,
                        "INTERNAL_ERROR",
                        "固件仓库未初始化",
                    )
                    val sha = call.parameters["sha256"].orEmpty()
                    val bytes = call.receiveChannel().toByteArray()
                    store.put(sha, bytes).fold(
                        onSuccess = { call.respond(HttpStatusCode.Created, BlobPutResponse(sha256 = sha, size = bytes.size)) },
                        onFailure = { call.respondError(HttpStatusCode.BadRequest, "BAD_REQUEST", it.message ?: "上传校验失败") },
                    )
                }

                get("/v1/blobs/{sha256}") {
                    authenticateOrRespond(call, BridgePermissionScope.MONITOR_ONLY) ?: return@get
                    val store = blobStore ?: return@get call.respond(HttpStatusCode.ServiceUnavailable)
                    val sha = call.parameters["sha256"].orEmpty()
                    val bytes = store.readBytes(sha)
                        ?: return@get call.respondError(HttpStatusCode.NotFound, "NOT_FOUND", "Blob 不存在")
                    call.respondBytes(bytes, ContentType.Application.OctetStream)
                }

                post("/v1/devices/{id}/flash") {
                    val client = authenticateOrRespond(call, BridgePermissionScope.FULL_CONTROL) ?: return@post
                    val deviceId = checkDeviceAndLease(call, client.clientId) ?: return@post
                    val delegate = hardwareDelegate ?: return@post
                    val store = blobStore ?: return@post
                    val req = runCatching { call.receive<FlashJobRequest>() }.getOrElse {
                        return@post call.respondError(HttpStatusCode.BadRequest, "BAD_REQUEST", "刷写请求体格式错误")
                    }
                    runGuardedHardwareCall(call) {
                        val jobId = delegate.startFlashJob(deviceId, req, store)
                        call.respond(HttpStatusCode.Accepted, FlashJobCreatedDto(jobId))
                    }
                }

                get("/v1/jobs/{jobId}") {
                    authenticateOrRespond(call, BridgePermissionScope.MONITOR_ONLY) ?: return@get
                    val jobId = call.parameters["jobId"].orEmpty()
                    val status = hardwareDelegate?.getJobStatus(jobId)
                        ?: return@get call.respondError(HttpStatusCode.NotFound, "NOT_FOUND", "任务不存在")
                    call.respond(status)
                }

                delete("/v1/jobs/{jobId}") {
                    authenticateOrRespond(call, BridgePermissionScope.FULL_CONTROL) ?: return@delete
                    val jobId = call.parameters["jobId"].orEmpty()
                    val ok = hardwareDelegate?.cancelJob(jobId) ?: false
                    call.respond(mapOf("cancelled" to ok))
                }

                webSocket("/v1/jobs/{jobId}/events") {
                    val auth = authenticateWs(
                        call.request.headers[HttpHeaders.Authorization],
                        BridgePermissionScope.MONITOR_ONLY,
                        call.request.headers[CHANNEL_HEADER].orEmpty(),
                    )
                    if (auth == null) {
                        close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "UNAUTHORIZED"))
                        return@webSocket
                    }
                    val jobId = call.parameters["jobId"].orEmpty()
                    val flow = hardwareDelegate?.observeJobEvents(jobId)
                    if (flow == null) {
                        close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "JOB_NOT_FOUND"))
                        return@webSocket
                    }
                    flow.collect { status ->
                        send(Frame.Text(json.encodeToString(status)))
                        if (status.done) {
                            close(CloseReason(CloseReason.Codes.NORMAL, "DONE"))
                            return@collect
                        }
                    }
                }

                webSocket("/v1/devices/{id}/serial") {
                    val client = authenticateWs(
                        call.request.headers[HttpHeaders.Authorization],
                        BridgePermissionScope.MONITOR_ONLY,
                        call.request.headers[CHANNEL_HEADER].orEmpty(),
                    )
                    if (client == null) {
                        close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "UNAUTHORIZED"))
                        return@webSocket
                    }
                    val deviceId = call.parameters["id"]?.toIntOrNull()
                    val delegate = hardwareDelegate
                    if (deviceId == null || delegate == null) {
                        close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "BAD_DEVICE"))
                        return@webSocket
                    }
                    val baud = call.request.queryParameters["baudRate"]?.toIntOrNull()
                    val handle = runCatching { delegate.openSerialSession(deviceId, baud) }.getOrElse {
                        send(Frame.Text(json.encodeToString(SerialWsOutbound(type = "sys", message = it.message))))
                        close(CloseReason(CloseReason.Codes.INTERNAL_ERROR, "OPEN_FAILED"))
                        return@webSocket
                    }

                    val sendJob = launch {
                        val encoder = Base64.getEncoder()
                        handle.incomingBytes.collect { bytes ->
                            val frame = SerialWsOutbound(
                                type = "rx",
                                dataBase64 = encoder.encodeToString(bytes),
                            )
                            send(Frame.Text(json.encodeToString(frame)))
                        }
                    }

                    try {
                        val decoder = Base64.getDecoder()
                        for (frame in incoming) {
                            if (frame !is Frame.Text) continue
                            val msg = runCatching { json.decodeFromString<SerialWsInbound>(frame.readText()) }.getOrNull()
                                ?: continue
                            if (client.scope != BridgePermissionScope.FULL_CONTROL.cliValue) {
                                send(
                                    Frame.Text(
                                        json.encodeToString(
                                            SerialWsOutbound(type = "sys", message = "只读权限禁止写入串口或控制引脚"),
                                        ),
                                    ),
                                )
                                continue
                            }
                            if (!leaseManager.ensureCanOperate(deviceId, client.clientId)) {
                                send(
                                    Frame.Text(
                                        json.encodeToString(
                                            SerialWsOutbound(type = "sys", message = "设备正被其他客户端租约锁定"),
                                        ),
                                    ),
                                )
                                continue
                            }
                            when (msg.type) {
                                "tx" -> msg.dataBase64?.let { b64 ->
                                    handle.writeBytes(decoder.decode(b64))
                                }
                                "control" -> handle.updateControl(msg.baudRate, msg.dtr, msg.rts)
                            }
                        }
                    } finally {
                        sendJob.cancel()
                        handle.close()
                    }
                }

                post("/v1/devices/{id}/reset") {
                    val client = authenticateOrRespond(call, BridgePermissionScope.FULL_CONTROL) ?: return@post
                    val deviceId = checkDeviceAndLease(call, client.clientId) ?: return@post
                    val req = runCatching { call.receive<ResetRequest>() }.getOrDefault(ResetRequest())
                    runGuardedHardwareCall(call) {
                        hardwareDelegate?.resetDevice(deviceId, req)
                        call.respond(mapOf("ok" to true))
                    }
                }

                post("/v1/devices/{id}/erase") {
                    val client = authenticateOrRespond(call, BridgePermissionScope.FULL_CONTROL) ?: return@post
                    val deviceId = checkDeviceAndLease(call, client.clientId) ?: return@post
                    val req = runCatching { call.receive<EraseRequest>() }.getOrElse {
                        return@post call.respondError(HttpStatusCode.BadRequest, "BAD_REQUEST", "擦除参数格式错误")
                    }
                    runGuardedHardwareCall(call) {
                        hardwareDelegate?.eraseDevice(deviceId, req)
                        call.respond(mapOf("ok" to true))
                    }
                }

                post("/v1/devices/{id}/dump") {
                    val client = authenticateOrRespond(call, BridgePermissionScope.FULL_CONTROL) ?: return@post
                    val deviceId = checkDeviceAndLease(call, client.clientId) ?: return@post
                    val store = blobStore ?: return@post
                    val req = runCatching { call.receive<DumpRequest>() }.getOrElse {
                        return@post call.respondError(HttpStatusCode.BadRequest, "BAD_REQUEST", "转储参数格式错误")
                    }
                    runGuardedHardwareCall(call) {
                        val res = hardwareDelegate!!.dumpFlash(deviceId, req, store)
                        call.respond(res)
                    }
                }

                options("/mcp") {
                    val origin = call.request.headers[HttpHeaders.Origin]
                    if (!isAllowedMcpOrigin(origin)) {
                        return@options call.respondError(
                            HttpStatusCode.Forbidden,
                            "FORBIDDEN_ORIGIN",
                            "拒绝不受信任的 Origin 来源访问 /mcp",
                        )
                    }
                    applyMcpCorsHeaders(call, origin)
                    call.respondBytes(ByteArray(0), status = HttpStatusCode.NoContent)
                }

                get("/mcp") {
                    call.response.header(HttpHeaders.Allow, "POST, DELETE, OPTIONS")
                    call.respondError(
                        HttpStatusCode.MethodNotAllowed,
                        "METHOD_NOT_ALLOWED",
                        "MCP Streamable HTTP 端点请使用 POST 或 DELETE /mcp",
                    )
                }

                post("/mcp") {
                    val origin = call.request.headers[HttpHeaders.Origin]
                    if (!isAllowedMcpOrigin(origin)) {
                        return@post call.respondError(
                            HttpStatusCode.Forbidden,
                            "FORBIDDEN_ORIGIN",
                            "拒绝不受信任的 Origin 来源访问 /mcp",
                        )
                    }
                    applyMcpCorsHeaders(call, origin)

                    val client = authenticateOrRespond(
                        call = call,
                        requiredScope = BridgePermissionScope.MONITOR_ONLY,
                        defaultChannel = "mcp-local",
                    ) ?: return@post

                    val body = runCatching { call.receiveText() }.getOrElse {
                        return@post call.respondError(HttpStatusCode.BadRequest, "BAD_REQUEST", "读取 MCP 请求体失败")
                    }
                    val incomingSessionId = call.request.headers[MCP_SESSION_HEADER]
                    val outcome = mcpHandler.handleRequest(body, client, incomingSessionId)
                    outcome.sessionId?.takeIf { it.isNotBlank() }?.let { sid ->
                        call.response.header(MCP_SESSION_HEADER, sid)
                    }
                    val replyJson = outcome.responseJson
                    if (replyJson == null) {
                        // 显式 Content-Length: 0 避免 HTTP/1.1 Keep-Alive 复用挂起
                        call.respondBytes(ByteArray(0), status = HttpStatusCode.Accepted)
                    } else {
                        call.respondText(replyJson, ContentType.Application.Json, HttpStatusCode.OK)
                    }
                }

                delete("/mcp") {
                    val origin = call.request.headers[HttpHeaders.Origin]
                    if (!isAllowedMcpOrigin(origin)) {
                        return@delete call.respondError(
                            HttpStatusCode.Forbidden,
                            "FORBIDDEN_ORIGIN",
                            "拒绝不受信任的 Origin 来源访问 /mcp",
                        )
                    }
                    applyMcpCorsHeaders(call, origin)

                    val client = authenticateOrRespond(
                        call = call,
                        requiredScope = BridgePermissionScope.MONITOR_ONLY,
                        defaultChannel = "mcp-local",
                    ) ?: return@delete

                    val incomingSessionId = call.request.headers[MCP_SESSION_HEADER]
                    val (cancelled, released) = mcpHandler.terminateSession(incomingSessionId, client.clientId)
                    val respText = mcpJson.encodeToString(
                        buildJsonObject {
                            put("closed", true)
                            put("cancelledRequests", cancelled)
                            put("releasedLeases", released)
                        },
                    )
                    call.respondText(respText, ContentType.Application.Json, HttpStatusCode.OK)
                }

                get("/v1/cli/binary") {
                    authenticateOrRespond(
                        call = call,
                        requiredScope = BridgePermissionScope.MONITOR_ONLY,
                        defaultChannel = "cli-local",
                    ) ?: return@get
                    val binFile = cliBinaryProvider?.invoke()?.takeIf { it.isFile }
                        ?: return@get call.respondError(
                            HttpStatusCode.NotFound,
                            "CLI_BINARY_MISSING",
                            "当前 APK 未打包 linux/arm64 espbridge 二进制文件",
                        )
                    call.response.header(
                        HttpHeaders.ContentDisposition,
                        "attachment; filename=\"espbridge\"",
                    )
                    call.respondFile(binFile)
                }

                get("/v1/cli/install.sh") {
                    val client = authenticateOrRespond(
                        call = call,
                        requiredScope = BridgePermissionScope.MONITOR_ONLY,
                        defaultChannel = "cli-local",
                    ) ?: return@get
                    val safeToken = client.token.replace("'", "")
                    val baseUrl = "http://127.0.0.1:${config.port}"
                    val script = """
                        #!/usr/bin/env sh
                        set -eu
                        BASE_URL='$baseUrl'
                        TOKEN='$safeToken'
                        if [ -n "${'$'}{PREFIX:-}" ] && [ -d "${'$'}PREFIX/bin" ]; then
                          BIN_DIR="${'$'}PREFIX/bin"
                        else
                          BIN_DIR="${'$'}HOME/.local/bin"
                        fi
                        mkdir -p "${'$'}BIN_DIR"
                        TMP_BIN="${'$'}BIN_DIR/.espbridge.tmp.$$"
                        echo ">>> 从本机 EspBridge 离线下载 espbridge (arm64)..."
                        curl -fsSL -H "Authorization: Bearer ${'$'}TOKEN" "${'$'}BASE_URL/v1/cli/binary" -o "${'$'}TMP_BIN"
                        chmod +x "${'$'}TMP_BIN"
                        mv -f "${'$'}TMP_BIN" "${'$'}BIN_DIR/espbridge"
                        echo ">>> 正在绑定本机 EspBridge 节点..."
                        "${'$'}BIN_DIR/espbridge" pair-local --token "${'$'}TOKEN" --url "${'$'}BASE_URL"
                        echo ">>> 安装完成！示例:"
                        echo "    espbridge devices"
                        echo "    espbridge info"
                        echo "    espbridge serial-bridge --pty ~/ttyESP0 --rfc2217 127.0.0.1:4000"
                    """.trimIndent() + "\n"
                    call.respondText(
                        text = script,
                        contentType = ContentType("text", "x-shellscript").withParameter("charset", "utf-8"),
                        status = HttpStatusCode.OK,
                    )
                }
            }
        }
        instance.start(wait = false)
        server = instance
        _isRunning.value = true
    }

    fun stop() {
        mcpHandler.cancelAll()
        server?.stop(gracePeriodMillis = 300, timeoutMillis = 1000)
        server = null
        _isRunning.value = false
    }

    private suspend fun authenticateOrRespond(
        call: ApplicationCall,
        requiredScope: BridgePermissionScope,
        defaultChannel: String = "",
    ): StoredPairedClient? {
        val auth = authManager ?: run {
            call.respondError(HttpStatusCode.ServiceUnavailable, "INTERNAL_ERROR", "鉴权器未初始化")
            return null
        }
        val channel = call.request.headers[CHANNEL_HEADER]?.takeIf { it.isNotBlank() } ?: defaultChannel
        return when (val res = auth.authenticate(call.request.headers[HttpHeaders.Authorization], requiredScope, channel)) {
            is AuthResult.Authorized -> res.client
            is AuthResult.Unauthorized -> {
                call.respondError(HttpStatusCode.Unauthorized, "UNAUTHORIZED", res.reason)
                null
            }
            is AuthResult.Forbidden -> {
                call.respondError(HttpStatusCode.Forbidden, "FORBIDDEN", res.reason)
                null
            }
        }
    }

    private fun isAllowedMcpOrigin(origin: String?): Boolean {
        if (origin.isNullOrBlank()) return true
        val host = runCatching { URI(origin).host?.lowercase() }.getOrNull() ?: return false
        return host == "127.0.0.1" ||
            host == "localhost" ||
            host == "::1" ||
            host == "[::1]" ||
            host.endsWith(".ts.net") ||
            host.endsWith(".trycloudflare.com")
    }

    private fun applyMcpCorsHeaders(call: ApplicationCall, origin: String?) {
        if (!origin.isNullOrBlank()) {
            call.response.header(HttpHeaders.AccessControlAllowOrigin, origin)
            call.response.header(HttpHeaders.Vary, HttpHeaders.Origin)
        }
        call.response.header("Access-Control-Allow-Methods", "POST, DELETE, OPTIONS")
        call.response.header("Access-Control-Expose-Headers", MCP_SESSION_HEADER)
        call.response.header(
            "Access-Control-Allow-Headers",
            "Content-Type, Authorization, Accept, $MCP_SESSION_HEADER, $CHANNEL_HEADER",
        )
    }

    private fun authenticateWs(
        authHeader: String?,
        requiredScope: BridgePermissionScope,
        channel: String = "",
    ): StoredPairedClient? {
        val auth = authManager ?: return null
        return when (val res = auth.authenticate(authHeader, requiredScope, channel)) {
            is AuthResult.Authorized -> res.client
            else -> null
        }
    }

    companion object {
        const val CHANNEL_HEADER = "X-EspBridge-Channel"
        const val MCP_SESSION_HEADER = "Mcp-Session-Id"
    }

    private suspend fun checkDeviceAndLease(call: ApplicationCall, clientId: String): Int? {
        val deviceId = call.parameters["id"]?.toIntOrNull()
        if (deviceId == null) {
            call.respondError(HttpStatusCode.BadRequest, "BAD_REQUEST", "无效 deviceId")
            return null
        }
        if (!leaseManager.ensureCanOperate(deviceId, clientId)) {
            call.respondError(HttpStatusCode.Conflict, "DEVICE_LOCKED", "设备当前正被其他客户端租约锁定")
            return null
        }
        return deviceId
    }

    private suspend inline fun runGuardedHardwareCall(call: ApplicationCall, block: () -> Unit) {
        try {
            block()
        } catch (t: IllegalStateException) {
            val msg = t.message ?: "设备未就绪"
            val code = if (msg.contains("未连接") || msg.contains("未找到")) "NO_DEVICE" else "BAD_REQUEST"
            val status = if (code == "NO_DEVICE") HttpStatusCode.NotFound else HttpStatusCode.BadRequest
            call.respondError(status, code, msg)
        } catch (t: IllegalArgumentException) {
            call.respondError(HttpStatusCode.BadRequest, "BAD_REQUEST", t.message ?: "请求参数非法")
        } catch (t: Throwable) {
            call.respondError(HttpStatusCode.InternalServerError, "INTERNAL_ERROR", t.message ?: "内部执行错误")
        }
    }

    private suspend fun ApplicationCall.respondError(
        status: HttpStatusCode,
        code: String,
        message: String,
    ) {
        respond(status, ErrorResponse(code = code, message = message))
    }
}
