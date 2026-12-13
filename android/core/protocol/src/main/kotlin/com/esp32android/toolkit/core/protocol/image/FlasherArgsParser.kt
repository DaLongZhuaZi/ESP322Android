package com.esp32android.toolkit.core.protocol.image

import com.esp32android.toolkit.core.protocol.engine.AfterResetMode
import com.esp32android.toolkit.core.protocol.engine.BeforeResetMode
import com.esp32android.toolkit.core.protocol.engine.FlashFreq
import com.esp32android.toolkit.core.protocol.engine.FlashMode
import com.esp32android.toolkit.core.protocol.engine.FlashOptions
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class FlashFileEntry(
    val offset: Long,
    val relativePath: String,
)

data class FlasherArgsManifest(
    val chipName: String?,
    val options: FlashOptions,
    val files: List<FlashFileEntry>,
)

@Serializable
private data class RawFlashSettings(
    @SerialName("flash_mode") val flashMode: String? = null,
    @SerialName("flash_freq") val flashFreq: String? = null,
    @SerialName("flash_size") val flashSize: String? = null,
)

@Serializable
private data class RawExtraArgs(
    val before: String? = null,
    val after: String? = null,
    val stub: Boolean? = null,
    val chip: String? = null,
)

@Serializable
private data class RawFlasherArgsJson(
    @SerialName("flash_settings") val flashSettings: RawFlashSettings? = null,
    @SerialName("flash_files") val flashFiles: Map<String, String> = emptyMap(),
    @SerialName("extra_esptool_args") val extraArgs: RawExtraArgs? = null,
)

/**
 * ESP-IDF `flasher_args.json` 解析器。
 */
object FlasherArgsParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(jsonText: String): FlasherArgsManifest {
        val raw = json.decodeFromString<RawFlasherArgsJson>(jsonText)

        val flashMode = when (raw.flashSettings?.flashMode?.lowercase()) {
            "qio" -> FlashMode.QIO
            "qout" -> FlashMode.QOUT
            "dio" -> FlashMode.DIO
            "dout" -> FlashMode.DOUT
            else -> FlashMode.KEEP
        }
        val flashFreq = when (raw.flashSettings?.flashFreq?.lowercase()) {
            "80m" -> FlashFreq.FREQ_80M
            "40m" -> FlashFreq.FREQ_40M
            "26m" -> FlashFreq.FREQ_26M
            "20m" -> FlashFreq.FREQ_20M
            else -> FlashFreq.KEEP
        }
        val flashSize = raw.flashSettings?.flashSize?.takeIf { it.isNotBlank() } ?: "detect"

        val before = when (raw.extraArgs?.before?.lowercase()) {
            "usb_reset" -> BeforeResetMode.USB_RESET
            "no_reset" -> BeforeResetMode.NO_RESET
            else -> BeforeResetMode.DEFAULT_RESET
        }
        val after = when (raw.extraArgs?.after?.lowercase()) {
            "no_reset" -> AfterResetMode.NO_RESET
            "no_reset_stub" -> AfterResetMode.NO_RESET_STUB
            else -> AfterResetMode.HARD_RESET
        }

        val entries = raw.flashFiles.entries.map { (offsetStr, path) ->
            FlashFileEntry(
                offset = parseOffset(offsetStr),
                relativePath = path,
            )
        }.sortedBy { it.offset }

        return FlasherArgsManifest(
            chipName = raw.extraArgs?.chip,
            options = FlashOptions(
                flashMode = flashMode,
                flashFreq = flashFreq,
                flashSize = flashSize,
                beforeReset = before,
                afterReset = after,
                useStub = raw.extraArgs?.stub ?: true,
            ),
            files = entries,
        )
    }

    fun parseOffset(text: String): Long {
        val clean = text.trim().lowercase()
        return if (clean.startsWith("0x")) {
            clean.removePrefix("0x").toLong(16)
        } else {
            clean.toLong(10)
        }
    }
}
