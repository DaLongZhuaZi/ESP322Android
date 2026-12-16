package com.esp32android.toolkit

import com.esp32android.toolkit.ui.docs.DocSection
import com.esp32android.toolkit.ui.docs.InlineMarkdownSpan
import com.esp32android.toolkit.ui.docs.MarkdownBlock
import com.esp32android.toolkit.ui.docs.applyTokenPlaceholder
import com.esp32android.toolkit.ui.docs.parseInlineMarkdownSpans
import com.esp32android.toolkit.ui.docs.parseMarkdownBlocks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DocsMarkdownParserTest {

    @Test
    fun `doc section resolution handles known keys and unknown fallback`() {
        assertEquals(DocSection.SKILL, DocSection.fromKey(null))
        assertEquals(DocSection.SKILL, DocSection.fromKey("unknown"))
        assertEquals(DocSection.LOCAL_MCP, DocSection.fromKey("local_mcp"))
        assertEquals(DocSection.TERMUX, DocSection.fromKey("TERMUX"))
        assertEquals(DocSection.API, DocSection.fromKey("api"))
        assertEquals("Agent Skill", DocSection.SKILL.title)
        assertEquals("API 规范", DocSection.API.title)
    }

    @Test
    fun `parser extracts frontmatter, headings, code blocks, quotes, lists, tables and dividers`() {
        val sample = """
            ---
            name: espbridge
            description: test
            ---

            # 主标题

            > 这是一段提示

            ## 二级标题

            - 第一条说明
            1. 第二条步骤

            | 退出码 | 含义 |
            | :--- | :--- |
            | `0` | 执行成功 |
            | `10` | 节点不可达 |

            ---

            ```bash
            espbridge devices --json
            ```

            普通收尾段落。
        """.trimIndent()

        val blocks = parseMarkdownBlocks(sample)
        assertTrue(blocks[0] is MarkdownBlock.Frontmatter)
        assertEquals("name: espbridge\ndescription: test", (blocks[0] as MarkdownBlock.Frontmatter).raw)

        assertEquals(MarkdownBlock.Heading(1, "主标题"), blocks[1])
        assertEquals(MarkdownBlock.Quote("这是一段提示"), blocks[2])
        assertEquals(MarkdownBlock.Heading(2, "二级标题"), blocks[3])
        assertEquals(MarkdownBlock.BulletItem("第一条说明"), blocks[4])
        assertEquals(MarkdownBlock.BulletItem("1. 第二条步骤"), blocks[5])
        assertEquals(
            MarkdownBlock.Table(
                headers = listOf("退出码", "含义"),
                rows = listOf(
                    listOf("`0`", "执行成功"),
                    listOf("`10`", "节点不可达"),
                ),
            ),
            blocks[6],
        )
        assertEquals(MarkdownBlock.Divider, blocks[7])
        assertEquals(MarkdownBlock.CodeBlock("bash", "espbridge devices --json"), blocks[8])
        assertEquals(MarkdownBlock.Paragraph("普通收尾段落。"), blocks[9])
    }

    @Test
    fun `token placeholder substitution only applies when enabled and token non-blank`() {
        val tpl = "Bearer <YOUR_TOKEN> / ESPBRIDGE_TOKEN=<TOKEN>"
        assertEquals(tpl, applyTokenPlaceholder(tpl, "esp_tok_123", enabled = false))
        assertEquals(tpl, applyTokenPlaceholder(tpl, "", enabled = true))
        val replaced = applyTokenPlaceholder(tpl, "esp_tok_123", enabled = true)
        assertEquals("Bearer esp_tok_123 / ESPBRIDGE_TOKEN=esp_tok_123", replaced)
        assertFalse(replaced.contains("<YOUR_TOKEN>"))
    }

    @Test
    fun `inline markdown span parser supports plain text and nested code inside bold`() {
        assertEquals(
            listOf(InlineMarkdownSpan.Plain("纯文本快速路径")),
            parseInlineMarkdownSpans("纯文本快速路径"),
        )
        assertEquals(
            listOf(
                InlineMarkdownSpan.Plain("前置 "),
                InlineMarkdownSpan.Bold("仅 "),
                InlineMarkdownSpan.BoldCode("full-control"),
                InlineMarkdownSpan.Bold(" 可用"),
                InlineMarkdownSpan.Plain(" 与 "),
                InlineMarkdownSpan.Code("--json"),
            ),
            parseInlineMarkdownSpans("前置 **仅 `full-control` 可用** 与 `--json`"),
        )
    }
}
