package com.esp32android.toolkit.core.bridge

import com.esp32android.toolkit.core.protocol.chip.PartitionEntry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

interface RemoteSerialHandle {
    val incomingBytes: Flow<ByteArray>
    suspend fun writeBytes(data: ByteArray)
    suspend fun updateControl(baudRate: Int?, dtr: Boolean?, rts: Boolean?)
    suspend fun close()
}

/**
 * 硬件转接网关业务委托接口，由 :app 层 BridgeController 实现。
 */
interface BridgeHardwareDelegate {
    suspend fun getNodeInfo(): NodeInfoDto
    suspend fun listDevices(): List<BridgeDeviceDto>
    suspend fun probeDevice(deviceId: Int): ProbeResponseDto
    suspend fun readPartitions(deviceId: Int): List<PartitionEntry>
    suspend fun startFlashJob(deviceId: Int, req: FlashJobRequest, blobStore: BlobStore): String
    suspend fun getJobStatus(jobId: String): FlashJobStatusDto?
    suspend fun cancelJob(jobId: String): Boolean
    fun observeJobEvents(jobId: String): StateFlow<FlashJobStatusDto>?
    suspend fun resetDevice(deviceId: Int, req: ResetRequest)
    suspend fun eraseDevice(deviceId: Int, req: EraseRequest)
    suspend fun dumpFlash(deviceId: Int, req: DumpRequest, blobStore: BlobStore): DumpResponse
    suspend fun openSerialSession(deviceId: Int, baudRate: Int?): RemoteSerialHandle
}
