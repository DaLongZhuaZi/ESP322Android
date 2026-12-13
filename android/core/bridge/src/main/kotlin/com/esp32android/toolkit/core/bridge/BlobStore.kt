package com.esp32android.toolkit.core.bridge

import java.io.File
import java.security.MessageDigest

/**
 * 基于 SHA-256 内容寻址的固件缓存仓库（Store-and-Flash 核心组件）。
 */
class BlobStore(
    private val cacheDir: File,
    private val maxTotalBytes: Long = 256L * 1024L * 1024L,
) {
    init {
        if (!cacheDir.exists()) {
            cacheDir.mkdirs()
        }
    }

    private val lock = Any()

    fun exists(sha256: String): Boolean {
        val clean = normalizeSha(sha256) ?: return false
        return File(cacheDir, "$clean.bin").isFile
    }

    fun put(expectedSha256: String, bytes: ByteArray): Result<Unit> {
        val clean = normalizeSha(expectedSha256)
            ?: return Result.failure(IllegalArgumentException("非法的 SHA-256 摘要格式"))
        val actual = sha256Hex(bytes)
        if (!actual.equals(clean, ignoreCase = true)) {
            return Result.failure(IllegalArgumentException("固件 SHA-256 校验不匹配（期望 $clean，实际 $actual）"))
        }
        synchronized(lock) {
            val target = File(cacheDir, "$clean.bin")
            target.writeBytes(bytes)
            target.setLastModified(System.currentTimeMillis())
            trimIfNeededLocked()
        }
        return Result.success(Unit)
    }

    fun putAndHash(bytes: ByteArray): String {
        val hash = sha256Hex(bytes)
        synchronized(lock) {
            val target = File(cacheDir, "$hash.bin")
            target.writeBytes(bytes)
            target.setLastModified(System.currentTimeMillis())
            trimIfNeededLocked()
        }
        return hash
    }

    fun readBytes(sha256: String): ByteArray? {
        val clean = normalizeSha(sha256) ?: return null
        val file = File(cacheDir, "$clean.bin")
        if (!file.isFile) return null
        file.setLastModified(System.currentTimeMillis())
        return file.readBytes()
    }

    private fun trimIfNeededLocked() {
        val files = cacheDir.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= maxTotalBytes) break
            val len = f.length()
            if (f.delete()) {
                total -= len
            }
        }
    }

    companion object {
        private val shaRegex = Regex("^[0-9a-fA-F]{64}$")

        fun normalizeSha(raw: String): String? {
            val trimmed = raw.trim().lowercase()
            return if (shaRegex.matches(trimmed)) trimmed else null
        }

        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return digest.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        }
    }
}
