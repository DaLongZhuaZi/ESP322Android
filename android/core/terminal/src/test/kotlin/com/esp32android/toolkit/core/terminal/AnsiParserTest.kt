package com.esp32android.toolkit.core.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnsiParserTest {

    @Test
    fun `parse esp-idf colored log and strip ansi sequences`() {
        val raw = "\u001B[0;32mI (123) main: \u001B[1;33mready\u001B[0m done"
        val segments = AnsiParser.parse(raw)

        assertEquals(3, segments.size)
        assertEquals("I (123) main: ", segments[0].text)
        assertEquals(AnsiColor.GREEN, segments[0].color)
        assertFalse(segments[0].bold)

        assertEquals("ready", segments[1].text)
        assertEquals(AnsiColor.YELLOW, segments[1].color)
        assertTrue(segments[1].bold)

        assertEquals(" done", segments[2].text)
        assertEquals(AnsiColor.DEFAULT, segments[2].color)
        assertFalse(segments[2].bold)

        assertEquals("I (123) main: ready done", AnsiParser.stripAnsi(raw))
    }
}
