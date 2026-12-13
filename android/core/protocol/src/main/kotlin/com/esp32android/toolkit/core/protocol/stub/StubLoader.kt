package com.esp32android.toolkit.core.protocol.stub

import com.esp32android.toolkit.core.protocol.chip.EspChipSpec
import com.esp32android.toolkit.core.protocol.command.EspCommandClient
import com.esp32android.toolkit.core.protocol.command.EspProtocolException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Base64

@Serializable
private data class StubJsonSpec(
    val entry: Long,
    val text: String,
    @SerialName("text_start") val textStart: Long,
    val data: String? = null,
    @SerialName("data_start") val dataStart: Long? = null,
)

data class StubPayload(
    val entry: Long,
    val text: ByteArray,
    val textStart: Long,
    val data: ByteArray?,
    val dataStart: Long?,
)

fun interface StubAssetProvider {
    fun loadStubJson(chip: EspChipSpec): String?
}

object StubParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(jsonText: String): StubPayload {
        val spec = json.decodeFromString<StubJsonSpec>(jsonText)
        val decoder = Base64.getDecoder()
        val textBytes = decoder.decode(spec.text)
        val dataBytes = spec.data?.takeIf { it.isNotEmpty() }?.let { decoder.decode(it) }
        return StubPayload(
            entry = spec.entry,
            text = textBytes,
            textStart = spec.textStart,
            data = dataBytes,
            dataStart = spec.dataStart,
        )
    }
}

/**
 * 将官方 Stub RAM 程序上传至目标芯片 SRAM 并校验 `"OHAI"` 启动握手帧。
 */
object StubLoader {
    private const val RAM_BLOCK_SIZE = 1024

    suspend fun uploadAndStart(client: EspCommandClient, stub: StubPayload) {
        uploadSegment(client, stub.text, stub.textStart)
        if (stub.data != null && stub.dataStart != null && stub.data.isNotEmpty()) {
            uploadSegment(client, stub.data, stub.dataStart)
        }

        client.memEnd(executeFlag = 0L, entryPoint = stub.entry)

        val greeting = client.readRawSlipPacket(timeoutMs = 3000)
        val greetingStr = String(greeting, Charsets.US_ASCII)
        if (greetingStr != "OHAI") {
            throw EspProtocolException("Stub 启动握手异常，期望 OHAI，实际收到: $greetingStr")
        }
        client.inStubMode = true
    }

    private suspend fun uploadSegment(client: EspCommandClient, bytes: ByteArray, startAddr: Long) {
        val totalSize = bytes.size.toLong()
        val blocks = ((bytes.size + RAM_BLOCK_SIZE - 1) / RAM_BLOCK_SIZE).toLong()
        client.memBegin(
            size = totalSize,
            blocks = blocks,
            blockSize = RAM_BLOCK_SIZE.toLong(),
            offset = startAddr,
        )
        var seq = 0L
        var offset = 0
        while (offset < bytes.size) {
            val end = minOf(offset + RAM_BLOCK_SIZE, bytes.size)
            val slice = bytes.copyOfRange(offset, end)
            client.memData(slice, seq)
            seq++
            offset = end
        }
    }
}
