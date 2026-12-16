package com.esp32android.toolkit.ui.docs

/**
 * App 内离线文档与 Agent Skills 的 4 个固定分区。
 */
enum class DocSection(
    val key: String,
    val title: String,
    val assetPath: String,
) {
    SKILL("skill", "Agent Skill", "docs/SKILL.md"),
    LOCAL_MCP("local_mcp", "本机 MCP", "docs/local_mcp.md"),
    TERMUX("termux", "Termux", "docs/termux_serial_bridge.md"),
    API("api", "API 规范", "docs/bridge_api_v1.md");

    companion object {
        fun fromKey(key: String?): DocSection {
            val normalized = key?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.key == normalized } ?: SKILL
        }
    }
}

/**
 * 轻量级纯 Kotlin Markdown 块结构模型，用于无外部依赖安全渲染与代码块逐段复制。
 */
sealed interface MarkdownBlock {
    data class Frontmatter(val raw: String) : MarkdownBlock
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class CodeBlock(val language: String, val code: String) : MarkdownBlock
    data class Quote(val text: String) : MarkdownBlock
    data class BulletItem(val text: String) : MarkdownBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MarkdownBlock
    data object Divider : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
}

/**
 * 按需将文档中的 `<YOUR_TOKEN>` / `<TOKEN>` 占位符替换为当前生成的本机 Token。
 */
fun applyTokenPlaceholder(raw: String, token: String, enabled: Boolean): String {
    if (!enabled || token.isBlank()) return raw
    return raw
        .replace("<YOUR_TOKEN>", token)
        .replace("<TOKEN>", token)
}

/**
 * 将 Markdown 文本拆分为结构化块列表，支持 YAML Frontmatter、围栏代码块、标题、引用、列表、表格、分割线与段落。
 */
fun parseMarkdownBlocks(raw: String): List<MarkdownBlock> {
    val lines = raw.replace("\r\n", "\n").split('\n')
    if (lines.isEmpty()) return emptyList()

    val blocks = mutableListOf<MarkdownBlock>()
    var i = 0

    // 识别文件头部 YAML Frontmatter
    if (lines.firstOrNull()?.trim() == "---") {
        val fmLines = mutableListOf<String>()
        var j = 1
        var closed = false
        while (j < lines.size) {
            if (lines[j].trim() == "---") {
                closed = true
                j++
                break
            }
            fmLines.add(lines[j])
            j++
        }
        if (closed && fmLines.isNotEmpty()) {
            blocks.add(MarkdownBlock.Frontmatter(fmLines.joinToString("\n")))
            i = j
        }
    }

    val paragraphBuf = mutableListOf<String>()
    fun flushParagraph() {
        if (paragraphBuf.isNotEmpty()) {
            blocks.add(MarkdownBlock.Paragraph(paragraphBuf.joinToString("\n")))
            paragraphBuf.clear()
        }
    }

    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()

        // 围栏代码块
        if (trimmed.startsWith("```")) {
            flushParagraph()
            val lang = trimmed.removePrefix("```").trim()
            val codeLines = mutableListOf<String>()
            i++
            while (i < lines.size && !lines[i].trim().startsWith("```")) {
                codeLines.add(lines[i])
                i++
            }
            if (i < lines.size && lines[i].trim().startsWith("```")) {
                i++
            }
            blocks.add(MarkdownBlock.CodeBlock(language = lang, code = codeLines.joinToString("\n")))
            continue
        }

        if (trimmed.isEmpty()) {
            flushParagraph()
            i++
            continue
        }

        if (trimmed == "---" || trimmed == "***") {
            flushParagraph()
            blocks.add(MarkdownBlock.Divider)
            i++
            continue
        }

        val headingMatch = HEADING_REGEX.matchEntire(trimmed)
        if (headingMatch != null) {
            flushParagraph()
            val level = headingMatch.groupValues[1].length.coerceIn(1, 4)
            val text = headingMatch.groupValues[2].trim()
            blocks.add(MarkdownBlock.Heading(level = level, text = text))
            i++
            continue
        }

        if (trimmed.startsWith(">")) {
            flushParagraph()
            val quoteLines = mutableListOf<String>()
            while (i < lines.size && lines[i].trim().startsWith(">")) {
                quoteLines.add(lines[i].trim().removePrefix(">").trim())
                i++
            }
            blocks.add(MarkdownBlock.Quote(quoteLines.joinToString("\n")))
            continue
        }

        // 连续 Markdown 表格行（至少两行以 | 开头）
        if (isTableRow(trimmed) && i + 1 < lines.size && isTableRow(lines[i + 1].trim())) {
            flushParagraph()
            val rawTableLines = mutableListOf<String>()
            while (i < lines.size && isTableRow(lines[i].trim())) {
                rawTableLines.add(lines[i].trim())
                i++
            }
            val parsedTable = parseTableLines(rawTableLines)
            if (parsedTable != null) {
                blocks.add(parsedTable)
            } else {
                blocks.add(MarkdownBlock.Paragraph(rawTableLines.joinToString("\n")))
            }
            continue
        }

        val bulletText = extractBulletText(trimmed)
        if (bulletText != null) {
            flushParagraph()
            blocks.add(MarkdownBlock.BulletItem(bulletText))
            i++
            continue
        }

        paragraphBuf.add(trimmed)
        i++
    }

    flushParagraph()
    return blocks
}

private val HEADING_REGEX = Regex("^(#{1,4})\\s+(.+)$")
private val ORDERED_LIST_REGEX = Regex("^(\\d+\\.\\s+.+)$")
private val TABLE_DIVIDER_CELL_REGEX = Regex("^:?-{2,}:?$")

private fun isTableRow(trimmed: String): Boolean =
    trimmed.startsWith("|") && trimmed.count { it == '|' } >= 2

private fun splitTableCells(row: String): List<String> =
    row.removePrefix("|")
        .removeSuffix("|")
        .split('|')
        .map { it.trim() }

private fun isTableDividerRow(cells: List<String>): Boolean =
    cells.isNotEmpty() && cells.all { it.isNotEmpty() && TABLE_DIVIDER_CELL_REGEX.matches(it) }

private fun parseTableLines(rawLines: List<String>): MarkdownBlock.Table? {
    val parsed = rawLines.map(::splitTableCells).filter { it.isNotEmpty() }
    if (parsed.size < 2) return null
    val headers = parsed.first()
    val rows = parsed.drop(1).filterNot(::isTableDividerRow)
    if (headers.isEmpty()) return null
    return MarkdownBlock.Table(headers = headers, rows = rows)
}

private fun extractBulletText(trimmed: String): String? {
    if (trimmed.startsWith("- ") || trimmed.startsWith("* ")) {
        return trimmed.substring(2).trim()
    }
    if (ORDERED_LIST_REGEX.matches(trimmed)) {
        return trimmed
    }
    return null
}

/**
 * 内联 Markdown 片段类型：用于一次性预构建富文本并支持粗体内嵌套行内代码。
 */
internal sealed interface InlineMarkdownSpan {
    data class Plain(val text: String) : InlineMarkdownSpan
    data class Bold(val text: String) : InlineMarkdownSpan
    data class Code(val text: String) : InlineMarkdownSpan
    data class BoldCode(val text: String) : InlineMarkdownSpan
}

/**
 * 将单段内联文本拆分为有序片段列表，支持 `**粗体**`、`` `行内代码` `` 以及 `**粗体内嵌套 \`代码\`**`。
 */
internal fun parseInlineMarkdownSpans(text: String): List<InlineMarkdownSpan> {
    if (text.isEmpty()) return emptyList()
    if (!text.contains('*') && !text.contains('`')) {
        return listOf(InlineMarkdownSpan.Plain(text))
    }

    val spans = mutableListOf<InlineMarkdownSpan>()
    val plainBuf = StringBuilder()

    fun flushPlain() {
        if (plainBuf.isNotEmpty()) {
            spans.add(InlineMarkdownSpan.Plain(plainBuf.toString()))
            plainBuf.setLength(0)
        }
    }

    var i = 0
    val len = text.length
    while (i < len) {
        if (text.startsWith("**", i)) {
            val end = text.indexOf("**", startIndex = i + 2)
            if (end > i + 2) {
                flushPlain()
                appendBoldSegmentSpans(text.substring(i + 2, end), spans)
                i = end + 2
                continue
            }
        }
        if (text[i] == '`') {
            val end = text.indexOf('`', startIndex = i + 1)
            if (end > i + 1) {
                flushPlain()
                spans.add(InlineMarkdownSpan.Code(text.substring(i + 1, end)))
                i = end + 1
                continue
            }
        }
        plainBuf.append(text[i])
        i++
    }
    flushPlain()
    return spans
}

private fun appendBoldSegmentSpans(
    segment: String,
    out: MutableList<InlineMarkdownSpan>,
) {
    if (!segment.contains('`')) {
        out.add(InlineMarkdownSpan.Bold(segment))
        return
    }
    val boldBuf = StringBuilder()
    fun flushBold() {
        if (boldBuf.isNotEmpty()) {
            out.add(InlineMarkdownSpan.Bold(boldBuf.toString()))
            boldBuf.setLength(0)
        }
    }
    var i = 0
    val len = segment.length
    while (i < len) {
        if (segment[i] == '`') {
            val end = segment.indexOf('`', startIndex = i + 1)
            if (end > i + 1) {
                flushBold()
                out.add(InlineMarkdownSpan.BoldCode(segment.substring(i + 1, end)))
                i = end + 1
                continue
            }
        }
        boldBuf.append(segment[i])
        i++
    }
    flushBold()
}
