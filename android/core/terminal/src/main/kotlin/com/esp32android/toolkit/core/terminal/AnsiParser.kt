package com.esp32android.toolkit.core.terminal

/**
 * ANSI SGR 前景色枚举，覆盖标准 8 色与高亮 8 色（常见于 ESP-IDF 彩色日志）。
 */
enum class AnsiColor {
    DEFAULT,
    BLACK,
    RED,
    GREEN,
    YELLOW,
    BLUE,
    MAGENTA,
    CYAN,
    WHITE,
    BRIGHT_BLACK,
    BRIGHT_RED,
    BRIGHT_GREEN,
    BRIGHT_YELLOW,
    BRIGHT_BLUE,
    BRIGHT_MAGENTA,
    BRIGHT_CYAN,
    BRIGHT_WHITE,
}

/**
 * 解析后的文本片段，携带前景颜色与粗体样式。
 */
data class AnsiSegment(
    val text: String,
    val color: AnsiColor = AnsiColor.DEFAULT,
    val bold: Boolean = false,
)

/**
 * ANSI/VT100 转义序列解析器。
 */
object AnsiParser {
    private val sgrRegex = Regex("""\u001B\[([0-9;]*)m""")
    private val otherEscapeRegex = Regex("""\u001B\[[0-9;?]*[A-Za-z]""")

    /**
     * 将含 ANSI SGR 控制码的字符串拆分为带样式的片段列表。
     */
    fun parse(input: String): List<AnsiSegment> {
        if (input.isEmpty()) return emptyList()

        val result = mutableListOf<AnsiSegment>()
        var currentColor = AnsiColor.DEFAULT
        var currentBold = false
        var lastIndex = 0

        for (match in sgrRegex.findAll(input)) {
            if (match.range.first > lastIndex) {
                val plain = stripNonSgrEscapes(input.substring(lastIndex, match.range.first))
                if (plain.isNotEmpty()) {
                    result += AnsiSegment(text = plain, color = currentColor, bold = currentBold)
                }
            }

            val paramsRaw = match.groupValues[1]
            val codes = if (paramsRaw.isEmpty()) {
                listOf(0)
            } else {
                paramsRaw.split(';').mapNotNull { it.toIntOrNull() }
            }

            for (code in codes) {
                when (code) {
                    0 -> {
                        currentColor = AnsiColor.DEFAULT
                        currentBold = false
                    }
                    1 -> currentBold = true
                    22 -> currentBold = false
                    30 -> currentColor = AnsiColor.BLACK
                    31 -> currentColor = AnsiColor.RED
                    32 -> currentColor = AnsiColor.GREEN
                    33 -> currentColor = AnsiColor.YELLOW
                    34 -> currentColor = AnsiColor.BLUE
                    35 -> currentColor = AnsiColor.MAGENTA
                    36 -> currentColor = AnsiColor.CYAN
                    37 -> currentColor = AnsiColor.WHITE
                    39 -> currentColor = AnsiColor.DEFAULT
                    90 -> currentColor = AnsiColor.BRIGHT_BLACK
                    91 -> currentColor = AnsiColor.BRIGHT_RED
                    92 -> currentColor = AnsiColor.BRIGHT_GREEN
                    93 -> currentColor = AnsiColor.BRIGHT_YELLOW
                    94 -> currentColor = AnsiColor.BRIGHT_BLUE
                    95 -> currentColor = AnsiColor.BRIGHT_MAGENTA
                    96 -> currentColor = AnsiColor.BRIGHT_CYAN
                    97 -> currentColor = AnsiColor.BRIGHT_WHITE
                }
            }
            lastIndex = match.range.last + 1
        }

        if (lastIndex < input.length) {
            val tail = stripNonSgrEscapes(input.substring(lastIndex))
            if (tail.isNotEmpty()) {
                result += AnsiSegment(text = tail, color = currentColor, bold = currentBold)
            }
        }
        return result
    }

    /**
     * 剥离所有 ANSI/VT100 转义序列，用于纯文本搜索或文件导出。
     */
    fun stripAnsi(input: String): String {
        if (!input.contains('\u001B')) return input
        return otherEscapeRegex.replace(input, "")
    }

    private fun stripNonSgrEscapes(text: String): String {
        if (!text.contains('\u001B')) return text
        return otherEscapeRegex.replace(text, "")
    }
}
