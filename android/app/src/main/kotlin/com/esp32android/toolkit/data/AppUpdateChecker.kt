package com.esp32android.toolkit.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.HttpURLConnection
import java.net.URL

@Serializable
data class AppReleaseInfo(
    @SerialName("tag_name") val tagName: String = "",
    @SerialName("html_url") val htmlUrl: String = "",
    val body: String = "",
    val assets: List<AppReleaseAsset> = emptyList(),
)

@Serializable
data class AppReleaseAsset(
    val name: String = "",
    @SerialName("browser_download_url") val downloadUrl: String = "",
)

data class AppUpdateResult(
    val currentVersion: String,
    val latestVersion: String,
    val hasUpdate: Boolean,
    val releaseUrl: String,
    val apkDownloadUrl: String?,
)

object AppUpdateChecker {
    const val DEFAULT_RELEASE_API = "https://api.github.com/repos/DaLongZhuaZi/ESP322Android/releases/latest"

    private val json = Json { ignoreUnknownKeys = true }

    fun compareSemver(a: String, b: String): Int {
        val (numsA, preA) = splitSemver(a)
        val (numsB, preB) = splitSemver(b)
        for (i in 0 until 3) {
            if (numsA[i] < numsB[i]) return -1
            if (numsA[i] > numsB[i]) return 1
        }
        if (preA == preB) return 0
        if (preA.isEmpty()) return 1
        if (preB.isEmpty()) return -1
        return preA.compareTo(preB)
    }

    private fun splitSemver(raw: String): Pair<IntArray, String> {
        val noPrefix = raw.trim().removePrefix("v")
        val dashIdx = noPrefix.indexOf('-')
        val core = if (dashIdx >= 0) noPrefix.substring(0, dashIdx) else noPrefix
        val pre = if (dashIdx >= 0) noPrefix.substring(dashIdx + 1) else ""
        val parts = core.split(".")
        val nums = IntArray(3)
        for (i in 0 until minOf(3, parts.size)) {
            nums[i] = parts[i].toIntOrNull() ?: 0
        }
        return nums to pre
    }

    fun parseReleaseResponse(currentVersion: String, rawJson: String): AppUpdateResult {
        val parsed = json.decodeFromString<AppReleaseInfo>(rawJson)
        val latest = parsed.tagName.trim().removePrefix("v")
        val apkAsset = parsed.assets.firstOrNull { it.name.endsWith(".apk") }
        return AppUpdateResult(
            currentVersion = currentVersion.trim().removePrefix("v"),
            latestVersion = latest,
            hasUpdate = compareSemver(currentVersion, latest) < 0,
            releaseUrl = parsed.htmlUrl,
            apkDownloadUrl = apkAsset?.downloadUrl,
        )
    }

    suspend fun fetchLatest(currentVersion: String, apiUrl: String): Result<AppUpdateResult> = withContext(Dispatchers.IO) {
        runCatching {
            val target = apiUrl.ifBlank { DEFAULT_RELEASE_API }
            val conn = (URL(target).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10000
                readTimeout = 10000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "ESP322Android/$currentVersion")
            }
            try {
                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()
                    ?.use { it.readText() }
                    .orEmpty()
                if (code !in 200..299) {
                    error("HTTP $code: ${body.take(180)}")
                }
                parseReleaseResponse(currentVersion, body)
            } finally {
                conn.disconnect()
            }
        }
    }
}
