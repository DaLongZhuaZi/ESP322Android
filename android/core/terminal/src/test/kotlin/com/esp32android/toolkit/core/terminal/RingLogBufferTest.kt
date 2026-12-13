package com.esp32android.toolkit.core.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RingLogBufferTest {

    @Test
    fun `evicts oldest entries when exceeding maxLines or maxChars`() {
        val buffer = RingLogBuffer(maxLines = 3, maxChars = 100)
        buffer.append(LogDirection.RX, byteArrayOf(), "line-1")
        buffer.append(LogDirection.RX, byteArrayOf(), "line-2")
        buffer.append(LogDirection.RX, byteArrayOf(), "line-3")
        buffer.append(LogDirection.RX, byteArrayOf(), "line-4")

        val snap = buffer.snapshot()
        assertEquals(3, snap.size)
        assertEquals(listOf("line-2", "line-3", "line-4"), snap.map { it.plainText })

        val filtered = buffer.snapshot("LINE-3")
        assertEquals(1, filtered.size)
        assertEquals("line-3", filtered.first().plainText)

        val exported = buffer.exportText(includeTimestamp = false, asHex = false)
        assertTrue(exported.contains("[RX] line-2"))
    }
}
