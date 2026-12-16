package com.esp32android.toolkit.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.esp32android.toolkit.di.AppContainer
import com.esp32android.toolkit.ui.docs.DocSection
import com.esp32android.toolkit.ui.docs.InlineMarkdownSpan
import com.esp32android.toolkit.ui.docs.MarkdownBlock
import com.esp32android.toolkit.ui.docs.applyTokenPlaceholder
import com.esp32android.toolkit.ui.docs.parseInlineMarkdownSpans
import com.esp32android.toolkit.ui.docs.parseMarkdownBlocks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

private val ShapeCard8 = RoundedCornerShape(8.dp)
private val ShapeCard10 = RoundedCornerShape(10.dp)
private val ShapeTableTop = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp)
private val ShapeTableBottom = RoundedCornerShape(bottomStart = 8.dp, bottomEnd = 8.dp)
private val ShapeQuoteBar = RoundedCornerShape(2.dp)

private val DocAssetCache = ConcurrentHashMap<String, String>()

@Immutable
private data class DocsRenderPalette(
    val inlineCodeBg: Color,
    val inlineCodeFg: Color,
    val cardBg: Color,
    val codeBlockBg: Color,
    val quoteBg: Color,
    val tableBg: Color,
    val tableHeaderDivider: Color,
    val tableRowDivider: Color,
    val primary: Color,
    val onSurface: Color,
    val onSurfaceVariant: Color,
)

@Immutable
private sealed interface RenderedDocItem {
    val id: String
    val contentType: String

    @Immutable
    data class Frontmatter(
        override val id: String,
        val raw: String,
        val hasSpacerAbove: Boolean,
    ) : RenderedDocItem {
        override val contentType: String = "frontmatter"
    }

    @Immutable
    data class Heading(
        override val id: String,
        val level: Int,
        val text: AnnotatedString,
        val hasSpacerAbove: Boolean,
    ) : RenderedDocItem {
        override val contentType: String = "heading"
    }

    @Immutable
    data class CodeBlock(
        override val id: String,
        val languageLabel: String,
        val code: String,
        val hasSpacerAbove: Boolean,
    ) : RenderedDocItem {
        override val contentType: String = "code_block"
    }

    @Immutable
    data class Quote(
        override val id: String,
        val text: AnnotatedString,
        val hasSpacerAbove: Boolean,
    ) : RenderedDocItem {
        override val contentType: String = "quote"
    }

    @Immutable
    data class BulletItem(
        override val id: String,
        val text: AnnotatedString,
        val hasSpacerAbove: Boolean,
    ) : RenderedDocItem {
        override val contentType: String = "bullet_item"
    }

    @Immutable
    data class TableHeaderRow(
        override val id: String,
        val headers: List<AnnotatedString>,
        val hasRows: Boolean,
        val hasSpacerAbove: Boolean,
    ) : RenderedDocItem {
        override val contentType: String = "table_header"
    }

    @Immutable
    data class TableBodyRow(
        override val id: String,
        val cells: List<AnnotatedString>,
        val columnCount: Int,
        val isLastRow: Boolean,
    ) : RenderedDocItem {
        override val contentType: String = "table_row"
    }

    @Immutable
    data class Divider(
        override val id: String,
        val hasSpacerAbove: Boolean,
    ) : RenderedDocItem {
        override val contentType: String = "divider"
    }

    @Immutable
    data class Paragraph(
        override val id: String,
        val text: AnnotatedString,
        val hasSpacerAbove: Boolean,
    ) : RenderedDocItem {
        override val contentType: String = "paragraph"
    }
}

@Immutable
private data class RawDocChunk(
    val id: String,
    val text: String,
)

@Immutable
private data class PreparedDoc(
    val section: DocSection,
    val displayText: String,
    val supportsTokenFill: Boolean,
    val items: List<RenderedDocItem>,
    val rawChunks: List<RawDocChunk>,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocsScreen(
    initialSection: String,
    appContainer: AppContainer,
    onBack: () -> Unit,
    onNotify: (String) -> Unit,
) {
    val context = LocalContext.current
    val controller = appContainer.bridgeController

    // 仅订阅 localMcpToken 变化，隔离后台状态秒级心跳引起的整页无效重组
    val localMcpToken by remember(controller) {
        controller.uiState
            .map { it.localMcpToken }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = controller.uiState.value.localMcpToken)

    var selectedSectionKey by rememberSaveable { mutableStateOf(DocSection.fromKey(initialSection).key) }
    var rawMode by rememberSaveable { mutableStateOf(false) }
    var fillLocalToken by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(initialSection) {
        selectedSectionKey = DocSection.fromKey(initialSection).key
    }

    val currentSection = DocSection.fromKey(selectedSectionKey)
    val selectedIndex = DocSection.entries.indexOf(currentSection).coerceAtLeast(0)

    LaunchedEffect(fillLocalToken, localMcpToken) {
        if (fillLocalToken && localMcpToken.isBlank()) {
            controller.ensureLocalMcpToken()
        }
    }

    val colorScheme = MaterialTheme.colorScheme
    val palette = remember(colorScheme) {
        DocsRenderPalette(
            inlineCodeBg = colorScheme.surfaceVariant,
            inlineCodeFg = colorScheme.onSurfaceVariant,
            cardBg = colorScheme.surfaceVariant.copy(alpha = 0.55f),
            codeBlockBg = colorScheme.surfaceVariant.copy(alpha = 0.72f),
            quoteBg = colorScheme.primaryContainer.copy(alpha = 0.42f),
            tableBg = colorScheme.surfaceVariant.copy(alpha = 0.45f),
            tableHeaderDivider = colorScheme.outlineVariant,
            tableRowDivider = colorScheme.outlineVariant.copy(alpha = 0.5f),
            primary = colorScheme.primary,
            onSurface = colorScheme.onSurface,
            onSurfaceVariant = colorScheme.onSurfaceVariant,
        )
    }

    val effectiveToken = if (fillLocalToken) localMcpToken else ""

    val preparedDoc by produceState<PreparedDoc?>(
        initialValue = null,
        key1 = currentSection,
        key2 = effectiveToken,
        key3 = palette,
    ) {
        value = withContext(Dispatchers.Default) {
            prepareDocument(
                context = context,
                section = currentSection,
                token = effectiveToken,
                fillLocalToken = fillLocalToken,
                palette = palette,
            )
        }
    }

    val renderedListState = rememberLazyListState()
    val rawListState = rememberLazyListState()
    LaunchedEffect(currentSection, rawMode) {
        if (rawMode) {
            rawListState.scrollToItem(0)
        } else {
            renderedListState.scrollToItem(0)
        }
    }

    val copyToClipboard = remember(context, onNotify) {
        { label: String, text: String ->
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText(label, text))
            onNotify("已复制$label")
        }
    }
    val onCopyCode = remember(copyToClipboard) {
        { code: String -> copyToClipboard("代码片段", code) }
    }

    val activeDoc = preparedDoc

    Column(modifier = Modifier.fillMaxSize()) {
        // 极简 1 行顶栏：左返回 + 标题 + 右仅保留 2 个无边框轻文字操作
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = onBack,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text("← 返回", maxLines = 1)
            }
            Text(
                text = "文档与 Skills",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = { rawMode = !rawMode },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(if (rawMode) "排版" else "原文", maxLines = 1)
            }
            TextButton(
                enabled = activeDoc != null,
                onClick = {
                    activeDoc?.let { copyToClipboard(currentSection.title, it.displayText) }
                },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text("复制", maxLines = 1)
            }
        }

        // 标准下划线 Tab 分页栏
        PrimaryScrollableTabRow(
            selectedTabIndex = selectedIndex,
            edgePadding = 12.dp,
            divider = { HorizontalDivider() },
        ) {
            DocSection.entries.forEach { section ->
                Tab(
                    selected = section == currentSection,
                    onClick = { selectedSectionKey = section.key },
                    text = { Text(section.title, maxLines = 1) },
                )
            }
        }

        // 轻量化 Token 替换条（仅在当前文档包含占位符时显示 1 条）
        if (activeDoc?.supportsTokenFill == true) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colorScheme.secondaryContainer.copy(alpha = 0.45f))
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (fillLocalToken) "已代入当前手机本机 Token" else "文档中 Token 已脱敏 (<YOUR_TOKEN>)",
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = { fillLocalToken = !fillLocalToken },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) {
                    Text(if (fillLocalToken) "还原" else "代入本机 Token", maxLines = 1)
                }
            }
        }

        if (activeDoc == null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "正在载入 ${currentSection.title}…",
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                )
            }
        } else if (rawMode) {
            // 原文模式：按行分块在 LazyColumn 中流式渲染，外层仅保留 1 个 SelectionContainer 支持划词
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 14.dp, vertical = 10.dp)
                    .clip(ShapeCard10)
                    .background(palette.cardBg),
            ) {
                SelectionContainer(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = rawListState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(14.dp),
                    ) {
                        items(
                            items = activeDoc.rawChunks,
                            key = { it.id },
                            contentType = { "raw_chunk" },
                        ) { chunk ->
                            Text(
                                text = chunk.text,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = palette.onSurface,
                            )
                        }
                    }
                }
            }
        } else {
            // 排版模式：全预构建 AnnotatedString + 按行虚拟化表格 + 零逐项 SelectionContainer
            LazyColumn(
                state = renderedListState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            ) {
                items(
                    items = activeDoc.items,
                    key = { it.id },
                    contentType = { it.contentType },
                ) { item ->
                    RenderedDocItemRow(
                        item = item,
                        palette = palette,
                        onCopyCode = onCopyCode,
                    )
                }
            }
        }
    }
}

private fun prepareDocument(
    context: Context,
    section: DocSection,
    token: String,
    fillLocalToken: Boolean,
    palette: DocsRenderPalette,
): PreparedDoc {
    val rawContent = DocAssetCache.getOrPut(section.assetPath) {
        runCatching {
            context.assets.open(section.assetPath).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrElse { err ->
            "# 读取文档失败\n\n未能加载 `${section.assetPath}`：${err.message}"
        }
    }
    val supportsTokenFill = rawContent.contains("<YOUR_TOKEN>") || rawContent.contains("<TOKEN>")
    val displayText = applyTokenPlaceholder(rawContent, token, fillLocalToken)
    val blocks = parseMarkdownBlocks(displayText)

    val items = buildList {
        blocks.forEachIndexed { blockIdx, block ->
            val hasSpacerAbove = blockIdx > 0
            val prefix = "${section.key}_$blockIdx"
            when (block) {
                is MarkdownBlock.Frontmatter -> add(
                    RenderedDocItem.Frontmatter(
                        id = prefix,
                        raw = block.raw,
                        hasSpacerAbove = hasSpacerAbove,
                    ),
                )

                is MarkdownBlock.Heading -> add(
                    RenderedDocItem.Heading(
                        id = prefix,
                        level = block.level,
                        text = buildInlineAnnotatedString(block.text, palette.inlineCodeBg, palette.inlineCodeFg),
                        hasSpacerAbove = hasSpacerAbove,
                    ),
                )

                is MarkdownBlock.CodeBlock -> add(
                    RenderedDocItem.CodeBlock(
                        id = prefix,
                        languageLabel = block.language.ifBlank { "code" }.uppercase(),
                        code = block.code,
                        hasSpacerAbove = hasSpacerAbove,
                    ),
                )

                is MarkdownBlock.Quote -> add(
                    RenderedDocItem.Quote(
                        id = prefix,
                        text = buildInlineAnnotatedString(block.text, palette.inlineCodeBg, palette.inlineCodeFg),
                        hasSpacerAbove = hasSpacerAbove,
                    ),
                )

                is MarkdownBlock.BulletItem -> add(
                    RenderedDocItem.BulletItem(
                        id = prefix,
                        text = buildInlineAnnotatedString(block.text, palette.inlineCodeBg, palette.inlineCodeFg),
                        hasSpacerAbove = hasSpacerAbove,
                    ),
                )

                is MarkdownBlock.Table -> {
                    val headerAnnotated = block.headers.map {
                        buildInlineAnnotatedString(it, palette.inlineCodeBg, palette.inlineCodeFg)
                    }
                    add(
                        RenderedDocItem.TableHeaderRow(
                            id = "${prefix}_th",
                            headers = headerAnnotated,
                            hasRows = block.rows.isNotEmpty(),
                            hasSpacerAbove = hasSpacerAbove,
                        ),
                    )
                    block.rows.forEachIndexed { rowIdx, cells ->
                        val cellAnnotated = block.headers.indices.map { colIdx ->
                            buildInlineAnnotatedString(
                                cells.getOrElse(colIdx) { "" },
                                palette.inlineCodeBg,
                                palette.inlineCodeFg,
                            )
                        }
                        add(
                            RenderedDocItem.TableBodyRow(
                                id = "${prefix}_tr_$rowIdx",
                                cells = cellAnnotated,
                                columnCount = block.headers.size,
                                isLastRow = rowIdx == block.rows.lastIndex,
                            ),
                        )
                    }
                }

                MarkdownBlock.Divider -> add(
                    RenderedDocItem.Divider(
                        id = prefix,
                        hasSpacerAbove = hasSpacerAbove,
                    ),
                )

                is MarkdownBlock.Paragraph -> add(
                    RenderedDocItem.Paragraph(
                        id = prefix,
                        text = buildInlineAnnotatedString(block.text, palette.inlineCodeBg, palette.inlineCodeFg),
                        hasSpacerAbove = hasSpacerAbove,
                    ),
                )
            }
        }
    }

    val rawLines = displayText.split('\n')
    val rawChunks = rawLines.chunked(16).mapIndexed { idx, chunk ->
        RawDocChunk(
            id = "${section.key}_raw_$idx",
            text = chunk.joinToString("\n"),
        )
    }

    return PreparedDoc(
        section = section,
        displayText = displayText,
        supportsTokenFill = supportsTokenFill,
        items = items,
        rawChunks = rawChunks,
    )
}

@Composable
private fun RenderedDocItemRow(
    item: RenderedDocItem,
    palette: DocsRenderPalette,
    onCopyCode: (String) -> Unit,
) {
    val typography = MaterialTheme.typography
    when (item) {
        is RenderedDocItem.Frontmatter -> {
            var expanded by rememberSaveable(item.id) { mutableStateOf(false) }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = if (item.hasSpacerAbove) 10.dp else 0.dp)
                    .clip(ShapeCard8)
                    .background(palette.cardBg)
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Skill 元数据 (YAML Frontmatter)",
                        style = typography.labelMedium,
                        color = palette.onSurfaceVariant,
                    )
                    Text(
                        text = if (expanded) "收起 ▲" else "展开 ▾",
                        style = typography.labelSmall,
                        color = palette.primary,
                    )
                }
                if (expanded) {
                    Text(
                        text = item.raw,
                        style = typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = palette.onSurfaceVariant,
                    )
                }
            }
        }

        is RenderedDocItem.Heading -> {
            val style: TextStyle = when (item.level) {
                1 -> typography.titleLarge
                2 -> typography.titleMedium
                else -> typography.titleSmall
            }
            val topGap = when {
                !item.hasSpacerAbove -> 0.dp
                item.level <= 2 -> 12.dp
                else -> 10.dp
            }
            Text(
                text = item.text,
                style = style,
                fontWeight = FontWeight.SemiBold,
                color = palette.onSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = topGap),
            )
        }

        is RenderedDocItem.CodeBlock -> {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = if (item.hasSpacerAbove) 10.dp else 0.dp)
                    .clip(ShapeCard10)
                    .background(palette.codeBlockBg)
                    .padding(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = item.languageLabel,
                        style = typography.labelSmall,
                        color = palette.onSurfaceVariant,
                    )
                    TextButton(
                        onClick = { onCopyCode(item.code) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text("复制", maxLines = 1)
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = item.code,
                        style = typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = palette.onSurface,
                    )
                }
            }
        }

        is RenderedDocItem.Quote -> {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = if (item.hasSpacerAbove) 10.dp else 0.dp)
                    .clip(ShapeCard8)
                    .background(palette.quoteBg)
                    .padding(10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Box(
                    modifier = Modifier
                        .padding(end = 8.dp, top = 2.dp)
                        .width(3.dp)
                        .height(18.dp)
                        .background(palette.primary, ShapeQuoteBar),
                )
                Text(
                    text = item.text,
                    style = typography.bodySmall,
                    color = palette.onSurface,
                )
            }
        }

        is RenderedDocItem.BulletItem -> {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = if (item.hasSpacerAbove) 8.dp else 0.dp, start = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "•",
                    style = typography.bodySmall,
                    color = palette.primary,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = item.text,
                    style = typography.bodySmall,
                    color = palette.onSurface,
                )
            }
        }

        is RenderedDocItem.TableHeaderRow -> {
            val shape = if (item.hasRows) ShapeTableTop else ShapeCard8
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = if (item.hasSpacerAbove) 10.dp else 0.dp)
                    .clip(shape)
                    .background(palette.tableBg)
                    .padding(horizontal = 10.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item.headers.forEachIndexed { colIdx, head ->
                        Text(
                            text = head,
                            style = typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.onSurface,
                            modifier = Modifier.weight(if (colIdx == item.headers.lastIndex) 2f else 1f),
                        )
                    }
                }
                if (item.hasRows) {
                    HorizontalDivider(color = palette.tableHeaderDivider)
                }
            }
        }

        is RenderedDocItem.TableBodyRow -> {
            val shape = if (item.isLastRow) ShapeTableBottom else RectangleShape
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(palette.tableBg)
                    .padding(horizontal = 10.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 5.dp, bottom = if (item.isLastRow) 8.dp else 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item.cells.forEachIndexed { colIdx, cell ->
                        Text(
                            text = cell,
                            style = typography.labelSmall,
                            color = palette.onSurface,
                            modifier = Modifier.weight(if (colIdx == item.columnCount - 1) 2f else 1f),
                        )
                    }
                }
                if (!item.isLastRow) {
                    HorizontalDivider(color = palette.tableRowDivider)
                }
            }
        }

        is RenderedDocItem.Divider -> {
            HorizontalDivider(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = if (item.hasSpacerAbove) 12.dp else 2.dp, bottom = 2.dp),
            )
        }

        is RenderedDocItem.Paragraph -> {
            Text(
                text = item.text,
                style = typography.bodySmall,
                color = palette.onSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = if (item.hasSpacerAbove) 10.dp else 0.dp),
            )
        }
    }
}

private fun buildInlineAnnotatedString(
    text: String,
    codeBg: Color,
    codeFg: Color,
): AnnotatedString {
    if (text.isEmpty()) return AnnotatedString("")
    if (!text.contains('*') && !text.contains('`')) return AnnotatedString(text)

    val spans = parseInlineMarkdownSpans(text)
    if (spans.size == 1 && spans[0] is InlineMarkdownSpan.Plain) {
        return AnnotatedString((spans[0] as InlineMarkdownSpan.Plain).text)
    }

    val boldStyle = SpanStyle(fontWeight = FontWeight.SemiBold)
    val codeStyle = SpanStyle(
        fontFamily = FontFamily.Monospace,
        background = codeBg,
        color = codeFg,
    )
    val boldCodeStyle = SpanStyle(
        fontWeight = FontWeight.SemiBold,
        fontFamily = FontFamily.Monospace,
        background = codeBg,
        color = codeFg,
    )

    return buildAnnotatedString {
        spans.forEach { span ->
            when (span) {
                is InlineMarkdownSpan.Plain -> append(span.text)
                is InlineMarkdownSpan.Bold -> withStyle(boldStyle) { append(span.text) }
                is InlineMarkdownSpan.Code -> withStyle(codeStyle) { append(" ${span.text} ") }
                is InlineMarkdownSpan.BoldCode -> withStyle(boldCodeStyle) { append(" ${span.text} ") }
            }
        }
    }
}
