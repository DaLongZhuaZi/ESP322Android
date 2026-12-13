package com.esp32android.toolkit.core.protocol.chip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EspChipSpecTest {

    @Test
    fun `lookup by security chip id matches modern chips`() {
        assertEquals(EspChipSpec.ESP32_C3, EspChipSpec.fromSecurityChipId(5))
        assertEquals(EspChipSpec.ESP32_S3, EspChipSpec.fromSecurityChipId(9))
        assertEquals(EspChipSpec.ESP32_C6, EspChipSpec.fromSecurityChipId(13))
        assertEquals(EspChipSpec.ESP32_H2, EspChipSpec.fromSecurityChipId(16))
        assertNull(EspChipSpec.fromSecurityChipId(999))
    }

    @Test
    fun `lookup by magic register matches legacy and fallback chips`() {
        assertEquals(EspChipSpec.ESP32, EspChipSpec.fromMagicValue(0x00F01D83L))
        assertEquals(EspChipSpec.ESP32_S2, EspChipSpec.fromMagicValue(0x000007C6L))
        assertEquals(EspChipSpec.ESP32_C3, EspChipSpec.fromMagicValue(0x6921506FL))
        assertEquals(EspChipSpec.ESP32_C3, EspChipSpec.fromMagicValue(0x1B31506FL))
    }

    @Test
    fun `bootloader default offsets match espressif spec`() {
        assertEquals(0x1000L, EspChipSpec.ESP32.bootloaderOffset)
        assertEquals(0x1000L, EspChipSpec.ESP32_S2.bootloaderOffset)
        assertEquals(0x0L, EspChipSpec.ESP32_S3.bootloaderOffset)
        assertEquals(0x0L, EspChipSpec.ESP32_C3.bootloaderOffset)
        assertEquals(0x0L, EspChipSpec.ESP32_C6.bootloaderOffset)
        assertEquals(0x0L, EspChipSpec.ESP32_H2.bootloaderOffset)
    }
}
