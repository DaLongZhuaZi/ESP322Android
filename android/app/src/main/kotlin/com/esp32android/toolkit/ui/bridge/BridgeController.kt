package com.esp32android.toolkit.ui.bridge

import android.content.Context
import android.os.Build
import com.esp32android.toolkit.core.bridge.BlobStore
import com.esp32android.toolkit.core.bridge.BridgeAuthManager
import com.esp32android.toolkit.core.bridge.BridgeConfig
import com.esp32android.toolkit.core.bridge.BridgeDeviceDto
import com.esp32android.toolkit.core.bridge.BridgeHardwareDelegate
import com.esp32android.toolkit.core.bridge.BridgePermissionScope
import com.esp32android.toolkit.core.bridge.BridgeServer
import com.esp32android.toolkit.core.bridge.DeviceLeaseManager
import com.esp32android.toolkit.core.bridge.DumpRequest
import com.esp32android.toolkit.core.bridge.DumpResponse
import com.esp32android.toolkit.core.bridge.EraseRequest
import com.esp32android.toolkit.core.bridge.FlashJobRequest
import com.esp32android.toolkit.core.bridge.FlashJobStatusDto
import com.esp32android.toolkit.core.bridge.LeaseResponse
import com.esp32android.toolkit.core.bridge.NodeInfoDto
import com.esp32android.toolkit.core.bridge.PairedClientDto
import com.esp32android.toolkit.core.bridge.PairingSession
import com.esp32android.toolkit.core.bridge.ProbeResponseDto
import com.esp32android.toolkit.core.bridge.RemoteSerialHandle
import com.esp32android.toolkit.core.bridge.ResetRequest
import com.esp32android.toolkit.core.protocol.chip.PartitionEntry
import com.esp32android.toolkit.core.protocol.engine.AfterResetMode
import com.esp32android.toolkit.core.protocol.engine.BeforeResetMode
import com.esp32android.toolkit.core.protocol.engine.EspFlasherEngine
import com.esp32android.toolkit.core.protocol.engine.FlashRegion
import com.esp32android.toolkit.core.protocol.engine.FlasherPhase
import com.esp32android.toolkit.core.protocol.stub.StubAssetProvider
import com.esp32android.toolkit.core.tunnel.CloudflaredAdapter
import com.esp32android.toolkit.core.tunnel.CloudflaredTunnelConfig
import com.esp32android.toolkit.core.tunnel.LanTlsProxy
import com.esp32android.toolkit.core.tunnel.NsdAdvertiser
import com.esp32android.toolkit.core.tunnel.ReverseSshTunnelConfig
import com.esp32android.toolkit.core.tunnel.TailnetTunnelConfig
import com.esp32android.toolkit.core.tunnel.TunnelDaemonClient
import com.esp32android.toolkit.core.tunnel.TunnelDaemonStatus
import com.esp32android.toolkit.core.tunnel.TunnelState
import com.esp32android.toolkit.core.usb.DeviceDiagnostics
import com.esp32android.toolkit.core.usb.ExclusiveFlashSession
import com.esp32android.toolkit.core.usb.ResetExecutor
import com.esp32android.toolkit.core.usb.ResetStrategy
import com.esp32android.toolkit.core.usb.ResetTimings
import com.esp32android.toolkit.core.usb.UsbDeviceManager
import com.esp32android.toolkit.core.usb.UsbSessionManager
import com.esp32android.toolkit.core.usb.UsbSessionMode
import com.esp32android.toolkit.data.SettingsRepository
import com.esp32android.toolkit.service.BridgeDaemonService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class BridgeUiState(
    val serverRunning: Boolean = false,
    val lanTlsEnabled: Boolean = true,
    val lanTlsState: TunnelState = TunnelState.Stopped,
    val nsdAdvertising: Boolean = false,
    val certSha256: String = "",
    val nodeId: String = "",
    val nodeName: String = Build.MODEL ?: "Android-ESPBridge",
    val activePairing: PairingSession? = null,
    val clients: List<PairedClientDto> = emptyList(),
    val activeLeases: Map<Int, LeaseResponse> = emptyMap(),
    val tailnetConfig: TailnetTunnelConfig = TailnetTunnelConfig(),
    val cloudflaredConfig: CloudflaredTunnelConfig = CloudflaredTunnelConfig(),
    val reverseSshConfig: ReverseSshTunnelConfig = ReverseSshTunnelConfig(),
    val daemonStatus: TunnelDaemonStatus? = null,
    val tailnetState: TunnelState = TunnelState.Stopped,
    val cloudflaredState: TunnelState = TunnelState.Stopped,
    val sshState: TunnelState = TunnelState.Stopped,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)

/**
 * Android 硬件转接网关总控器：
 * 统筹 Ktor BridgeServer、SHA-256 BlobStore、零信任配对鉴权、设备租赁锁与 5 大内置安全隧道。
 */
class BridgeController(
    context: Context,
    private val usbDeviceManager: UsbDeviceManager,
    private val usbSessionManager: UsbSessionManager,
    private val settingsRepository: SettingsRepository,
    private val scope: CoroutineScope,
    val bridgeConfig: BridgeConfig = BridgeConfig(),
) : BridgeHardwareDelegate {

    private val appContext = context.applicationContext
    private val nodeId: String = runBlocking { settingsRepository.getOrCreateNodeId() }
    private val nodeName: String = (Build.MODEL ?: "Android-ESPBridge").trim()

    val blobStore = BlobStore(File(appContext.cacheDir, "espbridge_blobs"))
    val leaseManager = DeviceLeaseManager()
    val authManager = BridgeAuthManager(
        nodeId = nodeId,
        onClientsChanged = { list ->
            scope.launch(Dispatchers.IO) { settingsRepository.savePairedClients(list) }
        },
    )

    private val bridgeServer = BridgeServer(
        config = bridgeConfig,
        authManager = authManager,
        blobStore = blobStore,
        leaseManager = leaseManager,
        hardwareDelegate = this,
    )

    private val lanTlsProxy = LanTlsProxy(scope = scope)
    private val nsdAdvertiser = NsdAdvertiser(appContext)
    private val tunnelDaemonClient = TunnelDaemonClient(appContext, scope)
    private val cloudflaredAdapter = CloudflaredAdapter(appContext, scope)

    private val stubProvider = StubAssetProvider { chip ->
        runCatching {
            appContext.assets.open(chip.stubAssetFile).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull()
    }

    private val jobFlows = ConcurrentHashMap<String, MutableStateFlow<FlashJobStatusDto>>()
    private val jobHandles = ConcurrentHashMap<String, Job>()

    private val _uiState = MutableStateFlow(
        BridgeUiState(
            nodeId = nodeId,
            nodeName = nodeName,
        ),
    )
    val uiState: StateFlow<BridgeUiState> = _uiState.asStateFlow()

    init {
        scope.launch {
            val savedClients = settingsRepository.pairedClientsFlow.first()
            authManager.restoreClients(savedClients)
            _uiState.value = _uiState.value.copy(
                tailnetConfig = settingsRepository.tailnetConfigFlow.first(),
                cloudflaredConfig = settingsRepository.cloudflaredConfigFlow.first(),
                reverseSshConfig = settingsRepository.reverseSshConfigFlow.first(),
            )
        }
        scope.launch {
            authManager.clients.collect { list ->
                _uiState.value = _uiState.value.copy(clients = list)
            }
        }
        scope.launch {
            leaseManager.leasesState.collect { leases ->
                _uiState.value = _uiState.value.copy(activeLeases = leases)
            }
        }
        scope.launch {
            bridgeServer.isRunning.collect { running ->
                _uiState.value = _uiState.value.copy(serverRunning = running)
            }
        }
        scope.launch {
            lanTlsProxy.state.collect { st ->
                _uiState.value = _uiState.value.copy(lanTlsState = st)
            }
        }
        scope.launch {
            lanTlsProxy.certSha256.collect { sha ->
                _uiState.value = _uiState.value.copy(certSha256 = sha)
            }
        }
        scope.launch {
            nsdAdvertiser.isAdvertising.collect { adv ->
                _uiState.value = _uiState.value.copy(nsdAdvertising = adv)
            }
        }
        scope.launch {
            tunnelDaemonClient.daemonStatus.collect { st ->
                _uiState.value = _uiState.value.copy(daemonStatus = st)
            }
        }
        scope.launch {
            tunnelDaemonClient.tailnetState.collect { st ->
                _uiState.value = _uiState.value.copy(tailnetState = st)
            }
        }
        scope.launch {
            tunnelDaemonClient.sshState.collect { st ->
                _uiState.value = _uiState.value.copy(sshState = st)
            }
        }
        scope.launch {
            cloudflaredAdapter.state.collect { st ->
                _uiState.value = _uiState.value.copy(cloudflaredState = st)
            }
        }
    }

    fun startBridge() {
        scope.launch {
            runCatching {
                val sha = lanTlsProxy.ensureCertificateSha256()
                bridgeServer.start()
                if (_uiState.value.lanTlsEnabled) {
                    lanTlsProxy.start(bridgeConfig.port)
                    nsdAdvertiser.start(
                        serviceName = "espbridge-${nodeName.take(16)}",
                        port = lanTlsProxy.listenPort,
                        nodeId = nodeId,
                        certSha256 = sha,
                    )
                }
                val usbOnline = usbSessionManager.state.value.connectedDevice != null
                BridgeDaemonService.startForBridge(appContext, usbConnected = usbOnline)
                _uiState.value = _uiState.value.copy(
                    statusMessage = "转接网关已启动 (${bridgeConfig.host}:${bridgeConfig.port})",
                    errorMessage = null,
                )
            }.onFailure { err ->
                _uiState.value = _uiState.value.copy(errorMessage = "启动网关失败: ${err.message}")
            }
        }
    }

    fun stopBridge() {
        scope.launch {
            cloudflaredAdapter.stop()
            tunnelDaemonClient.stopAll()
            nsdAdvertiser.stop()
            lanTlsProxy.stop()
            bridgeServer.stop()
            BridgeDaemonService.stopBridge(appContext)
            _uiState.value = _uiState.value.copy(
                activePairing = null,
                statusMessage = "转接网关与所有隧道已停止",
            )
        }
    }

    fun setLanTlsEnabled(enabled: Boolean) {
        _uiState.value = _uiState.value.copy(lanTlsEnabled = enabled)
        if (_uiState.value.serverRunning) {
            scope.launch {
                if (enabled) {
                    val sha = lanTlsProxy.ensureCertificateSha256()
                    lanTlsProxy.start(bridgeConfig.port)
                    nsdAdvertiser.start("espbridge-${nodeName.take(16)}", lanTlsProxy.listenPort, nodeId, sha)
                } else {
                    nsdAdvertiser.stop()
                    lanTlsProxy.stop()
                }
            }
        }
    }

    fun saveAndStartTailnet(config: TailnetTunnelConfig) {
        scope.launch {
            if (!_uiState.value.serverRunning) startBridge()
            settingsRepository.saveTailnetConfig(config)
            _uiState.value = _uiState.value.copy(tailnetConfig = config, errorMessage = null)
            tunnelDaemonClient.startTailnet(config, bridgeConfig.port).onFailure { err ->
                _uiState.value = _uiState.value.copy(errorMessage = "Tailnet 启动失败: ${err.message}")
            }
        }
    }

    fun stopTailnet() {
        scope.launch {
            tunnelDaemonClient.stopTailnet()
        }
    }

    fun saveAndStartCloudflared(config: CloudflaredTunnelConfig) {
        scope.launch {
            if (!_uiState.value.serverRunning) startBridge()
            settingsRepository.saveCloudflaredConfig(config)
            _uiState.value = _uiState.value.copy(cloudflaredConfig = config, errorMessage = null)
            cloudflaredAdapter.startWithConfig(config, bridgeConfig.port)
        }
    }

    fun stopCloudflared() {
        scope.launch {
            cloudflaredAdapter.stop()
        }
    }

    fun saveAndStartReverseSsh(config: ReverseSshTunnelConfig) {
        scope.launch {
            if (!_uiState.value.serverRunning) startBridge()
            settingsRepository.saveReverseSshConfig(config)
            _uiState.value = _uiState.value.copy(reverseSshConfig = config, errorMessage = null)
            tunnelDaemonClient.startReverseSsh(config, bridgeConfig.port).onFailure { err ->
                _uiState.value = _uiState.value.copy(errorMessage = "反向 SSH 启动失败: ${err.message}")
            }
        }
    }

    fun stopReverseSsh() {
        scope.launch {
            tunnelDaemonClient.stopReverseSsh()
        }
    }

    fun generatePairingSession() {
        val sha = lanTlsProxy.ensureCertificateSha256()
        val endpointMap = collectActiveEndpoints()
        val taggedEndpoints = endpointMap.map { (ch, url) -> "$ch=$url" }

        val session = authManager.createPairingSession(
            nodeName = nodeName,
            endpoints = taggedEndpoints,
            certSha256 = sha,
        )
        _uiState.value = _uiState.value.copy(
            activePairing = session,
            statusMessage = "已生成 5 分钟有效的一次性配对 URI（含 ${endpointMap.size} 个通道）",
        )
    }

    fun updateClientScope(clientId: String, scope: BridgePermissionScope) {
        authManager.updateClientScope(clientId, scope)
    }

    fun revokeClient(clientId: String) {
        authManager.revokeClient(clientId)
    }

    fun forceReleaseLease(deviceId: Int) {
        leaseManager.forceRelease(deviceId)
    }

    override suspend fun getNodeInfo(): NodeInfoDto {
        val diag = DeviceDiagnostics.collect(appContext)
        val devices = usbDeviceManager.refreshDevices()
        return NodeInfoDto(
            nodeId = nodeId,
            nodeName = nodeName,
            model = "${Build.MANUFACTURER} ${Build.MODEL}",
            batteryPercent = diag.batteryPercent,
            usbHostSupported = diag.usbHostSupported,
            activeEndpoints = collectActiveEndpoints(),
            connectedDeviceCount = devices.size,
        )
    }

    override suspend fun listDevices(): List<BridgeDeviceDto> {
        val activeConn = usbSessionManager.state.value.connectedDevice
        return usbDeviceManager.refreshDevices().map { dev ->
            val lease = leaseManager.getActiveLease(dev.deviceId)
            BridgeDeviceDto(
                deviceId = dev.deviceId,
                vendorId = dev.vendorId,
                productId = dev.productId,
                vendorIdHex = dev.vendorIdHex,
                productIdHex = dev.productIdHex,
                productName = dev.productName,
                driverName = dev.driverName,
                isEspNativeUsb = dev.isEspNativeUsb,
                hasPermission = dev.hasPermission,
                isConnected = activeConn?.deviceId == dev.deviceId &&
                    usbSessionManager.state.value.mode != UsbSessionMode.DISCONNECTED,
                leaseOwner = lease?.ownerName,
                leaseExpiresAtMs = lease?.expiresAtMs,
            )
        }
    }

    override suspend fun probeDevice(deviceId: Int): ProbeResponseDto {
        ensureDeviceConnected(deviceId)
        return usbSessionManager.withExclusiveFlashSession { session ->
            val (strategy, timings, _) = loadPrefs()
            val engine = createEngine(session, strategy, timings)
            val res = engine.probeDevice()
            ProbeResponseDto(
                chip = res.chip.chipName,
                architecture = res.chip.architecture,
                inStubMode = res.inStubMode,
                secureBoot = res.securityInfo?.secureBootEnabled,
                secureDownload = res.securityInfo?.secureDownloadEnabled,
                flashEncryption = res.securityInfo?.flashEncryptionEnabled,
                jtagDisabled = res.securityInfo?.jtagDisabled,
            )
        }
    }

    override suspend fun readPartitions(deviceId: Int): List<PartitionEntry> {
        ensureDeviceConnected(deviceId)
        return usbSessionManager.withExclusiveFlashSession { session ->
            val (strategy, timings, _) = loadPrefs()
            val engine = createEngine(session, strategy, timings)
            engine.readPartitionTable()
        }
    }

    override suspend fun startFlashJob(
        deviceId: Int,
        req: FlashJobRequest,
        blobStore: BlobStore,
    ): String {
        ensureDeviceConnected(deviceId)
        val regions = req.regions.map { ref ->
            val bytes = blobStore.readBytes(ref.sha256)
                ?: throw IllegalArgumentException("缓存中缺少 SHA-256 为 ${ref.sha256} 的固件 Blob，请先上传")
            FlashRegion(offset = ref.offset, data = bytes, label = ref.label)
        }
        val jobId = UUID.randomUUID().toString()
        val statusFlow = MutableStateFlow(
            FlashJobStatusDto(
                jobId = jobId,
                phase = FlasherPhase.IDLE.name,
                progressPercent = 0f,
                message = "远程刷写任务已排队",
            ),
        )
        jobFlows[jobId] = statusFlow

        val job = scope.launch {
            try {
                usbSessionManager.withExclusiveFlashSession { session ->
                    val (strategy, timings, forceNoStub) = loadPrefs()
                    val engine = createEngine(session, strategy, timings)
                    val monitorJob = launch {
                        engine.progress.collect { p ->
                            statusFlow.value = FlashJobStatusDto(
                                jobId = jobId,
                                phase = p.phase.name,
                                progressPercent = p.progressPercent,
                                speedKBps = p.speedKBps,
                                etaSeconds = p.etaSeconds,
                                message = p.message,
                                done = false,
                                success = false,
                            )
                        }
                    }
                    try {
                        val opts = if (forceNoStub) req.options.copy(useStub = false) else req.options
                        val res = engine.flashRegions(regions, opts)
                        statusFlow.value = FlashJobStatusDto(
                            jobId = jobId,
                            phase = FlasherPhase.SUCCESS.name,
                            progressPercent = 100f,
                            message = "远程刷写与校验完成 (${res.chip.chipName})",
                            done = true,
                            success = true,
                        )
                    } finally {
                        monitorJob.cancel()
                    }
                }
            } catch (_: CancellationException) {
                statusFlow.value = statusFlow.value.copy(
                    phase = FlasherPhase.CANCELLED.name,
                    message = "远程刷写任务已被取消",
                    done = true,
                    success = false,
                    error = "任务已取消",
                )
            } catch (t: Throwable) {
                statusFlow.value = statusFlow.value.copy(
                    phase = FlasherPhase.ERROR.name,
                    message = t.message ?: "远程刷写失败",
                    done = true,
                    success = false,
                    error = t.message ?: "远程刷写失败",
                )
            } finally {
                jobHandles.remove(jobId)
            }
        }
        jobHandles[jobId] = job
        return jobId
    }

    override suspend fun getJobStatus(jobId: String): FlashJobStatusDto? = jobFlows[jobId]?.value

    override suspend fun cancelJob(jobId: String): Boolean {
        val job = jobHandles[jobId] ?: return false
        job.cancel()
        return true
    }

    override fun observeJobEvents(jobId: String): StateFlow<FlashJobStatusDto>? = jobFlows[jobId]

    override suspend fun resetDevice(deviceId: Int, req: ResetRequest) {
        ensureDeviceConnected(deviceId)
        val (_, timings, _) = loadPrefs()
        when (req.mode.lowercase()) {
            "hard_reset" -> usbSessionManager.hardResetTarget().getOrThrow()
            "usb_reset" -> usbSessionManager.resetTarget(ResetStrategy.NATIVE_USB_SERIAL_JTAG, timings).getOrThrow()
            "default_reset" -> usbSessionManager.resetTarget(ResetStrategy.CLASSIC_UART_BRIDGE, timings).getOrThrow()
            "lines" -> {
                req.dtr?.let { usbSessionManager.setDtr(it).getOrThrow() }
                req.rts?.let { usbSessionManager.setRts(it).getOrThrow() }
            }
            else -> throw IllegalArgumentException("不支持的复位模式: ${req.mode}")
        }
    }

    override suspend fun eraseDevice(deviceId: Int, req: EraseRequest) {
        ensureDeviceConnected(deviceId)
        usbSessionManager.withExclusiveFlashSession { session ->
            val (strategy, timings, _) = loadPrefs()
            val engine = createEngine(session, strategy, timings)
            if (req.eraseAll) {
                val parts = engine.readPartitionTable()
                val totalEnd = parts.maxOfOrNull { it.offset + it.size } ?: 0x400000L
                engine.eraseRegion(0x0L, totalEnd)
                return@withExclusiveFlashSession
            }
            val label = req.partitionLabel
            if (!label.isNullOrBlank()) {
                val parts = engine.readPartitionTable()
                val target = parts.firstOrNull { it.label.equals(label, ignoreCase = true) }
                    ?: throw IllegalArgumentException("片内分区表中未找到名为 $label 的分区")
                engine.eraseRegion(target.offset, target.size)
            } else {
                val off = req.offset
                val sz = req.size
                if (off != null && sz != null) {
                    engine.eraseRegion(off, sz)
                } else {
                    throw IllegalArgumentException("必须指定 partitionLabel、offset/size 或 eraseAll=true")
                }
            }
        }
    }

    override suspend fun dumpFlash(deviceId: Int, req: DumpRequest, blobStore: BlobStore): DumpResponse {
        ensureDeviceConnected(deviceId)
        val bytes = usbSessionManager.withExclusiveFlashSession { session ->
            val (strategy, timings, _) = loadPrefs()
            val engine = createEngine(session, strategy, timings)
            engine.dumpFlash(req.offset, req.size)
        }
        val sha = blobStore.putAndHash(bytes)
        return DumpResponse(sha256 = sha, size = bytes.size)
    }

    override suspend fun openSerialSession(deviceId: Int, baudRate: Int?): RemoteSerialHandle {
        ensureDeviceConnected(deviceId)
        if (baudRate != null && baudRate > 0) {
            val currentCfg = usbSessionManager.state.value.config
            usbSessionManager.updateConfig(currentCfg.copy(baudRate = baudRate)).getOrThrow()
        }
        return object : RemoteSerialHandle {
            override val incomingBytes: Flow<ByteArray> = usbSessionManager.incomingBytes

            override suspend fun writeBytes(data: ByteArray) {
                usbSessionManager.writeBytes(data).getOrThrow()
            }

            override suspend fun updateControl(baudRate: Int?, dtr: Boolean?, rts: Boolean?) {
                if (baudRate != null && baudRate > 0) {
                    val cur = usbSessionManager.state.value.config
                    usbSessionManager.updateConfig(cur.copy(baudRate = baudRate)).getOrThrow()
                }
                dtr?.let { usbSessionManager.setDtr(it).getOrThrow() }
                rts?.let { usbSessionManager.setRts(it).getOrThrow() }
            }

            override suspend fun close() = Unit
        }
    }

    private fun collectActiveEndpoints(): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        map["adb"] = "http://127.0.0.1:${bridgeConfig.port}"

        val lanSt = _uiState.value.lanTlsState
        if (lanSt is TunnelState.Running) {
            map["lan"] = lanSt.endpoint
        } else {
            LanTlsProxy.findLanIpv4Address()?.let { ip ->
                map["lan"] = "https://$ip:${lanTlsProxy.listenPort}"
            }
        }

        val tsSt = _uiState.value.tailnetState
        if (tsSt is TunnelState.Running && tsSt.endpoint.isNotBlank()) {
            map["tailnet"] = tsSt.endpoint
        }

        val cfSt = _uiState.value.cloudflaredState
        if (cfSt is TunnelState.Running && cfSt.endpoint.startsWith("http")) {
            map["cloudflared"] = cfSt.endpoint
        }
        return map
    }

    private suspend fun ensureDeviceConnected(deviceId: Int) {
        val current = usbSessionManager.state.value
        if (current.connectedDevice?.deviceId == deviceId && current.mode != UsbSessionMode.DISCONNECTED) {
            return
        }
        val list = usbDeviceManager.refreshDevices()
        val target = list.firstOrNull { it.deviceId == deviceId }
            ?: throw IllegalStateException("未找到设备 deviceId=$deviceId")
        if (!target.hasPermission) {
            usbDeviceManager.requestPermission(deviceId)
            throw IllegalStateException("设备尚未授权 USB 权限，请在手机屏幕点击确认授权")
        }
        val savedCfg = settingsRepository.serialConfigFlow.first()
        usbSessionManager.connect(deviceId, savedCfg).getOrThrow()
    }

    private suspend fun loadPrefs(): Triple<ResetStrategy, ResetTimings, Boolean> {
        val strategy = settingsRepository.resetStrategyFlow.first()
        val timings = settingsRepository.resetTimingsFlow.first()
        val forceNoStub = settingsRepository.forceNoStubFlow.first()
        return Triple(strategy, timings, forceNoStub)
    }

    private fun createEngine(
        session: ExclusiveFlashSession,
        strategy: ResetStrategy,
        timings: ResetTimings,
    ): EspFlasherEngine {
        return EspFlasherEngine(
            initialTransport = session.transport,
            stubProvider = stubProvider,
            isNativeUsb = session.device.isEspNativeUsb,
            onResetToBootloader = { before ->
                val eff = when (before) {
                    BeforeResetMode.NO_RESET -> ResetStrategy.MANUAL_BOOT
                    BeforeResetMode.USB_RESET -> ResetStrategy.NATIVE_USB_SERIAL_JTAG
                    BeforeResetMode.DEFAULT_RESET -> strategy
                }
                ResetExecutor.enterBootloader(session.transport, eff, session.device.isEspNativeUsb, timings)
            },
            onWaitReenumeration = { session.reenumerateIfNeeded(timings.reenumerationTimeoutMs) },
            onHardReset = { ResetExecutor.hardReset(session.transport, session.device.isEspNativeUsb) },
        )
    }

    fun dispose() {
        jobHandles.values.forEach { it.cancel() }
        nsdAdvertiser.stop()
        scope.launch {
            cloudflaredAdapter.stop()
            tunnelDaemonClient.stopAll()
            lanTlsProxy.stop()
        }
        bridgeServer.stop()
    }
}
