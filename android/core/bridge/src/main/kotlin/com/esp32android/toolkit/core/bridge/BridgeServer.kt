package com.esp32android.toolkit.core.bridge

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.receive
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.head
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
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private var server: EmbeddedServer<*, *>? = null
    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    fun start() {
        if (server != null) return
        val instance = embeddedServer(CIO, host = config.host, port = config.port) {
            install(ContentNegotiation) {
                json(json)
            }
            install(WebSockets)

            routing {
                get("/v1/health") {
                    call.respond(HealthResponse(status = "ok", apiVersion = "v1"))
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
                    val auth = authenticateWs(call.request.headers[HttpHeaders.Authorization], BridgePermissionScope.MONITOR_ONLY)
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
                    val client = authenticateWs(call.request.headers[HttpHeaders.Authorization], BridgePermissionScope.MONITOR_ONLY)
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
            }
        }
        instance.start(wait = false)
        server = instance
        _isRunning.value = true
    }

    fun stop() {
        server?.stop(gracePeriodMillis = 300, timeoutMillis = 1000)
        server = null
        _isRunning.value = false
    }

    private suspend fun authenticateOrRespond(
        call: ApplicationCall,
        requiredScope: BridgePermissionScope,
    ): StoredPairedClient? {
        val auth = authManager ?: run {
            call.respondError(HttpStatusCode.ServiceUnavailable, "INTERNAL_ERROR", "鉴权器未初始化")
            return null
        }
        return when (val res = auth.authenticate(call.request.headers[HttpHeaders.Authorization], requiredScope)) {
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

    private fun authenticateWs(authHeader: String?, requiredScope: BridgePermissionScope): StoredPairedClient? {
        val auth = authManager ?: return null
        return when (val res = auth.authenticate(authHeader, requiredScope)) {
            is AuthResult.Authorized -> res.client
            else -> null
        }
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
