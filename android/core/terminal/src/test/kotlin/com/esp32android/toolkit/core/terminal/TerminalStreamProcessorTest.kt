package com.esp32android.toolkit.core.terminal

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalStreamProcessorTest {

    @Test
    fun `reassembles fragmented packets and throttles snapshot updates`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val processor = TerminalStreamProcessor(
            scope = scope,
            throttleIntervalMs = 20L,
            partialFlushTimeoutMs = 50L,
        )
        processor.start()

        processor.onBytesReceived("Hello ".toByteArray())
        processor.onBytesReceived("ESP32\r\nPrompt>".toByteArray())

        delay(120L)
        val snap = processor.snapshot.value
        assertEquals(2, snap.entries.size)
        assertEquals("Hello ESP32", snap.entries[0].plainText)
        assertEquals("Prompt>", snap.entries[1].plainText)
        assertEquals("Hello ESP32\r\nPrompt>".length.toLong(), snap.totalReceivedBytes)

        processor.updateConfig(SerialConfig(encoding = DisplayEncoding.HEX))
        processor.onBytesReceived(byteArrayOf(0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte(), 0xEF.toByte()))
        delay(60L)
        assertTrue(processor.snapshot.value.entries.last().plainText == "DE AD BE EF")

        processor.stop()
        scope.cancel()
    }
}
