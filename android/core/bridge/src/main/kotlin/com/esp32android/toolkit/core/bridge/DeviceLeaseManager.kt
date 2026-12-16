package com.esp32android.toolkit.core.bridge

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 设备独占租赁锁管理器：避免多个远程 Agent 或本地端同时抢占串口引发刷写冲突。
 */
class DeviceLeaseManager {
    private val lock = Any()
    private val leases = HashMap<Int, LeaseResponse>()

    private val _leasesState = MutableStateFlow<Map<Int, LeaseResponse>>(emptyMap())
    val leasesState: StateFlow<Map<Int, LeaseResponse>> = _leasesState.asStateFlow()

    fun getActiveLease(deviceId: Int): LeaseResponse? {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            purgeExpiredLocked(now)
            return leases[deviceId]
        }
    }

    fun acquireOrRenew(
        deviceId: Int,
        clientId: String,
        clientName: String,
        ttlSeconds: Int,
        force: Boolean,
    ): Result<LeaseResponse> {
        val now = System.currentTimeMillis()
        val safeTtlMs = ttlSeconds.coerceIn(10, 600) * 1000L
        synchronized(lock) {
            purgeExpiredLocked(now)
            val existing = leases[deviceId]
            if (existing != null && existing.ownerClientId != clientId && !force) {
                return Result.failure(
                    IllegalStateException("设备已被「${existing.ownerName}」锁定，需等待释放或传入 force=true 抢占"),
                )
            }
            val next = LeaseResponse(
                deviceId = deviceId,
                ownerClientId = clientId,
                ownerName = clientName,
                expiresAtMs = now + safeTtlMs,
            )
            leases[deviceId] = next
            _leasesState.value = leases.toMap()
            return Result.success(next)
        }
    }

    fun ensureCanOperate(deviceId: Int, clientId: String): Boolean {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            purgeExpiredLocked(now)
            val existing = leases[deviceId] ?: return true
            return existing.ownerClientId == clientId
        }
    }

    fun release(deviceId: Int, clientId: String): Boolean {
        synchronized(lock) {
            val existing = leases[deviceId] ?: return false
            if (existing.ownerClientId != clientId) return false
            leases.remove(deviceId)
            _leasesState.value = leases.toMap()
            return true
        }
    }

    fun forceRelease(deviceId: Int) {
        synchronized(lock) {
            if (leases.remove(deviceId) != null) {
                _leasesState.value = leases.toMap()
            }
        }
    }

    /**
     * 释放指定客户端当前持有的全部设备租约，返回清理数量。
     */
    fun releaseAllForClient(clientId: String): Int {
        if (clientId.isBlank()) return 0
        synchronized(lock) {
            var count = 0
            val it = leases.entries.iterator()
            while (it.hasNext()) {
                if (it.next().value.ownerClientId == clientId) {
                    it.remove()
                    count++
                }
            }
            if (count > 0) {
                _leasesState.value = leases.toMap()
            }
            return count
        }
    }

    private fun purgeExpiredLocked(now: Long) {
        if (leases.entries.removeIf { it.value.expiresAtMs <= now }) {
            _leasesState.value = leases.toMap()
        }
    }
}
