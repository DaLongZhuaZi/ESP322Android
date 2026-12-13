package com.esp32android.toolkit.core.protocol.image

import com.esp32android.toolkit.core.protocol.chip.EspChipSpec
import com.esp32android.toolkit.core.protocol.chip.PartitionTableParser
import com.esp32android.toolkit.core.protocol.command.EspBinaryUtils
import com.esp32android.toolkit.core.protocol.engine.BeforeResetMode
import com.esp32android.toolkit.core.protocol.engine.FlashFreq
import com.esp32android.toolkit.core.protocol.engine.FlashMode
import com.esp32android.toolkit.core.protocol.engine.FlashOptions
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

class ImageHeaderAndArgsTest {

    @Test
    fun `parses esp-idf flasher_args json cleanly`() {
        val sampleJson = """
            {
              "flash_settings": {
                "flash_mode": "dio",
                "flash_size": "8MB",
                "flash_freq": "80m"
              },
              "flash_files": {
                "0x10000": "app.bin",
                "0x0": "bootloader/bootloader.bin",
                "0x8000": "partition_table/partition-table.bin"
              },
              "extra_esptool_args": {
                "after": "hard_reset",
                "before": "usb_reset",
                "stub": true,
                "chip": "esp32s3"
              }
            }
        """.trimIndent()

        val manifest = FlasherArgsParser.parse(sampleJson)
        assertEquals("esp32s3", manifest.chipName)
        assertEquals(FlashMode.DIO, manifest.options.flashMode)
        assertEquals(FlashFreq.FREQ_80M, manifest.options.flashFreq)
        assertEquals("8MB", manifest.options.flashSize)
        assertEquals(BeforeResetMode.USB_RESET, manifest.options.beforeReset)
        assertEquals(listOf(0x0L, 0x8000L, 0x10000L), manifest.files.map { it.offset })
    }

    @Test
    fun `patches bootloader header and recalculates trailing sha256`() {
        val raw = ByteArray(64) { 0x11 }
        raw[0] = 0xE9.toByte()
        raw[2] = 0x00 // 原始 qio
        raw[3] = 0x20 // 4MB / 40M
        raw[23] = 0x01 // 启用尾部 SHA-256

        val patched = ImageHeaderPatcher.patchIfNeeded(
            chip = EspChipSpec.ESP32_S3,
            offset = 0x0L,
            imageBytes = raw,
            options = FlashOptions(
                flashMode = FlashMode.DIO,
                flashFreq = FlashFreq.FREQ_80M,
                flashSize = "8MB",
            ),
        )

        assertEquals(0x02.toByte(), patched[2]) // dio
        assertEquals(0x3F.toByte(), patched[3]) // 8MB(3) + 80m(F)

        val expectedSha = MessageDigest.getInstance("SHA-256").digest(patched.copyOf(32))
        assertArrayEquals(expectedSha, patched.copyOfRange(32, 64))
    }

    @Test
    fun `parses binary partition table entries until MD5 marker`() {
        val out = ByteArrayOutputStream()
        fun writeEntry(type: Int, subtype: Int, offset: Long, size: Long, label: String, flags: Long = 0) {
            out.write(0xAA)
            out.write(0x50)
            out.write(type)
            out.write(subtype)
            EspBinaryUtils.putU32LE(out, offset)
            EspBinaryUtils.putU32LE(out, size)
            val labelBytes = ByteArray(16)
            val rawLabel = label.toByteArray()
            System.arraycopy(rawLabel, 0, labelBytes, 0, minOf(rawLabel.size, 16))
            out.write(labelBytes)
            EspBinaryUtils.putU32LE(out, flags)
        }
        writeEntry(0x01, 0x02, 0x9000L, 0x6000L, "nvs")
        writeEntry(0x00, 0x10, 0x10000L, 0x100000L, "ota_0", flags = 1L)
        out.write(0xEB)
        out.write(0xEB)
        out.write(ByteArray(30))

        val entries = PartitionTableParser.parse(out.toByteArray())
        assertEquals(2, entries.size)
        assertEquals("nvs", entries[0].label)
        assertEquals("data", entries[0].typeName)
        assertEquals("nvs", entries[0].subtypeName)
        assertEquals("ota_0", entries[1].label)
        assertTrue(entries[1].encrypted)
    }
}
