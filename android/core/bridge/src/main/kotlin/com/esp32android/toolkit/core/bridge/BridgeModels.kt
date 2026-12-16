package com.esp32android.toolkit.core.bridge

import com.esp32android.toolkit.core.protocol.chip.PartitionEntry
import com.esp32android.toolkit.core.protocol.engine.FlashOptions
import kotlinx.serialization.Serializable

@Serializable
data class HealthResponse(
    val status: String,
    val apiVersion: String,
    val service: String = "espbridge-android",
    val nodeId: String = "",
    val nodeName: String = "",
)

@Serializable
data class ErrorResponse(
    val code: String,
    val message: String,
)

@Serializable
data class NodeInfoDto(
    val nodeId: String,
    val nodeName: String,
    val model: String,
    val batteryPercent: Int,
    val usbHostSupported: Boolean,
    val activeEndpoints: Map<String, String>,
    val connectedDeviceCount: Int,
)

@Serializable
data class BridgeDeviceDto(
    val deviceId: Int,
    val vendorId: Int,
    val productId: Int,
    val vendorIdHex: String,
    val productIdHex: String,
    val productName: String?,
    val driverName: String,
    val isEspNativeUsb: Boolean,
    val hasPermission: Boolean,
    val isConnected: Boolean,
    val leaseOwner: String? = null,
    val leaseExpiresAtMs: Long? = null,
)

@Serializable
data class PairExchangeRequest(
    val pairCode: String,
    val clientName: String,
    val requestedScope: String = BridgePermissionScope.FULL_CONTROL.cliValue,
)

@Serializable
data class PairExchangeResponse(
    val clientId: String,
    val token: String,
    val scope: String,
    val nodeId: String,
    val nodeName: String,
)

@Serializable
data class PairedClientDto(
    val clientId: String,
    val name: String,
    val scope: String,
    val createdAtMs: Long,
    val lastSeenMs: Long,
    val lastChannel: String = "",
)

@Serializable
data class ActiveClientAccess(
    val clientId: String,
    val clientName: String,
    val channel: String,
    val atMs: Long,
)

@Serializable
data class LeaseRequest(
    val ttlSeconds: Int = 60,
    val force: Boolean = false,
)

@Serializable
data class LeaseResponse(
    val deviceId: Int,
    val ownerClientId: String,
    val ownerName: String,
    val expiresAtMs: Long,
)

@Serializable
data class ProbeResponseDto(
    val chip: String,
    val architecture: String,
    val inStubMode: Boolean,
    val secureBoot: Boolean? = null,
    val secureDownload: Boolean? = null,
    val flashEncryption: Boolean? = null,
    val jtagDisabled: Boolean? = null,
)

@Serializable
data class PartitionsResponseDto(
    val partitions: List<PartitionEntry>,
)

@Serializable
data class FlashRegionRefDto(
    val offset: Long,
    val sha256: String,
    val label: String = "",
)

@Serializable
data class FlashJobRequest(
    val regions: List<FlashRegionRefDto>,
    val options: FlashOptions = FlashOptions(),
)

@Serializable
data class FlashJobCreatedDto(
    val jobId: String,
)

@Serializable
data class FlashJobStatusDto(
    val jobId: String,
    val phase: String,
    val progressPercent: Float,
    val speedKBps: Float = 0f,
    val etaSeconds: Int? = null,
    val message: String = "",
    val done: Boolean = false,
    val success: Boolean = false,
    val error: String? = null,
)

@Serializable
data class ResetRequest(
    val mode: String = "hard_reset",
    val dtr: Boolean? = null,
    val rts: Boolean? = null,
)

@Serializable
data class EraseRequest(
    val eraseAll: Boolean = false,
    val offset: Long? = null,
    val size: Long? = null,
    val partitionLabel: String? = null,
)

@Serializable
data class DumpRequest(
    val offset: Long,
    val size: Long,
)

@Serializable
data class DumpResponse(
    val sha256: String,
    val size: Int,
)

@Serializable
data class BlobPutResponse(
    val sha256: String,
    val size: Int,
)

@Serializable
data class SerialWsOutbound(
    val type: String,
    val dataBase64: String? = null,
    val message: String? = null,
    val ts: Long = System.currentTimeMillis(),
)

@Serializable
data class SerialWsInbound(
    val type: String,
    val dataBase64: String? = null,
    val baudRate: Int? = null,
    val dtr: Boolean? = null,
    val rts: Boolean? = null,
)
